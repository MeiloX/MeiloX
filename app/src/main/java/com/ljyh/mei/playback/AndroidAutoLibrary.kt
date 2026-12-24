package com.ljyh.mei.playback

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.util.LruCache
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.ljyh.mei.R
import com.ljyh.mei.data.model.MediaMetadata as MeiMediaMetadata
import com.ljyh.mei.data.model.room.SourceType
import com.ljyh.mei.data.model.toMediaItem
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.di.repository.HistoryRepository
import com.ljyh.mei.di.repository.SongRepository
import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.ArtistRef
import com.ljyh.mei.source.api.ContentType
import com.ljyh.mei.source.api.FeedKind
import com.ljyh.mei.source.api.LibraryCollection
import com.ljyh.mei.source.api.PageRequest
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceAlbumInfo
import com.ljyh.mei.source.api.SourceArtistInfo
import com.ljyh.mei.source.api.SourceCapability
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceFeedCard
import com.ljyh.mei.source.api.SourceFeedPage
import com.ljyh.mei.source.api.SourceFeedSection
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.SourcePage
import com.ljyh.mei.source.api.SourcePlaylist
import com.ljyh.mei.source.api.SourceStatus
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRefCodec
import com.ljyh.mei.source.core.SourcePreferences
import com.ljyh.mei.source.core.SourceRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Android Auto / Media3 [androidx.media3.session.MediaLibraryService] browse tree backed by
 * MeiloX's v2 multi-source router and local Room repositories.
 *
 * Hierarchy (<= 3 levels):
 * - Root: Home, Explore, Library, History
 * - Home: active source's HOME feed sections (cards, playlists, albums, tracks)
 * - Explore: active source's DISCOVER feed sections + categories
 * - Library: flat shortcuts (Liked Songs, Local/Downloads) + Created/Saved Playlists + Saved Albums
 * - History: recent local playback history (also returned for AA `isRecent` resumption)
 */
@UnstableApi
internal class AndroidAutoLibrary(
    private val context: Context,
    private val scope: CoroutineScope,
    private val sourceRouter: SourceRouter,
    private val sourcePreferences: SourcePreferences,
    private val historyRepository: HistoryRepository,
    private val songRepository: SongRepository,
) {
    // Retain recently browsed siblings for queue expansion. Media3 strips local tags across IPC.
    private val childrenCache = LruCache<String, List<MediaItem>>(12)

    fun invalidate() = childrenCache.evictAll()

    fun onGetLibraryRoot(params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> {
        val styles = Bundle().apply {
            putBoolean(EXTRAS_KEY_CONTENT_STYLE_SUPPORTED, true)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
            putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
        }
        val resultParams = LibraryParams.Builder()
            .setRecent(params?.isRecent == true)
            .setOffline(params?.isOffline == true)
            .setSuggested(params?.isSuggested == true)
            .setExtras(styles)
            .build()
        val root = if (params?.isRecent == true) {
            browsableItem(HISTORY, context.getString(R.string.app_tab_library_history))
        } else {
            browsableItem(ROOT, context.getString(R.string.app_name), extras = styles)
        }
        return Futures.immediateFuture(LibraryResult.ofItem(root, resultParams))
    }

    fun onGetChildren(
        controller: MediaSession.ControllerInfo,
        parentId: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
        return libraryRequest {
            val items = if (page == 0) loadChildren(parentId) else loadChildrenCached(parentId)
            browserPage(controller, items, page, pageSize, params)
        }
    }

    private fun browserPage(
        controller: MediaSession.ControllerInfo,
        items: List<MediaItem>,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): LibraryResult<ImmutableList<MediaItem>> {
        val visible = paginate(items, page, pageSize)
        visible.forEach { ArtworkContentProvider.grantRead(context, controller.packageName, it) }
        return LibraryResult.ofItemList(visible, params)
    }

    private fun <T : Any> libraryRequest(block: suspend () -> LibraryResult<T>): ListenableFuture<LibraryResult<T>> =
        scope.future(Dispatchers.IO) {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.tag(TAG).w(error, "Library request failed")
                LibraryResult.ofError(SessionError.ERROR_UNKNOWN)
            }
        }

    fun onGetItem(
        controller: MediaSession.ControllerInfo,
        mediaId: String,
    ): ListenableFuture<LibraryResult<MediaItem>> = libraryRequest {
        val item = resolveItem(mediaId) ?: return@libraryRequest LibraryResult.ofError(SessionError.ERROR_BAD_VALUE)
        ArtworkContentProvider.grantRead(context, controller.packageName, item)
        LibraryResult.ofItem(item, null)
    }

    fun onSearch(
        session: MediaLibraryService.MediaLibrarySession,
        controller: MediaSession.ControllerInfo,
        query: String,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<Void>> = libraryRequest {
        // Legacy browsers complete their detached request only after this notification.
        var count = 0
        try {
            count = search(query, refresh = true).size
            LibraryResult.ofVoid(params)
        } finally {
            withContext(Dispatchers.Main) {
                session.notifySearchResultChanged(controller, query, count, params)
            }
        }
    }

    fun onGetSearchResult(
        controller: MediaSession.ControllerInfo,
        query: String,
        page: Int,
        pageSize: Int,
        params: LibraryParams?,
    ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = libraryRequest {
        browserPage(controller, search(query), page, pageSize, params)
    }

    private suspend fun search(query: String, refresh: Boolean = false): List<MediaItem> {
        sourceRouter.registry.awaitInitialized()
        val preferred = sourcePreferences.snapshot().preferredSearchProvider
        val searchable = sourceRouter.registry.providers.value.filter { ContentType.TRACK in sourceRouter.searchTypes(it.id) }
        val provider = searchable.firstOrNull { it.id == preferred }?.id
            ?: searchable.firstOrNull()?.id ?: return emptyList()
        val parentId = SEARCH_PREFIX + encodeContentRef(provider, query.trim())
        if (!refresh) return loadChildrenCached(parentId)
        return try {
            loadChildren(parentId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // A legacy getSearchResult immediately follows even when the provider failed.
            childrenCache.put(parentId, emptyList())
            throw error
        }
    }

    fun resolvePlayableItems(mediaItems: List<MediaItem>): ListenableFuture<List<MediaItem>> =
        scope.future(Dispatchers.IO) { mediaItems.map { resolvePlayable(it) } }

    fun resolveSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future(Dispatchers.IO) {
        val requested = mediaItems.singleOrNull()
        val query = requested?.requestMetadata?.searchQuery
        if (query != null) {
            val results = if (query.isBlank()) recentTracks(HISTORY) else search(query, refresh = true)
            val tracks = results.filter { it.mediaMetadata.isPlayable == true }.map { resolvePlayable(it) }
            require(tracks.isNotEmpty()) { "No playable search results" }
            return@future MediaSession.MediaItemsWithStartPosition(tracks, 0, startPositionMs)
        }
        if (requested != null) {
            queueForSelection(requested.mediaId, startPositionMs)?.let { return@future it }
        }
        MediaSession.MediaItemsWithStartPosition(mediaItems.map { resolvePlayable(it) }, startIndex, startPositionMs)
    }

    private suspend fun queueForSelection(mediaId: String, position: Long): MediaSession.MediaItemsWithStartPosition? {
        val parent = parseTrackMediaId(mediaId).first ?: return null
        val children = loadChildrenCached(parent)
        val selected = children.firstOrNull { it.mediaId == mediaId && it.mediaMetadata.isPlayable == true } ?: return null
        val groupKey = MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE
        val group = selected.mediaMetadata.extras?.getString(groupKey)
        val siblings = children.filter {
            it.mediaMetadata.isPlayable == true && it.mediaMetadata.extras?.getString(groupKey) == group
        }
        return MediaSession.MediaItemsWithStartPosition(
            siblings.map { resolvePlayable(it) }, siblings.indexOf(selected), position,
        )
    }

    private suspend fun loadChildrenCached(parentId: String): List<MediaItem> {
        childrenCache.get(parentId)?.let { return it }
        return loadChildren(parentId)
    }

    private suspend fun loadChildren(parentId: String): List<MediaItem> {
        val items = when {
            parentId == ROOT || parentId.isEmpty() -> rootTabs()
            parentId.startsWith(SEARCH_PREFIX) -> {
                val (provider, query) = parseContentRef(parentId.removePrefix(SEARCH_PREFIX)) ?: return emptyList()
                sourceRouter.registry.awaitInitialized()
                sourceRouter.search(provider, query, ContentType.TRACK, PageRequest(limit = 50)).items
                    .filterIsInstance<SourceItem.TrackItem>()
                    .map { trackBrowseItem(parentId, it.track) }
            }
            parentId == HOME -> homeChildren()
            parentId == EXPLORE -> exploreChildren()
            parentId == LIBRARY -> libraryFlatChildren()
            parentId == HISTORY -> recentTracks(parentId = HISTORY)
            parentId == LIB_SONGS -> likedTracks(parentId = LIB_SONGS, providerId = null)
            parentId.startsWith(LIB_SONGS_PREFIX) ->
                likedTracks(parentId = parentId, providerId = parentId.removePrefix(LIB_SONGS_PREFIX))
            parentId == LIB_DOWNLOADS -> downloadTracks(parentId = LIB_DOWNLOADS)
            parentId.startsWith(PLAYLIST_PREFIX) -> {
                val ref = parseContentRef(parentId.removePrefix(PLAYLIST_PREFIX))
                if (ref != null) playlistTracks(parentId, PlaylistRef(ref.first, ref.second)) else listOf(emptyItem())
            }
            parentId.startsWith(ALBUM_PREFIX) -> {
                val ref = parseContentRef(parentId.removePrefix(ALBUM_PREFIX))
                if (ref != null) albumTracks(parentId, AlbumRef(ref.first, ref.second)) else listOf(emptyItem())
            }
            parentId.startsWith(ARTIST_PREFIX) -> {
                val ref = parseContentRef(parentId.removePrefix(ARTIST_PREFIX))
                if (ref != null) artistTracks(parentId, ArtistRef(ref.first, ref.second)) else listOf(emptyItem())
            }
            parentId.startsWith(EXPLORE_CAT_PREFIX) -> {
                val parsed = parseContentRef(parentId.removePrefix(EXPLORE_CAT_PREFIX))
                if (parsed != null) exploreCategoryChildren(parentId, parsed.first, parsed.second) else listOf(emptyItem())
            }
            else -> emptyList()
        }
        if (items.any { it.mediaId == ERROR_ID }) childrenCache.remove(parentId)
        else childrenCache.put(parentId, items)
        return items
    }

    private fun rootTabs(): List<MediaItem> = listOf(
        rootTab(HOME, R.string.app_tab_home, R.drawable.ic_aa_tab_home),
        rootTab(EXPLORE, R.string.app_tab_explore, R.drawable.ic_aa_tab_explore),
        rootTab(LIBRARY, R.string.app_tab_library, R.drawable.ic_aa_tab_library),
        rootTab(HISTORY, R.string.app_tab_library_history, R.drawable.ic_aa_tab_history),
    )

    private fun rootTab(
        mediaId: String,
        @StringRes titleRes: Int,
        @DrawableRes iconRes: Int,
    ): MediaItem {
        val extras = Bundle().apply {
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM,
            )
            putInt(
                MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE,
                MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM,
            )
        }
        return MediaItem.Builder()
            .setMediaId(mediaId)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(context.getString(titleRes))
                    .setIsBrowsable(true)
                    .setIsPlayable(false)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)
                    .setArtworkUri(resourceUri(iconRes))
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    private suspend fun activeBrowseProviderId(): String? {
        sourceRouter.registry.awaitInitialized()
        val preferred = sourcePreferences.snapshot().preferredBrowseProvider
        val providers = sourceRouter.registry.providers.value.filter { it.status == SourceStatus.READY }
        val preferredProvider = providers.firstOrNull { it.id == preferred }
        if (preferredProvider != null) return preferredProvider.id
        return providers.firstOrNull { it.id != ProviderIds.LOCAL }?.id
            ?: providers.firstOrNull()?.id
    }

    private suspend fun homeChildren(): List<MediaItem> {
        val providerId = activeBrowseProviderId() ?: return listOf(emptyItem())
        return try {
            val page = sourceRouter.getFeed(providerId, FeedKind.HOME)
            val items = feedPageToMediaItems(HOME, page)
            items.ifEmpty { listOf(emptyItem()) }
        } catch (error: SourceException) {
            handleSourceError("homeChildren", error)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).e(error, "homeChildren failed")
            listOf(errorItem())
        }
    }

    private suspend fun exploreChildren(): List<MediaItem> {
        val providerId = activeBrowseProviderId() ?: return listOf(emptyItem())
        return try {
            val page = sourceRouter.getFeed(providerId, FeedKind.DISCOVER)
            val items = ArrayList<MediaItem>()
            items += feedPageToMediaItems(EXPLORE, page)
            if (page.categories.isNotEmpty()) {
                val catGroup = context.getString(R.string.app_tab_explore)
                for (category in page.categories) {
                    val extras = Bundle().apply {
                        putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, catGroup)
                    }
                    items += browsableItem(
                        mediaId = "$EXPLORE_CAT_PREFIX${encodeContentRef(providerId, category.id)}",
                        title = category.title,
                        mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_PLAYLISTS,
                        extras = extras,
                    )
                }
            }
            items.ifEmpty { listOf(emptyItem()) }
        } catch (error: SourceException) {
            handleSourceError("exploreChildren", error)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).e(error, "exploreChildren failed")
            listOf(errorItem())
        }
    }

    private suspend fun exploreCategoryChildren(
        parentId: String,
        providerId: String,
        categoryId: String,
    ): List<MediaItem> {
        return try {
            sourceRouter.registry.awaitInitialized()
            val page = sourceRouter.getFeed(providerId, FeedKind.DISCOVER, categoryId = categoryId)
            feedPageToMediaItems(parentId, page).ifEmpty { listOf(emptyItem()) }
        } catch (error: SourceException) {
            handleSourceError("exploreCategoryChildren", error)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).e(error, "exploreCategoryChildren failed")
            listOf(errorItem())
        }
    }

    private fun feedPageToMediaItems(parentId: String, page: SourceFeedPage): List<MediaItem> {
        val items = ArrayList<MediaItem>()
        for (section in page.sections) {
            items += feedSectionToMediaItems(parentId, section)
        }
        return items
    }

    private fun feedSectionToMediaItems(parentId: String, section: SourceFeedSection): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        val groupTitle = section.title.takeIf { it.isNotBlank() }
        for (card in section.cards) {
            feedCardToMediaItem(card, groupTitle)?.let { out += it }
        }
        for (item in section.items) {
            sourceItemToMediaItem(parentId, item, groupTitle)?.let { out += it }
        }
        return out
    }

    private fun feedCardToMediaItem(card: SourceFeedCard, groupTitle: String?): MediaItem? {
        val target = card.target as? SourceFeedTarget.Content ?: return null
        val extras = Bundle().apply {
            if (!groupTitle.isNullOrBlank()) {
                putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, groupTitle)
            }
        }
        return when (val ref = target.ref) {
            is PlaylistRef -> browsableItem(
                mediaId = "$PLAYLIST_PREFIX${encodeContentRef(ref.providerId, ref.playlistId)}",
                title = card.title,
                subtitle = card.subtitle.takeIf { it.isNotBlank() },
                artworkUri = browseArtworkUri(card.artworkUrl),
                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                extras = extras,
            )
            is AlbumRef -> browsableItem(
                mediaId = "$ALBUM_PREFIX${encodeContentRef(ref.providerId, ref.albumId)}",
                title = card.title,
                subtitle = card.subtitle.takeIf { it.isNotBlank() },
                artworkUri = browseArtworkUri(card.artworkUrl),
                mediaType = MediaMetadata.MEDIA_TYPE_ALBUM,
                extras = extras,
            )
            is ArtistRef -> browsableItem(
                mediaId = "$ARTIST_PREFIX${encodeContentRef(ref.providerId, ref.artistId)}",
                title = card.title,
                subtitle = card.subtitle.takeIf { it.isNotBlank() },
                artworkUri = browseArtworkUri(card.artworkUrl),
                mediaType = MediaMetadata.MEDIA_TYPE_ARTIST,
                extras = extras,
            )
            else -> null
        }
    }

    private fun sourceItemToMediaItem(
        parentId: String,
        item: SourceItem,
        groupTitle: String?,
    ): MediaItem? = when (item) {
        is SourceItem.TrackItem -> trackBrowseItem(parentId, item.track, groupTitle)
        is SourceItem.PlaylistItem -> playlistBrowseItem(item.playlist, groupTitle)
        is SourceItem.AlbumItem -> albumBrowseItem(item.album, groupTitle)
        is SourceItem.ArtistItem -> artistBrowseItem(item.artist, groupTitle)
    }

    private suspend fun libraryFlatChildren(): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        val providerId = activeBrowseProviderId()
        val shortcutsGroup = context.getString(R.string.app_tab_library)

        val provider = providerId?.let(sourceRouter.registry::provider)
        val hasLibrary = provider != null && SourceCapability.LIBRARY in provider.capabilities
        if (hasLibrary) {
            out += browsableItem(
                mediaId = "$LIB_SONGS_PREFIX$providerId",
                title = context.getString(R.string.app_tab_library_songs),
                mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
                extras = Bundle().apply {
                    putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, shortcutsGroup)
                },
            )
        }
        out += browsableItem(
            mediaId = LIB_DOWNLOADS,
            title = context.getString(R.string.app_tab_library_downloads),
            mediaType = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
            extras = Bundle().apply {
                putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, shortcutsGroup)
            },
        )

        if (providerId == null || !hasLibrary) return out

        val createdGroup = context.getString(R.string.library_created_playlists)
        val savedGroup = context.getString(R.string.library_collected_playlists)
        val albumGroup = context.getString(R.string.library_collected_albums)

        val collections = listOf(
            LibraryCollection.CREATED_PLAYLISTS to createdGroup,
            LibraryCollection.SAVED_PLAYLISTS to savedGroup,
            LibraryCollection.SAVED_ALBUMS to albumGroup,
        )
        for ((collection, group) in collections) {
            try {
                val entries = collectSourcePages { request -> sourceRouter.library(providerId, collection, request) }
                entries.mapNotNullTo(out) { sourceItemToMediaItem(LIBRARY, it, group) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (isAuthError(error)) {
                    out.add(0, loginItem())
                    break
                }
                Timber.tag(TAG).w(error, "Unable to read %s", collection)
            }
        }
        return out
    }

    private suspend fun likedTracks(parentId: String, providerId: String?): List<MediaItem> {
        val provider = providerId ?: activeBrowseProviderId() ?: return listOf(emptyItem())
        return trackCollection(parentId) {
            val items = collectSourcePages { request ->
                sourceRouter.library(provider, LibraryCollection.LIKED_TRACKS, request)
            }
            items.filterIsInstance<SourceItem.TrackItem>().map { it.track }
        }
    }

    private suspend fun playlistTracks(parentId: String, ref: PlaylistRef) = trackCollection(parentId) {
        collectSourcePages { sourceRouter.playlistTracks(ref, it) }
    }

    private suspend fun albumTracks(parentId: String, ref: AlbumRef) = trackCollection(parentId) {
        collectSourcePages { sourceRouter.albumTracks(ref, it) }
    }

    private suspend fun artistTracks(parentId: String, ref: ArtistRef) = trackCollection(parentId) {
        collectSourcePages { sourceRouter.artistTracks(ref, it) }
    }

    private suspend fun trackCollection(
        parentId: String,
        load: suspend () -> List<Track>,
    ): List<MediaItem> = try {
        sourceRouter.registry.awaitInitialized()
        load().map { trackBrowseItem(parentId, it) }.ifEmpty { listOf(emptyItem()) }
    } catch (error: SourceException) {
        handleSourceError("trackCollection", error)
    }

    private suspend fun downloadTracks(parentId: String): List<MediaItem> {
        return try {
            val local = songRepository.getLocalSongs().first()
            val downloaded = songRepository.getSongsBySource(SourceType.DOWNLOAD).first()
            val seen = HashSet<String>()
            val combined = ArrayList<MeiMediaMetadata>()
            for (song in downloaded + local) {
                val meta = song.toMediaMetadata()
                val mediaId = TrackRefCodec.mediaId(meta.trackRef)
                if (seen.add(mediaId)) combined += meta
            }
            if (combined.isEmpty()) listOf(emptyItem())
            else combined.map { metadataBrowseItem(parentId, it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).e(error, "downloadTracks failed")
            listOf(errorItem())
        }
    }

    private suspend fun recentTracks(parentId: String): List<MediaItem> {
        return try {
            val recent = historyRepository.getRecentSongs(limit = 50)
            if (recent.isEmpty()) listOf(emptyItem())
            else recent.map { metadataBrowseItem(parentId, it.song.toMediaMetadata()) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).e(error, "recentTracks failed")
            listOf(errorItem())
        }
    }

    private fun playlistBrowseItem(playlist: SourcePlaylist, groupTitle: String?): MediaItem {
        val subtitle = playlist.subtitle?.takeIf { it.isNotBlank() }
            ?: playlist.trackCount.takeIf { it > 0 }?.let {
                context.resources.getQuantityString(R.plurals.android_auto_track_count, it, it)
            }
            ?: playlist.creatorName.takeIf { it.isNotBlank() }
        val extras = Bundle().apply {
            if (!groupTitle.isNullOrBlank()) {
                putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, groupTitle)
            }
        }
        return browsableItem(
            mediaId = "$PLAYLIST_PREFIX${encodeContentRef(playlist.ref.providerId, playlist.ref.playlistId)}",
            title = playlist.title,
            subtitle = subtitle,
            artworkUri = browseArtworkUri(playlist.artworkUrl),
            mediaType = MediaMetadata.MEDIA_TYPE_PLAYLIST,
            extras = extras,
        )
    }

    private fun albumBrowseItem(album: SourceAlbumInfo, groupTitle: String?): MediaItem {
        val subtitle = album.artists.joinToString(" / ") { it.name }.takeIf { it.isNotBlank() }
            ?: album.trackCount.takeIf { it > 0 }?.let {
                context.resources.getQuantityString(R.plurals.android_auto_track_count, it, it)
            }
        val extras = Bundle().apply {
            if (!groupTitle.isNullOrBlank()) {
                putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, groupTitle)
            }
        }
        return browsableItem(
            mediaId = "$ALBUM_PREFIX${encodeContentRef(album.ref.providerId, album.ref.albumId)}",
            title = album.title,
            subtitle = subtitle,
            artworkUri = browseArtworkUri(album.artworkUrl),
            mediaType = MediaMetadata.MEDIA_TYPE_ALBUM,
            extras = extras,
        )
    }

    private fun artistBrowseItem(artist: SourceArtistInfo, groupTitle: String?): MediaItem {
        val extras = Bundle().apply {
            if (!groupTitle.isNullOrBlank()) {
                putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, groupTitle)
            }
        }
        return browsableItem(
            mediaId = "$ARTIST_PREFIX${encodeContentRef(artist.ref.providerId, artist.ref.artistId)}",
            title = artist.name,
            artworkUri = browseArtworkUri(artist.artworkUrl),
            mediaType = MediaMetadata.MEDIA_TYPE_ARTIST,
            extras = extras,
        )
    }

    private fun trackBrowseItem(
        parentId: String,
        track: Track,
        groupTitle: String? = null,
    ): MediaItem = metadataBrowseItem(parentId, track.toMediaMetadata(), groupTitle)

    private fun metadataBrowseItem(
        parentId: String,
        meta: MeiMediaMetadata,
        groupTitle: String? = null,
    ): MediaItem {
        val songId = TrackRefCodec.mediaId(meta.trackRef)
        val artistText = meta.artists.joinToString(" / ") { it.name }
        val extras = Bundle().apply {
            if (!groupTitle.isNullOrBlank()) {
                putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, groupTitle)
            }
        }
        return MediaItem.Builder()
            .setMediaId(encodeTrackMediaId(parentId, songId))
            .setUri(songId)
            .setTag(meta)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(meta.title)
                    .setArtist(artistText)
                    .setSubtitle(artistText)
                    .setAlbumTitle(meta.album.title)
                    .setIsBrowsable(false)
                    .setIsPlayable(true)
                    .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                    .setArtworkUri(browseArtworkUri(meta.coverUrl))
                    .setExtras(extras)
                    .build(),
            )
            .build()
    }

    private suspend fun resolveItem(mediaId: String): MediaItem? {
        if (mediaId == ROOT) {
            return browsableItem(ROOT, context.getString(R.string.app_name))
        }
        rootTabs().firstOrNull { it.mediaId == mediaId }?.let { return it }
        val (parent, songId) = parseTrackMediaId(mediaId)
        if (parent != null) {
            childrenCache.get(parent)?.firstOrNull { it.mediaId == mediaId }?.let { return it }
        } else {
            for (items in childrenCache.snapshot().values) {
                items.firstOrNull { it.mediaId == mediaId }?.let { return it }
            }
        }
        val ref = TrackRefCodec.decode(songId) ?: return null
        val local = songRepository.getSong(TrackRefCodec.storageKey(ref)).first()
        val metadata = local?.toMediaMetadata() ?: run {
            sourceRouter.registry.awaitInitialized()
            sourceRouter.getTrack(ref)?.toMediaMetadata() ?: return null
        }
        return metadataBrowseItem(parent.orEmpty(), metadata).buildUpon().setMediaId(mediaId).build()
    }

    private suspend fun resolvePlayable(item: MediaItem): MediaItem {
        val metadata = item.localConfiguration?.tag as? MeiMediaMetadata
            ?: resolveItem(item.mediaId)?.localConfiguration?.tag as? MeiMediaMetadata
            ?: throw IllegalArgumentException("Unknown track")
        return metadata.toMediaItem()
    }

    private fun browsableItem(
        mediaId: String,
        title: String,
        subtitle: String? = null,
        artworkUri: Uri? = null,
        mediaType: Int = MediaMetadata.MEDIA_TYPE_FOLDER_MIXED,
        extras: Bundle? = null,
    ): MediaItem = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setSubtitle(subtitle)
                .setIsBrowsable(true)
                .setIsPlayable(false)
                .setMediaType(mediaType)
                .setArtworkUri(artworkUri)
                .apply { if (extras != null) setExtras(extras) }
                .build(),
        )
        .build()

    private fun loginItem(): MediaItem = infoItem(LOGIN_ID, R.string.android_auto_login_required)
    private fun emptyItem(): MediaItem = infoItem(EMPTY_ID, R.string.android_auto_empty)
    private fun errorItem(): MediaItem = infoItem(ERROR_ID, R.string.android_auto_error)

    private fun infoItem(mediaId: String, @StringRes titleRes: Int): MediaItem = MediaItem.Builder()
        .setMediaId(mediaId)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(context.getString(titleRes))
                .setIsBrowsable(false)
                .setIsPlayable(false)
                .build(),
        )
        .build()

    private fun browseArtworkUri(rawUrl: String?): Uri? =
        rawUrl?.takeIf { it.isNotBlank() }?.let(ArtworkContentProvider::browseUri)

    private fun resourceUri(@DrawableRes resId: Int): Uri = Uri.Builder()
        .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
        .authority(context.resources.getResourcePackageName(resId))
        .appendPath(context.resources.getResourceTypeName(resId))
        .appendPath(context.resources.getResourceEntryName(resId))
        .build()

    private fun isAuthError(error: Throwable): Boolean =
        error is SourceException &&
            (error.code == SourceErrorCode.AUTH_REQUIRED || error.code == SourceErrorCode.AUTH_EXPIRED)

    private fun handleSourceError(where: String, error: SourceException): List<MediaItem> {
        Timber.tag(TAG).w(error, "%s source error: %s", where, error.code)
        return when (error.code) {
            SourceErrorCode.AUTH_REQUIRED, SourceErrorCode.AUTH_EXPIRED -> listOf(loginItem())
            SourceErrorCode.UNSUPPORTED -> listOf(emptyItem())
            else -> listOf(errorItem())
        }
    }

    private fun paginate(items: List<MediaItem>, page: Int, pageSize: Int): ImmutableList<MediaItem> {
        if (items.isEmpty() || page < 0 || pageSize <= 0) return ImmutableList.of()
        val from = (page.toLong() * pageSize.toLong()).coerceAtMost(items.size.toLong()).toInt()
        if (from >= items.size) return ImmutableList.of()
        val to = (from + pageSize).coerceAtMost(items.size)
        return ImmutableList.copyOf(items.subList(from, to))
    }

    companion object {
        private const val TAG = "AndroidAutoLibrary"
        private const val EXTRAS_KEY_CONTENT_STYLE_SUPPORTED = "android.media.browse.CONTENT_STYLE_SUPPORTED"

        const val TRACK_SEP = "/track:"

        fun encodeTrackMediaId(parentId: String, songId: String): String = "$parentId$TRACK_SEP$songId"

        fun parseTrackMediaId(mediaId: String): Pair<String?, String> {
            val idx = mediaId.indexOf(TRACK_SEP)
            if (idx <= 0) return null to mediaId
            val parent = mediaId.substring(0, idx)
            val song = mediaId.substring(idx + TRACK_SEP.length)
            if (parent.isBlank() || song.isBlank()) return null to mediaId
            return parent to song
        }

        private fun encodeContentRef(providerId: String, contentId: String): String =
            "${Uri.encode(providerId)}|${Uri.encode(contentId)}"

        private fun parseContentRef(encoded: String): Pair<String, String>? {
            val sep = encoded.indexOf('|')
            if (sep <= 0 || sep >= encoded.lastIndex) return null
            val providerId = Uri.decode(encoded.substring(0, sep))
            val contentId = Uri.decode(encoded.substring(sep + 1))
            if (providerId.isBlank() || contentId.isBlank()) return null
            return providerId to contentId
        }

        private const val SEARCH_PREFIX = "aa_search:"
        const val ROOT = "aa_root"
        const val HOME = "aa_home"
        const val EXPLORE = "aa_explore"
        const val LIBRARY = "aa_library"
        const val HISTORY = "aa_history"
        const val LIB_SONGS = "aa_lib_songs"
        const val LIB_SONGS_PREFIX = "aa_lib_songs:"
        const val LIB_DOWNLOADS = "aa_lib_downloads"
        const val EXPLORE_CAT_PREFIX = "aa_explore_cat:"
        const val PLAYLIST_PREFIX = "aa_playlist:"
        const val ALBUM_PREFIX = "aa_album:"
        const val ARTIST_PREFIX = "aa_artist:"
        private const val LOGIN_ID = "aa_login_required"
        private const val EMPTY_ID = "aa_empty"
        private const val ERROR_ID = "aa_error"
    }
}


/** Cursor providers may also require the raw offset. Reject loops without deduplicating playlist entries. */
internal suspend fun <T> collectSourcePages(load: suspend (PageRequest) -> SourcePage<T>): List<T> {
    val items = mutableListOf<T>()
    val cursors = mutableSetOf<String>()
    var request = PageRequest(limit = 100)
    var previous: List<T>? = null
    while (true) {
        currentCoroutineContext().ensureActive()
        val page = load(request)
        if (page.hasMore && (page.items.isEmpty() || page.items == previous && page.nextCursor == null)) {
            throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        }
        items.addAll(page.items)
        if (!page.hasMore) return items
        if (page.nextCursor != null && !cursors.add(page.nextCursor)) {
            throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        }
        previous = page.items
        request = request.copy(offset = items.size, cursor = page.nextCursor)
    }
}
