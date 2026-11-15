package com.davidlang.wifimapper

import android.content.Context

object WalkSettings {
    private const val PREFS = "walk_settings"

    fun scanChoices(): List<Long> = (8..20).map { it * 1000L }

    fun rttChoices(): List<Long> = (2..9).map { it * 1000L }

    fun pauseChoices(): List<Long> = (1..30).map { it * 1000L } + listOf(60_000L)

    fun scanTimeoutMs(context: Context): Long = choice(context, "scan_timeout_ms", WalkConstants.SCAN_TIMEOUT_MS, scanChoices())

    fun rttTimeoutMs(context: Context): Long = choice(context, "rtt_timeout_ms", WalkConstants.RTT_TIMEOUT_MS, rttChoices())

    fun pauseMs(context: Context): Long = choice(context, "pause_ms", WalkConstants.PAUSE_MS, pauseChoices())

    fun gpsOn(context: Context): Boolean = prefs(context).getBoolean("gps", true)

    fun stepsOn(context: Context): Boolean = prefs(context).getBoolean("steps", true)

    fun arcoreOn(context: Context): Boolean = prefs(context).getBoolean("arcore", false)

    fun setScanTimeoutMs(context: Context, value: Long) = putLong(context, "scan_timeout_ms", value)

    fun setRttTimeoutMs(context: Context, value: Long) = putLong(context, "rtt_timeout_ms", value)

    fun setPauseMs(context: Context, value: Long) = putLong(context, "pause_ms", value)

    fun setGpsOn(context: Context, value: Boolean) = putBool(context, "gps", value)

    fun setStepsOn(context: Context, value: Boolean) = putBool(context, "steps", value)

    fun setArcoreOn(context: Context, value: Boolean) = putBool(context, "arcore", value)

    private fun choice(context: Context, key: String, fallback: Long, choices: List<Long>): Long {
        val stored = prefs(context).getLong(key, fallback)
        return if (stored in choices) stored else fallback
    }

    private fun putLong(context: Context, key: String, value: Long) {
        prefs(context).edit().putLong(key, value).apply()
    }

    private fun putBool(context: Context, key: String, value: Boolean) {
        prefs(context).edit().putBoolean(key, value).apply()
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
