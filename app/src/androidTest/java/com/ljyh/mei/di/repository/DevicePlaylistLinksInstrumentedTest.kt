package com.ljyh.mei.di.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ljyh.mei.data.model.room.Song
import com.ljyh.mei.data.model.room.SourceType
import com.ljyh.mei.di.AppDatabase
import com.ljyh.mei.source.api.*
import androidx.lifecycle.viewModelScope
import com.ljyh.mei.playback.queue.SourceContentQueue
import com.ljyh.mei.source.core.ProviderRegistry
import com.ljyh.mei.source.core.SourcePreferences
import com.ljyh.mei.source.core.SourceRouter
import com.ljyh.mei.ui.screen.source.SourceContentRequest
import com.ljyh.mei.ui.screen.source.SourceContentViewModel
import com.ljyh.mei.ui.screen.source.SourceContentViewModel.PlaylistAddition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DevicePlaylistLinksInstrumentedTest {
    @Test fun localAddNeverSearchesOrWritesEvenWithAnExactMatchAndMixedPlaybackStillPages() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val ref = PlaylistRef("device-link-test", "playlist")
        val recording = Track(TrackRef(ref.providerId, "match"), "Song", listOf(SourceArtist("Artist")), durationMs = 180_000)
        val song = Song("local_22", "Song", listOf("Artist"), "", "", 180_000,
            path = "content://media/external/audio/media/22", sourceType = SourceType.LOCAL)
        val source = object : MusicProvider, AccountCapability, AccountRevisionCapability, LibraryCapability,
            PlaylistCapability, PlaylistEditCapability, CatalogCapability, CatalogIndexCapability {
            override val id = ref.providerId
            override val displayName = "Device playlist test"
            override val capabilities = setOf(SourceCapability.ACCOUNT, SourceCapability.LIBRARY, SourceCapability.SEARCH,
                SourceCapability.PLAYLIST, SourceCapability.PLAYLIST_EDIT)
            override val accountRevision = MutableStateFlow("session")
            override val collections = setOf(LibraryCollection.CREATED_PLAYLISTS)
            override val playlistEditActions = setOf(PlaylistEditAction.ADD_TRACKS)
            val writes = mutableListOf<TrackRef>()
            val reads = mutableListOf<PageRequest>()
            var searches = 0
            var indexReads = 0
            override suspend fun completeTrackIds(playlistId: String, collection: LibraryCollection?): SourceTrackIndex? {
                indexReads++
                return null
            }
            override suspend fun account() = SourceAccount(SourceAccountRef(instanceId, ProviderAccountId("user")), "User")
            override suspend fun library(collection: LibraryCollection, page: PageRequest) =
                SourcePage<SourceItem>(listOf(SourceItem.PlaylistItem(playlist(ref))))
            override suspend fun playlist(ref: PlaylistRef) =
                SourcePlaylist(ref, "Playlist", trackCount = 2, editableActions = playlistEditActions)
            override suspend fun playlistTracks(ref: PlaylistRef, page: PageRequest): SourcePage<Track> {
                reads += page
                return SourcePage(listOf(recording.copy(ref = TrackRef(id, "row-${page.offset}"))),
                    hasMore = page.offset == 0, nextCursor = "more".takeIf { page.offset == 0 })
            }
            override suspend fun search(query: String, page: PageRequest): SourcePage<Track> {
                searches++
                return SourcePage(listOf(recording))
            }
            override suspend fun getTrack(ref: TrackRef) = recording.takeIf { it.ref == ref }
            override suspend fun addTracks(ref: PlaylistRef, tracks: List<TrackRef>) {
                writes.addAll(tracks)
            }
        }
        val registry = ProviderRegistry(listOf(source))
        val links = DevicePlaylistLinks(db, context)
        val model = SourceContentViewModel(SourceRouter(registry), SourcePreferences(context), registry, deviceLinks = links)
        val library = SourceContentRequest.Library(LibraryCollection.CREATED_PLAYLISTS, source.id)
        try {
            db.songDao().insertSong(song)
            withContext(Dispatchers.Main) {
                withTimeout(10_000) {
                    model.open(library)
                    model.state.first { !it.loading && it.items.firstOrNull()?.ref == ref }
                    assertEquals(PlaylistAddition.Local, model.addLocalSong(ref, song, model.state.value))
                    assertEquals(0, source.searches)
                    assertEquals(0, source.indexReads)
                    assertTrue(source.writes.isEmpty())
                    model.open(SourceContentRequest.Detail(ref))
                    val state = model.state.first { !it.loading && it.detail?.ref == ref }
                    val local = model.localTracks(ref, state.accountRevision).first()
                    val queue = model.playlistPlaybackQueue(ref, local, local.single().track.ref, "", null) as SourceContentQueue
                    try {
                        assertEquals("-22", queue.getInitialStatus().ids.first().first)
                        assertEquals(1, source.reads.size)
                        queue.nextPage()
                        assertEquals(PageRequest(1, 30, "more"), source.reads.last())
                        assertEquals(listOf("local_22", "row-0", "row-1"), queue.loadedTracks().map { it.ref.trackId })
                        assertFalse(queue.hasNextPage())
                    } finally { queue.release() }
                    model.open(library)
                    model.state.first { !it.loading && it.items.firstOrNull()?.ref == ref }
                    val readsBeforeAdd = source.indexReads
                    assertEquals(PlaylistAddition.Duplicate, model.addLocalSong(ref, song, model.state.value))
                    val saved = links.observe(ref, source.instanceId, "session") { source.account() }.first().single()
                    assertEquals(ProviderIds.LOCAL, saved.track.ref.providerId)
                    assertNull(saved.beforeTrackId)
                    assertEquals(2, saved.originalCount)
                    links.remove(ref, source.instanceId, "session", saved.track.ref) { source.account() }
                    assertEquals(PlaylistAddition.Local, model.addLocalSong(ref, song, model.state.value))
                    assertEquals(1, links.observe(ref, source.instanceId, "session") { source.account() }.first().size)
                    assertEquals(0, source.searches)
                    assertEquals(readsBeforeAdd, source.indexReads)
                    assertTrue(source.writes.isEmpty())
                    val previousSelection = model.state.value
                    source.accountRevision.value = "different-session"
                    model.state.first { !it.loading && it.accountRevision == "different-session" }
                    val stale = runCatching { model.addLocalSong(ref, song, previousSelection) }.exceptionOrNull()
                    assertTrue(stale is IllegalStateException)
                    assertEquals(song.path, db.songDao().getById(song.id)?.path)
                }
            }
        } finally {
            model.viewModelScope.cancel()
            db.close()
            context.getSharedPreferences("device_playlist_owners", Context.MODE_PRIVATE).edit()
                .remove("account:${source.id}").remove("revision:${source.id}").apply()
        }
    }

    @Test fun reopenSwitchAccountsAndRemoveWithoutTouchingSong(): Unit = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val instance = ProviderInstanceId("test-device-playlist")
        val ref = PlaylistRef(ProviderIds.NETEASE, "123")
        val user = SourceAccount(SourceAccountRef(instance, ProviderAccountId("a")), "A")
        val other = SourceAccount(SourceAccountRef(instance, ProviderAccountId("b")), "B")
        val song = Song("local_11", "Song", listOf("Artist"), "Album", "", 1234,
            path = "content://media/external/audio/media/11", sourceType = SourceType.LOCAL)
        try {
            db.songDao().insertSong(song)
            val links = DevicePlaylistLinks(db, context)
            assertTrue(links.add(ref, user, "s1", song, "42", 1))
            assertFalse(links.add(ref, user, "s1", song, "43", 2))
            val reopened = DevicePlaylistLinks(db, context)
            val row = reopened.observe(ref, instance, "s1") { error("offline") }.first().single()
            assertEquals("42", row.beforeTrackId)
            assertEquals(ProviderIds.LOCAL, row.track.ref.providerId)
            assertTrue(reopened.observe(ref, instance, "s2") { other }.first().isEmpty())
            assertEquals(row, reopened.observe(ref, instance, "s3") { user }.first().single())
            reopened.remove(ref, instance, "s3", row.track.ref) { error("offline") }
            assertTrue(reopened.observe(ref, instance, "s3") { error("offline") }.first().isEmpty())
            assertEquals(song.path, db.songDao().getById(song.id)?.path)
        } finally {
            db.close()
            context.getSharedPreferences("device_playlist_owners", Context.MODE_PRIVATE).edit()
                .remove("account:${instance.value}").remove("revision:${instance.value}").apply()
        }
    }
}
