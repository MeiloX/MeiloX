package com.ljyh.mei.ui.screen.main.library.component

import com.ljyh.mei.utils.DownloadManager.DeleteKind
import com.ljyh.mei.utils.DownloadManager.DeleteTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/** Keeps each system consent request well below MediaStore's per-request limit. */
internal const val SYSTEM_DELETE_BATCH_SIZE = 250

/** Counts targets per kind in declaration order, independent of selection order. */
internal fun batchDeletionSummary(targets: Collection<DeleteTarget>): List<Pair<DeleteKind, Int>> {
    val counts = targets.groupingBy { it.kind }.eachCount()
    return DeleteKind.entries.mapNotNull { kind -> counts[kind]?.let { kind to it } }
}

private val mediaStoreItemUri = Regex("""content://media/[^/?#]+/(audio|video|images)/media/\d+""")

/** MediaStore.createDeleteRequest only accepts URIs of individual media items. */
internal fun isMediaStoreItemUri(path: String): Boolean = mediaStoreItemUri.matches(path)

internal enum class BatchDeletionStep {
    /** Waiting for a system consent request. */
    QUEUED,
    /** Included in the consent dialog that is currently open. */
    REQUESTED,
    /** Removed by the system; the library record still has to be cleared. */
    APPROVED,
    /** Can be removed without system consent. */
    READY,
    DELETED,
    FAILED,
}

internal data class BatchDeletionPlan(val steps: Map<DeleteTarget, BatchDeletionStep>) {
    val isFinished: Boolean get() = steps.values.all { it == BatchDeletionStep.DELETED || it == BatchDeletionStep.FAILED }
    val failed: Set<DeleteTarget> get() = targetsAt(BatchDeletionStep.FAILED).toSet()

    fun targetsAt(step: BatchDeletionStep): List<DeleteTarget> =
        steps.entries.filter { it.value == step }.map { it.key }

    fun move(targets: Collection<DeleteTarget>, step: BatchDeletionStep): BatchDeletionPlan {
        if (targets.isEmpty()) return this
        val moved = targets.toSet()
        return BatchDeletionPlan(steps.mapValues { (target, current) -> if (target in moved) step else current })
    }

    /** Declining consent stops the rest of the batch but keeps cleanup of files already removed. */
    fun resolveRequest(approved: Boolean): BatchDeletionPlan = BatchDeletionPlan(steps.mapValues { (_, step) ->
        when {
            step == BatchDeletionStep.REQUESTED -> if (approved) BatchDeletionStep.APPROVED else BatchDeletionStep.FAILED
            !approved && (step == BatchDeletionStep.QUEUED || step == BatchDeletionStep.READY) -> BatchDeletionStep.FAILED
            else -> step
        }
    })

    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(GZIPOutputStream(bytes)).use { out ->
            out.writeInt(ENCODING_VERSION)
            out.writeInt(steps.size)
            for ((target, step) in steps) {
                out.writeUTF(target.songId)
                out.writeBoolean(target.requestId != null)
                target.requestId?.let(out::writeUTF)
                out.writeUTF(target.path)
                out.writeUTF(target.kind.name)
                out.writeBoolean(target.completed)
                out.writeUTF(step.name)
            }
        }
        return bytes.toByteArray()
    }

    companion object {
        private const val ENCODING_VERSION = 1

        fun start(selection: Set<DeleteTarget>) = BatchDeletionPlan(selection.associateWith {
            if (it.needsSystemDelete) BatchDeletionStep.QUEUED else BatchDeletionStep.READY
        })

        fun decode(bytes: ByteArray): BatchDeletionPlan? = try {
            DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes))).use { input ->
                if (input.readInt() != ENCODING_VERSION) return null
                val steps = LinkedHashMap<DeleteTarget, BatchDeletionStep>()
                repeat(input.readInt()) {
                    val songId = input.readUTF()
                    val requestId = if (input.readBoolean()) input.readUTF() else null
                    val path = input.readUTF()
                    val kind = DeleteKind.valueOf(input.readUTF())
                    val completed = input.readBoolean()
                    steps[DeleteTarget(songId, requestId, path, kind, completed)] =
                        BatchDeletionStep.valueOf(input.readUTF())
                }
                BatchDeletionPlan(steps)
            }
        } catch (_: Exception) {
            null
        }
    }
}

internal interface BatchDeletionBackend<R : Any> {
    suspend fun canRequest(target: DeleteTarget): Boolean
    suspend fun createRequest(targets: List<DeleteTarget>): R
    /** Returns the targets that could not be removed. */
    suspend fun delete(targets: Set<DeleteTarget>, systemDeleted: Set<DeleteTarget>): Set<DeleteTarget>
    fun logFailure(error: Exception) {}
}

internal data class PreparedDeletion<R : Any>(
    val targets: List<DeleteTarget>,
    val rejected: List<DeleteTarget>,
    val request: R?,
)

private suspend fun <T> attempt(backend: BatchDeletionBackend<*>, block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (error: Exception) {
    backend.logFailure(error)
    Result.failure(error)
}

/** Builds one consent request for every eligible target and isolates the ones that fail. */
internal suspend fun <R : Any> prepareSystemDeletion(
    backend: BatchDeletionBackend<R>, candidates: List<DeleteTarget>,
): PreparedDeletion<R> {
    val eligible = candidates.filter { target -> attempt(backend) { backend.canRequest(target) }.getOrDefault(false) }
    if (eligible.isEmpty()) return PreparedDeletion(emptyList(), candidates, null)

    suspend fun create(targets: List<DeleteTarget>) = attempt(backend) { backend.createRequest(targets) }.getOrNull()
    suspend fun accepted(targets: List<DeleteTarget>): List<DeleteTarget> = when {
        create(targets) != null -> targets
        targets.size == 1 -> emptyList()
        else -> targets.chunked((targets.size + 1) / 2).flatMap { accepted(it) }
    }

    var targets = eligible
    var request = create(targets)
    if (request == null && targets.size > 1) {
        targets = targets.chunked((targets.size + 1) / 2).flatMap { accepted(it) }
        if (targets.isNotEmpty()) request = create(targets)
    }
    if (request == null) return PreparedDeletion(emptyList(), candidates, null)
    val included = targets.toSet()
    return PreparedDeletion(targets, candidates.filterNot(included::contains), request)
}

/**
 * Drives a confirmed batch deletion independently of any composition.
 * All calls and [scope] must be confined to a single thread.
 */
internal class BatchDeletionController<R : Any>(
    val id: String,
    private val scope: CoroutineScope,
    private val backend: BatchDeletionBackend<R>,
    restored: BatchDeletionPlan? = null,
) {
    private val _plan = MutableStateFlow(restored)
    /** Null while idle; a finished plan stays until [consumeResult]. */
    val plan: StateFlow<BatchDeletionPlan?> = _plan.asStateFlow()
    private val launcher = MutableStateFlow<((R) -> Unit)?>(null)
    private var driver: Job? = null

    init { drive() }

    fun start(selection: Set<DeleteTarget>) {
        if (_plan.value != null || selection.isEmpty()) return
        _plan.value = BatchDeletionPlan.start(selection)
        drive()
    }

    fun attach(launch: (R) -> Unit) { launcher.value = launch }

    fun detach(launch: (R) -> Unit) { launcher.compareAndSet(launch, null) }

    fun onRequestResult(approved: Boolean) {
        val current = _plan.value ?: return
        if (current.targetsAt(BatchDeletionStep.REQUESTED).isEmpty()) return
        _plan.value = current.resolveRequest(approved)
        drive()
    }

    fun consumeResult(): Set<DeleteTarget>? {
        val current = _plan.value?.takeIf { it.isFinished } ?: return null
        _plan.value = null
        return current.failed
    }

    private fun drive() {
        if (_plan.value == null || driver?.isActive == true) return
        driver = scope.launch {
            try {
                advance()
            } finally {
                driver = null
            }
        }
    }

    private suspend fun advance() {
        while (true) {
            val current = _plan.value ?: return
            if (current.isFinished || current.targetsAt(BatchDeletionStep.REQUESTED).isNotEmpty()) return
            val approved = current.targetsAt(BatchDeletionStep.APPROVED).toSet()
            val queued = current.targetsAt(BatchDeletionStep.QUEUED).take(SYSTEM_DELETE_BATCH_SIZE)
            when {
                // Clear records right away so an abandoned later dialog cannot leave them stale.
                approved.isNotEmpty() -> apply(current, approved, approved)
                queued.isEmpty() -> apply(current, current.targetsAt(BatchDeletionStep.READY).toSet(), emptySet())
                else -> request(current, queued)
            }
        }
    }

    private suspend fun apply(current: BatchDeletionPlan, targets: Set<DeleteTarget>, systemDeleted: Set<DeleteTarget>) {
        val failed = attempt(backend) { backend.delete(targets, systemDeleted) }.getOrDefault(targets)
        _plan.value = current.move(targets - failed, BatchDeletionStep.DELETED).move(failed, BatchDeletionStep.FAILED)
    }

    private suspend fun request(current: BatchDeletionPlan, candidates: List<DeleteTarget>) {
        val prepared = prepareSystemDeletion(backend, candidates)
        val next = current.move(prepared.rejected, BatchDeletionStep.FAILED)
        _plan.value = next
        val request = prepared.request ?: return
        val launch = launcher.filterNotNull().first()
        _plan.value = next.move(prepared.targets, BatchDeletionStep.REQUESTED)
        try {
            launch(request)
        } catch (error: Exception) {
            backend.logFailure(error)
            _plan.value = next.move(prepared.targets, BatchDeletionStep.FAILED)
        }
    }
}
