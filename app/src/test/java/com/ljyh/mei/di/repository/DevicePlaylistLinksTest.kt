package com.ljyh.mei.di.repository

import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.source.api.*
import com.ljyh.mei.ui.screen.source.sourceDetailMatches
import org.junit.Assert.*
import org.junit.Test

class DevicePlaylistLinksTest {
    private fun cloud(id: String) = Track(TrackRef(ProviderIds.NETEASE, id), "Cloud $id", emptyList())
    private fun local(id: String) = Track(TrackRef(ProviderIds.LOCAL, "local_$id"), "Local $id", emptyList())

    @Test fun newCloudFavoritesPrecedePreviouslyAddedLocalTracks() {
        val songs = listOf(cloud("3"), cloud("2"), cloud("1"))
        val local = listOf(DeviceTrack(local("8"), "2", 2), DeviceTrack(local("7"), "1", 1))
        val mixed = mergeDeviceTracks(songs, local, 3)
        assertEquals(listOf("3", "local_8", "2", "local_7", "1"), mixed.map { it.ref.trackId })
        assertEquals(listOf("3", "2", "1"), songs.map { it.ref.trackId })
        val match = sourceDetailMatches(mixed, "Local 7").single()
        assertEquals(3, match.index)
        assertTrue(match.value.toMediaMetadata().isLocal)
        assertEquals("local_7", TrackRefCodec.storageKey(match.value.ref))
    }

    @Test fun emptyPlaylistAndDeletedAnchorKeepNewestFirst() {
        val local = listOf(DeviceTrack(local("2"), null, 0), DeviceTrack(local("1"), null, 0))
        assertEquals(local.map { it.track }, mergeDeviceTracks(emptyList(), local, 0))
        assertEquals(listOf(cloud("1"), local("2"), local("1")), mergeDeviceTracks(listOf(cloud("1")), local, 1))
        val orphan = DeviceTrack(local("3"), "gone", 1)
        assertEquals(listOf(cloud("4"), orphan.track, cloud("1")),
            mergeDeviceTracks(listOf(cloud("4"), cloud("1")), listOf(orphan), 2))
    }

    @Test fun unanchoredLocalTracksMergeByOriginalCount() {
        val current = listOf(cloud("2"), cloud("1"))
        val top = listOf(DeviceTrack(local("9"), null, 2))
        assertEquals(listOf("local_9", "2", "1"), mergeDeviceTracks(current, top, 2).map { it.ref.trackId })
        assertEquals(listOf("local_9", "2"), mergeDeviceTracks(listOf(cloud("2")), top, 2).map { it.ref.trackId })

        val updated = listOf(cloud("4"), cloud("3"), cloud("2"), cloud("1"))
        val multiple = listOf(DeviceTrack(local("10"), null, 3), DeviceTrack(local("9"), null, 2))
        assertEquals(
            listOf("4", "local_10", "3", "local_9", "2", "1"),
            mergeDeviceTracks(updated, multiple, 4).map { it.ref.trackId },
        )
    }

    @Test fun scopedKeysDoNotCollideAcrossAccountsSourcesOrPlaylists() {
        val ref = PlaylistRef(ProviderIds.NETEASE, "42")
        val owner = ProviderInstanceId("primary")
        val key = devicePlaylistKey(ref, owner, "alice")
        assertNotEquals(key, devicePlaylistKey(ref, owner, "bob"))
        assertNotEquals(key, devicePlaylistKey(ref, ProviderInstanceId("secondary"), "alice"))
        assertNotEquals(key, devicePlaylistKey(ref.copy(playlistId = "43"), owner, "alice"))
        assertNotEquals(key, devicePlaylistKey(ref.copy(providerId = "other"), owner, "alice"))
    }
}
