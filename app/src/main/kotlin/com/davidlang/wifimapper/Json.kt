package com.davidlang.wifimapper

import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.putValue(key: String, value: Any?): JSONObject {
    if (value != null) {
        put(key, value)
    }
    return this
}

internal fun jsonEquals(a: Any?, b: Any?): Boolean {
    if (a is JSONObject && b is JSONObject) {
        if (a.length() != b.length()) return false
        val keys = a.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!b.has(key) || !jsonEquals(a.get(key), b.get(key))) return false
        }
        return true
    }
    if (a is JSONArray && b is JSONArray) {
        if (a.length() != b.length()) return false
        for (i in 0 until a.length()) {
            if (!jsonEquals(a.get(i), b.get(i))) return false
        }
        return true
    }
    if (a is Number && b is Number) {
        return a.toDouble() == b.toDouble()
    }
    return a == b
}

internal fun containsJsonNull(value: Any?): Boolean {
    when (value) {
        null, JSONObject.NULL -> return true
        is JSONObject -> {
            val keys = value.keys()
            while (keys.hasNext()) {
                if (containsJsonNull(value.get(keys.next()))) return true
            }
        }
        is JSONArray -> {
            for (i in 0 until value.length()) {
                if (containsJsonNull(value.get(i))) return true
            }
        }
    }
    return false
}

internal fun JSONObject.optStringOrNull(key: String): String? {
    if (!has(key) || isNull(key)) return null
    return getString(key)
}

internal fun JSONObject.optIntOrNull(key: String): Int? {
    if (!has(key) || isNull(key)) return null
    return getInt(key)
}

internal fun JSONObject.optLongOrNull(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    return getLong(key)
}

internal fun JSONObject.optDoubleOrNull(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    return getDouble(key)
}

internal fun JSONObject.optBoolOrNull(key: String): Boolean? {
    if (!has(key) || isNull(key)) return null
    return getBoolean(key)
}
