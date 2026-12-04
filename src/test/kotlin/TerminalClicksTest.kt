import com.github.noamm9.features.impl.floor7.terminals.TerminalClick
import com.github.noamm9.features.impl.floor7.terminals.TerminalClicks
import kotlin.test.*

class TerminalClicksTest {
    @BeforeTest
    fun reset() = TerminalClicks.clear()

    private fun ticks(n: Int) = repeat(n) { TerminalClicks.tick() }

    @Test
    fun `unanswered click survives 40 ticks and expires on the 41st`() {
        TerminalClicks.add(TerminalClick(10))
        ticks(TerminalClicks.UNANSWERED_TICKS)
        assertTrue(TerminalClicks.expired().isEmpty())
        ticks(1)
        assertEquals(listOf(10), TerminalClicks.expired().map { it.slotId })
        assertTrue(TerminalClicks.expired().isEmpty())
    }

    @Test
    fun `answer settles only clicks on that slot and passes older ones`() {
        TerminalClicks.add(TerminalClick(10))
        TerminalClicks.add(TerminalClick(20))
        assertEquals(listOf(20), TerminalClicks.answered(20).map { it.slotId })
        assertTrue(TerminalClicks.expired().isEmpty())
        ticks(TerminalClicks.PASSED_TICKS)
        assertTrue(TerminalClicks.expired().isEmpty())
        ticks(1)
        assertEquals(listOf(10), TerminalClicks.expired().map { it.slotId })
    }

    @Test
    fun `passed click answered inside its grace is not re-offered`() {
        TerminalClicks.add(TerminalClick(10))
        TerminalClicks.add(TerminalClick(20))
        TerminalClicks.answered(20)
        ticks(1)
        assertEquals(listOf(10), TerminalClicks.answered(10).map { it.slotId })
        ticks(5)
        assertTrue(TerminalClicks.expired().isEmpty())
    }
}
