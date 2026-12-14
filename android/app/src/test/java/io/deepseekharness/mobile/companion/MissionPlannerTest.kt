package io.deepseekharness.mobile.companion

import org.junit.Assert.*
import org.junit.Test

class MissionPlannerTest {
    private val valid = """{"steps":[{"id":"C","task":"combine","dependsOn":["B"]},{"id":"A","task":"extra","dependsOn":[]},{"id":"B","task":"base","dependsOn":[]}]}"""

    @Test fun stableSortAndDirectInputsOnly() {
        val fence = "`".repeat(3)
        val steps = MissionPlanner.parse("${fence}json\n$valid\n$fence")
        assertEquals(listOf("A", "B", "C"), steps.map { it.id })
        val prompt = MissionPlanner.stepPrompt("goal", "facts", steps.last(), mapOf("A" to "unrelated", "B" to "needed"))
        assertTrue(prompt.contains("needed"))
        assertFalse(prompt.contains("unrelated"))
    }

    @Test fun rejectsInvalidPlans() {
        for (raw in listOf("", "{}", valid + " tail", valid.replace("B\"]", "Z\"]"),
            valid.replace("\"id\":\"C\"", "\"id\":\"B\""),
            valid.replace("\"base\"", "42"), valid.replace("base", "a".repeat(181)),
            valid.replace("[]", "[\"C\"]"), valid.replace("[\"B\"]", "[\"B\",\"B\"]"),
            """{"steps":[{"id":"A","task":"one","dependsOn":[]}]}""")) {
            assertThrows(IllegalArgumentException::class.java) { MissionPlanner.parse(raw) }
        }
    }
}
