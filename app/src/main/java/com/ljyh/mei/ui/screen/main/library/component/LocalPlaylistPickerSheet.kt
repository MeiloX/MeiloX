package com.ljyh.mei.ui.screen.main.library.component

import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ljyh.mei.R
import com.ljyh.mei.data.model.room.Song
import com.ljyh.mei.source.api.*
import com.ljyh.mei.ui.component.playlist.AddToPlaylistSheet
import com.ljyh.mei.ui.component.playlist.playlistPickerCellContrast
import com.ljyh.mei.ui.component.sheet.rememberMeiloXSheetDismissal
import com.ljyh.mei.ui.screen.account.observedAccountRevision
import com.ljyh.mei.ui.screen.source.SourceContentRequest
import com.ljyh.mei.ui.screen.source.SourceContentState
import com.ljyh.mei.ui.screen.source.SourceContentViewModel
import com.ljyh.mei.ui.screen.source.sourceContentStatus
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSegmentedControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import timber.log.Timber

/** Only matched catalog IDs can be submitted to a writable playlist. */
@Composable
internal fun LocalPlaylistPickerSheet(
    song: Song,
    providerId: String?,
    onDismiss: () -> Unit,
    saved: SourceContentViewModel = hiltViewModel(key = "local-playlist-picker-saved"),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dismissal = rememberMeiloXSheetDismissal(onDismiss)
    val preferred by saved.selectedProviderId.collectAsState()
    val id = providerId ?: preferred
    val providers by saved.providers.collectAsState()
    val provider = providers.firstOrNull { it.id == id && it.status == SourceStatus.READY }
    val revision = (provider as? AccountRevisionCapability)?.accountRevision.observedAccountRevision()
    val available = (provider as? LibraryCapability)?.collections.orEmpty()
    val tabs = listOf(
        LibraryCollection.SAVED_PLAYLISTS to stringResource(R.string.library_filter_subscribed),
        LibraryCollection.CREATED_PLAYLISTS to stringResource(R.string.library_filter_created),
    ).filter { it.first in available }
    var collection by remember(id, available) { mutableStateOf(tabs.firstOrNull()?.first) }
    var saving by remember { mutableStateOf(false) }
    val created = collection == LibraryCollection.CREATED_PLAYLISTS
    val model = if (created) hiltViewModel<SourceContentViewModel>(key = "local-playlist-picker-created") else saved
    DisposableEffect(model, id, collection) {
        collection?.let {
            model.open(SourceContentRequest.Library(it, id, includeLikedPlaylist = created && id == ProviderIds.NETEASE))
        }
        onDispose { model.close() }
    }
    val current = key(model) { model.state.collectAsState().value }
    val state = current.takeIf {
        it.providerId == id && it.providerVersion == provider?.version && it.accountRevision == revision
    } ?: SourceContentState(loading = true)
    val liked = state.likedPlaylist
    val playlists = buildList {
        liked?.let { add(SourceItem.PlaylistItem(it)) }
        addAll(state.items.filterIsInstance<SourceItem.PlaylistItem>().filter { it.ref != liked?.ref })
    }
    fun addSong(ref: PlaylistRef) {
        if (saving || dismissal.isDismissing) return
        saving = true
        scope.launch {
            try {
                val added = model.addLocalSong(ref, song)
                val message = when (added) {
                    SourceContentViewModel.PlaylistAddition.Synced -> R.string.local_playlist_synced
                    SourceContentViewModel.PlaylistAddition.Local -> R.string.local_playlist_added
                    SourceContentViewModel.PlaylistAddition.Duplicate -> R.string.local_playlist_duplicate
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                dismissal.requestDismiss()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.w(error, "Unable to add local song to playlist")
                Toast.makeText(context, R.string.source_save_failed, Toast.LENGTH_SHORT).show()
            } finally {
                saving = false
            }
        }
    }
    AddToPlaylistSheet(stringResource(R.string.add_to_playlist_title), dismissal) {
        item("local-playlist-info") {
            Text(stringResource(R.string.local_playlist_hint), modifier = Modifier.padding(bottom = 12.dp),
                style = IosTypography.subheadline, color = LocalGlassColors.current.secondaryContent)
            if (tabs.size > 1) GlasmioSegmentedControl(
                items = tabs,
                selected = collection ?: tabs.first().first,
                onSelected = { if (!saving) collection = it },
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
            )
        }
        if (tabs.isEmpty() || (state.account == null && !state.loading && state.error == null)) {
            item("local-playlist-unavailable") {
                Text(stringResource(if (tabs.isEmpty()) R.string.source_unsupported_error else R.string.source_auth_error),
                    color = LocalGlassColors.current.secondaryContent)
            }
            return@AddToPlaylistSheet
        }
        groupedLazyItems(playlists, key = { it.ref.playlistId }) { item, index ->
            GlasmioListRow(
                title = if (item.ref == liked?.ref) stringResource(R.string.library_liked_playlist_title) else item.title,
                modifier = Modifier.playlistPickerCellContrast(),
                showTopSeparator = index > 0,
                enabled = !saving && !dismissal.isDismissing && state.account != null,
                onClick = { addSong(item.ref) },
            )
        }
        sourceContentStatus(state.copy(items = playlists), model::refresh, model::loadMore)
    }
}
