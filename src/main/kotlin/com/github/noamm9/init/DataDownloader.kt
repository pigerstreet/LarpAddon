package com.github.noamm9.init

import com.github.noamm9.utils.GsonUtils
import org.slf4j.LoggerFactory
import java.io.*
import java.net.URI
import java.nio.file.*
import java.util.zip.*
import javax.net.ssl.HttpsURLConnection
import kotlin.io.path.*

object DataDownloader {
    private const val DOWNLOAD_URL = "https://api.noamm.org/na/data/download"
    private const val HASH_URL = "https://api.noamm.org/na/data/version"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 20_000
    private val LOGGER = LoggerFactory.getLogger("@MOD_NAME@-${this.javaClass.simpleName}")

    val modDataPath = File("config/@MOD_NAME@/data").toPath().also {
        if (! it.exists()) it.createDirectories()
    }

    @JvmStatic
    fun downloadData() {
        runCatching {
        val versionFile = modDataPath.resolve("version.txt")

        LOGGER.info("Checking for remote data updates...")

        val connection = URI.create(HASH_URL).toURL().openConnection() as HttpsURLConnection
        connection.setRequestProperty("User-Agent", LOGGER.name)
        // fork: HttpsURLConnection defaults to an infinite timeout, and this runs on a thread of its own before the game
        // window is up; a stalled DNS/TLS/read parked that thread for the life of the process
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS

        // fork: trimmed on both sides. The endpoint sends a trailing newline, the local file is written back with it and
        // read back trimmed, so the comparison never matched and the whole data zip was downloaded on every launch
        val remoteHash = connection.inputStream.bufferedReader().use(BufferedReader::readText).trim()
        val localHash = if (versionFile.exists()) versionFile.readText().trim() else null

        if (remoteHash != localHash || ! modDataPath.exists()) {
            LOGGER.info("Update required. Remote: $remoteHash, Local: ${localHash ?: "None"}")
            update(versionFile, remoteHash)
        }
        else LOGGER.info("Data is up-to-date (Version: $localHash).")
    }.onFailure {
        // fork: an uncaught throw here killed the download thread and left every consumer's object initialiser to fail
        LOGGER.warn("Could not check for data updates: ${it.message}")
    }
    }

    private fun update(versionFile: Path, newHash: String) = runCatching {
        val tempZipFile = Files.createTempFile("data-download-", ".zip")
        val connection = URI.create(DOWNLOAD_URL).toURL().openConnection() as HttpsURLConnection
        connection.setRequestProperty("User-Agent", LOGGER.name)
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS

        connection.inputStream.use { input ->
            Files.copy(input, tempZipFile, StandardCopyOption.REPLACE_EXISTING)
        }

        // fork: unzip into a staging directory and only then swap. The old code deleted the working data set first, so a
        // truncated or corrupt zip (a proxy cutting the body short does not raise) left the user with a half-written
        // data directory and no way back until the next successful download
        val staging = modDataPath.parent.resolve("data-staging")
        staging.toFile().deleteRecursively()
        staging.createDirectories()

        unzip(tempZipFile, staging)

        if (modDataPath.exists()) modDataPath.toFile().deleteRecursively()
        Files.move(staging, modDataPath)

        versionFile.writeText(newHash)
        tempZipFile.deleteIfExists()

        LOGGER.info("Data update successful.")
    }.onFailure {
        LOGGER.error("Error while updating @MOD_NAME@-data", it)
    }

    private fun unzip(zipFilePath: Path, targetDir: Path) = ZipInputStream(zipFilePath.inputStream()).use { zis ->
        val root = targetDir.toAbsolutePath().normalize()
        var rootDirName: String? = null

        while (true) {
            val entry = zis.nextEntry ?: break

            if (rootDirName == null) rootDirName = entry.name.substringBefore('/') + "/"

            val entryName = entry.name.removePrefix(rootDirName).ifEmpty { continue }
            val targetPath = root.resolve(entryName).normalize()

            if (! targetPath.startsWith(root)) throw IOException("Blocked path traversal entry: ${entry.name}")

            if (entry.isDirectory) targetPath.createDirectories()
            else {
                targetPath.parent?.createDirectories()
                Files.copy(zis, targetPath, StandardCopyOption.REPLACE_EXISTING)
            }

            zis.closeEntry()
        }
    }

    /**
     * fork: null means "no usable data", not a crash. The file only exists after a successful download, and the first
     * launch can happen with the API unreachable - the old signature threw `FileNotFoundException` inside object
     * initialisers (`ScanUtils`, the solvers, `ChatFeatures`), which escaped as `ExceptionInInitializerError` and took
     * the game down on the first use of any consumer. Callers now fall back to their empty data set.
     */
    @PublishedApi
    internal fun readDataFile(fileName: String): String? = runCatching {
        modDataPath.resolve(fileName).readText()
    }.onFailure {
        LOGGER.warn("Data file $fileName is not usable (${it.message}); continuing without it")
    }.getOrNull()

    inline fun <reified T: Any> loadJson(fileName: String): T? =
        readDataFile(fileName)?.let { runCatching { GsonUtils.decode<T>(it) }.getOrNull() }
}