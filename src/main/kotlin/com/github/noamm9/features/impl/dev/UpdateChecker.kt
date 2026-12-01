package com.github.noamm9.features.impl.dev

import com.github.noamm9.NoammAddons.MOD_NAME
import com.github.noamm9.NoammAddons.MOD_VERSION
import com.github.noamm9.NoammAddons.logger
import com.github.noamm9.compat.openUri
import com.github.noamm9.config.types.ButtonSetting
import com.github.noamm9.config.types.DropdownSetting
import com.github.noamm9.features.Feature
import com.github.noamm9.ui.notification.NotificationManager
import com.github.noamm9.utils.ThreadUtils
import com.github.noamm9.utils.network.WebUtils
import kotlinx.serialization.Serializable
import java.net.URI
import java.util.*
import kotlin.time.Instant

object UpdateChecker: Feature(
    "Checks GitHub for new releases or Action builds of the mod.\n&c&lDOES NOT AUTO UPDATE",
    toggled = true,
) {
    val source by DropdownSetting("Update Source", 0, listOf("Releases", "Action Builds")).withDescription("Releases checks the latest published GitHub release. Action Builds checks the latest successful CI build.")
    val check by ButtonSetting("Check For Updates") { ThreadUtils.async { runCheck(true) } }.withDescription("Manually checks using the source selected above.")
    val openPage by ButtonSetting("Open Latest Build/Release") { openPage() }.withDescription("Opens the latest release or Actions run page in your browser.")

    private const val RELEASE_URL = "https://api.noamm.org/na/data/release"
    private const val ACTION_URL = "https://api.noamm.org/na/data/action"
    private val title = "$MOD_NAME $name"
    private var page: String? = null

    /// fork: nothing here runs on its own any more. Upstream ran a bare hourly `ThreadUtils.loop` that called
    /// `runCheck()` with no regard for either `enabled` or a setting, and a startup check a few seconds after the
    /// game loaded; the hourly loop is gone, and so is the startup one and its `Check On Startup` toggle. This fork is
    /// built from a newer base than the release the API reports, so an automatic check could only ever claim a new
    /// version that is not this build. `Check For Updates` is the single entry point now, and it only runs if clicked.
    /// Upstream's multiversion line made the hourly loop unconditional again and added a `Disabled` toggle whose only
    /// effect is to hide the notification - the fetch still runs. Both stay out.

    suspend fun runCheck(manual: Boolean = false) = runCatching {
        logger.info("Checking for updates...")
        if (source.value == 0) checkReleases(manual) else checkActionBuilds(manual)

    }.onFailure {
        logger.error("UpdateChecker: failed to check for updates", it)
        if (manual) NotificationManager.push(title, "Failed to check for updates, see logs.")
    }

    private suspend fun checkReleases(manual: Boolean) {
        val release = WebUtils.getAs<Release>(RELEASE_URL).getOrThrow()
        val releaseMillis = Instant.parse(release.created_at).toEpochMilliseconds()
        val remoteVersion = release.tag_name
        page = release.html_url

        when {
            (BuildInfo.isCiBuild && releaseMillis > BuildInfo.builtAt) || isNewerVersion(remoteVersion, MOD_VERSION) -> {
                val suffix = if (BuildInfo.isCiBuild) " (old action build)" else ""
                NotificationManager.push(
                    title,
                    "NoammAddons $remoteVersion is out, you're on $MOD_VERSION.$suffix",
                    6000L
                )
            }

            manual -> NotificationManager.push(title, "You're already up to date ($MOD_VERSION).")
        }
    }

    private suspend fun checkActionBuilds(manual: Boolean) {
        val latest = WebUtils.getAs<Action>(ACTION_URL).getOrThrow().workflow_runs.firstOrNull() ?: return
        val latestMillis = Instant.parse(latest.created_at).toEpochMilliseconds()
        page = latest.html_url

        if (latestMillis > BuildInfo.builtAt) NotificationManager.push(title, "A new Action build (${latest.head_sha.take(7)}).", 6000L)
        else if (manual) NotificationManager.push(title, "You're already running the latest Action build.")
    }


    private fun isNewerVersion(remote: String, local: String): Boolean {
        // fork: a tag like "v1.3.7" or "1.3.7-beta" threw NumberFormatException out of here, and the single catch-all
        // in runCheck reported a successful check as "failed to check for updates"
        fun parts(v: String) = v.trim().removePrefix("v").split(".").map { it.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        val r = parts(remote)
        val l = parts(local)

        for (i in 0 until maxOf(r.size, l.size)) {
            val rv = r.getOrNull(i) ?: 0
            val lv = l.getOrNull(i) ?: 0
            if (rv != lv) return rv > lv
        }

        return false
    }

    private fun openPage() {
        val repo = "Noamm9/NoammAddons"
        val releases = "https://github.com/$repo/releases/latest"
        val actions = "https://github.com/$repo/actions"
        val fallback = URI(if (source.value == 0) releases else actions)
        // fork: `page` comes straight from the API response; only an http(s) github.com page is ever opened, so a
        // compromised or misconfigured relay cannot hand the button a file:/custom-scheme URI
        val uri = runCatching { URI(page ?: fallback.toString()) }.getOrNull()
            ?.takeIf { it.scheme in setOf("http", "https") && it.host in setOf("github.com", "www.github.com") }
            ?: fallback
        openUri(uri)
    }

    @Serializable private data class Release(val tag_name: String, val html_url: String, val created_at: String)
    @Serializable private data class Action(val workflow_runs: List<Run>)
    @Serializable private data class Run(val head_sha: String, val html_url: String, val created_at: String)

    object BuildInfo {
        val isCiBuild: Boolean
        val builtAt: Long

        init {
            val props = Properties()
            BuildInfo::class.java.classLoader.getResourceAsStream("build-info.properties")?.use(props::load)
            isCiBuild = props.getProperty("ci")?.toBoolean() ?: false
            builtAt = if (isCiBuild) props.getProperty("built_at")?.toLongOrNull() ?: 0L else 0L
        }
    }
}
