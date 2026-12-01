package dev.velox.downloader.engine

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/**
 * Thread-safe token-bucket bandwidth cap shared across all concurrent download segments.
 * Zero overhead when limitBytesPerSec == 0 (Unlimited).
 */
class TokenBucketLimiter {

    private val limitBytesPerSec = AtomicLong(0L)
    private val mutex = Mutex()
    private var availableTokens: Double = 0.0
    private var lastRefillNanos: Long = System.nanoTime()

    fun setLimitKbps(limitKbps: Long) {
        val bytesPerSec = if (limitKbps <= 0L) 0L else limitKbps * 1024L
        limitBytesPerSec.set(bytesPerSec)
    }

    suspend fun acquire(bytes: Int) {
        val limit = limitBytesPerSec.get()
        if (limit <= 0L || bytes <= 0) return

        var waitMs = 0L
        mutex.withLock {
            val currentLimit = limitBytesPerSec.get()
            if (currentLimit <= 0L) return

            val now = System.nanoTime()
            val elapsedSec = ((now - lastRefillNanos).coerceAtLeast(0L)) / 1_000_000_000.0
            lastRefillNanos = now

            val capacity = (currentLimit.toDouble() * 0.5).coerceAtLeast(bytes.toDouble())
            availableTokens = (availableTokens + elapsedSec * currentLimit).coerceAtMost(capacity)

            if (availableTokens >= bytes) {
                availableTokens -= bytes
            } else {
                val deficit = bytes - availableTokens
                availableTokens = 0.0
                waitMs = ((deficit / currentLimit) * 1000.0).toLong().coerceIn(1L, 1000L)
            }
        }

        if (waitMs > 0L) {
            delay(waitMs)
        }
    }
}
