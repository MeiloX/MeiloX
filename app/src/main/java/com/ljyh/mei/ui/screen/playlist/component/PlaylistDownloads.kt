package com.ljyh.mei.ui.screen.playlist.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ljyh.mei.di.AppDatabase
import kotlinx.coroutines.flow.map

@Composable
internal fun rememberPlaylistDownloads(): Set<String> {
    val context = LocalContext.current.applicationContext
    val downloads = remember(context) {
        AppDatabase.getDatabase(context).downloadDao().downloadedSongIds().map { it.toSet() }
    }
    return downloads.collectAsStateWithLifecycle(initialValue = emptySet()).value
}
