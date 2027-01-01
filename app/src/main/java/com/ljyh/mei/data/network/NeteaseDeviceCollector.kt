package com.ljyh.mei.data.network

import android.app.ActivityManager
import android.content.Context
import android.content.ContextWrapper
import android.content.ComponentName
import android.webkit.WebView
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES10
import android.provider.Settings
import android.telephony.TelephonyManager
import android.hardware.input.InputManager
import android.view.InputDevice
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Collections
import java.util.Date
import android.os.LocaleList
import android.content.res.Resources
import java.net.NetworkInterface
import java.util.Locale
import java.util.TimeZone

/**
 * Device facts of the registration payload (formerly gathered by native code).
 *
 * The registration service only answers queries for records laid out like the original one, so every field of the
 * original layout is present. Device facts are reported as the user entered them or as this device has them.
 */
internal class NeteaseDeviceCollector(private val context: Context) {
    init {
        // The plain copy of the record kept for the earlier comparison is no longer written.
        runCatching { File(context.filesDir, "netease-fp-diagnostic.bin").delete() }
    }
    fun collect(productId: String): Map<Int, Any> {
        val started = SystemClock.elapsedRealtime()
        val fields = linkedMapOf<Int, Any>()
        fun str(field: Int, value: String?) {
            if (!value.isNullOrEmpty()) fields[field] = value.toByteArray()
        }
        fun text(field: Int, value: String) {
            fields[field] = value.toByteArray()
        }
        fun num(field: Int, value: Long) {
            if (value != 0L) fields[field] = value
        }

        val application = context.applicationContext
        val packageName = application.packageName
        val packageInfo = application.packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        val state = deviceState()
        val now = System.currentTimeMillis()
        val facts = NeteaseDeviceFacts.of(context)

        // The app the registration belongs to.
        num(2, 1)
        str(3, productId)
        str(6, facts.osRelease)
        str(7, SDK_VERSION)
        num(8, facts.osSdk.toLong())
        str(9, packageName)
        str(10, "2.0.2")
        num(11, packageInfo.firstInstallTime)
        num(12, packageInfo.lastUpdateTime)
        str(13, packageInfo.signatures?.firstOrNull()?.toCharsString()?.let(::md5))
        str(14, application.applicationInfo.sourceDir)
        str(15, "com.netease.cloudmusic")
        str(16, "ct")
        num(17, 2)
        str(149, runCatching { val base = (context as? ContextWrapper)?.baseContext ?: context; base.packageManager.getApplicationInfo(base.packageName, 0).loadLabel(base.packageManager).toString() }.getOrNull())
        num(151, 2701)
        num(153, 1)
        str(152, packageName)

        // The registration state tied to the device token.
        str(83, state.getValue("si"))
        num(112, state.getValue("hash").toLong())
        str(124, state.getValue("id1"))
        str(129, state.getValue("id2"))
        str(214, state.getValue("id3"))
        str(135, state.getValue("token"))
        str(174, state.getValue("id4") + "-" + state.getValue("id5"))
        str(78, state.getValue("id6") + "-A")
        str(120, "baiduv2:" + state.getValue("oaid"))

        // The model: build, platform, firmware and display.
        str(18, facts.brand)
        str(19, facts.model)
        str(34, "Qualcomm^^Adreno (TM) 740")
        str(39, runCatching { File("/proc/version").bufferedReader().use { it.readLine()?.trim() } }.getOrNull())
        str(46, Build.VERSION.SECURITY_PATCH)
        str(47, systemProperty("ro.system.build.version.incremental"))
        str(50, Build.SUPPORTED_ABIS.joinToString(","))
        str(51, "${facts.screenWidth}x${facts.screenHeight}")
        str(57, facts.buildDescription)
        val productBuild = "${facts.brand}/${facts.product}/${facts.device}:${facts.osRelease}/${Build.ID}"
        str(58, facts.buildFingerprint)
        str(59, facts.device)
        str(61, "qcom")
        str(62, facts.product)
        str(63, facts.board)
        str(64, facts.board)
        str(65, facts.manufacturer)
        str(66, facts.model)
        str(158, "$productBuild/${Build.VERSION.INCREMENTAL.orEmpty()}:${Build.TYPE}/${Build.TAGS}")
        str(159, Build.ID)
        str(160, Build.TYPE)
        str(161, Build.TAGS)
        str(162, facts.buildFingerprint)
        str(163, "$productBuild/${Build.VERSION.INCREMENTAL.orEmpty()}:${Build.TYPE}/${Build.TAGS}")
        num(130, application.applicationInfo.targetSdkVersion.toLong())
        num(191, Build.TIME)
        val utc = SimpleDateFormat("EEE MMM dd HH:mm:ss 'UTC' yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        str(192, utc.format(Date(Build.TIME)))
        str(195, if (Environment.isExternalStorageEmulated()) "encrypted" else "none")
        num(269, application.applicationInfo.minSdkVersion.toLong())

        // Device facts as the user entered them, or as this device has them.
        val resolver = context.contentResolver
        val androidId = Settings.Secure.getString(resolver, Settings.Secure.ANDROID_ID)
        str(31, networkAddresses())
        str(34, openGlRenderer())
        str(37, androidId)
        str(38, androidId)
        str(48, inputDevices())
        str(54, listOf(facts.soc, facts.soc).filter(String::isNotBlank).joinToString(","))
        val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
        val slots = runCatching { telephony?.activeModemCount ?: 1 }.getOrDefault(1).coerceAtLeast(1)
        str(56, facts.simStates?.joinToString(",") ?: (0 until slots).joinToString(",") { i ->
            simStateName(runCatching { telephony?.getSimState(i) ?: TelephonyManager.SIM_STATE_UNKNOWN }.getOrDefault(TelephonyManager.SIM_STATE_UNKNOWN))
        })
        // Accessibility services are never reported.
        str(110, facts.network ?: networkTransport())
        // Device facts about other apps come from the system's own package manager; the official identity stays with the fields above.
        val devicePackageManager = ((context as? ContextWrapper)?.baseContext ?: context).packageManager
        // Application paths: this app, the WebView provider, the Google framework and the default keyboard.
        val keyboardPackage = facts.keyboardPackage ?: Settings.Secure.getString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD)?.substringBefore('/')
        str(115, (listOfNotNull(application.applicationInfo.sourceDir) + listOfNotNull(
            runCatching { WebView.getCurrentWebViewPackage()?.packageName }.getOrNull(),
            "com.google.android.gms",
            keyboardPackage,
        ).mapNotNull { pkg -> runCatching { devicePackageManager.getApplicationInfo(pkg, 0).sourceDir }.getOrNull() }).joinToString(","))
        str(148, facts.inputMethod ?: Settings.Secure.getString(resolver, Settings.Secure.DEFAULT_INPUT_METHOD))
        str(150, frameworkJars())
        // The installer is always the platform package installer.
        str(165, "com.android.packageinstaller")
        str(219, facts.countryIso)
        str(220, facts.language)
        val locales = LocaleList.getDefault()
        str(238, if (facts.localeEntered) listOf(facts.language, facts.region).filter(String::isNotBlank).joinToString("_") else Resources.getSystem().configuration.locales[0].toString())
        str(239, if (facts.localeEntered) listOf(facts.language, facts.region).filter(String::isNotBlank).joinToString("-") else locales.toLanguageTags())
        str(240, if (facts.localeEntered) facts.region.lowercase() + "," else (0 until locales.size()).joinToString(",") { locales.get(it).country.lowercase() } + ",")
        str(241, if (facts.localeEntered) listOf(facts.language, facts.region).filter(String::isNotBlank).joinToString("-") else locales[0].toLanguageTag())
        str(242, if (facts.localeEntered) facts.region else locales[0].country)
        str(245, facts.dns ?: dnsServers())
        str(255, "internal-display")
        text(270, autofillService(devicePackageManager, resolver))
        num(40, 2)
        num(49, 4)
        num(52, 50)
        num(84, 10_000)
        num(85, 152)
        num(86, 6)
        num(90, 1)
        num(91, 1)
        num(98, 1)
        num(99, 1)
        num(100, 1)
        num(133, 1)
        num(147, 335)
        num(177, 1)
        num(187, 2)
        num(188, 2)
        num(204, 20_004)
        num(221, 478)
        num(227, 1)
        num(228, 7_888)
        num(231, 600_000)
        num(235, 33)
        num(236, 2)
        num(251, 16_889)
        num(263, 1)

        // Memory, storage and clocks.
        val memory = ActivityManager.MemoryInfo().also {
            (application.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(it)
        }
        num(41, facts.memFreeKb ?: (memory.availMem / 1024))
        num(42, Runtime.getRuntime().maxMemory() / 1024)
        val storage = runCatching { StatFs(android.os.Environment.getExternalStorageDirectory().path) }.getOrNull()
        num(79, facts.storageAvailableGb?.shl(30) ?: storage?.availableBytes ?: 0L)
        num(80, facts.storageTotalGb?.shl(30) ?: storage?.totalBytes ?: 0L)
        num(81, facts.storageAvailableGb?.shl(18) ?: storage?.freeBlocksLong ?: 0L)
        num(82, facts.storageTotalGb?.shl(18) ?: storage?.blockCountLong ?: 0L)
        num(121, now)
        num(123, SystemClock.elapsedRealtime() - started)
        num(172, stateFile().lastModified())
        num(173, SystemClock.elapsedRealtime())
        num(175, now - SystemClock.elapsedRealtime())
        num(252, state.getValue("c1").toLong())
        num(253, state.getValue("c2").toLong())
        num(254, state.getValue("c3").toLong())
        num(258, android.os.Process.myUid().toLong())
        num(259, android.os.Process.myUid().toLong())
        return fields
    }

    /** Values kept across runs in the app's private directory (random on first use): the stand-ins and the registration state. */
    private fun deviceState(): Map<String, String> {
        val state = loadState()
        val generator = java.security.SecureRandom()
        fun hex(count: Int) = ByteArray(count).also(generator::nextBytes).joinToString("") { "%02x".format(it) }
        val counter = { (generator.nextLong() and 0x7fffffffffffL).toString() }
        val defaults = linkedMapOf("si" to { hex(16) }, "id1" to { uuid(generator) }, "id2" to { uuid(generator) }, "id3" to { uuid(generator) },
            "token" to { hex(8) }, "id4" to { uuid(generator) }, "id5" to { hex(6) }, "id6" to { hex(32) }, "hash" to { (generator.nextInt() and 0x7fffffff).toString() },
            "oaid" to { ByteArray(70).also(generator::nextBytes).let(::base64) },
            "m1" to { hex(6) }, "m2" to { hex(6) }, "m3" to { hex(6) }, "c1" to counter, "c2" to counter, "c3" to counter)
        defaults.filterKeys { it !in state }.forEach { (key, make) -> state[key] = make() }
        saveState(state)
        return state
    }

    /** The token of the last registration, for as long as the server's validity window lasts. */
    fun registeredToken(): String? {
        val state = loadState()
        val token = state["dt"] ?: return null
        val start = state["dst"]?.toLongOrNull() ?: return null
        val duration = state["det"]?.toLongOrNull() ?: return null
        return token.takeIf { System.currentTimeMillis() in start until start + duration }
    }

    /** Drops the previous registration identity, so that the next one is new to the server. */
    fun forgetRegistration() {
        stateFile().delete()
    }

    /** The registration is kept: its session id is the si fact of the next payloads and its token is reused while valid. */
    fun storeRegistration(si: String, token: String, start: Long, duration: Long) {
        val state = loadState()
        state["si"] = si
        state["dt"] = token
        state["dst"] = start.toString()
        state["det"] = duration.toString()
        saveState(state)
    }

    private fun stateFile() = File(context.filesDir, ".ne_xt")

    private fun loadState(): LinkedHashMap<String, String> {
        val state = linkedMapOf<String, String>()
        stateFile().takeIf { it.exists() }?.readLines()?.forEach { line -> state[line.substringBefore('=')] = line.substringAfter('=') }
        return state
    }

    private fun saveState(state: Map<String, String>) {
        stateFile().writeText(state.entries.joinToString("\n") { it.key + "=" + it.value })
    }

    private fun uuid(generator: java.security.SecureRandom): String {
        val bytes = ByteArray(16).also(generator::nextBytes)
        bytes[6] = (bytes[6].toInt() and 0x0f or 0x40).toByte()
        bytes[8] = (bytes[8].toInt() and 0x3f or 0x80).toByte()
        val hex = bytes.joinToString("") { "%02x".format(it) }
        return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16) + "-" + hex.substring(16, 20) + "-" + hex.substring(20)
    }

    private fun networkAddresses(): String? = runCatching {
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        Collections.list(interfaces)
            .mapNotNull { iface ->
                val hw = runCatching { iface.hardwareAddress }.getOrNull() ?: return@mapNotNull null
                iface.name + ":" + hw.joinToString(":") { "%02x".format(it) }
            }
            .joinToString(",")
            .ifEmpty { null }
    }.getOrNull()

    private fun openGlRenderer(): String? = runCatching {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (display == EGL14.EGL_NO_DISPLAY) return null
        val version = IntArray(2)
        if (!EGL14.eglInitialize(display, version, 0, version, 1)) return null
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        if (!EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) || count[0] < 1) return null
        var surface = EGL14.EGL_NO_SURFACE
        var glContext = EGL14.EGL_NO_CONTEXT
        try {
            surface = EGL14.eglCreatePbufferSurface(display, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
            glContext = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            if (surface == EGL14.EGL_NO_SURFACE || glContext == EGL14.EGL_NO_CONTEXT) return null
            if (!EGL14.eglMakeCurrent(display, surface, surface, glContext)) return null
            val vendor = GLES10.glGetString(GLES10.GL_VENDOR) ?: return null
            val renderer = GLES10.glGetString(GLES10.GL_RENDERER) ?: return null
            "$vendor^^$renderer"
        } finally {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (glContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, glContext)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
        }
    }.getOrNull()

    private fun inputDevices(): String? {
        val manager = context.getSystemService(Context.INPUT_SERVICE) as? InputManager ?: return null
        val names = ArrayList<String>()
        // name_id_sources_keyboardType_isVirtual_isExternal; the built-in virtual device first, then by name.
        val devices = ArrayList<InputDevice>()
        for (id in manager.inputDeviceIds) InputDevice.getDevice(id)?.let(devices::add)
        for (device in devices.sortedWith(compareBy<InputDevice> { it.id >= 0 }.thenBy { it.name })) {
            names.add("${device.name}_${device.id}_${device.sources}_${device.keyboardType}_${if (device.isVirtual) 1 else 0}_${if (device.isExternal) 1 else 0}")
        }
        return names.takeIf { it.isNotEmpty() }?.joinToString(",")
    }

    private fun simStateName(state: Int): String = when (state) {
        TelephonyManager.SIM_STATE_ABSENT -> "ABSENT"
        TelephonyManager.SIM_STATE_PIN_REQUIRED -> "PIN_REQUIRED"
        TelephonyManager.SIM_STATE_PUK_REQUIRED -> "PUK_REQUIRED"
        TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "NETWORK_LOCKED"
        5 -> "LOADED"
        else -> "UNKNOWN"
    }

    private fun networkTransport(): String {
        val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return "none"
        val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return "none") ?: return "none"
        return when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
            else -> "other"
        }
    }

    private fun frameworkJars(): String? =
        File("/system/framework").list()?.filter { it.startsWith("com.") && it.endsWith(".jar") && !it.startsWith("com.android.") }
            ?.joinToString(",")?.ifEmpty { null }

    private fun dnsServers(): String? {
        val manager = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return null
        val link = manager.getLinkProperties(manager.activeNetwork ?: return null) ?: return null
        return link.dnsServers.joinToString(",") { it.hostAddress }.ifEmpty { null }
    }

    private fun base64(data: ByteArray): String = android.util.Base64.encodeToString(data, android.util.Base64.NO_WRAP)

    private fun md5(data: String): String = MessageDigest.getInstance("MD5").digest(data.toByteArray()).joinToString("") { "%02x".format(it) }

    companion object {
        const val SDK_VERSION = "2.7.0.1"

        /** The enabled autofill service as "<component>|<label>", empty when none is enabled. */
        fun autofillService(packageManager: PackageManager, resolver: android.content.ContentResolver): String {
            val component = Settings.Secure.getString(resolver, "autofill_service") ?: return ""
            val name = ComponentName.unflattenFromString(component) ?: return ""
            val label = runCatching { packageManager.getServiceInfo(name, 0).loadLabel(packageManager).toString() }.getOrDefault("")
            return "$component|$label"
        }

    }
    private fun systemProperty(name: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as? String ?: ""
    }.getOrDefault("")

}
