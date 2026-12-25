package com.ljyh.mei.di.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.ljyh.mei.data.model.room.Song
import com.ljyh.mei.data.model.room.SourceType
import com.ljyh.mei.di.AppDatabase
import com.ljyh.mei.source.api.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DevicePlaylistLinksInstrumentedTest {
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
