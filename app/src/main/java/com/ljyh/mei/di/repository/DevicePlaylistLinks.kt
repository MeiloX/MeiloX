package com.ljyh.mei.di.repository

import android.content.Context
import com.ljyh.mei.data.model.room.PlaylistSongCrossRef
import com.ljyh.mei.data.model.room.Song
import com.ljyh.mei.data.model.room.SourceType
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.data.model.toSourceTrack
import com.ljyh.mei.di.AppDatabase
import com.ljyh.mei.source.api.*
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

// Length prefixes keep opaque provider IDs unambiguous and separate from widget playlist keys.
internal fun devicePlaylistKey(ref: PlaylistRef, instance: ProviderInstanceId, account: String) =
    listOf(ref.providerId, instance.value, account, ref.playlistId)
        .joinToString("", prefix = "device:") { "${it.length}:$it" }

data class DeviceTrack(val track: Track, val beforeTrackId: String?, val originalCount: Int)

// Newer cloud additions precede the local track. Use the original size only if the anchor disappeared.
internal fun mergeDeviceTracks(cloud: List<Track>, local: List<DeviceTrack>, total: Int): List<Track> {
    if (local.isEmpty()) return cloud
    val positions = cloud.withIndex().associate { it.value.ref.trackId to it.index }
    val groups = local.groupBy { entry ->
        positions[entry.beforeTrackId] ?: (maxOf(total, cloud.size) - entry.originalCount).coerceIn(0, cloud.size)
    }
    return buildList {
        for (index in 0..cloud.size) {
            groups[index]?.forEach { add(it.track) }
            if (index < cloud.size) add(cloud[index])
        }
    }
}

class DevicePlaylistLinks @Inject constructor(db: AppDatabase, @ApplicationContext context: Context) {
    private val dao = db.playlistSongCrossRefDao()
    private val owners = context.getSharedPreferences("device_playlist_owners", Context.MODE_PRIVATE)

    // A session can be resolved offline after the first successful read. Links survive re-login.
    private fun remember(account: SourceAccount, revision: String?) {
        val instance = account.ref.instanceId.value
        owners.edit().putString("account:$instance", account.ref.accountId.value)
            .putString("revision:$instance", revision).apply()
    }

    private fun cached(instance: ProviderInstanceId, revision: String?): String? {
        val snapshot = owners.all
        if (revision == null || snapshot["revision:${instance.value}"] != revision) return null
        return snapshot["account:${instance.value}"] as? String
    }

    suspend fun add(ref: PlaylistRef, account: SourceAccount, revision: String?, song: Song,
        beforeTrackId: String?, count: Int): Boolean =
        withContext(Dispatchers.IO) {
            require(song.sourceType == SourceType.LOCAL && song.providerId == ProviderIds.LOCAL && !song.path.isNullOrBlank())
            val key = devicePlaylistKey(ref, account.ref.instanceId, account.ref.accountId.value)
            remember(account, revision)
            dao.addLocalLink(PlaylistSongCrossRef(key, song.id, sortOrder = count, beforeTrackId = beforeTrackId)) != -1L
        }

    suspend fun unlink(ref: PlaylistRef, account: SourceAccount, song: Song) {
        val key = devicePlaylistKey(ref, account.ref.instanceId, account.ref.accountId.value)
        dao.delete(key, song.id)
    }

    suspend fun observe(ref: PlaylistRef, instance: ProviderInstanceId, revision: String?,
        resolve: suspend () -> SourceAccount?): Flow<List<DeviceTrack>> {
        if (!owners.contains("account:${instance.value}")) return flowOf(emptyList())
        val account = cached(instance, revision) ?: resolve()?.also { remember(it, revision) }?.ref?.accountId?.value
            ?: return flowOf(emptyList())
        return dao.localSongs(devicePlaylistKey(ref, instance, account)).map { songs ->
            songs.filter { it.song.providerId == ProviderIds.LOCAL }.map {
                DeviceTrack(it.song.toMediaMetadata().toSourceTrack(), it.beforeTrackId, it.sortOrder)
            }
        }
    }

    suspend fun remove(ref: PlaylistRef, instance: ProviderInstanceId, revision: String?, track: TrackRef,
        resolve: suspend () -> SourceAccount?) {
        val account = cached(instance, revision) ?: checkNotNull(resolve()).ref.accountId.value
        check(dao.removeLocalLink(devicePlaylistKey(ref, instance, account), track.trackId) > 0)
    }
}
