package com.github.noamm9.features.impl.floor7.terminals

/**
 * fork: ported from engineerClient's terminal handler (`TerminalHandler.kt`, its `Pending`/`answer` model).
 *
 * A click stays in flight until the server shows a change on its slot. A change answers that click and every click
 * older than it (Hypixel processes terminal clicks in order and drops the ones it refuses, so anything older that is
 * still waiting was dropped). A click nothing answers inside the window is undone and the solver offers it again.
 *
 * LarpAddon used to forget every in-flight click after one fixed poll, which re-offered clicks the server had already
 * taken - that is the duplicate-click / "clicked it twice" class this replaces.
 */
object TerminalClicks {
    private class Pending(val click: TerminalClick, val at: Long, val seq: Int)

    private const val MAX_PENDING = 16
    private const val MIN_TIMEOUT_MS = 250L
    private const val MAX_TIMEOUT_MS = 1_000L

    private val pending = ArrayList<Pending>()
    private var seq = 0

    fun add(click: TerminalClick) {
        if (pending.size >= MAX_PENDING) pending.removeAt(0)
        pending.add(Pending(click, System.nanoTime(), seq ++))
    }

    /** [slot] changed: the clicks that are settled now (that slot's, and every older one, which must have been dropped). */
    fun answered(slot: Int): List<TerminalClick> {
        val mine = pending.filter { it.click.slotId == slot }
        if (mine.isEmpty()) return emptyList()
        val answeredSeq = mine.maxOf { it.seq }
        val done = pending.filter { it.seq <= answeredSeq }.map { it.click }
        pending.removeAll { it.seq <= answeredSeq }
        return done
    }

    /** Clicks nothing answered in time; the caller re-solves so they are offered again. */
    fun expired(timeoutMs: Long): List<TerminalClick> {
        if (pending.isEmpty()) return emptyList()
        val now = System.nanoTime()
        val window = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS) * 1_000_000L
        val done = pending.filter { now - it.at > window }.map { it.click }
        pending.removeAll { now - it.at > window }
        return done
    }

    fun clear() {
        pending.clear()
        seq = 0
    }
}
