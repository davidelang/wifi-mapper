package com.davidlang.wifimapper

object GnssMath {
    const val SPEED_OF_LIGHT_MPS = 299792458.0
    private const val WEEK_S = 604800.0
    private const val DAY_S = 86400.0

    fun periodSeconds(constellation: String): Double {
        return if (constellation == "glonass") DAY_S else WEEK_S
    }

    fun pseudorangeMeters(
        timeNanos: Long,
        fullBiasNanos: Long,
        biasNanos: Double,
        timeOffsetNanos: Double,
        receivedSvTimeNanos: Long,
        constellation: String,
    ): Double {
        val tRxSec = (timeNanos - fullBiasNanos) * 1e-9 - biasNanos * 1e-9 - timeOffsetNanos * 1e-9
        val tTxSec = receivedSvTimeNanos * 1e-9
        val period = periodSeconds(constellation)
        var delta = (tRxSec - tTxSec) % period
        if (delta < 0) delta += period
        return delta * SPEED_OF_LIGHT_MPS
    }
}

fun constellationName(platformType: Int): String? = when (platformType) {
    1 -> "gps"
    2 -> "sbas"
    3 -> "glonass"
    4 -> "qzss"
    5 -> "beidou"
    6 -> "galileo"
    7 -> "irnss"
    else -> null
}
