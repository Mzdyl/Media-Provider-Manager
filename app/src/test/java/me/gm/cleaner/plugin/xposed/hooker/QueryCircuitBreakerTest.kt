package me.gm.cleaner.plugin.xposed.hooker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueryCircuitBreakerTest {
    private var now = 1_000_000L
    private fun breaker(threshold: Int = 600) = QueryCircuitBreaker(clock = { now }).apply {
        thresholdPerWindow = threshold
        cooldownMillis = 30_000L
    }

    @Test
    fun runawayPackageTripsOnceAndIsSuppressedUntilCooldown() {
        val breaker = breaker(threshold = 10)
        repeat(9) { assertEquals(QueryCircuitBreaker.PASS, breaker.record("fast.app")) }
        assertEquals(QueryCircuitBreaker.TRIPPED, breaker.record("fast.app"))
        assertTrue(breaker.isTripped("fast.app"))

        now += 1_000
        repeat(5) { assertEquals(QueryCircuitBreaker.TRIPPED_NOW, breaker.record("fast.app")) }
        assertEquals(5L, breaker.takeSuppressed("fast.app"))
        assertEquals(0L, breaker.takeSuppressed("fast.app"))
    }

    @Test
    fun cooldownEndsWithOneRecoveryAndCountingRestarts() {
        val breaker = breaker(threshold = 3)
        repeat(3) { breaker.record("fast.app") }
        now += 30_000
        assertEquals(QueryCircuitBreaker.RECOVERED, breaker.record("fast.app"))
        assertEquals(QueryCircuitBreaker.PASS, breaker.record("fast.app"))
        assertFalse(breaker.isTripped("fast.app"))
    }

    @Test
    fun slowCallerNeverTripsBecauseTheWindowSlides() {
        val breaker = breaker(threshold = 600)
        repeat(500) {
            now += 200
            assertEquals(QueryCircuitBreaker.PASS, breaker.record("album.app"))
        }
        assertFalse(breaker.isTripped("album.app"))
    }

    @Test
    fun consecutiveWindowIsCountedFromArrivalTime() {
        val breaker = breaker(threshold = 600)
        repeat(599) {
            now += 50
            assertEquals(QueryCircuitBreaker.PASS, breaker.record("burst.app"))
        }
        assertEquals(QueryCircuitBreaker.TRIPPED, breaker.record("burst.app"))
        assertEquals(600, breaker.takeTripWindowCount("burst.app"))
    }

    @Test
    fun packagesAreIsolatedAndZeroThresholdDisablesTheBreaker() {
        val breaker = breaker(threshold = 2)
        repeat(2) { breaker.record("first.app") }
        assertEquals(QueryCircuitBreaker.PASS, breaker.record("second.app"))

        val disabled = breaker(threshold = 0)
        repeat(10_000) { assertEquals(QueryCircuitBreaker.PASS, disabled.record("first.app")) }
        assertFalse(disabled.isTripped("first.app"))
    }

    @Test
    fun oversizedAndEmptyPackageNamesAreNotCounted() {
        val breaker = breaker(threshold = 1)
        assertEquals(QueryCircuitBreaker.PASS, breaker.record(""))
        repeat(5) { assertEquals(QueryCircuitBreaker.PASS, breaker.record("x".repeat(10_000))) }
        assertFalse(breaker.isTripped("x".repeat(10_000)))
    }
}
