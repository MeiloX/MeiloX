package com.ljyh.mei.data.network

import android.annotation.SuppressLint

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.content.pm.VersionedPackage
import android.content.res.Resources
import android.os.Build
import android.os.SystemClock
import android.test.mock.MockPackageManager
import android.util.Base64
import java.security.SecureRandom
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.ljyh.mei.constants.NeteaseNmcidKey
import com.ljyh.mei.constants.NeteaseNmdiFinalKey
import com.ljyh.mei.constants.NeteaseNmdiKey
import com.ljyh.mei.constants.NeteaseNmtidKey
import java.net.InetAddress
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

class NeteaseLoginSecurity internal constructor(
    private val context: Context,
    private val client: OkHttpClient,
    private val sourceStore: DataStore<Preferences>,
    private val networkAllowed: () -> Boolean = { true },
) {
    /** The app wearing the official identity, for the parts of the vendor code that insist on it. */
    private val sdkContext: Context by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OfficialNeteaseSecurityContext(context)
    }

    @Volatile
    private var cachedYdDeviceToken: String? = null

    private val watchManNetworkStarted = AtomicInteger()
    private val watchManNetworkCompleted = AtomicInteger()
    private val watchManNetworkFailed = AtomicInteger()
    private val serverTrackId = AtomicReference("")
    private val persistenceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)


    private val deviceFingerprint by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        NeteaseDeviceFingerprint(FingerprintTransport())
    }

    private val watchMan: NeteaseWatchMan by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        NeteaseWatchMan(
            context = sdkContext,
            transport = WatchManTransport(),
            collector = NeteaseWatchManCollector(sdkContext, OFFICIAL_CHANNEL),
        )
    }

    suspend fun freshCheckToken(): String = withContext(Dispatchers.IO) {
        val checkpoint = watchManNetworkSnapshot()
        val token = watchManToken()
        awaitWatchManNetworkIdle(checkpoint)
        token
    }

    // The official client asks WatchMan for a token for every QR action. Prewarming
    // initializes the SDK; its token must never be reused for later requests.
    suspend fun pcQrCheckToken(): String = freshCheckToken()

    suspend fun prepareForPcQrLogin(): String = withContext(Dispatchers.IO) {
        restoreServerTrackId()
        val ydDeviceToken = ydDeviceToken()
        val checkpoint = watchManNetworkSnapshot()
        val checkToken = watchManToken()
        awaitWatchManNetworkIdle(checkpoint)
        val watchManDeviceId = awaitWatchManDeviceId()
        securityCookies()
        Log.i(
            TAG,
            "Security prewarm ready ydDeviceToken=${ydDeviceToken.length} " +
                "ydid=${watchManDeviceId.length} checkToken=${checkToken.length}",
        )
        ydDeviceToken
    }

    suspend fun ydDeviceToken(): String = withContext(Dispatchers.IO) {
        cachedYdDeviceToken?.takeIf(String::isNotBlank) ?: synchronized(this@NeteaseLoginSecurity) {
            cachedYdDeviceToken?.takeIf(String::isNotBlank) ?: deviceFingerprint.register(DEVICE_PRODUCT_ID, NeteaseDeviceCollector(sdkContext)).let { registration ->
                if (registration.registered) cachedYdDeviceToken = registration.token
                registration.token
            }
        }
    }

    suspend fun securityCookies(): NeteaseSecurityCookies = withContext(Dispatchers.IO) {
        val preferences = sourceStore.data.first()
        val watchManDeviceId = awaitWatchManDeviceId()
        val nmcid = preferences[NeteaseNmcidKey].orEmpty().ifBlank(::createNmcid)
        val existingNmdi = preferences[NeteaseNmdiKey].orEmpty()
        val nmdiWasFinal = preferences[NeteaseNmdiFinalKey] == true
        val nmdiIsFinal = nmdiWasFinal || watchManDeviceId.isNotBlank()
        val nmdi = when {
            watchManDeviceId.isNotBlank() && !nmdiWasFinal -> createNmdi(watchManDeviceId)
            existingNmdi.isNotBlank() -> existingNmdi
            else -> createNmdi(watchManDeviceId)
        }
        val nmtid = serverTrackId.get().ifBlank {
            preferences[NeteaseNmtidKey].orEmpty().also { storedTrackId ->
                if (storedTrackId.isNotBlank()) updateServerTrackId(storedTrackId, persist = false)
            }
        }
        sourceStore.edit { values ->
            values[NeteaseNmcidKey] = nmcid
            values[NeteaseNmdiKey] = nmdi
            values[NeteaseNmdiFinalKey] = nmdiIsFinal
        }
        Log.i(
            TAG,
            "Security cookies ready nmcid=${nmcid.length} nmdi=${nmdi.length} " +
                "nmtid=${nmtid.length} ydid=${watchManDeviceId.length} final=$nmdiIsFinal",
        )
        NeteaseSecurityCookies(nmcid = nmcid, nmdi = nmdi, nmtid = nmtid)
    }

    private suspend fun restoreServerTrackId() {
        val storedTrackId = sourceStore.data.first()[NeteaseNmtidKey].orEmpty()
        if (storedTrackId.isNotBlank()) updateServerTrackId(storedTrackId, persist = false)
    }

    internal fun updateServerTrackId(trackId: String, persist: Boolean) {
        if (trackId.isBlank() || serverTrackId.getAndSet(trackId) == trackId) return
        watchMan.setServerTrackId(trackId)
        Log.i(TAG, "Security track ID updated length=${trackId.length}")
        if (persist) {
            persistenceScope.launch {
                if (serverTrackId.get() == trackId) {
                    sourceStore.edit { it[NeteaseNmtidKey] = trackId }
                }
            }
        }
    }

    private suspend fun awaitWatchManDeviceId(): String {
        val deviceId = withTimeoutOrNull(WATCHMAN_NETWORK_TIMEOUT_MS) {
            var current = watchMan.deviceId
            while (current.isBlank()) {
                delay(WATCHMAN_NETWORK_POLL_INTERVAL_MS)
                current = watchMan.deviceId
            }
            current
        }
        check(!deviceId.isNullOrBlank()) { "NetEase WatchMan device ID synchronization timed out" }
        return deviceId
    }

    private suspend fun awaitWatchManNetworkIdle(checkpoint: WatchManNetworkSnapshot) {
        val settled = withTimeoutOrNull(WATCHMAN_NETWORK_TIMEOUT_MS) {
            var current = watchManNetworkSnapshot()
            var quietSince = SystemClock.elapsedRealtime()
            while (
                current.completed < current.started ||
                SystemClock.elapsedRealtime() - quietSince < WATCHMAN_NETWORK_QUIET_MS
            ) {
                delay(WATCHMAN_NETWORK_POLL_INTERVAL_MS)
                val next = watchManNetworkSnapshot()
                val now = SystemClock.elapsedRealtime()
                if (next != current) {
                    current = next
                    quietSince = now
                }
            }
            current
        }
        check(settled != null) { "NetEase WatchMan network synchronization timed out" }
        check(settled.failed == checkpoint.failed) {
            "NetEase WatchMan network synchronization failed"
        }
        Log.i(
            TAG,
            "WatchMan network ready started=${settled.started - checkpoint.started} " +
                "completed=${settled.completed - checkpoint.completed}",
        )
    }

    private fun watchManNetworkSnapshot() = WatchManNetworkSnapshot(
        started = watchManNetworkStarted.get(),
        completed = watchManNetworkCompleted.get(),
        failed = watchManNetworkFailed.get(),
    )

    /** Sixteen random bytes in Base64, the form the NMCID cookie carries when the login is accepted. */
    private fun createNmcid(): String = Base64.encodeToString(ByteArray(NMCID_RANDOM_LENGTH).also(SecureRandom()::nextBytes), Base64.NO_WRAP)

    private fun createNmdi(watchManDeviceId: String): String {
        val deviceInfo = org.json.JSONObject().apply {
            watchManDeviceId.takeIf(String::isNotBlank)?.let { put("ydid", it) }
        }.toString()
        return URLEncoder.encode(
            NeteaseCaesarson.encrypt(deviceInfo),
            Charsets.UTF_8.name(),
        )
    }

    private inner class FingerprintTransport : NeteaseDeviceFingerprint.Transport {
        override fun upload(body: ByteArray): String {
            if (!networkAllowed()) return ""
            return try {
                val request = Request.Builder()
                    .url(FINGERPRINT_UPLOAD_URL)
                    .post(body.toRequestBody(OCTET_STREAM_MEDIA_TYPE))
                    .build()
                val uploadClient = client.newBuilder()
                    .connectTimeout(FINGERPRINT_UPLOAD_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
                    .readTimeout(FINGERPRINT_UPLOAD_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
                    .writeTimeout(FINGERPRINT_UPLOAD_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
                    .build()
                if (!networkAllowed()) return ""
                uploadClient.newCall(request).execute().use { response ->
                    if (response.code != SDK_SUCCESS) "" else response.body.string()
                }
            } catch (_: Exception) {
                ""
            }
        }
    }

    private fun watchManToken(): String = watchMan.token(WATCHMAN_TOKEN_TIMEOUT, WATCHMAN_PRODUCT_ID, serverTrackId.get()).also {
        Log.i(TAG, "Generated checkToken length=${it.length}")
    }

    private inner class WatchManTransport : NeteaseWatchMan.Transport {
        override fun get(url: String, timeoutMs: Int): Pair<Int, String> = executeWatchManRequest(url, null, timeoutMs)

        override fun post(url: String, body: String, timeoutMs: Int): Pair<Int, String> =
            executeWatchManRequest(url, body, timeoutMs)
    }

    private fun executeWatchManRequest(
        url: String?,
        content: String?,
        timeoutMs: Int,
    ): Pair<Int, String> {
        var tracked = false
        var succeeded = false
        return try {
            check(networkAllowed()) { "Security capability is no longer active" }
            check(!url.isNullOrBlank()) { "WatchMan request URL is empty" }
            val request = Request.Builder()
                .url(url)
                .header("User-Agent", OFFICIAL_ANDROID_USER_AGENT)
                .apply {
                    if (content == null) {
                        get()
                    } else {
                        post(content.toRequestBody(FORM_MEDIA_TYPE))
                    }
                }
                .build()
            watchManNetworkStarted.incrementAndGet()
            tracked = true
            Log.i(
                TAG,
                "WatchMan network request host=${request.url.host} " +
                    "path=${request.url.encodedPath} timeoutMs=$timeoutMs",
            )
            val phaseTimeoutMs = timeoutMs.toLong()
                .coerceIn(MIN_WATCHMAN_REQUEST_TIMEOUT_MS, DEFAULT_NETWORK_TIMEOUT_MS.toLong())
            val requestClient = client.newBuilder()
                .connectTimeout(phaseTimeoutMs, TimeUnit.MILLISECONDS)
                .readTimeout(phaseTimeoutMs, TimeUnit.MILLISECONDS)
                .writeTimeout(phaseTimeoutMs, TimeUnit.MILLISECONDS)
                .build()
            check(networkAllowed()) { "Security capability is no longer active" }
            requestClient.newCall(request).execute().use { response ->
                val responseBody = response.body.string()
                Log.i(
                    TAG,
                    "WatchMan network response host=${request.url.host} " +
                        "path=${request.url.encodedPath} code=${response.code}",
                )
                succeeded = response.code == SDK_SUCCESS
                Pair(response.code, responseBody)
            }
        } catch (error: Exception) {
            Log.e(TAG, "WatchMan network request failed", error)
            Pair(SDK_NETWORK_ERROR, "")
        } finally {
            if (tracked) {
                if (!succeeded) watchManNetworkFailed.incrementAndGet()
                watchManNetworkCompleted.incrementAndGet()
            }
        }
    }

    private data class WatchManNetworkSnapshot(
        val started: Int,
        val completed: Int,
        val failed: Int,
    )

    internal companion object {
        const val TAG = "PcQrLogin"
        const val FINGERPRINT_UPLOAD_URL = "https://fp-upload.dun.163.com/v1/ad/d"
        const val FINGERPRINT_UPLOAD_TIMEOUT_MS = 5_000
        const val DEVICE_PRODUCT_ID = "946be734f7a741f5b1f36970b3075c7f"
        const val WATCHMAN_PRODUCT_ID = "YD00000558929251"
        const val OFFICIAL_CHANNEL = NeteaseAndroidClientProfile.CHANNEL
        const val OFFICIAL_PACKAGE_NAME = "com.netease.cloudmusic"
        const val OFFICIAL_VERSION_NAME = NeteaseAndroidClientProfile.APP_VERSION
        const val OFFICIAL_VERSION_CODE = NeteaseAndroidClientProfile.VERSION_CODE
        const val OFFICIAL_SIGNING_CERTIFICATE =
            "MIIDjzCCAnegAwIBAgIEGyUU4TANBgkqhkiG9w0BAQsFADB3MQ8wDQYDVQQGEwYzMTAwMDAxETAPBgNVBAgTCFpoZUppYW5nMREwDwYDVQQHEwhIYW5nWmhvdTETMBEGA1UEChMKQ2xvdWRNdXNpYzEVMBMGA1UECxMMQ29ycC5OZXRlYXNlMRIwEAYDVQQDEwlMaWFuZ0ppYW4wIBcNMTMwMTIwMTQ0MzIwWhgPMjA2MzAxMDgxNDQzMjBaMHcxDzANBgNVBAYTBjMxMDAwMDERMA8GA1UECBMIWmhlSmlhbmcxETAPBgNVBAcTCEhhbmdaaG91MRMwEQYDVQQKEwpDbG91ZE11c2ljMRUwEwYDVQQLEwxDb3JwLk5ldGVhc2UxEjAQBgNVBAMTCUxpYW5nSmlhbjCCASIwDQYJKoZIhvcNAQEBBQADggEPADCCAQoCggEBANTrEZcFfWqtwBeApTdPYxe3MAk37iaJ5FMkQsH2RYibNZhwA7c5m2X0Aug/onE/9OuUjVGp/1jrgm/MTT3w0nq6IiBfkfhxlGmQ1clbQ4Ji16rsbKQ/bwueHIL5YwAVbgZHIyhzaZtRlIBxIfFYNgA6Bcr1uaHhg19RH5/M7ZzIAZSH0N2LVIOO4zTXWr7hIshOe1DjIZbZCcp83GtC9yBJFiS9ywjSSluRAlpJqhpTFMohMhZVvZ3StTDjrbslEfr06zPCUKdQmRVIq/3AoloRPud11w25d2r2gjDPTbVDSIcbFrOsfjarwupnS9ouc5hEPtWlFu/H5sxkfkm2UXUCAwEAAaMhMB8wHQYDVR0OBBYEFK/ssCUZYOZ+iPz0Gfm/KdkP6rtwMA0GCSqGSIb3DQEBCwUAA4IBAQBjSNtESSXKcVEDqaPR60h03MW4UDTcVugSCRBD/OZPEL31hGNb+QtvFtXUr6GJly+slYjymIr7M/6aVkOD8HiajsggzeuWpyTfNfeb2+CBJ8O6JWSzyGpWHlUnKMskuXmpPE2F1CZfgbDLBILh+wzu3Icgn7waAXOw83skUhpk580kJ5yxzC/5yg3P93IpbjQ4jAWZM573aQ48upiAheCnlR17U5019w5+XsRuFqComyfty+128ZkOyFIeutIxHnOqJeGJAqh+VXR8Cp+0wL4d/qR9Fyy+4cCQpMvTk/E76VmaQIjjiSyaI2PvDAy75bJ2qbb/GIKIEkSd8LsQyLvy"
        const val OFFICIAL_ANDROID_USER_AGENT = NeteaseAndroidClientProfile.USER_AGENT_PREFIX
        const val SDK_SUCCESS = 200
        const val SDK_OFFLINE_SUCCESS = 201
        const val SDK_NETWORK_ERROR = 601
        const val WATCHMAN_TOKEN_TIMEOUT = 5_000
        const val MIN_WATCHMAN_REQUEST_TIMEOUT_MS = 5_000L
        const val WATCHMAN_NETWORK_TIMEOUT_MS = 20_000L
        const val WATCHMAN_NETWORK_POLL_INTERVAL_MS = 20L
        const val WATCHMAN_NETWORK_QUIET_MS = 1_000L
        const val NMCID_RANDOM_LENGTH = 16
            const val DEFAULT_NETWORK_TIMEOUT_MS = 10_000
        const val SDK_CALLBACK_TIMEOUT_SECONDS = 20L
        val FORM_MEDIA_TYPE = "application/x-www-form-urlencoded".toMediaType()
        private val OCTET_STREAM_MEDIA_TYPE = "application/octet-stream".toMediaType()
    }
}

internal object NeteaseSecurityDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> = lookup(hostname, Dns.SYSTEM)

    internal fun lookup(hostname: String, resolver: Dns): List<InetAddress> {
        val systemLookup = runCatching { resolver.lookup(hostname) }
        val systemAddresses = systemLookup.getOrNull()
        val needsFallback = hostname.equals(WATCHMAN_PRIMARY_HOST, ignoreCase = true) &&
            (systemAddresses.isNullOrEmpty() || systemAddresses.all { it.isDnsSinkhole() })

        if (!needsFallback) {
            return systemLookup.getOrThrow()
        }

        val fallbackAddresses = resolver.lookup(WATCHMAN_FALLBACK_HOST)
            .filterNot { it.isDnsSinkhole() }
        if (fallbackAddresses.isEmpty()) {
            throw UnknownHostException(
                "WatchMan DNS fallback returned no usable addresses for $hostname",
            )
        }

        runCatching {
            Log.i(
                NeteaseLoginSecurity.TAG,
                "WatchMan DNS fallback host=$hostname via=$WATCHMAN_FALLBACK_HOST " +
                    "addresses=${fallbackAddresses.size}",
            )
        }
        return fallbackAddresses
    }

    private fun InetAddress.isDnsSinkhole(): Boolean = isAnyLocalAddress || isLoopbackAddress

    private const val WATCHMAN_PRIMARY_HOST = "ac.dun.163yun.com"
    private const val WATCHMAN_FALLBACK_HOST = "ac.dun.163.com"
}

data class NeteaseSecurityCookies(
    val nmcid: String,
    val nmdi: String,
    val nmtid: String = "",
)

internal class OfficialNeteaseSecurityContext(
    base: Context,
) : ContextWrapper(base) {
    private val officialApplicationInfo by lazy(LazyThreadSafetyMode.NONE) {
        ApplicationInfo(base.applicationInfo).apply {
            packageName = NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME
        }
    }

    private val officialPackageManager by lazy(LazyThreadSafetyMode.NONE) {
        OfficialNeteasePackageManager(
            delegate = base.packageManager,
            sourcePackageName = base.packageName,
            officialApplicationInfo = officialApplicationInfo,
        )
    }

    override fun getApplicationContext(): Context = this

    override fun getApplicationInfo(): ApplicationInfo = officialApplicationInfo

    override fun getPackageManager(): PackageManager = officialPackageManager

    override fun getPackageName(): String = NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME
}

@Suppress("DEPRECATION")
private class OfficialNeteasePackageManager(
    private val delegate: PackageManager,
    private val sourcePackageName: String,
    private val officialApplicationInfo: ApplicationInfo,
) : MockPackageManager() {
    private val officialSignature = Signature(
        Base64.decode(NeteaseLoginSecurity.OFFICIAL_SIGNING_CERTIFICATE, Base64.DEFAULT),
    )

    // VERSION_JAR is the compile-time integer 1 accepted by the API 35 constructor.
    // SDK 37's signature-scheme IntDef is empty and incorrectly rejects this value.
    @SuppressLint("InlinedApi", "WrongConstant")
    override fun getPackageInfo(packageName: String, flags: Int): PackageInfo {
        if (packageName != NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME) {
            return delegate.getPackageInfo(packageName, flags)
        }
        val sourceInfo = delegate.getPackageInfo(sourcePackageName, flags)
        return PackageInfo().apply {
            this.packageName = NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME
            versionName = NeteaseLoginSecurity.OFFICIAL_VERSION_NAME
            versionCode = NeteaseLoginSecurity.OFFICIAL_VERSION_CODE.toInt()
            setLongVersionCode(NeteaseLoginSecurity.OFFICIAL_VERSION_CODE)
            applicationInfo = officialApplicationInfo
            firstInstallTime = sourceInfo.firstInstallTime
            lastUpdateTime = sourceInfo.lastUpdateTime
            signatures = arrayOf(officialSignature)
            // The four-argument constructor only exists from Android 15.
            // Older SDK consumers use the GET_SIGNATURES field populated above.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                signingInfo = SigningInfo(
                    SigningInfo.VERSION_JAR,
                    listOf(officialSignature),
                    emptyList(),
                    listOf(officialSignature),
                )
            }
        }
    }

    override fun getPackageInfo(versionedPackage: VersionedPackage, flags: Int): PackageInfo =
        getPackageInfo(versionedPackage.packageName, flags)

    override fun getApplicationInfo(packageName: String, flags: Int): ApplicationInfo =
        if (packageName == NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME) {
            officialApplicationInfo
        } else {
            delegate.getApplicationInfo(packageName, flags)
        }

    override fun getApplicationLabel(info: ApplicationInfo): CharSequence =
        if (info.packageName == NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME) {
            "网易云音乐"
        } else {
            delegate.getApplicationLabel(info)
        }

    override fun getNameForUid(uid: Int): String? =
        if (uid == officialApplicationInfo.uid) {
            NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME
        } else {
            delegate.getNameForUid(uid)
        }

    override fun getPackagesForUid(uid: Int): Array<String>? =
        if (uid == officialApplicationInfo.uid) {
            arrayOf(NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME)
        } else {
            delegate.getPackagesForUid(uid)
        }

    override fun checkPermission(permissionName: String, packageName: String): Int =
        delegate.checkPermission(
            permissionName,
            if (packageName == NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME) {
                sourcePackageName
            } else {
                packageName
            },
        )

    override fun hasSystemFeature(name: String): Boolean = delegate.hasSystemFeature(name)

    override fun hasSystemFeature(name: String, version: Int): Boolean =
        delegate.hasSystemFeature(name, version)

    override fun getResourcesForApplication(app: ApplicationInfo): Resources =
        if (app.packageName == NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME) {
            delegate.getResourcesForApplication(sourcePackageName)
        } else {
            delegate.getResourcesForApplication(app)
        }

    override fun getResourcesForApplication(packageName: String): Resources =
        delegate.getResourcesForApplication(
            if (packageName == NeteaseLoginSecurity.OFFICIAL_PACKAGE_NAME) {
                sourcePackageName
            } else {
                packageName
            },
        )
}

private class NeteaseLoginSecurityException(
    message: String,
    cause: Throwable,
) : IllegalStateException(message, cause)
