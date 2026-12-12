package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.constants.CloudMusicEnabledKey
import com.ljyh.mei.constants.CloudMusicTabEnabledKey
import com.ljyh.mei.constants.DownloadsEnabledKey
import com.ljyh.mei.constants.DownloadsTabEnabledKey
import com.ljyh.mei.constants.FindMusicTabEnabledKey
import com.ljyh.mei.constants.LibraryTabEnabledKey
import com.ljyh.mei.constants.ListeningHistoryEnabledKey
import com.ljyh.mei.constants.ListeningHistoryTabEnabledKey
import com.ljyh.mei.constants.NavigationTabOrderKey
import com.ljyh.mei.constants.PodcastsEnabledKey
import com.ljyh.mei.constants.PodcastsTabEnabledKey
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import io.github.neoruaa.glasmio.ui.GlasmioReorderableGroup
import io.github.neoruaa.glasmio.ui.GlasmioListRowText
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle
import io.github.neoruaa.glasmio.icons.SfSymbol
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.ContentFeature
import com.ljyh.mei.ui.screen.Index
import com.ljyh.mei.utils.rememberPreference

private data class ContentFeatureSetting(
    val feature: ContentFeature,
    val titleRes: Int,
    val descriptionRes: Int,
    val symbol: String,
)

private val contentFeatureSettings = listOf(
    ContentFeatureSetting(ContentFeature.Podcasts, R.string.content_podcasts, R.string.content_podcasts_description, "dot.radiowaves.left.and.right"),
    ContentFeatureSetting(ContentFeature.Downloads, R.string.content_downloads, R.string.content_downloads_description, "arrow.down.circle"),
    ContentFeatureSetting(ContentFeature.CloudMusic, R.string.content_cloud_music, R.string.content_cloud_music_description, "icloud"),
    ContentFeatureSetting(ContentFeature.ListeningHistory, R.string.content_history, R.string.content_history_description, "clock"),
)

@Composable
fun ContentsSetting() {
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val (podcasts, setPodcasts) = rememberPreference(PodcastsEnabledKey, true)
    val (downloads, setDownloads) = rememberPreference(DownloadsEnabledKey, true)
    val (cloud, setCloud) = rememberPreference(CloudMusicEnabledKey, true)
    val (history, setHistory) = rememberPreference(ListeningHistoryEnabledKey, true)
    val (findMusicTab, setFindMusicTab) = rememberPreference(FindMusicTabEnabledKey, true)
    val (libraryTab, setLibraryTab) = rememberPreference(LibraryTabEnabledKey, true)
    val (podcastsTab, setPodcastsTab) = rememberPreference(PodcastsTabEnabledKey, false)
    val (downloadsTab, setDownloadsTab) = rememberPreference(DownloadsTabEnabledKey, false)
    val (cloudTab, setCloudTab) = rememberPreference(CloudMusicTabEnabledKey, false)
    val (historyTab, setHistoryTab) = rememberPreference(ListeningHistoryTabEnabledKey, false)
    val (order, setOrder) = rememberPreference(
        NavigationTabOrderKey,
        Index.DefaultOrder.joinToString(",", transform = Index::name),
    )
    val enabledByFeature = mapOf(
        ContentFeature.Podcasts to podcasts,
        ContentFeature.Downloads to downloads,
        ContentFeature.CloudMusic to cloud,
        ContentFeature.ListeningHistory to history,
    )
    val setFeature: (ContentFeature, Boolean) -> Unit = { feature, value ->
        when (feature) {
            ContentFeature.Podcasts -> setPodcasts(value)
            ContentFeature.Downloads -> setDownloads(value)
            ContentFeature.CloudMusic -> setCloud(value)
            ContentFeature.ListeningHistory -> setHistory(value)
        }
    }
    val tabEnabled: (ContentFeature) -> Boolean = {
        when (it) {
            ContentFeature.Podcasts -> podcastsTab
            ContentFeature.Downloads -> downloadsTab
            ContentFeature.CloudMusic -> cloudTab
            ContentFeature.ListeningHistory -> historyTab
        }
    }
    val setTabEnabled: (ContentFeature, Boolean) -> Unit = { feature, value ->
        when (feature) {
            ContentFeature.Podcasts -> setPodcastsTab(value)
            ContentFeature.Downloads -> setDownloadsTab(value)
            ContentFeature.CloudMusic -> setCloudTab(value)
            ContentFeature.ListeningHistory -> setHistoryTab(value)
        }
    }

    MeiloXPinnedListPage(
        title = stringResource(R.string.content_settings),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            SettingsGroup(stringResource(R.string.content_modules)) {
                contentFeatureSettings.forEach { setting ->
                    val enabled = enabledByFeature.getValue(setting.feature)
                    SettingsToggleRow(
                        title = stringResource(setting.titleRes),
                        symbol = setting.symbol,
                        description = stringResource(setting.descriptionRes),
                        checked = enabled,
                        onCheckedChange = { setFeature(setting.feature, it) },
                    )
                }
            }
        }
        item {
            SettingsGroup(
                title = stringResource(R.string.content_tab_bar),
                footer = stringResource(R.string.content_tab_order_hint),
            ) {
                listOf(
                    Triple(Index.FindMusic, findMusicTab, setFindMusicTab),
                    Triple(Index.Library, libraryTab, setLibraryTab),
                ).forEach { (item, enabled, setEnabled) ->
                    SettingsToggleRow(
                        title = stringResource(item.labelRes),
                        symbol = item.symbol.systemName,
                        checked = enabled,
                        onCheckedChange = setEnabled,
                    )
                }
                contentFeatureSettings.forEach { setting ->
                    val moduleEnabled = enabledByFeature.getValue(setting.feature)
                    val enabled = tabEnabled(setting.feature)
                    val navigationItem = when (setting.feature) {
                        ContentFeature.Podcasts -> Index.Podcasts
                        ContentFeature.Downloads -> Index.Downloads
                        ContentFeature.CloudMusic -> Index.Cloud
                        ContentFeature.ListeningHistory -> Index.History
                    }
                    SettingsToggleRow(
                        title = stringResource(setting.titleRes),
                        symbol = navigationItem.symbol.systemName,
                        checked = enabled && moduleEnabled,
                        onCheckedChange = { setTabEnabled(setting.feature, it) },
                        enabled = moduleEnabled,
                    )
                }
            }
        }
        val currentOrder = order.split(',')
            .mapNotNull { name -> Index.entries.firstOrNull { it.name == name } }
            .distinct()
            .toMutableList()
            .apply { Index.entries.forEach { if (it !in this) add(it) } }
        val reorderable = currentOrder.filter {
            it != Index.Home && it != Index.Settings && it != Index.Search
        }
        item {
            Column {
                GlasmioSectionTitle(stringResource(R.string.content_tab_order))
                SettingsReorderableRows {
                    GlasmioReorderableGroup(
                        items = reorderable,
                        onReorder = { reordered ->
                            val reorderedIterator = reordered.iterator()
                            val updatedOrder = currentOrder.map { item ->
                                if (item in reorderable) reorderedIterator.next() else item
                            }
                            setOrder(updatedOrder.joinToString(",", transform = Index::name))
                        },
                        dragHandleContentDescription = stringResource(R.string.reorder_drag_handle),
                        moveUpLabel = stringResource(R.string.move_up),
                        moveDownLabel = stringResource(R.string.move_down),
                    ) { item ->
                        Box(Modifier.width(30.dp), contentAlignment = Alignment.Center) {
                            SettingsOptionIcon(item.symbol.systemName)
                        }
                        GlasmioListRowText(
                            text = stringResource(item.labelRes),
                            modifier = Modifier.weight(1f).padding(start = 12.dp),
                        )
                    }
                }
            }
        }
    }
}
