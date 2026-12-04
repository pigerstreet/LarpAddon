import com.github.noamm9.features.impl.floor7.terminals.ClickWindow
import kotlin.test.*

class ClickWindowTest {
    @Test
    fun `sixth click inside the window is blocked`() {
        val w = ClickWindow()
        repeat(5) {
            assertFalse(w.full(0))
            w.sent(0)
        }
        assertTrue(w.full(0))
    }

    @Test
    fun `unanswered clicks expire so the limit fails open`() {
        val w = ClickWindow()
        repeat(5) { w.sent(0) }
        assertTrue(w.full(2))
        assertFalse(w.full(3))
    }

    @Test
    fun `plinged clicks count for 10 ticks`() {
        val w = ClickWindow()
        repeat(5) { w.sent(0) }
        repeat(5) { w.pling(1) }
        assertTrue(w.full(5))
        assertFalse(w.full(11))
    }
}
