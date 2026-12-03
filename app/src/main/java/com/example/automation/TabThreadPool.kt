package com.example.automation

import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicInteger

/**
 * Dedicated multi-threaded execution pool for the 4 WebView automation tabs.
 * Keeps heavy automation loops, DOM JSON parsing, HTTP polling, and retry timers
 * completely off the Android Main/UI thread while marshaling all UI/WebView mutations
 * safely onto the Main looper.
 */
class TabThreadPool(
    private val tabCount: Int = DEFAULT_POOL_SIZE
) {
    private val safeTabCount = tabCount.coerceAtLeast(1)
    private val threadSeq = AtomicInteger(1)

    private val perTabExecutors: List<ExecutorService> = List(safeTabCount) { tabIdx ->
        Executors.newSingleThreadExecutor { runnable ->
            val seq = threadSeq.getAndIncrement()
            Thread(runnable, "AutoTask-TabPool-${tabIdx + 1}-$seq").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY
            }
        }
    }

    private val perTabDispatchers: List<ExecutorCoroutineDispatcher> =
        perTabExecutors.map { it.asCoroutineDispatcher() }

    val dispatcher: CoroutineDispatcher
        get() = perTabDispatchers[0]

    fun dispatcherForTab(tabIndex: Int): CoroutineDispatcher =
        perTabDispatchers[tabIndex.coerceIn(0, perTabDispatchers.lastIndex)]

    @Volatile
    private var isShutdown = false

    fun isActive(): Boolean = !isShutdown && perTabExecutors.none { it.isShutdown }

    fun executeBackground(task: Runnable) {
        if (!isActive()) return
        runCatching { perTabExecutors[0].execute(task) }
    }

    fun executeForTab(tabIndex: Int, task: Runnable) {
        if (!isActive()) return
        val idx = tabIndex.coerceIn(0, perTabExecutors.lastIndex)
        runCatching { perTabExecutors[idx].execute(task) }
    }

    fun shutdown() {
        if (isShutdown) return
        isShutdown = true
        perTabDispatchers.forEach { d -> runCatching { d.close() } }
        perTabExecutors.forEach { ex -> runCatching { ex.shutdownNow() } }
    }

    companion object {
        const val DEFAULT_POOL_SIZE = 4
        const val STAGGERED_TAB_LAUNCH_DELAY_MS = 180L

        private val mainHandler = Handler(Looper.getMainLooper())

        fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

        fun runOnUiThread(block: () -> Unit) {
            if (isMainThread()) {
                runCatching { block() }
            } else {
                mainHandler.post {
                    runCatching { block() }
                }
            }
        }

        fun postOnUiThreadDelayed(delayMs: Long, block: () -> Unit) {
            mainHandler.postDelayed({
                runCatching { block() }
            }, delayMs.coerceAtLeast(0L))
        }
    }
}
