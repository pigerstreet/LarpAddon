package com.github.noamm9.features.impl.floor7.terminals

/**
 * fork: ported from engineerClient's terminal handler (`TerminalHandler.kt`, its `Pending`/`answer` model).
 *
 * A click stays in flight until the server shows a change on its slot. A change answers that click and every click
 * older than it (Hypixel processes terminal clicks in order and drops the ones it refuses, so anything older that is
 * still waiting was dropped). A click nothing answers within [UNANSWERED_TICKS] server ticks is undone and the solver
 * offers it again. Time is counted in server ticks ([tick]), not wall-clock, so a stalled connection does not expire it.
 *
 * LarpAddon used to forget every in-flight click after one fixed poll, which re-offered clicks the server had already
 * taken - that is the duplicate-click / "clicked it twice" class this replaces.
 */
object TerminalClicks {
    private class Pending(val click: TerminalClick, val at: Int, val seq: Int)

    private const val MAX_PENDING = 16
    const val UNANSWERED_TICKS = 40

    private val pending = ArrayList<Pending>()
    private var seq = 0
    private var now = 0

    /** One server tick passed. */
    fun tick() {
        now ++
    }

    fun add(click: TerminalClick) {
        if (pending.size >= MAX_PENDING) pending.removeAt(0)
        pending.add(Pending(click, now, seq ++))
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
    fun expired(): List<TerminalClick> {
        val done = pending.filter { now - it.at > UNANSWERED_TICKS }.map { it.click }
        pending.removeAll { now - it.at > UNANSWERED_TICKS }
        return done
    }

    fun clear() {
        pending.clear()
        seq = 0
        now = 0
    }
}
