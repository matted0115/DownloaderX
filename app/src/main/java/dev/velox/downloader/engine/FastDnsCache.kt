package dev.velox.downloader.engine

import okhttp3.Dns
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * High-speed in-memory DNS cache with multi-IP CDN edge rotation.
 * Eliminates repeated DNS latency across parallel segment workers and distributes
 * concurrent range connections across multiple CDN edge IPs when available.
 */
class FastDnsCache(
    private val ttlMs: Long = 60_000L
) : Dns {

    private data class CacheEntry(
        val addresses: List<InetAddress>,
        val expiresAtMs: Long,
        val cursor: AtomicInteger = AtomicInteger(0)
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()

    @Volatile
    var rotateEdgeIps: Boolean = true

    override fun lookup(hostname: String): List<InetAddress> {
        val now = System.currentTimeMillis()
        val cached = cache[hostname]
        val entry = if (cached != null && cached.expiresAtMs > now && cached.addresses.isNotEmpty()) {
            cached
        } else {
            val resolved = Dns.SYSTEM.lookup(hostname)
            CacheEntry(resolved, now + ttlMs).also { fresh ->
                if (resolved.isNotEmpty()) {
                    cache[hostname] = fresh
                }
            }
        }

        val addrs = entry.addresses
        if (!rotateEdgeIps || addrs.size <= 1) return addrs

        val shift = (entry.cursor.getAndIncrement() and Int.MAX_VALUE) % addrs.size
        if (shift == 0) return addrs
        return ArrayList<InetAddress>(addrs.size).apply {
            for (i in addrs.indices) {
                add(addrs[(i + shift) % addrs.size])
            }
        }
    }
}
