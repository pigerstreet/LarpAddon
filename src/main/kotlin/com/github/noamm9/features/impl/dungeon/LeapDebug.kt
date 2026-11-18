package com.github.noamm9.features.impl.dungeon

import com.github.noamm9.features.impl.dungeon.leapmenu.LeapMenu
import net.fabricmc.loader.api.FabricLoader
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/**
 * fork: a timeline of what the leap menu does (config/leap-debug.log in the game folder), for tracking down a menu that opens
 * twice. One line per event; a use-item packet carries the mods and methods that sent it. Switched by the Leap Debug setting.
 * The file is deleted and started again when it passes 300 KB.
 */
object LeapDebug {
    private val file by lazy { FabricLoader.getInstance().gameDir.resolve("config").resolve("leap-debug.log") }

    inline fun log(msg: () -> String?) {
        if (! LeapMenu.debugLog.value) return
        msg()?.let(::write)
    }

    @JvmStatic fun write(line: String) {
        runCatching {
            if (Files.exists(file) && Files.size(file) > 300_000) Files.delete(file)
            Files.writeString(file, "[${System.currentTimeMillis() % 1_000_000}] $line\n", StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        }
    }

    /** Who is on the stack: the first few frames that are not the JDK, Kotlin or this class. */
    fun who(): String = Throwable().stackTrace.asSequence()
        .filter { f -> f.className.let { ! it.startsWith("java.") && ! it.startsWith("jdk.") && ! it.startsWith("kotlin") && ! it.contains("LeapDebug") } }
        .take(9).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" }
}
