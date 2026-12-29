package com.ljyh.mei.ui.screen.main.library

import com.ljyh.mei.ui.screen.main.library.component.BatchDeletionBackend
import com.ljyh.mei.ui.screen.main.library.component.BatchDeletionController
import com.ljyh.mei.ui.screen.main.library.component.BatchDeletionPlan
import com.ljyh.mei.ui.screen.main.library.component.BatchDeletionStep
import com.ljyh.mei.ui.screen.main.library.component.SYSTEM_DELETE_BATCH_SIZE
import com.ljyh.mei.ui.screen.main.library.component.batchDeletionSummary
import com.ljyh.mei.ui.screen.main.library.component.isMediaStoreItemUri
import com.ljyh.mei.ui.screen.main.library.component.prepareSystemDeletion
import com.ljyh.mei.utils.DownloadManager.DeleteKind
import com.ljyh.mei.utils.DownloadManager.DeleteTarget
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchDeletionPlanTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val download = DeleteTarget("download", "request", "/music/a.flac")
    private val task = DeleteTarget("task", "request", "", DeleteKind.TASK, completed = false)
    private fun local(id: Int) = DeleteTarget("local_$id", null, "content://media/external/audio/media/$id", DeleteKind.LOCAL)

    private class FakeBackend : BatchDeletionBackend<List<DeleteTarget>> {
        val stale = mutableSetOf<DeleteTarget>()
        val broken = mutableSetOf<DeleteTarget>()
        val unrequestable = mutableSetOf<DeleteTarget>()
        val undeletable = mutableSetOf<DeleteTarget>()
        val deleted = mutableListOf<DeleteTarget>()
        val systemDeleted = mutableSetOf<DeleteTarget>()
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun canRequest(target: DeleteTarget): Boolean {
            check(target !in broken)
            return target !in stale
        }

        override suspend fun createRequest(targets: List<DeleteTarget>): List<DeleteTarget> {
            require(targets.none(unrequestable::contains))
            return targets
        }

        override suspend fun delete(targets: Set<DeleteTarget>, systemDeleted: Set<DeleteTarget>): Set<DeleteTarget> {
            gate?.await()
            this.systemDeleted += systemDeleted
            deleted += targets - undeletable
            return targets intersect undeletable
        }
    }

    private val backend = FakeBackend()
    private val launched = mutableListOf<List<DeleteTarget>>()
    private fun controller(restored: BatchDeletionPlan? = null, attach: Boolean = true) =
        BatchDeletionController("id", scope, backend, restored).also { if (attach) it.attach { request -> launched += request } }

    @Test
    fun summaryOrderIgnoresSelectionOrder() {
        val expected = listOf(DeleteKind.DOWNLOAD to 1, DeleteKind.LOCAL to 2, DeleteKind.TASK to 1)
        assertEquals(expected, batchDeletionSummary(linkedSetOf(task, local(1), download, local(2))))
        assertEquals(expected, batchDeletionSummary(linkedSetOf(local(2), download, task, local(1))))
        assertEquals(listOf(DeleteKind.TASK to 1), batchDeletionSummary(setOf(task)))
    }

    @Test
    fun onlyIndividualMediaStoreItemsAreRequestable() {
        assertTrue(isMediaStoreItemUri(local(7).path))
        assertTrue(isMediaStoreItemUri("content://media/external_primary/audio/media/7"))
        assertFalse(isMediaStoreItemUri("content://media/external/audio/media"))
        assertFalse(isMediaStoreItemUri("content://com.android.providers.media.documents/document/audio%3A7"))
        assertFalse(isMediaStoreItemUri("/music/a.flac"))
    }

    @Test
    fun preparationIsolatesInvalidTargets() = runBlocking {
        val targets = (1..9).map(::local)
        backend.stale += targets[0]
        backend.broken += targets[1]
        backend.unrequestable += setOf(targets[4], targets[8])
        val prepared = prepareSystemDeletion(backend, targets)
        val rejected = listOf(targets[0], targets[1], targets[4], targets[8])
        assertEquals(rejected, prepared.rejected)
        assertEquals(targets - rejected.toSet(), prepared.targets)
        assertEquals(prepared.targets, prepared.request)

        val none = prepareSystemDeletion(backend, rejected)
        assertNull(none.request)
        assertEquals(rejected, none.rejected)
    }

    @Test
    fun partialFailuresDoNotBlockOtherTargets() {
        backend.stale += local(1)
        backend.unrequestable += local(2)
        backend.undeletable += task
        val controller = controller()
        controller.start(linkedSetOf(download, local(1), local(2), local(3), task))
        assertEquals(listOf(listOf(local(3))), launched)
        assertNull(controller.consumeResult())
        controller.onRequestResult(true)
        assertEquals(setOf(local(3), download), backend.deleted.toSet())
        assertEquals(setOf(local(3)), backend.systemDeleted)
        assertEquals(setOf(local(1), local(2), task), controller.consumeResult())
        assertNull(controller.plan.value)
    }

    @Test
    fun directTargetsProceedWhenNoLocalTargetIsRequestable() {
        backend.stale += local(1)
        val controller = controller()
        controller.start(setOf(local(1), download, task))
        assertTrue(launched.isEmpty())
        assertEquals(setOf(download, task), backend.deleted.toSet())
        assertEquals(setOf(local(1)), controller.consumeResult())
    }

    @Test
    fun launchFailureOnlyAffectsThatRequest() {
        val controller = controller(attach = false)
        controller.attach { throw IllegalStateException("No handler") }
        controller.start(setOf(local(1), download))
        assertEquals(listOf(download), backend.deleted)
        assertEquals(setOf(local(1)), controller.consumeResult())
    }

    @Test
    fun restoredPlanAcceptsResultAndContinuesWithLaterBatches() {
        val locals = (0..SYSTEM_DELETE_BATCH_SIZE).map(::local)
        val original = controller()
        original.start((locals + download).toSet())
        assertEquals(SYSTEM_DELETE_BATCH_SIZE, launched.single().size)

        val saved = BatchDeletionPlan.decode(requireNotNull(original.plan.value).encode())
        assertEquals(original.plan.value, saved)
        val restored = controller(saved)
        assertEquals("An open consent dialog must not be launched twice", 1, launched.size)
        restored.onRequestResult(true)
        assertEquals(locals.dropLast(1), backend.deleted)
        assertEquals(listOf(locals.last()), launched.last())
        restored.onRequestResult(true)
        assertEquals(emptySet<DeleteTarget>(), restored.consumeResult())
        assertEquals(locals.size + 1, backend.deleted.size)
    }

    @Test
    fun decliningConsentStopsRemainingWorkAfterCleaningApprovedFiles() {
        val locals = (0..SYSTEM_DELETE_BATCH_SIZE).map(::local)
        val controller = controller()
        controller.start((locals + download).toSet())
        controller.onRequestResult(true)
        controller.onRequestResult(false)
        assertEquals(locals.dropLast(1), backend.deleted)
        assertEquals(setOf(locals.last(), download), controller.consumeResult())
    }

    @Test
    fun workSurvivesDetachedLauncherAndWaitsForReattachment() {
        val controller = controller(attach = false)
        controller.start(setOf(local(1)))
        assertTrue(launched.isEmpty())
        val launch: (List<DeleteTarget>) -> Unit = { launched += it }
        controller.attach(launch)
        assertEquals(1, launched.size)
        controller.detach(launch)
        val gate = CompletableDeferred<Unit>().also { backend.gate = it }
        controller.onRequestResult(true)
        controller.start(setOf(download))
        gate.complete(Unit)
        assertEquals(listOf(local(1)), backend.deleted)
        assertEquals(emptySet<DeleteTarget>(), controller.consumeResult())
    }

    @Test
    fun encodingRoundTripsEveryStepAndRejectsGarbage() {
        val plan = BatchDeletionPlan(BatchDeletionStep.entries.withIndex().associate { (index, step) ->
            (if (index % 2 == 0) task else local(index)).copy(songId = "歌曲-$index") to step
        })
        assertEquals(plan, BatchDeletionPlan.decode(plan.encode()))
        assertNull(BatchDeletionPlan.decode(byteArrayOf(1, 2, 3)))
    }
}
