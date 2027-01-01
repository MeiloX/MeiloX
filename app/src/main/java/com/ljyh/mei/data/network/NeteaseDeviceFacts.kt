package com.ljyh.mei.data.network

import android.content.Context
import com.ljyh.mei.R
import android.content.SharedPreferences
import android.os.Build
import android.provider.Settings as SystemSettings
import android.telephony.TelephonyManager
import java.util.Locale

/**
 * The device facts the NetEase registration and fingerprint report, as the user chose to present them.
 *
 * Every fact can be left empty, in which case the value of this device is reported. A fact the user filled in is
 * reported in its place in every payload: the anti-cheat registration, the fingerprint upload, the login requests and
 * the environment the source scripts run in.
 */
enum class NeteaseDeviceField(val key: String, val group: Group, val title: Int, val hint: Int? = null) {
    AppVersion("app_version", Group.Application, R.string.netease_field_app_version),
    OsRelease("os_release", Group.System, R.string.netease_field_os_release),
    OsSdk("os_sdk", Group.System, R.string.netease_field_os_sdk),
    Brand("brand", Group.Model, R.string.netease_field_brand),
    Model("model", Group.Model, R.string.netease_field_model),
    Device("device", Group.Model, R.string.netease_field_device),
    Product("product", Group.Model, R.string.netease_field_product),
    Manufacturer("manufacturer", Group.Model, R.string.netease_field_manufacturer),
    Board("board", Group.Model, R.string.netease_field_board),
    Soc("soc", Group.Model, R.string.netease_field_soc),
    SimStates("sim_states", Group.Sim, R.string.netease_field_sim_states, R.string.netease_field_sim_states_hint),
    CountryIso("country_iso", Group.Sim, R.string.netease_field_country_iso),
    Network("network", Group.Network, R.string.netease_field_network, R.string.netease_field_network_hint),
    Dns("dns", Group.Network, R.string.netease_field_dns),
    ScreenWidth("screen_width", Group.Screen, R.string.netease_field_screen_width),
    ScreenHeight("screen_height", Group.Screen, R.string.netease_field_screen_height),
    Brightness("brightness", Group.Screen, R.string.netease_field_brightness),
    ScreenSize("screen_size", Group.Screen, R.string.netease_field_screen_size, R.string.netease_field_screen_size_hint),
    Battery("battery", Group.Battery, R.string.netease_field_battery),
    Charging("charging", Group.Battery, R.string.netease_field_charging, R.string.netease_field_charging_hint),
    StorageAvailableGb("storage_available_gb", Group.Resources, R.string.netease_field_storage_available_gb),
    StorageTotalGb("storage_total_gb", Group.Resources, R.string.netease_field_storage_total_gb),
    MemFreeKb("mem_free_kb", Group.Resources, R.string.netease_field_mem_free_kb),
    MemTotalKb("mem_total_kb", Group.Resources, R.string.netease_field_mem_total_kb),
    Language("language", Group.Language, R.string.netease_field_language),
    Region("region", Group.Language, R.string.netease_field_region),
    InputMethod("input_method", Group.InputMethod, R.string.netease_field_input_method, R.string.netease_field_input_method_hint);

    enum class Group(val title: Int) {
        Application(R.string.netease_group_application),
        System(R.string.netease_group_system),
        Model(R.string.netease_group_model),
        Sim(R.string.netease_group_sim),
        Network(R.string.netease_group_network),
        Screen(R.string.netease_group_screen),
        Battery(R.string.netease_group_battery),
        Resources(R.string.netease_group_resources),
        Language(R.string.netease_group_language),
        InputMethod(R.string.netease_group_input_method),
    }

    companion object {
        /** The entries the user filled in; a fact that is blank or only whitespace is absent. */
        fun entries(context: Context): Map<String, String> =
            preferences(context).all.mapNotNull { (key, value) -> (value as? String)?.trim()?.takeIf(String::isNotEmpty)?.let { key to it } }.toMap()

        fun save(context: Context, entries: Map<String, String>) {
            val editor = preferences(context).edit().clear()
            for (field in entries) editor.putString(field.key, field.value)
            editor.apply()
            NeteaseDeviceFacts.invalidate()
        }

        /** Removes the plain copies of the fingerprint record that the earlier diagnostic builds left behind. */
        fun removePlainRecordCopies(context: Context) {
            val root = java.io.File(context.noBackupFilesDir, "source-sdk")
            root.listFiles()?.forEach { directory ->
                java.io.File(directory, "files/netease-fp-diagnostic.bin").delete()
            }
        }

        fun reset(context: Context) {
            preferences(context).edit().clear().apply()
            NeteaseDeviceFacts.invalidate()
        }

        private fun preferences(context: Context): SharedPreferences =
            context.getSharedPreferences("netease-device-profile", Context.MODE_PRIVATE)
    }
}

/** The facts as they are reported: the user's entries where present, the device's own values otherwise. */
class NeteaseDeviceFacts private constructor(context: Context, private val entries: Map<String, String>) {
    private fun text(field: NeteaseDeviceField) = entries[field.key]?.takeIf(String::isNotBlank)
    private fun number(field: NeteaseDeviceField): Long? = text(field)?.toLongOrNull()
    private fun whole(field: NeteaseDeviceField): Int? = number(field)?.takeIf { it in Int.MIN_VALUE..Int.MAX_VALUE }?.toInt()

    // The app is always presented as the official release: its version, package name and signing certificate.
    val appVersion: String = text(NeteaseDeviceField.AppVersion) ?: NeteaseAndroidClientProfile.APP_VERSION
    val osRelease: String = text(NeteaseDeviceField.OsRelease) ?: Build.VERSION.RELEASE
    val osSdk: Int = whole(NeteaseDeviceField.OsSdk) ?: Build.VERSION.SDK_INT
    val brand: String = text(NeteaseDeviceField.Brand) ?: Build.BRAND
    val model: String = text(NeteaseDeviceField.Model) ?: Build.MODEL
    val device: String = text(NeteaseDeviceField.Device) ?: Build.DEVICE
    val product: String = text(NeteaseDeviceField.Product) ?: Build.PRODUCT
    val manufacturer: String = text(NeteaseDeviceField.Manufacturer) ?: Build.MANUFACTURER
    val board: String = text(NeteaseDeviceField.Board) ?: Build.BOARD
    val soc: String = text(NeteaseDeviceField.Soc) ?: Build.SOC_MODEL.orEmpty()

    /** SIM state of every slot in upper case, `null` when the telephony service is to be asked. */
    val simStates: List<String>? = text(NeteaseDeviceField.SimStates)?.split(',')?.map { it.trim().uppercase() }
    val simAbsent: Boolean = simStates != null && simStates.all { it == "ABSENT" }
    val countryIso: String = text(NeteaseDeviceField.CountryIso)?.uppercase() ?: telephonyCountry(context)
    val simPresent: Boolean = simStates?.let { it.any { state -> state != "ABSENT" && state != "UNKNOWN" } }
        ?: runCatching {
            (context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.simState != TelephonyManager.SIM_STATE_ABSENT
        }.getOrDefault(false)

    /** Reported network type: `wifi`, `mobile`, `vpn`, `ethernet`, `none`, or `null` for the current network. */
    val network: String? = text(NeteaseDeviceField.Network)?.lowercase()
    val dns: String? = text(NeteaseDeviceField.Dns)

    val screenWidth: Int = whole(NeteaseDeviceField.ScreenWidth) ?: android.content.res.Resources.getSystem().displayMetrics.widthPixels
    val screenHeight: Int = whole(NeteaseDeviceField.ScreenHeight) ?: android.content.res.Resources.getSystem().displayMetrics.heightPixels
    val brightness: String = text(NeteaseDeviceField.Brightness) ?: SystemSettings.System.getString(context.contentResolver, "screen_brightness").orEmpty()
    /** Screen size class of the layout: 8 for large screens, 5 otherwise. */
    val screenSize: Int = whole(NeteaseDeviceField.ScreenSize)
        ?: if (context.resources.configuration.screenLayout and 15 >= 3) 8 else 5

    val battery: Int? = whole(NeteaseDeviceField.Battery)
    /** 1 charging or full, 0 discharging, -1 unknown; `null` when the battery service is to be asked. */
    val charging: Int? = whole(NeteaseDeviceField.Charging)

    val storageAvailableGb: Long? = number(NeteaseDeviceField.StorageAvailableGb)
    val storageTotalGb: Long? = number(NeteaseDeviceField.StorageTotalGb)
    val memFreeKb: Long? = number(NeteaseDeviceField.MemFreeKb)
    val memTotalKb: Long? = number(NeteaseDeviceField.MemTotalKb)

    val language: String = text(NeteaseDeviceField.Language) ?: Locale.getDefault().language
    val region: String = text(NeteaseDeviceField.Region) ?: Locale.getDefault().country
    /** Whether the user entered a language or a region; the locale facts are then composed from the two. */
    val localeEntered: Boolean = text(NeteaseDeviceField.Language) != null || text(NeteaseDeviceField.Region) != null

    /** Component of the default input method, `null` when the system setting is to be read. */
    val inputMethod: String? = text(NeteaseDeviceField.InputMethod)
    val keyboardPackage: String? get() = inputMethod?.substringBefore('/')

    /** Build description in the system's format, with the presented model and Android version. */
    val buildDescription: String = "$device-${Build.TYPE} $osRelease ${Build.ID} ${Build.VERSION.INCREMENTAL.orEmpty()} ${Build.TAGS}".replace("  ", " ")
    val buildFingerprint: String = "$brand/$product/$device:$osRelease/${Build.ID}/${Build.VERSION.INCREMENTAL.orEmpty()}:${Build.TYPE}/${Build.TAGS}"

    companion object {
        private class Revision(val version: Long, val facts: NeteaseDeviceFacts)

        private val profileVersion = java.util.concurrent.atomic.AtomicLong(0L)

        @Volatile
        private var cached: Revision? = null

        internal fun invalidate() {
            profileVersion.incrementAndGet()
            cached = null
        }

            /** The value this device has for a fact, shown next to an entry the user left empty. */
        fun deviceValue(context: Context, field: NeteaseDeviceField): String? {
            val base = (context as? android.content.ContextWrapper)?.baseContext ?: context
            return runCatching {
                when (field) {
                    NeteaseDeviceField.AppVersion -> NeteaseAndroidClientProfile.APP_VERSION
                    NeteaseDeviceField.OsRelease -> Build.VERSION.RELEASE
                    NeteaseDeviceField.OsSdk -> Build.VERSION.SDK_INT.toString()
                    NeteaseDeviceField.Brand -> Build.BRAND
                    NeteaseDeviceField.Model -> Build.MODEL
                    NeteaseDeviceField.Device -> Build.DEVICE
                    NeteaseDeviceField.Product -> Build.PRODUCT
                    NeteaseDeviceField.Manufacturer -> Build.MANUFACTURER
                    NeteaseDeviceField.Board -> Build.BOARD
                    NeteaseDeviceField.Soc -> Build.SOC_MODEL.orEmpty()
                    NeteaseDeviceField.SimStates -> {
                        val telephony = base.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
                        (0 until telephony.activeModemCount.coerceAtLeast(1)).joinToString(",") { slot ->
                            when (telephony.getSimState(slot)) {
                                TelephonyManager.SIM_STATE_ABSENT -> "ABSENT"
                                TelephonyManager.SIM_STATE_PIN_REQUIRED -> "PIN_REQUIRED"
                                TelephonyManager.SIM_STATE_PUK_REQUIRED -> "PUK_REQUIRED"
                                TelephonyManager.SIM_STATE_NETWORK_LOCKED -> "NETWORK_LOCKED"
                                5 -> "LOADED"
                                else -> "UNKNOWN"
                            }
                        }
                    }
                    NeteaseDeviceField.CountryIso -> telephonyCountry(base)
                    NeteaseDeviceField.Network -> {
                        val manager = base.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                        val network = manager.activeNetwork
                        val capabilities = network?.let(manager::getNetworkCapabilities)
                        when {
                            capabilities == null -> "none"
                            capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                            capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                            capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                            capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "mobile"
                            else -> "none"
                        }
                    }
                    NeteaseDeviceField.Dns -> {
                        val manager = base.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
                        manager.getLinkProperties(manager.activeNetwork)?.dnsServers?.joinToString(",") { it.hostAddress }
                    }
                    NeteaseDeviceField.ScreenWidth -> android.content.res.Resources.getSystem().displayMetrics.widthPixels.toString()
                    NeteaseDeviceField.ScreenHeight -> android.content.res.Resources.getSystem().displayMetrics.heightPixels.toString()
                    NeteaseDeviceField.Brightness -> SystemSettings.System.getString(base.contentResolver, "screen_brightness")
                    NeteaseDeviceField.ScreenSize -> (if (base.resources.configuration.screenLayout and 15 >= 3) 8 else 5).toString()
                    NeteaseDeviceField.Battery -> (base.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager)
                        .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it != Int.MIN_VALUE }?.toString()
                    NeteaseDeviceField.Charging -> when ((base.getSystemService(Context.BATTERY_SERVICE) as android.os.BatteryManager)
                        .getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_STATUS)) {
                        android.os.BatteryManager.BATTERY_STATUS_CHARGING, android.os.BatteryManager.BATTERY_STATUS_FULL -> "1"
                        android.os.BatteryManager.BATTERY_STATUS_DISCHARGING, android.os.BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "0"
                        else -> "-1"
                    }
                    NeteaseDeviceField.StorageAvailableGb -> (android.os.StatFs(base.dataDir.path).availableBytes / 0x40000000).toString()
                    NeteaseDeviceField.StorageTotalGb -> (android.os.StatFs(base.dataDir.path).totalBytes / 0x40000000).toString()
                    NeteaseDeviceField.MemFreeKb -> meminfo("MemFree:")
                    NeteaseDeviceField.MemTotalKb -> meminfo("MemTotal:")
                    NeteaseDeviceField.Language -> Locale.getDefault().language
                    NeteaseDeviceField.Region -> Locale.getDefault().country
                    NeteaseDeviceField.InputMethod -> SystemSettings.Secure.getString(base.contentResolver, SystemSettings.Secure.DEFAULT_INPUT_METHOD)
                }
            }.getOrNull()?.takeIf(String::isNotBlank)
        }

        private fun telephonyCountry(context: Context): String = runCatching {
            (context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager)?.networkCountryIso.orEmpty().uppercase()
        }.getOrDefault("")

        private fun meminfo(name: String): String? =
            java.io.File("/proc/meminfo").useLines { lines -> lines.firstOrNull { it.startsWith(name) }?.split(Regex("\\s+"))?.getOrNull(1) }

        /** The current facts; re-read after the user's entries change. */
        fun of(context: Context): NeteaseDeviceFacts {
            // The context may carry the official identity; the entries are the application's own.
            val applicationContext = (context as? android.content.ContextWrapper)?.baseContext?.applicationContext ?: context.applicationContext ?: context
            val version = profileVersion.get()
            cached?.takeIf { it.version == version }?.let { return it.facts }
            return NeteaseDeviceFacts(context, NeteaseDeviceField.entries(applicationContext)).also { facts ->
                cached = Revision(version, facts)
            }
        }
    }
}
