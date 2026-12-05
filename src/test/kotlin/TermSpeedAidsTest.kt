import com.github.noamm9.features.impl.floor7.terminals.TermSpeedAids
import kotlin.test.*

class TermSpeedAidsTest {
    @Test
    fun `digits are dark on bright fills and white on dark ones`() {
        for (fill in listOf(0xFFFFFF33, 0xFF00BB99, 0xFF9966FF, 0xFFFFEE33, 0xFF22E5FF, 0xFF4D88FF)) assertTrue(TermSpeedAids.darkReadsBetter(fill.toInt()), "dark on $fill")
        for (fill in listOf(0xFF0000DD, 0xFF222222)) assertFalse(TermSpeedAids.darkReadsBetter(fill.toInt()), "white on $fill")
    }

    @Test
    fun `computePath keeps order when ordered and walks nearest neighbours when not`() {
        assertContentEquals(intArrayOf(11, 25, 13), TermSpeedAids.computePath(listOf(11, 25, 13, 30), ordered = true, anchorSlot = 30, maxLen = 3))
        // slot 11 (r1,c2) -> 12 (r1,c3) -> 13 (r1,c4); the far slot 34 is skipped
        assertContentEquals(intArrayOf(11, 12, 13), TermSpeedAids.computePath(listOf(34, 13, 12, 11), ordered = false, anchorSlot = 11, maxLen = 3))
        // an anchor that is not a target starts at the nearest one; no anchor starts nearest the grid centre (22)
        assertContentEquals(intArrayOf(34, 33), TermSpeedAids.computePath(listOf(33, 34, 11), ordered = false, anchorSlot = 43, maxLen = 2))
        assertContentEquals(intArrayOf(21, 11), TermSpeedAids.computePath(listOf(11, 21), ordered = false, anchorSlot = -1, maxLen = 3))
        assertEquals(0, TermSpeedAids.computePath(emptyList(), ordered = false, anchorSlot = 5).size)
    }

    @Test
    fun `primaryTarget never fights a hovered valid slot`() {
        assertEquals(34, TermSpeedAids.primaryTarget(listOf(11, 12, 34), ordered = false, hoveredSlot = 34, lastClicked = 11))
        assertEquals(11, TermSpeedAids.primaryTarget(listOf(11, 12, 34), ordered = true, hoveredSlot = 34, lastClicked = 11))
        assertEquals(-1, TermSpeedAids.primaryTarget(emptyList(), ordered = false, hoveredSlot = 1, lastClicked = 1))
    }

    @Test
    fun `melodyStepsUntilAligned handles direct approach and wall bounces`() {
        assertEquals(0, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 3, direction = 1, targetCol = 3))
        assertEquals(1, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 2, direction = 1, targetCol = 3))
        assertEquals(2, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 1, direction = 1, targetCol = 3))
        assertEquals(3, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 4, direction = 1, targetCol = 3)) // 4 -> 5 -> 4 -> 3
        assertEquals(7, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 2, direction = 1, targetCol = 1)) // 2..5, back to 1
        assertEquals(-1, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 0, direction = 1, targetCol = 3))
        assertEquals(1, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 5, direction = 1, targetCol = 4)) // just arrived at the wall: heads back
        assertEquals(1, TermSpeedAids.melodyStepsUntilAligned(pointerCol = 1, direction = -1, targetCol = 2))
    }

    @Test
    fun `risingPitch climbs and peaks at one click left`() {
        val first = TermSpeedAids.risingPitch(remainingAfterClick = 9, totalClicks = 10)
        val mid = TermSpeedAids.risingPitch(remainingAfterClick = 5, totalClicks = 10)
        assertTrue(mid > first)
        assertEquals(1.9f, TermSpeedAids.risingPitch(remainingAfterClick = 1, totalClicks = 10))
    }

    @Test
    fun `dimRgba lowers brightness and keeps some opacity`() {
        val dimmed = TermSpeedAids.dimRgba(0xFF00FF00.toInt())
        assertTrue(((dimmed ushr 24) and 0xFF) in 150..200)
        assertTrue(((dimmed ushr 8) and 0xFF) in 100..130)
    }
}
