package com.ljyh.mei.data.network

import android.content.Context
import android.content.ContextWrapper
import android.os.BatteryManager
import android.system.Os
import android.telephony.TelephonyManager
import android.os.Process
import android.os.StatFs
import android.content.pm.PackageManager
import android.os.Build
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import java.io.File
import java.net.NetworkInterface
import java.util.zip.CRC32
import timber.log.Timber

/** Gathers the device facts of the anti-cheat registration payload (formerly collected by native code). */
internal class NeteaseWatchManCollector(private val context: Context, override val channel: String) : NeteaseWatchMan.Collector {
    override fun collect(): Map<String, Any> {
        val facts = NeteaseDeviceFacts.of(context)
        val accessibility = context.getSystemService(Context.ACCESSIBILITY_SERVICE)
        val device = (context as ContextWrapper).baseContext
        val wifi = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, Context.WIFI_SERVICE)
        return linkedMapOf(
            "ABS" to ACCESSIBILITY_REPORT,
            "F" to 0,
            "M" to environmentFlags(facts),
            "acl" to false,
            "bl" to batteryLevel(facts, device),
            "fd" to availableGb(facts, device),
            "fm" to memFreeKb(facts),
            "hf" to wifi?.javaClass?.name.orEmpty(),
            "nt" to networkState(facts),
            // Root is never reported.
            "r" to 0,
            "sin" to accessibility.javaClass.name,
            "sr" to mapOf("sw" to 0),
            "t" to facts.screenSize,
            "u" to 0,
            "vp" to "",
            "wp" to proxyAddress(),
            "y" to bootTime(),
        )
    }

    /**
     * Facts of the device registration payload. The app's own identity and the model and platform level every
     * request already names in its user agent are reported as the user entered them or as this device has them.
     * Accessibility services, debugging and root are never reported; the remaining facts carry the values the
     * original runtime reports when a fact is unavailable.
     */
    override fun collectRegistration(): Map<String, Any> {
        val application = context.applicationContext
        val packageInfo = application.packageManager.getPackageInfo(application.packageName, PackageManager.GET_SIGNATURES)
        val crc = CRC32()
        crc.update(packageInfo.signatures?.firstOrNull()?.hashCode().toString().toByteArray())
        val device = (context as ContextWrapper).baseContext
        val facts = NeteaseDeviceFacts.of(context)
        val payload = linkedMapOf<String, Any>(
            "A" to packageInfo.lastUpdateTime / 1000,
            "q" to packageInfo.firstInstallTime / 1000,
            "ABS" to ACCESSIBILITY_REPORT,
            "B" to facts.osSdk,
            "BP" to facts.board,
            "C" to systemProperty("wifi.interface"),
            "D" to "",
            "F" to 0,
            "GSS" to (facts.simStates?.joinToString(",")?.lowercase() ?: systemProperty("gsm.sim.state")),
            "GVB" to systemProperty("gsm.version.baseband"),
            "HW" to systemProperty("ro.hardware"),
            "I" to registrationIdentity(),
            "M" to environmentFlags(facts),
            "P" to openedDataFiles(),
            "PB" to facts.board,
            "PD" to facts.device,
            "PN" to facts.product,
            "BD" to facts.buildDescription,
            "BF" to facts.buildFingerprint,
            "a" to facts.model,
            "b" to systemProperty("ro.product.cpu.abi"),
            "bl" to batteryLevel(facts, device),
            "bn" to facts.brightness,
            "c" to "${facts.screenWidth}*${facts.screenHeight}",
            "cp" to (File("/proc/cpuinfo").readLines().firstOrNull { it.startsWith("Hardware") }?.substringAfter(": ")?.let { "($it)" } ?: "Unknown"),
            "cs" to chargingState(facts, device),
            "f" to Process.myPid(),
            "fd" to availableGb(facts, device),
            "fm" to memFreeKb(facts),
            "g" to facts.appVersion,
            "h" to SDK_DIGEST,
            "h2" to crc.value.toInt(),
            "hf" to Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
                .invoke(null, Context.WIFI_SERVICE)?.javaClass?.name.orEmpty(),
            "icp" to 0,
            "inf" to 0,
            "ll" to facts.language,
            "mf" to facts.manufacturer,
            "mo" to 0,
            "mr" to Process.myUid(),
            "n" to -1,
            "nt" to networkState(facts),
            "pn" to application.packageName,
            "psek" to "",
            // Root is never reported.
            "r" to 0,
            "rm" to 0,
            "sin" to "None",
            "t" to facts.screenSize,
            "ta" to systemProperty("ro.build.tags"),
            "td" to totalGb(facts, device),
            "tm" to memTotalKb(facts),
            "u" to 0,
            "US" to systemProperty("sys.usb.config"),
            "VD" to SDK_FINGERPRINT,
            "v" to facts.osRelease,
            "vp" to "",
            "wp" to "",
            "y" to bootTime(),
        )
        Timber.tag("NeteaseWire").i("NetEase registration shape %s", payload.entries.joinToString(",") { "${it.key}:${it.value.toString().length}" })
        return payload
    }

    private fun systemProperty(name: String): String =
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, name) as String

    /** The registration identity "I": the installation's own random 16 hex digits, used by the server to issue the device ID. */
    private fun registrationIdentity(): String = NeteaseOfficialDeviceId.installationId(context)

    /** Library constants of the original runtime: a fixed digest and its hash-like companion of the registration. */
    private val SDK_FINGERPRINT = "ef62f03183d74384dfbd40b221745a0b4940a7b216b4ee09217294e07e861ada"
    private val SDK_DIGEST = 157051756

    /**
     * Environment flags of the registration: bit 3 is always raised, bit 2 when the telephony service reports no
     * subscription, bit 4 when USB debugging is enabled, bit 5 and bit 0 when further checks of the original runtime hit.
     */
    private fun environmentFlags(facts: NeteaseDeviceFacts): Int {
        val device = (context as ContextWrapper).baseContext
        val telephony = device.getSystemService(Context.TELEPHONY_SERVICE) as TelephonyManager
        // Debugging is never reported; only the absence of a SIM raises the second flag.
        return if (facts.simAbsent || (facts.simStates == null && telephony.simState == TelephonyManager.SIM_STATE_ABSENT)) 12 else 8
    }

    /** Seconds between the epoch and the boot of the device, as the original runtime derives it from the clocks. */
    private fun bootTime(): Int = ((System.currentTimeMillis() - SystemClock.elapsedRealtime()) / 1000).toInt()

    private fun chargingState(facts: NeteaseDeviceFacts, device: Context): Int {
        facts.charging?.let { return it }
        val status = (device.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_STATUS)
        return when (status) {
            BatteryManager.BATTERY_STATUS_CHARGING, BatteryManager.BATTERY_STATUS_FULL -> 1
            BatteryManager.BATTERY_STATUS_DISCHARGING, BatteryManager.BATTERY_STATUS_NOT_CHARGING -> 0
            else -> -1
        }
    }

    private fun availableGb(facts: NeteaseDeviceFacts, device: Context): String =
        "${facts.storageAvailableGb ?: (StatFs(device.dataDir.path).availableBytes / 0x40000000)}"

    private fun totalGb(facts: NeteaseDeviceFacts, device: Context): String =
        "${facts.storageTotalGb ?: (StatFs(device.dataDir.path).totalBytes / 0x40000000)}"

    /**
     * Files open below the app's data directory at registration time, in descriptor order. The original runtime lists
     * its own descriptors the same way; the app's identity is reported with the official package name.
     */
    private fun openedDataFiles(): String {
        val markers = listOf("/data/data/${context.packageName}/", "/data/user/0/${context.packageName}/")
        return File("/proc/self/fd").list().orEmpty().mapNotNull { it.toIntOrNull() }.sorted().joinToString("") { descriptor ->
            val target = runCatching { Os.readlink("/proc/self/fd/$descriptor") }.getOrDefault("")
            val marker = markers.firstOrNull { target.startsWith(it) } ?: return@joinToString ""
            "##/data/data/${context.applicationContext.packageName}/" + target.substring(marker.length)
        }
    }

    private fun batteryLevel(facts: NeteaseDeviceFacts, device: Context): Int {
        facts.battery?.let { return it }
        val batteryDir = File("/sys/class/power_supply").list().orEmpty()
            .firstOrNull { File("/sys/class/power_supply", "$it/type").readText().trim() == "Battery" }
        return batteryDir?.let { File("/sys/class/power_supply", "$it/capacity").readText().trim().toInt() }
            ?: (device.getSystemService(Context.BATTERY_SERVICE) as BatteryManager).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
    }

    private fun memFreeKb(facts: NeteaseDeviceFacts): String = facts.memFreeKb?.toString() ?: meminfo("MemFree:")
    private fun memTotalKb(facts: NeteaseDeviceFacts): String = facts.memTotalKb?.toString() ?: meminfo("MemTotal:")

    private fun meminfo(field: String): String =
        File("/proc/meminfo").readLines().first { it.startsWith(field) }.split(Regex("\\s+"))[1]

    private fun interfaceAddress(): String =
        NetworkInterface.getNetworkInterfaces().asSequence().filter { it.name != "lo" }
            .flatMap { it.inetAddresses.asSequence() }.filterIsInstance<java.net.Inet4Address>()
            .firstOrNull()?.hostAddress ?: ""

    /** The network type code of the reported name: 1 Wi-Fi or Ethernet, 3 mobile, 0 anything else. */
    private fun reportedNetwork(name: String): Int = when (name) {
        "wifi", "ethernet" -> 1
        "mobile" -> 3
        else -> 0
    }

    private fun networkState(facts: NeteaseDeviceFacts): Int {
        facts.network?.let { return reportedNetwork(it) }
        val permission = context.checkCallingOrSelfPermission("android.permission.ACCESS_NETWORK_STATE")
        if (permission != 0) return permission
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return 0
        val capabilities = manager.getNetworkCapabilities(network) ?: return 0
        if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return 1
        if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return 0
        val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as android.telephony.TelephonyManager
        val subtype = telephony.networkType
        if (subtype == 13 && !telephony.isNetworkRoaming) return 4
        return if (subtype in setOf(3, 8, 5, 15, 14, 12, 10, 9, 6)) 3 else 2
    }

    private fun proxyAddress(): String =
        System.getProperty("http.proxyHost").orEmpty() + ":" + System.getProperty("http.proxyPort").orEmpty()
    private companion object {
        /** The accessibility report as the original runtime serialises it. */
        const val ACCESSIBILITY_REPORT = "{\n\t\"s\" : 0\n}\n"
    }
}

