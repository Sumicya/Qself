// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TabWidthTest {
    @Test fun visibleTabsShareOneMeasurementPass() {
        val positions = BadgePositions<Int>()
        val widths = listOf(0, 180, 120, 90)
        widths.forEachIndexed { badge, width -> positions.measure(badge, 0f, 0f, width) }
        val visited = mutableSetOf<Int>()
        val measured = positions.uniformTabWidth(1f) {
            assertTrue(visited.add(it), "重复读取角标 $it")
            it != 1
        }
        assertEquals(widths.indices.toSet(), visited)
        assertEquals(kernelTabWidth(1f, 120), measured)
    }

    @Test fun emptyAndHiddenStripsUseBaseWidth() {
        val base = kernelTabWidth(2f, 0)
        val positions = BadgePositions<Int>()
        assertEquals(base, positions.uniformTabWidth(2f) { error("空栏没有页签") })
        repeat(4) { positions.measure(it, 0f, 0f, 300) }
        assertEquals(base, positions.uniformTabWidth(2f) { false })
        assertEquals(300, positions.uniformTabWidth(2f) { true })
    }

    @Test fun remeasurePreservesOriginalPositionUntilUnbound() {
        val positions = BadgePositions<Any>()
        val badge = Any()
        val original = positions.measure(badge, 7f, -2f, 180)
        assertSame(original, positions.measure(badge, 13f, -9f, 98))
        assertEquals(98, positions.uniformTabWidth(1f) { true })
        assertSame(original, positions.remove(badge))
        assertEquals(7f, original.x)
        assertEquals(-2f, original.y)
        assertNull(positions.remove(badge))
        assertEquals(kernelTabWidth(1f, 0), positions.uniformTabWidth(1f) { true })
        assertEquals(13f, positions.measure(badge, 13f, 0f, 110).x)
    }

    @Test fun removingOneBadgeOrRestoringOneBarLeavesOtherViewsAlone() {
        val first = BadgePositions<Any>()
        val other = BadgePositions<Any>()
        val a = Any()
        val b = Any()
        first.measure(a, 0f, 0f, 200)
        first.measure(b, 5f, 3f, 100)
        first.remove(a)
        other.measure(a, 12f, 2f, 170)
        assertEquals(100, first.uniformTabWidth(1f) { true })
        val restored = mutableListOf<Any>()
        assertTrue(first.clear { badge, position ->
            restored += badge
            assertEquals(5f, position.x)
        })
        assertEquals(listOf(b), restored)
        assertFalse(first.clear { _, _ -> error("重复恢复") })
        assertTrue(a in other)
        assertEquals(170, other.uniformTabWidth(1f) { true })
    }
}
