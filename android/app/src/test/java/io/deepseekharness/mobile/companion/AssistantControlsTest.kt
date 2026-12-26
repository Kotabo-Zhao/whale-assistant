package io.deepseekharness.mobile.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantControlsTest {
    @Test fun oneTapNamesOnlyMatchTheirExactState() {
        for ((key, preset) in AssistantControls.presets) {
            val flags = AssistantControls.summarize(preset.tools, List(5) { preset.memory }, List(6) { preset.proactive })
            assertEquals(key, AssistantControls.matching(flags))
            assertEquals(preset, flags)
        }
        assertNull(AssistantControls.matching(AssistantControls.Flags(false, true, false)))
        assertNull(AssistantControls.matching(AssistantControls.Flags(true, false, true)))
    }

    @Test fun combinationsFromAnOlderInstallCanNeverMasqueradeAsFullyOnOrOff() {
        for (mask in 0 until 2048) {
            val bits = List(11) { (mask and (1 shl it)) != 0 }
            val memory = bits.take(5)
            val proactive = bits.drop(5)
            val flags = AssistantControls.summarize(true, memory, proactive)
            assertEquals(memory.contains(true), flags.memory)
            assertEquals(proactive.contains(true), flags.proactive)
            if (memory.toSet().size > 1 || proactive.toSet().size > 1) {
                assertTrue(flags.partialMemory || flags.partialProactive)
                assertNull(AssistantControls.matching(flags))
            }
        }
    }
}
