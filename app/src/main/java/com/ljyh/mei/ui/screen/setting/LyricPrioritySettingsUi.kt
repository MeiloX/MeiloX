package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ljyh.mei.R
import com.ljyh.mei.ui.component.sheet.MeiloXBottomSheet
import com.ljyh.mei.ui.component.sheet.rememberMeiloXSheetDismissal
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.model.LyricVariant
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.screen.Screen
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioHeaderScrollEdge
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioGroupedTableFooter
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioReorderableGroup
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle
import io.github.neoruaa.glasmio.ui.GlasmioSheetToolbarButton
import io.github.neoruaa.glasmio.ui.GlasmioSheetTopToolbar
import io.github.neoruaa.glasmio.ui.LocalGlasmioSheetContentPadding

@Composable
internal fun LyricsMatchingSection(
    viewModel: LyricPrioritySettingsViewModel,
) {
    val navController = LocalNavController.current
    val settings by viewModel.settings.collectAsState()
    val currentSourceLabel = stringResource(R.string.lyric_variant_current_source)
    Column {
        GlasmioSectionTitle(
            stringResource(R.string.lyric_matching_global_order),
            Modifier.semantics { heading() },
        )
        GlasmioReorderableGroup(
            items = settings.globalOrder,
            onReorder = viewModel::setGlobalOrder,
            dragHandleContentDescription = stringResource(R.string.reorder_drag_handle),
            moveUpLabel = stringResource(R.string.move_up),
            moveDownLabel = stringResource(R.string.move_down),
        ) { variant ->
            Text(
                lyricVariantLabel(variant, currentSourceLabel),
                modifier = Modifier.weight(1f),
            )
        }
        GlasmioGroupedTableFooter(stringResource(R.string.lyric_matching_global_hint))
        GlasmioGroupedList {
            GlasmioListRow(
                title = stringResource(R.string.lyric_matching_reset_order),
                systemName = "arrow.counterclockwise",
                showTopSeparator = false,
                onClick = viewModel::resetGlobalOrder,
            )
            GlasmioListRow(
                title = stringResource(R.string.lyric_matching_source_rules),
                subtitle = if (settings.sourceOverrides.isEmpty()) {
                    stringResource(R.string.lyric_matching_source_rules_none)
                } else {
                    stringResource(R.string.lyric_matching_source_rules_added, settings.sourceOverrides.size)
                },
                systemName = "list.bullet",
                showDisclosure = true,
                onClick = { Screen.LyricSourceRulesSettings.navigate(navController) },
            )
        }
    }
}

@Composable
fun LyricSourceRulesSettings() {
    val viewModel: LyricPrioritySettingsViewModel = hiltViewModel()
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val settings by viewModel.settings.collectAsState()
    val sources by viewModel.sources.collectAsState()
    var showPicker by rememberSaveable { mutableStateOf(false) }

    val providerNames = sources.associate { it.providerId to it.displayName }
    val availableSources = sources.filter { it.providerId !in settings.sourceOverrides }
    val rules = settings.sourceOverrides.entries
        .map { it.key to it.value }
        .sortedBy { providerNames[it.first] ?: it.first }

    MeiloXPinnedListPage(
        title = stringResource(R.string.lyric_matching_source_rules),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            GlasmioGroupedList {
                GlasmioListRow(
                    title = stringResource(R.string.lyric_matching_add_source_rule),
                    subtitle = if (availableSources.isNotEmpty()) {
                        stringResource(R.string.lyric_matching_add_source_rule_hint)
                    } else {
                        stringResource(R.string.lyric_matching_add_source_rule_unavailable)
                    },
                    systemName = "plus.circle",
                    showTopSeparator = false,
                    showDisclosure = false,
                    enabled = availableSources.isNotEmpty(),
                    onClick = { showPicker = true },
                )
            }
        }
        if (rules.isEmpty()) {
            item {
                GlasmioGroupedTableFooter(stringResource(R.string.lyric_matching_source_rules_none))
            }
        }
        rules.forEach { (providerId, order) ->
            val sourceName = providerNames[providerId] ?: providerId
            item(key = "lyric-rule:$providerId") {
                Column {
                    GlasmioSectionTitle(
                        sourceName,
                        Modifier.semantics { heading() },
                    )
                    GlasmioReorderableGroup(
                        items = order,
                        onReorder = { reordered -> viewModel.setSourceOrder(providerId, reordered) },
                        dragHandleContentDescription = stringResource(R.string.reorder_drag_handle),
                        moveUpLabel = stringResource(R.string.move_up),
                        moveDownLabel = stringResource(R.string.move_down),
                    ) { variant ->
                        Text(
                            lyricVariantLabel(variant, sourceName),
                            modifier = Modifier.weight(1f),
                        )
                    }
                    GlasmioGroupedTableFooter(stringResource(R.string.lyric_matching_source_rule_hint))
                }
            }
            item(key = "lyric-rule-remove:$providerId") {
                GlasmioGroupedList {
                    GlasmioListRow(
                        title = stringResource(R.string.lyric_matching_remove_rule),
                        subtitle = stringResource(R.string.lyric_matching_remove_rule_hint),
                        systemName = "trash",
                        showTopSeparator = false,
                        showDisclosure = false,
                        onClick = { viewModel.removeSourceRule(providerId) },
                    )
                }
            }
        }
        item {
            GlasmioGroupedTableFooter(stringResource(R.string.lyric_matching_manual_priority_hint))
        }
    }

    if (showPicker && availableSources.isNotEmpty()) {
        SourceRulePickerSheet(
            sources = availableSources,
            onDismiss = { showPicker = false },
            onSelect = viewModel::addSourceRule,
        )
    }
}

@Composable
private fun SourceRulePickerSheet(
    sources: List<LyricSourceOption>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val dismissal = rememberMeiloXSheetDismissal(onDismiss)
    val listState = rememberLazyListState()
    val title = stringResource(R.string.lyric_matching_source_picker_title)
    MeiloXBottomSheet(
        onDismissRequest = dismissal::onDismissed,
        sheetState = dismissal.state,
        skipPartiallyExpanded = false,
        fitContent = false,
        title = title,
        topBarBlurProgress = rememberGlasmioHeaderScrollEdge(listState),
        topBar = {
            GlasmioSheetTopToolbar(
                title = title,
                actions = {
                    GlasmioSheetToolbarButton(
                        onClick = { dismissal.requestDismiss() },
                        enabled = !dismissal.isDismissing,
                    ) { SfIcon("xmark", stringResource(R.string.lyric_matching_close)) }
                },
            )
        },
    ) {
        val padding = LocalGlasmioSheetContentPadding.current
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f),
            contentPadding = PaddingValues(
                start = 16.dp,
                top = padding.calculateTopPadding() + 8.dp,
                end = 16.dp,
                bottom = padding.calculateBottomPadding() + 16.dp,
            ),
        ) {
            item {
                GlasmioGroupedList {
                    sources.forEachIndexed { index, source ->
                        GlasmioListRow(
                            title = source.displayName,
                            systemName = "music.note",
                            showTopSeparator = index > 0,
                            enabled = !dismissal.isDismissing,
                            onClick = { dismissal.requestDismiss { onSelect(source.providerId) } },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun lyricVariantLabel(
    variant: LyricVariant,
    ownSourceLabel: String,
): String = when (variant) {
    LyricVariant.AppleMusic -> stringResource(R.string.lyric_variant_ttml)
    LyricVariant.NeteaseYrc -> stringResource(R.string.lyric_variant_netease_word)
    LyricVariant.NeteaseLrc -> stringResource(R.string.lyric_variant_netease_line)
    LyricVariant.QqQrc -> stringResource(R.string.lyric_variant_qq_word)
    LyricVariant.QqLrc -> stringResource(R.string.lyric_variant_qq_line)
    LyricVariant.ProviderQrc -> stringResource(R.string.lyric_variant_own_word, ownSourceLabel)
    LyricVariant.ProviderLrc -> stringResource(R.string.lyric_variant_own_line, ownSourceLabel)
}
