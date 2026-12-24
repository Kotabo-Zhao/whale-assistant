package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window
import io.deepseekharness.mobile.accessibility.WhaleUiTreeCompactor.CompactElement
import org.junit.Assert.*
import org.junit.Test

class FreefallElementTableTest {
    private val initial = Window("reader.app", 7)
    private val target = CompactElement(1, "Hint", "", "Layout", true, false, false, 70, 70, 40, 40, 100, 100)
    private val table = FreefallElementTable(initial, 1080, 2340, 25, listOf(target))

    @Test fun onlyAnUnambiguousUnchangedControlMayFollowPassiveRenumbering() {
        val banner = target.copy(label = "Updated", clickable = false)
        val live = target.copy(ref = 2)
        fun find(vararg rows: CompactElement) = table.resolve(1, initial, 1080, 2340, 42, rows.toList())
        assertEquals(live, find(banner, live))
        assertNull(find(banner, live, live.copy(ref = 3)))
        assertNull(find(banner.copy(label = "Hint"), live))
        assertNull(find(banner, live.copy(left = 12)))
        assertNull(find(banner, live.copy(viewId = "unrelated")))
        assertNull(find(banner, live, live.copy(ref = 3, label = "Search")))
        assertNull(table.resolve(1, initial, 1080, 2340, 42, listOf(banner,live), false))
        for (item in listOf(target.copy(editable = true),target.copy(label = "发送"),target.copy(label = "立即支付"))) {
            val unsafe = FreefallElementTable(initial,1080,2340,25,listOf(item))
            assertNull(unsafe.resolve(1,initial,1080,2340,42,listOf(banner,item.copy(ref = 2))))
        }
    }

    @Test fun invalidateOnWindowRotationExpiryOrReassignment() {
        fun read(element: CompactElement = target, window: Window = initial, at: Long = 42, width: Int = 1080) =
            table.resolve(1, window, width, 2340, at, listOf(element))
        assertEquals(target, read())
        assertNull(read(window = initial.copy(id = 9)))
        assertNull(read(window = initial.copy(app = "other.app")))
        assertNull(read(window = initial.copy(display = 2)))
        assertNull(read(width = 2400))
        assertNull(read(at = 15_026))
        assertNull(read(at = 10))
        assertNull(read(target.copy(label = "Send")))
        assertNull(read(target.copy(clickable = false)))
        assertNull(read(target.copy(left = 12)))
        assertNull(read(target.copy(ref = 2)))
    }
}
