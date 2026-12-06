package com.github.noamm9.features.impl.floor7.terminals

import com.github.noamm9.utils.dungeons.DungeonListener
import com.github.noamm9.utils.dungeons.enums.DungeonClass

/// fork: the P3 terminal roles, ported from Engineer Client's terminal role table. Drawing only: the role's next
/// not-done terminal feeds TerminalESP's tracer. EC's melody-stack detection is not here; this is the order alone.

fun interface TermDone {
    fun done(n: Int): Boolean
}

data class TermRule(val stack: String, val ifMelody: Int)

data class SectionRole(val terminals: List<Int>, val tasks: String, val rules: List<TermRule>) {
    // role's terminals in its order; out of order = role played wrong
    fun next(done: TermDone): Int? {
        for (i in terminals.indices) if (! done.done(terminals[i])) return terminals[i]
        return null
    }
}

class RoleSet(val name: String, val roles: Map<DungeonClass, List<SectionRole>>) {
    fun role(clazz: DungeonClass, section: Int): SectionRole? = roles[clazz]?.getOrNull(section - 1)

    override fun toString() = name
}

object TermRoles {
    /// the class a role is read as; Auto asks the tab list
    enum class TermClass(val clazz: DungeonClass?) {
        Auto(null),
        Archer(DungeonClass.Archer),
        Tank(DungeonClass.Tank),
        Berserk(DungeonClass.Berserk),
        Healer(DungeonClass.Healer),
        Mage(DungeonClass.Mage)
    }

    /// the Tracer Class dropdown's options, in TermClass order
    val names = TermClass.entries.map { it.name }

    /// the role the [index] class plays in [section]; Auto uses the player's own class. null when the class is unknown.
    fun role(index: Int, section: Int): SectionRole? {
        val clazz = TermClass.entries.getOrNull(index)?.clazz ?: myClass() ?: return null
        return PF.role(clazz, section)
    }

    private fun myClass() = DungeonListener.thePlayer?.clazz?.takeUnless { it == DungeonClass.Empty }

    private val CLASSES = mapOf(
        "arch" to DungeonClass.Archer, "archer" to DungeonClass.Archer,
        "tank" to DungeonClass.Tank,
        "bers" to DungeonClass.Berserk, "berserk" to DungeonClass.Berserk, "berserker" to DungeonClass.Berserk,
        "heal" to DungeonClass.Healer, "healer" to DungeonClass.Healer,
        "mage" to DungeonClass.Mage,
    )
    private val NOTE = Regex("""\(([^)]*)\)""")
    private val RULE = Regex("""(?i)stack\s+(\S+)\s+if\s+(\d)\s+is\s+melody""")

    private fun terminalsIn(section: Int) = if (section == 2) 5 else 4

    private fun parse(name: String, text: String): RoleSet {
        val roles = LinkedHashMap<DungeonClass, List<SectionRole>>()
        for (line in text.lines()) {
            val colon = line.indexOf(':')
            if (colon < 0) continue
            val clazz = CLASSES[line.substring(0, colon).trim().lowercase()] ?: continue
            roles[clazz] = line.substring(colon + 1).split('/').mapIndexed { i, part -> section(i + 1, part) }
        }
        return RoleSet(name, roles)
    }

    private fun section(n: Int, part: String): SectionRole {
        val max = terminalsIn(n)
        val rules = NOTE.findAll(part).flatMap { RULE.findAll(it.groupValues[1]) }
            .map { TermRule(it.groupValues[1], it.groupValues[2].toInt()) }
            .filter { it.ifMelody in 1..max }.toList()
        val tasks = NOTE.replace(part, "").trim().replace(Regex("""\s+"""), " ")
        val terminals = tasks.split(' ').filter { t -> t.isNotEmpty() && t.all(Char::isDigit) }
            .flatMap { t -> t.map { it.digitToInt() } }.filter { it in 1..max }
        return SectionRole(terminals, tasks, rules)
    }

    /// the PF role table: the party finder's roles, the only role set EC ships
    private val PF: RoleSet = parse(
        "pf",
        """
        Arch: 43 / 4 rl / 4 bl / 2 (no stack responsibilities)
        Tank: 21 / ll ee3 / 1 (stack bl if 4 is melody) / 1
        Bers: i4 / 53 (stack rl if 4 is melody) / 3 dev / 3 bl
        Heal: ss / 1 (stack 3 if 5 is melody, stack rl if 4 is melody) / 2 dev / 4 bl
        Mage: bl ee2 / 2 / core / recore
        """,
    )
}
