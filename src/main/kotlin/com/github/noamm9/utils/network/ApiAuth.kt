package com.github.noamm9.utils.network

import com.github.noamm9.NoammAddons.MOD_ID
import com.github.noamm9.NoammAddons.MOD_VERSION
import com.github.noamm9.NoammAddons.logger
import com.github.noamm9.NoammAddons.mc
import com.github.noamm9.event.EventBus.register
import com.github.noamm9.event.impl.GameStartEvent
import com.github.noamm9.event.impl.WorldChangeEvent
import com.github.noamm9.init.types.ISelfInit
import com.github.noamm9.interfaces.IAccountProfileKeyPairManager
import com.github.noamm9.mixin.IMinecraft
import com.github.noamm9.utils.GsonUtils.decode
import com.github.noamm9.utils.GsonUtils.encode
import com.github.noamm9.utils.ThreadUtils.async
import com.github.noamm9.utils.ThreadUtils.setTimeout
import com.github.noamm9.utils.network.WebUtils.client
import com.github.noamm9.websocket.WebSocket
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import net.minecraft.world.entity.player.ProfileKeyPair
import java.nio.ByteBuffer
import java.security.PrivateKey
import java.security.Signature
import java.util.*
import kotlin.io.encoding.Base64
import kotlin.jvm.optionals.getOrNull

object ApiAuth: ISelfInit {
    private const val AUTH_URL = "${NoammAPI.URL}/hypixel/auth"
    @Volatile private var tokenInfo: TokenResponse? = null
    @Volatile var keyPairUnavailable = false
        private set
    private var failedAuths = 0
    @Volatile var outdated = false
        private set
    /// fork (upstream 99fbbacd, ported small): the account the running auth chain is for; a new chain bumps
    /// the generation so the old chain's scheduled refreshes stop instead of running beside it.
    @Volatile private var authFor: UUID? = null
    @Volatile private var generation = 0

    private fun later(ms: Long) {
        val gen = generation
        setTimeout(ms) { if (gen == generation) updateToken() }
    }

    internal val token get() = tokenInfo?.token

    override fun init() {
        register<GameStartEvent> {
            async(::updateToken)
        }
        /// fork (upstream 99fbbacd): an account switch keeps the old account's token and socket; re-auth and reconnect.
        register<WorldChangeEvent> {
            val id = mc.user.profileId
            if (authFor == null || id == authFor) return@register
            logger.info("[ApiAuth] Account changed to ${mc.user.name}, re-authenticating")
            generation ++
            tokenInfo = null
            failedAuths = 0
            async(::updateToken)
            WebSocket.dropSession()
        }
    }

    private suspend fun updateToken(): Unit = try {
        authFor = mc.user.profileId
        val resolved = getProfileKeyPair() ?: return run {
            logger.error("[ApiAuth] No key pair available.")
            keyPairUnavailable = true
            later(5 * 60 * 1000L)
        }

        keyPairUnavailable = false

        val signedData = signRandomData(resolved.privateKey) ?: return run {
            logger.error("[ApiAuth] Failed to sign random data, retrying in 5 minutes")
            later(5 * 60 * 1000L)
        }

        val request = TokenRequest(
            KeyPairInfo(
                mc.user.profileId.toString(),
                Base64.encode(resolved.publicKey.data.key.encoded),
                Base64.encode(resolved.publicKey.data.keySignature),
                resolved.publicKey.data.expiresAt.toEpochMilli()
            ),
            signedData, MOD_ID, "@MINECRAFT_VERSION@", MOD_VERSION
        )

        val response = client.post(AUTH_URL) {
            contentType(ContentType.Application.Json)
            setBody(encode(request))
        }

        if (response.status == HttpStatusCode.UpgradeRequired) return run {
            logger.error("[ApiAuth] Mod version $MOD_VERSION is no longer supported by the API, not retrying")
            outdated = true
        }

        if (! response.status.isSuccess()) return run {
            val error = response.bodyAsText()
            /// fork: 2, 4, 8, then 15 minutes, not 15 every time: a 429 at launch otherwise leaves every API feature off
            /// for a quarter of an hour.
            val minutes = minOf(15, 2 shl minOf(failedAuths++, 3))
            logger.error("[ApiAuth] Auth failed (${response.status}): $error, retrying in $minutes minutes")
            later(minutes * 60 * 1000L)
        }
        failedAuths = 0

        val tokenResponse = decode<TokenResponse>(response.bodyAsText()).also { tokenInfo = it }
        val refreshAtMillis = (tokenResponse.expiresAt - tokenResponse.issuedAt) - 5 * 60 * 1000

        logger.info("[ApiAuth] Successfully authenticated, refreshing in ${refreshAtMillis / 1000}s")
        later(refreshAtMillis)
    } catch (e: Exception) {
        logger.error("[ApiAuth] Unexpected error during auth, retrying in 15 minutes", e)
        later(15 * 60 * 1000L)
    }

    private suspend fun getProfileKeyPair(): ProfileKeyPair? = withContext(Dispatchers.IO) {
        val profileKeyManager = (mc as IMinecraft).keyPair
        val playerKeypairOpt = profileKeyManager.prepareKeyPair().await()

        if (playerKeypairOpt.isPresent) {
            val data = playerKeypairOpt.get().publicKey().data()
            if (! data.hasExpired()) return@withContext playerKeypairOpt.get()

            logger.warn("[ApiAuth] Vanilla key pair present but expired, falling back to direct Mojang fetch")
        }
        else logger.warn("[ApiAuth] Vanilla returned no key pair, falling back to direct Mojang fetch")

        return@withContext (profileKeyManager as? IAccountProfileKeyPairManager)?.fetchKeyPair()?.getOrNull()
    }

    private fun signRandomData(privateKey: PrivateKey): SignedData? {
        return try {
            val sig = Signature.getInstance("SHA256withRSA")
            val uuid = UUID.randomUUID()
            val buf = ByteBuffer.allocate(16)
                .putLong(uuid.mostSignificantBits)
                .putLong(uuid.leastSignificantBits)

            sig.initSign(privateKey)
            sig.update(buf.array())
            val signed = sig.sign()

            SignedData(Base64.encode(buf.array()), Base64.encode(signed))
        } catch (e: Exception) {
            logger.error("[ApiAuth] Failed to sign random data", e)
            null
        }
    }

    private data class TokenRequest(val keyPair: KeyPairInfo, val signedData: SignedData, val mod: String, val minecraftVersion: String, val modVersion: String)
    private data class KeyPairInfo(val uuid: String, val publicKey: String, val publicKeySignature: String, val expiresAt: Long)
    private data class SignedData(val original: String, val signed: String)
    private data class TokenResponse(val token: String, val issuedAt: Long, val expiresAt: Long)
}