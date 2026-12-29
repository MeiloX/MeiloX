package com.ljyh.mei.ui.screen.main.library.component

import android.app.Activity
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.di.AppDatabase
import com.ljyh.mei.ui.component.item.trackRowPressIndication
import com.ljyh.mei.ui.component.utils.rememberAlertContent
import com.ljyh.mei.utils.DownloadManager
import com.ljyh.mei.utils.DownloadManager.DeleteKind
import com.ljyh.mei.utils.DownloadManager.DeleteTarget
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.util.UUID

@Composable
internal fun batchDeleteMessage(targets: Set<DeleteTarget>): String {
    val messages = mutableListOf<String>()
    for ((kind, count) in batchDeletionSummary(targets)) {
        val label = when (kind) {
            DeleteKind.DOWNLOAD -> R.plurals.batch_remove_downloads
            DeleteKind.LOCAL -> R.plurals.batch_remove_device
            DeleteKind.TASK -> R.plurals.batch_remove_tasks
        }
        messages += pluralStringResource(label, count, count)
    }
    return messages.joinToString("\n")
}

@Composable
internal fun BatchDeleteConfirmation(
    confirmation: Set<DeleteTarget>?,
    onDismiss: () -> Unit,
    onConfirm: (Set<DeleteTarget>) -> Unit,
) {
    val snapshot = rememberAlertContent(confirmation) ?: return
    GlasmioAlertDialog(
        visible = confirmation != null,
        onDismissRequest = onDismiss,
        title = pluralStringResource(R.plurals.download_delete_selected, snapshot.size, snapshot.size),
        message = batchDeleteMessage(snapshot),
        buttons = listOf(
            GlasmioAlertButtonSpec(stringResource(R.string.cancel), onDismiss, GlasmioAlertButtonRole.Cancel),
            GlasmioAlertButtonSpec(stringResource(R.string.delete), {
                if (confirmation != null) onConfirm(snapshot)
            }, GlasmioAlertButtonRole.Destructive),
        ),
    )
}

@Composable
internal fun DownloadSelectionRow(
    entry: DownloadLibraryEntry,
    checked: Boolean,
    enabled: Boolean,
    onToggle: () -> Unit,
    showDivider: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    Row(
        modifier.fillMaxWidth().selectable(
            selected = checked, enabled = enabled, role = Role.Checkbox,
            interactionSource = null, indication = trackRowPressIndication(), onClick = onToggle,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SfIcon(if (checked) "checkmark.circle.fill" else "circle", null,
            size = 24.dp, tint = if (checked) colors.accent else colors.secondaryContent)
        Spacer(Modifier.width(12.dp))
        DownloadLibraryRow(entry = entry, onPlay = {}, onMore = null, showDivider = showDivider, selecting = true)
    }
}

private class AndroidBatchDeletionBackend(private val context: Context) : BatchDeletionBackend<IntentSender> {
    override suspend fun canRequest(target: DeleteTarget): Boolean = withContext(Dispatchers.IO) {
        isMediaStoreItemUri(target.path) && DownloadManager.canDeleteLocal(AppDatabase.getDatabase(context), target)
    }

    override suspend fun createRequest(targets: List<DeleteTarget>): IntentSender = withContext(Dispatchers.IO) {
        MediaStore.createDeleteRequest(context.contentResolver, targets.map { Uri.parse(it.path) }).intentSender
    }

    override suspend fun delete(targets: Set<DeleteTarget>, systemDeleted: Set<DeleteTarget>): Set<DeleteTarget> =
        DownloadManager.deleteSelected(context, targets, systemDeleted).await()

    override fun logFailure(error: Exception) = Timber.w(error, "Unable to complete batch deletion step")
}

/**
 * Navigation entry ViewModels do not outlive Activity recreation here, so running batches are
 * retained per process and reattached through saved state. This avoids replaying work in flight.
 */
private object BatchDeletionSessions {
    private const val KEY_ID = "id"
    private const val KEY_PLAN = "plan"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val sessions = HashMap<String, BatchDeletionController<IntentSender>>()

    fun create(context: Context) = BatchDeletionController(UUID.randomUUID().toString(), scope, AndroidBatchDeletionBackend(context))

    fun retain(controller: BatchDeletionController<IntentSender>) {
        sessions[controller.id] = controller
    }

    fun release(controller: BatchDeletionController<IntentSender>) { sessions.remove(controller.id) }

    fun saver(context: Context) = Saver<BatchDeletionController<IntentSender>, Bundle>(
        save = { controller ->
            controller.plan.value?.let { plan ->
                Bundle().apply {
                    putString(KEY_ID, controller.id)
                    putByteArray(KEY_PLAN, plan.encode())
                }
            }
        },
        restore = { saved ->
            val id = saved.getString(KEY_ID) ?: return@Saver null
            sessions[id] ?: saved.getByteArray(KEY_PLAN)?.let(BatchDeletionPlan::decode)?.let { plan ->
                BatchDeletionController(id, scope, AndroidBatchDeletionBackend(context), plan).also(::retain)
            }
        },
    )
}

internal class BatchDeletion(val isRunning: Boolean, val start: (Set<DeleteTarget>) -> Unit)

// The system performs the MediaStore deletion itself. Only clear paths for approved batches.
@Composable
internal fun rememberBatchDeletion(onComplete: (Set<DeleteTarget>) -> Unit): BatchDeletion {
    val context = LocalContext.current.applicationContext
    val resources = LocalResources.current
    val complete by rememberUpdatedState(onComplete)
    val saver = remember(context) { BatchDeletionSessions.saver(context) }
    val controller = rememberSaveable(saver = saver) { BatchDeletionSessions.create(context) }
    val plan by controller.plan.collectAsState()

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        controller.onRequestResult(result.resultCode == Activity.RESULT_OK)
    }
    DisposableEffect(controller, launcher) {
        val launch: (IntentSender) -> Unit = { launcher.launch(IntentSenderRequest.Builder(it).build()) }
        controller.attach(launch)
        onDispose { controller.detach(launch) }
    }
    val finished = plan?.isFinished == true
    LaunchedEffect(controller, finished) {
        if (!finished) return@LaunchedEffect
        val failed = controller.consumeResult() ?: return@LaunchedEffect
        BatchDeletionSessions.release(controller)
        if (failed.isNotEmpty()) {
            Toast.makeText(context, resources.getQuantityString(R.plurals.download_delete_failures, failed.size, failed.size),
                Toast.LENGTH_SHORT).show()
        }
        complete(failed)
    }
    return BatchDeletion(isRunning = plan != null) { selection ->
        controller.start(selection)
        if (controller.plan.value != null) BatchDeletionSessions.retain(controller)
    }
}
