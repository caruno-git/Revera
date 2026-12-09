package com.music.spotui.data

import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal class NoInternetConnection : java.io.IOException("No internet connection")

/** An unvalidated VPN may work. Give it one bounded reachability check, not a player timeout. */
internal class InternetReachability(
    private val scope: CoroutineScope,
    private val probe: suspend () -> Boolean,
    private val timeoutMs: Long = 3_000,
    private val retryMs: Long = 15_000,
) {
    private val mutable = MutableStateFlow<Boolean?>(null)
    val available: StateFlow<Boolean?> = mutable
    private var job: Job? = null
    private var key: Pair<Any?, Int>? = null

    suspend fun <T> read(block: suspend () -> T): T = coroutineScope {
        if (available.first { it != null } != true) throw NoInternetConnection()
        val request = async { block() }
        val lost = async { available.first { it == false } }
        try {
            select {
                request.onAwait { it }
                lost.onAwait { throw NoInternetConnection() }
            }
        } finally { request.cancel(); lost.cancel() }
    }

    @Synchronized fun update(network: Any?, internet: Boolean, validated: Boolean, captive: Boolean) {
        val mode = when { network == null || !internet || captive -> 0; validated -> 1; else -> 2 }
        val next = network to mode
        if (key == next) return
        key = next
        job?.cancel()
        when (mode) {
            0 -> mutable.value = false
            1 -> mutable.value = true
            else -> {
                mutable.value = null
                job = scope.launch {
                    while (true) {
                        val reached = try { withTimeoutOrNull(timeoutMs) { probe() } == true }
                        catch (e: kotlinx.coroutines.CancellationException) { throw e }
                        catch (_: Exception) { false }
                        synchronized(this@InternetReachability) {
                            if (key != next) return@launch
                            mutable.value = reached
                        }
                        delay(retryMs)
                    }
                }
            }
        }
    }
}
