package com.davidlang.wifimapper

import android.content.Context
import java.util.UUID

/** Written once. The prefs file is excluded from backup. Import does not replace it. */
object DeviceId {
    private const val PREFS = "device_id"

    fun get(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val existing = prefs.getString("id", null)
        if (!existing.isNullOrBlank()) return existing
        val id = UUID.randomUUID().toString()
        prefs.edit().putString("id", id).commit()
        return id
    }
}
