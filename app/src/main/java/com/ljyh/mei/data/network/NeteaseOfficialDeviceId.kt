package com.ljyh.mei.data.network

import android.content.Context
import java.io.File
import android.util.Base64
import java.net.URLEncoder

internal object NeteaseOfficialDeviceId {
    fun create(context: Context, fallbackLocalId: String): NeteaseOfficialDeviceIdentity {
        // The vendor helper only inspects v1 signature files (META-INF/*.RSA) of the installed APK.
        // MeiloX is signed with the v2 scheme only, so both values are unavailable and the defaults apply.
        val wifiAddress = DEFAULT_WIFI_ADDRESS
        val androidId = installationId(context)
        val localId = normalizeLocalId(fallbackLocalId).also {
            check(it.length == LOCAL_ID_LENGTH) {
                "NetEase local device ID fallback must be $LOCAL_ID_LENGTH characters"
            }
        }
        val rawDeviceId = listOf(
            NULL_DEVICE_FIELD,
            wifiAddress,
            androidId,
            localId,
        ).joinToString("\t")
        return NeteaseOfficialDeviceIdentity(
            encoded = URLEncoder.encode(
                Base64.encodeToString(rawDeviceId.toByteArray(), Base64.NO_WRAP),
                Charsets.UTF_8.name(),
            ),
        )
    }

    /** DIAGNOSTIC BUILD: the system's per-device identifier, as the original reported it. */
    fun installationId(context: Context): String = android.provider.Settings.Secure.getString(context.contentResolver, android.provider.Settings.Secure.ANDROID_ID)

    private fun normalizeLocalId(value: String): String = when {
        value.length >= 24 -> value.substring(8, 24)
        value.length > LOCAL_ID_LENGTH -> value.take(LOCAL_ID_LENGTH)
        else -> value
    }

    private const val NULL_DEVICE_FIELD = "null"
    private const val DEFAULT_WIFI_ADDRESS = "02:00:00:00:00:00"
    private const val LOCAL_ID_LENGTH = 16
}

internal data class NeteaseOfficialDeviceIdentity(
    val encoded: String,
)
