import com.github.noamm9.features.impl.floor7.terminals.sim.MelodySim
import com.github.noamm9.features.impl.floor7.terminals.sim.NumbersSim
import kotlin.test.*

class SimWorstRngTest {
    @Test
    fun `numbers worst order is a permutation for every mirror`() {
        for (fx in listOf(false, true)) for (fy in listOf(false, true))
            assertEquals((1..10).toSet(), NumbersSim.worstOrder(fx, fy).toSet())
    }

    @Test
    fun `melody worst target is never the current column`() {
        for (at in 1..5) for (dir in listOf(-1, 1)) assertNotEquals(at, MelodySim.worstTarget(at, dir))
        assertEquals(5, MelodySim.worstTarget(1, 1))
        assertEquals(1, MelodySim.worstTarget(2, 1))
    }
}
