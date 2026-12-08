package com.wangzan101.mika.capsule

import androidx.compose.ui.unit.IntOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CapsuleShortcutLayoutTest {
    private val area = DockArea(360, 0, 24, 360, 720, 0, 360)

    @Test fun mirrorsOnEitherEdgeAtTheTopAndBottom() {
        for (y in listOf(48, 360, 696)) {
            val left = requireNotNull(CapsuleShortcutLayout.fit(area, IntOffset(36, y), DockSide.Left, 4, 1f))
            val right = requireNotNull(CapsuleShortcutLayout.fit(area, IntOffset(324, y), DockSide.Right, 4, 1f))
            assertTrue(left.bounds.top >= area.top && left.bounds.bottom <= area.bottom)
            assertEquals(360 - left.bounds.right, right.bounds.left)
            assertEquals(left.bounds.width, right.bounds.width)
            assertEquals(left.spots.map { it.y }, right.spots.map { it.y })
            assertEquals(left.spots.map { left.bounds.width - it.x }, right.spots.map { it.x })
            assertTrue(left.spots.zipWithNext().all { (a, b) -> b.y - a.y >= 48 })
        }
    }

    @Test fun shortWindowFallsBackToCard() {
        assertNull(CapsuleShortcutLayout.fit(area.copy(bottom = 170), IntOffset(36, 95), DockSide.Left, 4, 1f))
    }

    @Test fun urgentItemsSkipTheFan() {
        assertTrue(listOf(CapsuleKind.NeedAnswer, CapsuleKind.NeedConfirm, CapsuleKind.NeedTakeover, CapsuleKind.NeedStep)
            .all { it.opensDirectly })
        assertTrue(listOf(CapsuleKind.Idle, CapsuleKind.Running, CapsuleKind.Done).none { it.opensDirectly })
    }
}
