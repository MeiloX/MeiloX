package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import com.ljyh.mei.R
import com.ljyh.mei.data.network.NeteaseDeviceFacts
import com.ljyh.mei.data.network.NeteaseDeviceField
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioAlertFieldGroup
import io.github.neoruaa.glasmio.ui.GlasmioAlertTextField
import io.github.neoruaa.glasmio.ui.GlasmioListRow

/** The device details the NetEase sign-in reports; every field can be replaced by a value of the user's choosing. */
@Composable
internal fun NeteaseDeviceProfileSettings() {
    val context = LocalContext.current
    val nav = LocalNavController.current
    var entries by remember { mutableStateOf(NeteaseDeviceField.entries(context)) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var confirmReset by rememberSaveable { mutableStateOf(false) }
    // The plain record copies of the earlier diagnostic builds are not kept any longer.
    LaunchedEffect(context) { NeteaseDeviceField.removePlainRecordCopies(context) }
    val footer = stringResource(R.string.netease_device_profile_footer)
    val followsDevice = stringResource(R.string.netease_device_profile_follows_device)
    val followsDeviceUnknown = stringResource(R.string.netease_device_profile_follows_device_unknown)
    val officialDefault = stringResource(R.string.netease_device_profile_official_default)
    val invalidNumber = stringResource(R.string.netease_device_profile_invalid)

    MeiloXPinnedListPage(
        title = stringResource(R.string.netease_device_profile_title),
        onNavigateBack = nav::navigateUp,
        bottomPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding(),
    ) {
        item {
            SettingsGroup(stringResource(R.string.netease_device_profile_title), footer) {
                GlasmioListRow(
                    title = stringResource(R.string.netease_device_profile_reset),
                    enabled = entries.isNotEmpty(),
                    showDisclosure = false,
                    onClick = { confirmReset = true },
                )
            }
        }
        for (group in NeteaseDeviceField.Group.entries) {
            item(key = "group-${group.name}") {
                SettingsGroup(stringResource(group.title)) {
                    val fields = NeteaseDeviceField.entries.filter { it.group == group }
                    for (field in fields) {
                        val entered = entries[field.key]
                        val own = remember(field) { NeteaseDeviceFacts.deviceValue(context, field) }
                        // The version is that of the official release, not of this device.
                        val detail = entered
                            ?: own?.let { (if (field == NeteaseDeviceField.AppVersion) officialDefault else followsDevice).format(it) }
                            ?: followsDeviceUnknown
                        GlasmioListRow(
                            title = stringResource(field.title),
                            detail = detail,
                            onClick = { editing = field.key },
                        )
                    }
                }
            }
        }
    }

    val editingField = editing?.let { key -> NeteaseDeviceField.entries.firstOrNull { it.key == key } }
    editingField?.let { field ->
        val key = field.key
        val numeric = isNumeric(field)
        val allowSigned = field == NeteaseDeviceField.Charging
        val current = entries[key].orEmpty()
        val placeholder = remember(field) { NeteaseDeviceFacts.deviceValue(context, field) }
        var input by remember(key, current) { mutableStateOf(TextFieldValue(current, androidx.compose.ui.text.TextRange(current.length))) }
        val numberValid = !numeric || input.text.isBlank() || input.text.trim().toLongOrNull() != null
        GlasmioAlertDialog(
            visible = true,
            onDismissRequest = { editing = null },
            title = stringResource(field.title),
            message = listOfNotNull(
                field.hint?.let { stringResource(it) },
                if (!numberValid) invalidNumber else null,
            ).joinToString("\n").ifEmpty { null },
            buttons = listOf(
                GlasmioAlertButtonSpec(stringResource(R.string.cancel), role = GlasmioAlertButtonRole.Cancel, onClick = { editing = null }),
                GlasmioAlertButtonSpec(stringResource(R.string.confirm), enabled = numberValid, onClick = {
                    val value = input.text.trim()
                    entries = if (value.isEmpty()) entries - key else entries + (key to value)
                    NeteaseDeviceField.save(context, entries)
                    editing = null
                }),
            ),
        ) {
            GlasmioAlertFieldGroup {
                GlasmioAlertTextField(
                    value = input,
                    onValueChange = { next ->
                        if (next.text.length <= 200) {
                            input = next
                        } else {
                            val clamped = next.text.take(200)
                            input = next.copy(
                                text = clamped,
                                selection = androidx.compose.ui.text.TextRange(
                                    next.selection.start.coerceAtMost(clamped.length),
                                    next.selection.end.coerceAtMost(clamped.length),
                                ),
                            )
                        }
                    },
                    placeholder = placeholder,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = if (numeric && !allowSigned) KeyboardType.Number else KeyboardType.Text,
                    ),
                )
            }
        }
    }
    if (confirmReset) {
        GlasmioAlertDialog(
            visible = true,
            onDismissRequest = { confirmReset = false },
            title = stringResource(R.string.netease_device_profile_reset),
            message = stringResource(R.string.netease_device_profile_reset_confirm),
            buttons = listOf(
                GlasmioAlertButtonSpec(stringResource(R.string.cancel), role = GlasmioAlertButtonRole.Cancel, onClick = { confirmReset = false }),
                GlasmioAlertButtonSpec(stringResource(R.string.confirm), onClick = {
                    NeteaseDeviceField.reset(context)
                    entries = emptyMap()
                    confirmReset = false
                }),
            ),
        )
    }
}

private fun isNumeric(field: NeteaseDeviceField): Boolean = field in setOf(
    NeteaseDeviceField.OsSdk,
    NeteaseDeviceField.ScreenWidth,
    NeteaseDeviceField.ScreenHeight,
    NeteaseDeviceField.Brightness,
    NeteaseDeviceField.ScreenSize,
    NeteaseDeviceField.Battery,
    NeteaseDeviceField.Charging,
    NeteaseDeviceField.StorageAvailableGb,
    NeteaseDeviceField.StorageTotalGb,
    NeteaseDeviceField.MemFreeKb,
    NeteaseDeviceField.MemTotalKb,
)
