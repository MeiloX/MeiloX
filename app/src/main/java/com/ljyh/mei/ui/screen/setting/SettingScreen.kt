package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalPointerSlopOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import android.net.Uri
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.ui.screen.source.SourceProfileState
import com.ljyh.mei.ui.screen.source.SourceProfileViewModel
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import com.ljyh.mei.ui.component.sourceProfileClick
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.ui.component.AccountNameWithMembership
import com.ljyh.mei.ui.component.globalProfileHeaderAction
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioPopUpButton
import io.github.neoruaa.glasmio.ui.glasmioGroupedListSeparator
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.data.network.NeteaseSessionType
import com.ljyh.mei.ui.screen.account.accountDestinations
import com.ljyh.mei.ui.screen.account.rememberNeteaseSessionType

@Composable
fun SettingScreen() {
    val navController = LocalNavController.current
    val profileViewModel: SourceProfileViewModel = hiltViewModel(LocalActivity.current as ComponentActivity)
    val profile by profileViewModel.state.collectAsState()
    val openAccount = sourceProfileClick(profileViewModel, profile.providerId)
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    MeiloXPinnedListPage(
        title = stringResource(R.string.settings),
        bottomPadding = insets.calculateBottomPadding(),
        // A horizontal drag can stay inside a wide row until release. Cancel that tap on
        // the settings root, leaving vertical scrolling and detail-page back gestures to their owners.
        modifier = Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                awaitHorizontalPointerSlopOrCancellation(down.id, down.type) { change, _ -> change.consume() }
            }
        },
        actions = { listOf(globalProfileHeaderAction()) },
    ) {
        if ("accountProfile" in profile.features["account"].orEmpty()) {
            item { SettingsSectionTitle(stringResource(R.string.settings_account)) }
            item { SourceSettingsAccountGroup(profile, openAccount) }
        } else if (profile.providerId.isNotBlank() && profile.providerId != ProviderIds.LOCAL) {
            item { SettingsSectionTitle(stringResource(R.string.settings_account)) }
            item { SettingsGroupedList {
                SettingsAccountEntry(profile, openAccount)
            } }
        }
        item { SettingsSectionTitle(stringResource(R.string.settings_application)) }
        item {
            SettingsGroupedList {
                SettingsEntry(stringResource(R.string.general_settings), "gearshape", false) { Screen.GeneralSettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.settings_appearance), "paintbrush") { Screen.AppearanceSettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.settings_content), "rectangle.grid.1x2") { Screen.ContentSettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.settings_playback), "waveform") { Screen.PlaySettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.lyrics_settings), "quote.bubble") { Screen.LyricsSettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.settings_downloads), "arrow.down.circle") { Screen.DownloadSettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.storage_management), "internaldrive") { Screen.StorageManagement.navigate(navController) }
            }
        }
        val extensionScreens = listOf(
            Triple(Screen.PrivateMessages, R.string.private_messages, "message"),
            Triple(Screen.ListenTogether, R.string.listen_together, "person.2.wave.2"),
            Triple(Screen.SongRecognition, R.string.song_recognition, "waveform.badge.magnifyingglass"),
        ).filter { it.first.route in profile.featureRoutes }
        if (extensionScreens.isNotEmpty()) {
            item { SettingsSectionTitle(stringResource(R.string.settings_extensions)) }
            item { SettingsGroupedList {
                extensionScreens.forEachIndexed { index, (screen, title, icon) ->
                    SettingsEntry(stringResource(title), icon, index > 0) {
                        screen.navigate(navController) { addQuery("providerId", Uri.encode(profile.providerId)) }
                    }
                }
            } }
        }
        item { SettingsSectionTitle(stringResource(R.string.settings_information)) }
        item {
            SettingsGroupedList {
                SettingsEntry(stringResource(R.string.settings_about), "info.circle", false) { Screen.About.navigate(navController) }
            }
        }
    }
}

@Composable
private fun SourceSettingsAccountGroup(profile: SourceProfileState, openAccount: () -> Unit) {
    val navController = LocalNavController.current
    val sessionType = rememberNeteaseSessionType(profile.providerId)
    fun open(screen: Screen) = screen.navigate(navController) { addQuery("providerId", Uri.encode(profile.providerId)) }
    SettingsGroupedList {
        SettingsAccountEntry(profile, openAccount)
        if (profile.account != null) {
            val destinations = accountDestinations(profile.providerId, profile.featureRoutes, profile.features)
            if (Screen.NeteaseMusician in destinations) SettingsEntry(stringResource(R.string.netease_musician), "person.2.badge") { open(Screen.NeteaseMusician) }
            if (Screen.AccountSecurity in destinations) SettingsEntry(stringResource(R.string.account_security), "shield") { open(Screen.AccountSecurity) }
            if ((sessionType == NeteaseSessionType.Mobile || sessionType == NeteaseSessionType.Web) &&
                "preparePcQrLoginSecurity" in profile.features["login"].orEmpty()) {
                val canAuthorize = sessionType == NeteaseSessionType.Mobile
                GlasmioListRow(title = stringResource(R.string.pc_qr_login), systemName = "viewfinder",
                    subtitle = if (sessionType == NeteaseSessionType.Web) stringResource(R.string.pc_qr_login_mobile_only) else null,
                    enabled = canAuthorize,
                    showDisclosure = canAuthorize,
                    onClick = { open(Screen.PcQrLogin) })
            }
        }
    }
}

@Composable
private fun SettingsAccountEntry(profile: SourceProfileState, openAccount: () -> Unit) {
    GlasmioListRow(
        titleContent = {
            AccountNameWithMembership(profile.account?.displayName?.ifBlank { stringResource(R.string.account_home) }
                ?: profile.providerName, profile.account?.membership)
        },
        systemName = "person.crop.circle",
        showTopSeparator = false,
        onClick = openAccount,
    )
}

@Composable
internal fun SettingsSectionTitle(title: String) {
    Text(
        title,
        style = IosTypography.subheadline,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp, start = 16.dp),
    )
}

@Composable
fun SettingsGroup(
    title: String,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSectionTitle(title)
        SettingsGroupedList(content = content)
        footer?.let { SettingsFooter(it) }
    }
}

@Composable
internal fun SettingsGroupedList(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlasmioGroupedList(modifier = modifier, content = content)
}

internal val SettingsOptionIconSize = 24.dp
internal val SettingsOptionIconGap = 16.dp

@Composable
internal fun SettingsOptionIcon(systemName: String) {
    SfIcon(
        systemName,
        contentDescription = null,
        size = SettingsOptionIconSize,
        tint = LocalGlassColors.current.accent,
    )
}

@Composable
internal fun SettingsFooter(text: String) {
    Text(
        text,
        modifier = Modifier.padding(horizontal = 16.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun SettingsSliderRow(
    title: String,
    symbol: String? = null,
    description: String? = null,
    valueLabel: String? = null,
    modifier: Modifier = Modifier,
    slider: @Composable () -> Unit,
) {
    val colors = LocalGlassColors.current
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (symbol != null) {
                Box(Modifier.width(30.dp).padding(top = 12.dp), contentAlignment = Alignment.Center) {
                    SettingsOptionIcon(symbol)
                }
            }
            Column(
                Modifier.weight(1f)
                    .glasmioGroupedListSeparator(colors.separator)
                    .padding(top = 12.dp)
                    .heightIn(min = if (symbol == null) 0.dp else 24.dp),
                verticalArrangement = Arrangement.Bottom,
            ) {
                if (valueLabel == null) {
                    Text(title, style = IosTypography.body)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f).padding(end = 12.dp), style = IosTypography.body)
                        Text(valueLabel, style = IosTypography.subheadline, color = colors.secondaryContent)
                    }
                }
                if (description != null) {
                    Text(description, style = IosTypography.subheadline, color = colors.secondaryContent)
                }
            }
        }
        Box(Modifier.fillMaxWidth()) {
            slider()
        }
    }
}

@Composable
internal fun <T> SettingsChoice(
    titleRes: Int,
    systemName: String,
    selected: T,
    values: List<T>,
    valueLabel: @Composable (T) -> String,
    onSelected: (T) -> Unit,
    enabled: Boolean = true,
) = GlasmioListRow(
    title = stringResource(titleRes),
    systemName = systemName,
    enabled = enabled,
    trailing = {
        GlasmioPopUpButton(
            selected = selected,
            items = values,
            onSelected = onSelected,
            label = valueLabel,
            enabled = enabled,
        )
    },
)

@Composable
private fun SettingsEntry(
    title: String,
    systemName: String,
    showTopSeparator: Boolean = true,
    onClick: () -> Unit,
) = GlasmioListRow(
    title = title,
    systemName = systemName,
    showTopSeparator = showTopSeparator,
    onClick = onClick,
)
