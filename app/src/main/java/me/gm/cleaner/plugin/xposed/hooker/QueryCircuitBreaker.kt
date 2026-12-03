/*
 * Copyright 2021 Green Mushroom
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package me.gm.cleaner.plugin.xposed.hooker

import java.util.concurrent.ConcurrentHashMap

/**
 * Per-package query rate circuit breaker.
 *
 * A misbehaving third-party app can issue hundreds of MediaProvider queries per second; the
 * 2026-10-25 incident measured 380/s from a single package, every one of them paying the whole hook
 * path. The module cannot fix that app's bug, but it must not amplify it.
 *
 * This breaker counts calls per package inside a sliding one-minute window. Once a package crosses
 * the threshold it is tripped for a cooldown: unregulated packages bypass the hook entirely, while
 * regulated packages throttle diagnostic recording while keeping SQL filtering active. Entry and
 * exit transitions are always logged and surfaced in the usage record.
 *
 * The breaker is allocation-free on the hot path: [record] returns an `Int` verdict and touches a
 * small per-package ring of bucket counters.
 */
internal class QueryCircuitBreaker(
    private val bucketMs: Long = DEFAULT_BUCKET_MS,
    private val bucketCount: Int = DEFAULT_BUCKET_COUNT,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val maxPackages: Int = MAX_PACKAGES,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    /** Sliding window counters for one package. Mutated under its own monitor. */
    private class Window(val buckets: Int) {
        val counts = IntArray(buckets)
        var index = Long.MIN_VALUE
        var cursor = 0
        var tripped = false
        var trippedUntil = 0L
        var suppressed = 0L
        var tripWindowCount = 0

        fun advance(bucket: Long) {
            if (index == Long.MIN_VALUE) {
                index = bucket
                cursor = 0
                return
            }
            val delta = bucket - index
            if (delta <= 0) return
            if (delta >= buckets) {
                counts.fill(0)
                cursor = 0
            } else {
                repeat(delta.toInt()) {
                    cursor = (cursor + 1) % buckets
                    counts[cursor] = 0
                }
            }
            index = bucket
        }

        fun total(): Int = counts.sum()
    }

    @Volatile
    var enabled: Boolean = true

    /** Calls allowed inside one window before tripping. 0 (or negative) disables the breaker. */
    @Volatile
    var thresholdPerWindow: Int = DEFAULT_THRESHOLD_PER_MINUTE

    @Volatile
    var cooldownMillis: Long = cooldownMs

    private val windows = ConcurrentHashMap<String, Window>()

    /** Counts one query. Returns [PASS], [TRIPPED], [TRIPPED_NOW] or [RECOVERED]. */
    fun record(packageName: String): Int {
        if (!enabled) return PASS
        val threshold = thresholdPerWindow
        if (threshold <= 0) return PASS
        if (packageName.isEmpty() || packageName.length > MAX_PACKAGE_LENGTH) return PASS

        val now = clock()
        val bucket = floorDiv(now, bucketMs)
        if (!windows.containsKey(packageName) && windows.size >= maxPackages) {
            windows.entries.removeIf { (_, existing) ->
                synchronized(existing) { !existing.tripped || now - existing.trippedUntil >= 0L }
            }
            if (windows.size >= maxPackages) {
                windows.keys.firstOrNull()?.let { windows.remove(it) }
            }
        }
        val window = windows.computeIfAbsent(packageName) { Window(bucketCount) }

        synchronized(window) {
            if (window.tripped) {
                if (now - window.trippedUntil < 0L) {
                    window.suppressed++
                    return TRIPPED_NOW
                }
                window.tripped = false
                window.trippedUntil = 0L
                window.counts.fill(0)
                window.index = Long.MIN_VALUE
                window.advance(bucket)
                window.counts[window.cursor]++
                return RECOVERED
            }
            window.advance(bucket)
            window.counts[window.cursor]++
            val total = window.total()
            if (total < threshold) return PASS

            window.tripped = true
            window.trippedUntil = now + cooldownMillis
            window.counts.fill(0)
            window.index = Long.MIN_VALUE
            window.suppressed = 0
            window.tripWindowCount = total
            return TRIPPED
        }
    }

    /** Calls skipped by the current or most recent trip; reading resets the counter. */
    fun takeSuppressed(packageName: String): Long {
        val window = windows[packageName] ?: return 0L
        return synchronized(window) {
            val value = window.suppressed
            window.suppressed = 0L
            value
        }
    }

    /** Window total that caused the last trip, for the trip record. */
    fun takeTripWindowCount(packageName: String): Int {
        val window = windows[packageName] ?: return 0
        return synchronized(window) {
            val value = window.tripWindowCount
            window.tripWindowCount = 0
            value
        }
    }

    fun isTripped(packageName: String): Boolean {
        val window = windows[packageName] ?: return false
        return synchronized(window) { window.tripped && clock() - window.trippedUntil < 0L }
    }

    fun clear() = windows.clear()

    companion object {
        const val PASS = 0
        const val TRIPPED = 1
        const val TRIPPED_NOW = 2
        const val RECOVERED = 3

        const val DEFAULT_THRESHOLD_PER_MINUTE = 600
        const val DEFAULT_COOLDOWN_MS = 30_000L
        const val DEFAULT_BUCKET_MS = 10_000L
        const val DEFAULT_BUCKET_COUNT = 6
        const val MAX_PACKAGES = 128
        const val MAX_PACKAGE_LENGTH = 256

        private fun floorDiv(value: Long, divisor: Long): Long {
            val quotient = value / divisor
            return if (value % divisor != 0L && (value xor divisor) < 0) quotient - 1 else quotient
        }
    }
}
