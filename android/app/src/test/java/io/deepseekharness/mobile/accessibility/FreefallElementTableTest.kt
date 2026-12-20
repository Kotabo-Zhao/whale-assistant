package io.deepseekharness.mobile.accessibility

import io.deepseekharness.mobile.accessibility.FreefallProtocol.Window
import io.deepseekharness.mobile.accessibility.WhaleUiTreeCompactor.CompactElement
import org.junit.Assert.*
import org.junit.Test

class FreefallElementTableTest {
    private val initial = Window("reader.app", 7)
    private val target = CompactElement(1, "Hint", "", "Layout", true, false, false, 70, 70, 40, 40, 100, 100)
    private val table = FreefallElementTable(initial, 1080, 2340, 25, listOf(target))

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
