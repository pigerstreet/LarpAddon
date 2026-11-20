package com.github.noamm9.utils.network

import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.event.EventBus
import com.github.noamm9.event.impl.ChatMessageEvent
import com.github.noamm9.utils.ChatUtils
import com.github.noamm9.utils.ThreadUtils
import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.location.LocationUtils
import com.github.noamm9.utils.network.cache.*
import com.github.noamm9.utils.network.data.DungeonStats
import com.github.noamm9.utils.network.data.MojangData
import com.github.noamm9.websocket.WebSocket
import io.ktor.client.call.body
import io.ktor.client.request.*
import io.ktor.http.HttpHeaders
import io.ktor.http.isSuccess
import kotlinx.coroutines.*
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import java.io.IOException
import java.util.*

object ProfileUtils {
    private const val mowojang = "https://mowojang.matdoes.dev/"
    @Volatile private var mowojangDownUntil = 0L
    private const val mojangDirect = "https://api.minecraftservices.com/minecraft/profile/lookup/name/"

    suspend fun getUUIDbyName(name: String): Result<MojangData> {
        val key = name.lowercase()
        MojangCache.check(key)?.let { return it }

        // Only a real "no such player" is remembered as a miss: a timeout, 429 or 5xx cached the same way would hide
        // the name for the cache's whole hour after one hiccup.
        var notFound = false
        suspend fun lookup(url: String, who: String) = WebUtils.get(url).mapCatching { response ->
            if (response.status.value == 204 || response.status.value == 404) {
                notFound = true
                throw IOException("$name not found")
            }
            if (! response.status.isSuccess()) throw IOException("$who answered ${response.status.value} for $name")
            val mojangData = response.body<MojangData>()
            MojangCache.addToCache(mojangData)
            return@mapCatching mojangData
        }

        /// fork: mowojang is a third-party proxy and it was answering 502 for every name (2026-11-20), which failed every
        /// stats lookup before the stats APIs were even asked. Mojang's own endpoint (same {id, name} body) is the backup.
        // fork: while mowojang is known to be down (it failed within the last minute) Mojang is asked first, so a lookup does not
        // wait out a failing proxy every time; the one asked second only runs if the first failed
        val mowoDown = System.currentTimeMillis() < mowojangDownUntil
        val primary = if (mowoDown) mojangDirect else mowojang
        val backup = if (mowoDown) mowojang else mojangDirect
        val result = lookup(primary + key, if (mowoDown) "mojang" else "mowojang").let { first ->
            if (first.isSuccess || notFound) first else {
                if (! mowoDown) mowojangDownUntil = System.currentTimeMillis() + 60_000L
                lookup(backup + key, if (mowoDown) "mowojang" else "mojang").let { if (it.isSuccess || notFound) it else first }
            }
        }

        if (notFound) MojangCache.addFailedToCache(key)
        return result
    }

    suspend fun getMojangBatched(uuids: Collection<UUID>): Result<List<MojangData>> = runCatching {
        val cached = uuids.map { it to MojangCache.getOrNull(it.toString()) }

        val (hits, misses) = cached.partition { it.second != null }
        val data = hits.mapNotNull { it.second }
        if (misses.isEmpty()) return Result.success(data)

        val missingData = coroutineScope {
            val jobs = buildList {
                for (chunk in misses.chunked(100)) add(async {
                    /// fork: one chunk failing (a timeout, 429 or 5xx) used to throw out of awaitAll and take the
                    /// cached hits with it too, so every custom name disappeared while the lookup service was down
                    /// (2026-11-01: mowojang.matdoes.dev answered 502). A failed chunk now costs only its own names.
                    runCatching {
                        val response = WebUtils.client.post(mowojang) {
                            header(HttpHeaders.ContentType, "application/json")
                            setBody(buildJsonArray { chunk.forEach { add(it.first.toString()) } })
                        }

                        if (! response.status.isSuccess() || response.status.value == 204) return@runCatching null
                        val result = response.body<List<MojangData>>()
                        for (r in result) MojangCache.addToCache(r)
                        result
                    }.getOrNull()
                })
            }

            jobs.awaitAll().filterNotNull().flatten()
        }

        return Result.success(data + missingData)
    }

    /// fork: [fresh] skips the one-minute cache, for the end of a run's count (a baseline cached at the start must not be
    /// read back as the end total), and the NoammAddons API failing falls back on Odin's secrets endpoint.
    suspend fun getSecrets(playerName: String, fresh: Boolean = false): Result<Long> {
        val name = playerName.lowercase()
        if (name == mc.user.name.lowercase() && DungeonListener.thePlayer?.isDead == false) {
            return getSecretsCMD()
        }

        if (! fresh) SecretCache.check(name)?.let { return it }

        return getUUIDbyName(name).mapCatching { mojangData ->
            NoammAPI.getSecrets(mojangData.uuid).getOrElse { api ->
                ProfileFallback.secrets(mojangData.uuid).getOrElse { throw api }
            }
        }.apply {
            onSuccess { SecretCache.addToCache(name, it) }
            onFailure { error ->
                if (error is NoammAPI.NoammAPIException) return@onFailure
                SecretCache.addFailedToCache(name)
            }
        }
    }

    suspend fun getProfile(playerName: String): Result<DungeonStats> {
        val name = playerName.lowercase()
        ProfileCache.check(name)?.let { return it }

        return getUUIDbyName(name).mapCatching { mojangData ->
            /// fork: when the NoammAddons API cannot answer, Odin's, devonian's and EliteBot's ([ProfileFallback]). The API's
            /// own error is the one kept if they cannot either, so a NoammAPIException still leaves the name uncached as before.
            NoammAPI.getDungeonStats(mojangData.uuid).getOrElse { e ->
                ProfileFallback.dungeonStats(mojangData.uuid, mojangData.name).getOrElse { throw e }
            }
        }.apply {
            onSuccess { ProfileCache.addToCache(name, it) }
            onFailure { error ->
                if (error is NoammAPI.NoammAPIException) return@onFailure
                ProfileCache.addFailedToCache(name)
            }
        }
    }

    // usually I don't like running commands in the background
    // but this one seems to behave exactly like /locraw.
    // meaning it does not affect the message spam cooldown
    suspend fun getSecretsCMD(): Result<Long> {
        if (! LocationUtils.inSkyblock) return Result.failure(Exception("Not in Skyblock"))
        _totalSecrets = null
        chatListener.register()
        ChatUtils.sendCommand("/secretcount")
        ThreadUtils.setTimeout(5000) { chatListener.unregister() }
        while (chatListener.isActive) delay(50)
        val secrets = _totalSecrets ?: return Result.failure(Exception("Secrets count command timed out"))
        SecretCache.addToCache(mc.user.name.lowercase(), secrets)
        return Result.success(secrets)
    }

    private val regex = Regex("^\\w+: \\d+$")
    private var _totalSecrets: Long? = null
    private val chatListener = EventBus.listener<ChatMessageEvent> {
        if (event.unformattedText == "Secret Counts:") return@listener event.cancel()
        if (! event.unformattedText.matches(regex)) return@listener
        event.isCanceled = true

        if (event.unformattedText.substringBefore(":") != mc.user.name) return@listener
        _totalSecrets = event.unformattedText.substringAfter(": ").toLongOrNull()
        WebSocket.send(mapOf("type" to "secretcount", "secrets" to _totalSecrets))
        ThreadUtils.scheduledTaskServer(5) { listener.unregister() }
    }
}