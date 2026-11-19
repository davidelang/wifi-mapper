package com.davidlang.wifimapper

import android.content.Context
import android.net.wifi.ScanResult
import android.net.wifi.WifiAvailableChannel
import android.net.wifi.WifiManager
import android.os.Build
import android.telephony.TelephonyManager
import java.util.Locale

/** Frozen at walk start. An empty source is omitted, never stored as unknown. */
data class ChannelPlan(
    val mode: String,
    val country: String?,
    val dfs: Boolean,
    val nonstandard: Boolean,
    val allowedMhz: Set<Int>?,
    val cellularIso: String?,
    val simIso: String?,
    val countryIe: String?,
    val countryIeCount: Int?,
    val allowedText: String?,
    val localeIso: String?,
)

fun channelPlanOf(info: RunInfo?): ChannelPlan {
    if (info == null) return ChannelPlan("auto", null, true, false, null, null, null, null, null, null, null)
    val allowed = info.channelPlanAllowed?.split(',')?.mapNotNull { it.toIntOrNull() }?.toSet()
    return ChannelPlan(
        mode = info.channelPlan ?: "auto",
        country = info.channelPlanCountry,
        dfs = info.channelPlanDfs != false,
        nonstandard = info.channelPlanNonstandard == true,
        allowedMhz = allowed?.takeIf { it.isNotEmpty() },
        cellularIso = info.channelPlanCellularIso,
        simIso = info.channelPlanSimIso,
        countryIe = info.channelPlanCountryIe,
        countryIeCount = info.channelPlanCountryIeCount,
        allowedText = info.channelPlanAllowed,
        localeIso = info.channelPlanLocale,
    )
}

/** 5 GHz channels 52 through 144. */
fun dfsChannel(freqMhz: Int, channel: Int): Boolean {
    if (freqMhz < 5000 || freqMhz >= 5925) return false
    return channel in 52..144
}

fun outsideChannelPlan(freqMhz: Int, plan: ChannelPlan): Boolean {
    val channel = channelOfMhz(freqMhz)
    if (!plan.nonstandard && channel == null) return true
    if (channel != null && !plan.dfs && dfsChannel(freqMhz, channel)) return true
    val allowed = plan.allowedMhz
    if (plan.mode != "superset" && allowed != null && freqMhz !in allowed) return true
    return false
}

fun labelChannelPlan(observations: List<BssidObs>, plan: ChannelPlan): List<BssidObs> {
    return observations.map { obs ->
        val outside = outsideChannelPlan(obs.freqMhz, plan)
        if (outside == (obs.outOfPlan == true)) obs else obs.copy(outOfPlan = if (outside) true else null)
    }
}

fun channelPlanLabel(plan: ChannelPlan): String {
    val country = plan.country?.takeIf { it.isNotEmpty() }
    return when (plan.mode) {
        "country" -> if (country != null) "country $country" else "country"
        "superset" -> "superset"
        else -> "auto"
    }
}

/** Sources sampled at start. Blank strings are dropped. */
fun freezeChannelPlan(context: Context, mode: String, typedCountry: String, dfs: Boolean, nonstandard: Boolean): ChannelPlan {
    val cleanMode = when (mode) {
        "country" -> "country"
        "superset" -> "superset"
        else -> "auto"
    }
    val cellular = telephonyIso(context) { it.networkCountryIso }
    val sim = telephonyIso(context) { it.simCountryIso }
    val ie = countryElementFromLastScan(context)
    val allowed = allowedFrequencies(context)
    val locale = Locale.getDefault().country?.takeIf { it.length == 2 }?.uppercase(Locale.US)
    val typed = typedCountry.trim().uppercase(Locale.US).takeIf { it.length == 2 }
    val country = when (cleanMode) {
        "country" -> typed
        "superset" -> null
        else -> cellular ?: sim ?: ie?.first ?: locale
    }
    return ChannelPlan(
        mode = cleanMode,
        country = country,
        dfs = dfs,
        nonstandard = nonstandard,
        allowedMhz = if (cleanMode == "superset") null else allowed,
        cellularIso = cellular,
        simIso = sim,
        countryIe = ie?.first,
        countryIeCount = ie?.second,
        allowedText = allowed?.sorted()?.joinToString(","),
        localeIso = locale,
    )
}

private fun telephonyIso(context: Context, read: (TelephonyManager) -> String?): String? {
    return try {
        val tm = context.getSystemService(TelephonyManager::class.java) ?: return null
        read(tm)?.trim()?.uppercase(Locale.US)?.takeIf { it.length == 2 }
    } catch (_: Throwable) {
        null
    }
}

private fun allowedFrequencies(context: Context): Set<Int>? {
    if (Build.VERSION.SDK_INT < 34) return null
    val wifi = try {
        context.getSystemService(WifiManager::class.java)
    } catch (_: Throwable) {
        null
    } ?: return null
    val out = HashSet<Int>()
    // WifiScanner bands getAllowedChannels accepts. 5 GHz must include DFS (6), not WIFI_BAND_5_GHZ (2).
    val bands = intArrayOf(1, 6, 8)
    for (band in bands) {
        try {
            val rows = wifi.getAllowedChannels(band, WifiAvailableChannel.OP_MODE_STA)
            for (row in rows) out += row.frequencyMhz
        } catch (_: Throwable) {
            continue
        }
    }
    return out.takeIf { it.isNotEmpty() }
}

private fun countryElementFromLastScan(context: Context): Pair<String, Int>? {
    if (Build.VERSION.SDK_INT < 30) return null
    return try {
        val wifi = context.getSystemService(WifiManager::class.java) ?: return null
        val counts = HashMap<String, Int>()
        for (result in wifi.scanResults.orEmpty()) {
            val code = countryOf(result) ?: continue
            counts[code] = (counts[code] ?: 0) + 1
        }
        val best = counts.maxByOrNull { it.value } ?: return null
        best.key to best.value
    } catch (_: Throwable) {
        null
    }
}

private fun countryOf(result: ScanResult): String? {
    if (Build.VERSION.SDK_INT < 30) return null
    val elements = result.informationElements ?: return null
    for (element in elements) {
        if (element.id != 7) continue
        val bytes = element.bytes ?: continue
        if (bytes.remaining() < 2) continue
        val a = bytes.get().toInt().toChar()
        val b = bytes.get().toInt().toChar()
        val code = ("" + a + b).uppercase(Locale.US)
        if (code.length == 2 && code[0].isLetter() && code[1].isLetter()) return code
    }
    return null
}
