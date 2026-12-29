package com.ljyh.mei.ui.screen.main.library.component

import android.app.Activity
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ljyh.mei.R
import com.ljyh.mei.di.AppDatabase
import com.ljyh.mei.utils.DownloadManager
import com.ljyh.mei.utils.DownloadManager.DeleteKind
import com.ljyh.mei.utils.DownloadManager.DeleteTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import timber.log.Timber

@Composable
internal fun batchDeleteMessage(targets: Set<DeleteTarget>): String {
    val messages = mutableListOf<String>()
    for ((kind, count) in targets.groupingBy { it.kind }.eachCount()) {
        val label = when (kind) {
            DeleteKind.DOWNLOAD -> R.string.batch_remove_downloads
            DeleteKind.LOCAL -> R.string.batch_remove_device
            DeleteKind.TASK -> R.string.batch_remove_tasks
        }
        messages += stringResource(label, count)
    }
    return messages.joinToString("\n")
}

private data class DeviceRequest(
    val selection: Set<DeleteTarget>,
    val remaining: List<DeleteTarget>,
    val approved: Set<DeleteTarget> = emptySet(),
)

// The system performs the MediaStore deletion itself. Only clear paths for approved batches.
@Composable
internal fun rememberBatchDeletion(
    db: AppDatabase, onComplete: (Set<DeleteTarget>) -> Unit,
): (Set<DeleteTarget>) -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val complete by rememberUpdatedState(onComplete)
    var pending by remember { mutableStateOf<DeviceRequest?>(null) }
    var requested by remember { mutableStateOf(emptySet<DeleteTarget>()) }

    fun applyChanges(selection: Set<DeleteTarget>, approved: Set<DeleteTarget>) {
        scope.launch {
            val failed = DownloadManager.deleteSelected(context, selection, approved).await()
            complete(failed)
        }
    }

    fun stop(request: DeviceRequest) {
        pending = null
        requested = emptySet()
        scope.launch {
            val failed = DownloadManager.deleteSelected(context, request.approved, request.approved).await()
            complete((request.selection - request.approved) + failed)
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val request = pending ?: return@rememberLauncherForActivityResult
        if (result.resultCode == Activity.RESULT_OK) {
            pending = request.copy(remaining = request.remaining.drop(requested.size), approved = request.approved + requested)
            requested = emptySet()
        } else stop(request)
    }
    LaunchedEffect(pending) {
        val request = pending ?: return@LaunchedEffect
        if (request.remaining.isEmpty()) {
            pending = null
            applyChanges(request.selection, request.approved)
            return@LaunchedEffect
        }
        val batch = request.remaining.take(250)
        try {
            if (batch.any { !DownloadManager.canDeleteLocal(db, it) }) {
                stop(request)
                return@LaunchedEffect
            }
            val uris = batch.map { Uri.parse(it.path) }
            val intent = MediaStore.createDeleteRequest(context.contentResolver, uris)
            requested = batch.toSet()
            launcher.launch(IntentSenderRequest.Builder(intent.intentSender).build())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.w(error, "Unable to request system audio deletion")
            stop(request)
        }
    }
    return { selection -> pending = DeviceRequest(selection, selection.filter { it.needsSystemDelete }) }
}
