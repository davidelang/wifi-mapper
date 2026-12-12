package com.davidlang.wifimapper

import android.os.Handler
import android.os.SystemClock
import android.view.View
import java.util.concurrent.BlockingQueue
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Wall time, monotonic time, posted delays, sleeps, timed waits, and coroutine delays.
 * Each one is a separate wrapper. All of them read the one clock.
 * Debug and release read the real clock. Qa reads the harness clock.
 * This file is the only allowed platform-clock call site under app/src/main Kotlin.
 */
object AppClock {
    fun wallMs(): Long = QaBridge.hooks?.wallMs() ?: System.currentTimeMillis()

    fun monoNs(): Long = QaBridge.hooks?.monoNs() ?: SystemClock.elapsedRealtimeNanos()

    fun monoUs(): Long = monoNs() / 1_000L

    fun monoMs(): Long = QaBridge.hooks?.monoMs() ?: SystemClock.elapsedRealtime()

    fun uptimeMs(): Long = QaBridge.hooks?.uptimeMs() ?: SystemClock.uptimeMillis()

    fun nanoTime(): Long = QaBridge.hooks?.nanoTime() ?: System.nanoTime()

    fun post(handler: Handler, r: Runnable) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.post(handler, r) else handler.post(r)
    }

    fun post(view: View, r: Runnable) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.post(view, r) else view.post(r)
    }

    fun postDelayed(handler: Handler, r: Runnable, delayMs: Long) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.postDelayed(handler, r, delayMs) else handler.postDelayed(r, delayMs)
    }

    fun postDelayed(handler: Handler, r: Runnable, delayMs: Int) = postDelayed(handler, r, delayMs.toLong())

    fun postDelayed(handler: Handler, delayMs: Long, r: () -> Unit) = postDelayed(handler, Runnable { r() }, delayMs)

    fun postDelayed(handler: Handler, delayMs: Int, r: () -> Unit) = postDelayed(handler, delayMs.toLong(), r)

    fun postDelayed(view: View, r: Runnable, delayMs: Long) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.postDelayed(view, r, delayMs) else view.postDelayed(r, delayMs)
    }

    fun postDelayed(view: View, r: Runnable, delayMs: Int) = postDelayed(view, r, delayMs.toLong())

    fun removeCallbacks(handler: Handler, r: Runnable) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.removeCallbacks(handler, r) else handler.removeCallbacks(r)
    }

    fun removeCallbacks(view: View, r: Runnable) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.removeCallbacks(view, r) else view.removeCallbacks(r)
    }

    fun sleep(ms: Long) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.sleep(ms) else Thread.sleep(ms)
    }

    fun sleep(ms: Int) = sleep(ms.toLong())

    fun wait(lock: Object) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.wait(lock) else lock.wait()
    }

    fun wait(lock: Object, timeoutMs: Int) = wait(lock, timeoutMs.toLong())

    fun wait(lock: Object, timeoutMs: Long) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.wait(lock, timeoutMs) else lock.wait(timeoutMs)
    }

    fun wait(lock: Object, timeoutMs: Long, nanos: Int) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.wait(lock, timeoutMs, nanos) else lock.wait(timeoutMs, nanos)
    }

    fun await(latch: java.util.concurrent.CountDownLatch, timeoutMs: Long): Boolean {
        if (QaBridge.hooks != null) {
            val end = monoMs() + timeoutMs
            while (latch.count > 0L && monoMs() < end) sleep(20L)
            return latch.count == 0L
        }
        return latch.await(timeoutMs, TimeUnit.MILLISECONDS)
    }

    fun processWait(process: Process, timeoutMs: Long): Boolean {
        if (QaBridge.hooks != null) {
            val end = monoMs() + timeoutMs
            while (monoMs() < end) {
                try {
                    process.exitValue()
                    return true
                } catch (_: IllegalThreadStateException) {
                    sleep(20L)
                }
            }
            return try {
                process.exitValue()
                true
            } catch (_: IllegalThreadStateException) {
                false
            }
        }
        return process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
    }

    fun <T> poll(queue: BlockingQueue<T>, timeoutMs: Long): T? {
        val hooks = QaBridge.hooks
        if (hooks != null) return hooks.poll(queue, timeoutMs)
        return queue.poll(timeoutMs, TimeUnit.MILLISECONDS)
    }

    fun singleThread(factory: ThreadFactory? = null): ExecutorService {
        val real = if (factory == null) {
            Executors.newSingleThreadExecutor()
        } else {
            Executors.newSingleThreadExecutor(factory)
        }
        return QaBridge.hooks?.executor(real) ?: real
    }

    fun launch(scope: CoroutineScope, block: suspend CoroutineScope.() -> Unit): Job {
        val hooks = QaBridge.hooks
        if (hooks != null) return hooks.launch(scope, block)
        return scope.launch(block = block)
    }

    suspend fun delay(ms: Long) {
        val hooks = QaBridge.hooks
        if (hooks != null) hooks.delay(ms) else kotlinx.coroutines.delay(ms)
    }

    suspend fun <T> withTimeout(ms: Long, block: suspend CoroutineScope.() -> T): T {
        val hooks = QaBridge.hooks
        if (hooks != null) return hooks.withTimeout(ms, block)
        return kotlinx.coroutines.withTimeout(ms, block)
    }

    fun join(thread: Thread) {
        if (QaBridge.hooks != null) {
            while (thread.isAlive) sleep(20L)
            return
        }
        thread.join()
    }

    fun join(thread: Thread, timeoutMs: Long) {
        if (QaBridge.hooks != null) {
            val end = monoMs() + timeoutMs
            while (thread.isAlive && monoMs() < end) sleep(20L)
            return
        }
        thread.join(timeoutMs)
    }

    suspend fun join(job: Job) {
        if (QaBridge.hooks != null) {
            while (job.isActive) delay(20L)
            return
        }
        job.join()
    }
}
