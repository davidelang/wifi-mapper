package com.davidlang.wifimapper

import android.app.Activity
import android.os.Handler
import android.view.View
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ExecutorService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/**
 * The qa source set installs this before the application starts.
 * Debug and release leave it empty, so the wrappers stay on the real clock.
 */
internal interface QaHooks {
    fun wallMs(): Long
    fun monoNs(): Long
    fun monoMs(): Long
    fun uptimeMs(): Long
    fun nanoTime(): Long
    fun post(handler: Handler, r: Runnable)
    fun post(view: View, r: Runnable)
    fun postDelayed(handler: Handler, r: Runnable, delayMs: Long)
    fun postDelayed(view: View, r: Runnable, delayMs: Long)
    fun removeCallbacks(handler: Handler, r: Runnable)
    fun removeCallbacks(view: View, r: Runnable)
    fun sleep(ms: Long)
    fun wait(lock: Object)
    fun wait(lock: Object, timeoutMs: Long)
    fun wait(lock: Object, timeoutMs: Long, nanos: Int)
    fun <T> poll(queue: BlockingQueue<T>, timeoutMs: Long): T?
    fun executor(real: ExecutorService): ExecutorService
    fun launch(scope: CoroutineScope, block: suspend CoroutineScope.() -> Unit): Job
    suspend fun delay(ms: Long)
    suspend fun <T> withTimeout(ms: Long, block: suspend CoroutineScope.() -> T): T
    fun onAppCreate(app: WifiMapperApp)
    fun showMarker(activity: Activity)
    fun attach(activity: RecordingActivity)
    fun capabilities(): RunInfo
    fun association(): Association?
    fun takeAnswer(what: String): org.json.JSONObject?
    fun answerQueued(what: String): Boolean
    fun noteWaiting(what: String)
    fun clearPrompt(what: String)
    fun holdPrompt(what: String)
    fun releasePrompt(what: String)
    fun settingsStore(): android.content.SharedPreferences
}

internal object QaBridge {
    @Volatile
    var hooks: QaHooks? = null

    val qa: Boolean get() = hooks != null
}

/** Qa credential reads stay empty. Nothing here is written to the settings file. */
internal object QaEmptyPrefs : android.content.SharedPreferences {
    override fun getAll(): Map<String, *> = emptyMap<String, Any>()
    override fun getString(key: String?, def: String?) = def
    override fun getStringSet(key: String?, def: MutableSet<String>?) = def
    override fun getInt(key: String?, def: Int) = def
    override fun getLong(key: String?, def: Long) = def
    override fun getFloat(key: String?, def: Float) = def
    override fun getBoolean(key: String?, def: Boolean) = def
    override fun contains(key: String?) = false
    override fun edit(): android.content.SharedPreferences.Editor = Editor
    override fun registerOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    private object Editor : android.content.SharedPreferences.Editor {
        override fun putString(key: String?, value: String?) = this
        override fun putStringSet(key: String?, values: MutableSet<String>?) = this
        override fun putInt(key: String?, value: Int) = this
        override fun putLong(key: String?, value: Long) = this
        override fun putFloat(key: String?, value: Float) = this
        override fun putBoolean(key: String?, value: Boolean) = this
        override fun remove(key: String?) = this
        override fun clear() = this
        override fun commit() = true
        override fun apply() = Unit
    }
}
