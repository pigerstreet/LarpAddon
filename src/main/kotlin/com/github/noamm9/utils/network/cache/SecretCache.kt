@file:Suppress("DEPRECATION")

package com.github.noamm9.utils.network.cache

import com.github.noamm9.utils.network.abstracts.CacheResult
import com.github.noamm9.utils.network.abstracts.CachedEntry
import com.github.noamm9.utils.network.abstracts.NetworkCache
import com.google.common.cache.CacheBuilder
import java.util.concurrent.*

object SecretCache: NetworkCache<String, Long> {
    private const val FAILED_TTL_MS = 5_000L
    private val entries = CacheBuilder.newBuilder().expireAfterAccess(1, TimeUnit.MINUTES).build<String, CachedEntry<Long>>()

    override fun get(key: String): CacheResult<Long> {
        val entry = entries.getIfPresent(key.lowercase()) ?: return CacheResult.NotFound
        // fork: a failure used to be a failure for the whole 1 min expiry, so one 429 printed N/A for the player for
        // the rest of the run. Retry after the same short window ProfileCache uses.
        if (entry.value == null && System.currentTimeMillis() - entry.timestamp < FAILED_TTL_MS) return CacheResult.Failed
        if (entry.value == null) { entries.invalidate(key.lowercase()); return CacheResult.NotFound }
        return CacheResult.Success(entry.value)
    }

    override fun addToCache(key: String, value: Long) = entries.put(key.lowercase(), CachedEntry(value))
    override fun addFailedToCache(key: String) = entries.put(key.lowercase(), CachedEntry(null))
}