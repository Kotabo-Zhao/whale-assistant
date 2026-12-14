package io.deepseekharness.mobile.companion

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID

class ProjectMissionDeviceTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val id = "mission-test-" + UUID.randomUUID()
    private val directory = File(base.cacheDir, id).apply { mkdirs() }
    private val prefs = mutableSetOf<String>()
    private val isolated = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getNoBackupFilesDir() = directory
        override fun getSharedPreferences(name: String?, mode: Int) =
            base.getSharedPreferences((id + name).also { prefs.add(it) }, mode)
    }
    private val plan = """{"steps":[{"id":"A","task":"first","dependsOn":[]},{"id":"B","task":"second","dependsOn":["A"]}]}"""
    private fun local(text: String) = ProjectMission(isolated).run(text, { false }, {}) { error("unexpected inference") }

    @After fun cleanup() {
        prefs.forEach { base.deleteSharedPreferences(it) }
        directory.deleteRecursively()
    }

    @Test fun executionRoutesOnlyTheRequestedProject() {
        local("/pin Cedar budget=96")
        local("/pin Other budget=75")
        val mission = ProjectMission(isolated) { body, facts ->
            assertEquals("@timer check", body)
            assertTrue(facts.contains("96"))
            assertFalse(facts.contains("75"))
            "routed"
        }
        assertEquals("routed", mission.run("/execute Cedar @timer check", { false }, {}) { error("unexpected") })
    }

    @Test fun rememberCorrectForgetAndDisable() {
        local("/pin Cedar budget=80")
        local("/pin Cedar budget=96")
        assertEquals("[项目:Cedar] budget=96", local("/facts Cedar"))
        assertFalse(local("/facts Cedar2").contains("budget"))
        local("/unpin Cedar budget")
        assertFalse(local("/facts Cedar").contains("budget"))
        CompanionMemoryStore(isolated).enabled = false
        assertTrue(local("/pin Cedar budget=30").contains("已关闭"))
    }

    @Test fun staleCheckpointNeverReplays() {
        local("/pin Cedar budget=80")
        var calls = 0
        val paused = ProjectMission(isolated).run("/mission Cedar allocate", { calls == 2 }, {}) {
            assertTrue(it.contains("80"))
            if (++calls == 1) plan else "first"
        }
        assertTrue(paused.contains("已保留进度"))
        local("/pin Cedar budget=96")
        assertTrue(local("/resume Cedar").contains("已变化"))
        local("/discard Cedar")
        assertTrue(local("/resume Cedar").contains("没有待恢复"))
    }

    @Test fun repairOnceAndResumeOnlyMissingSteps() {
        var calls = 0
        val paused = ProjectMission(isolated).run("/mission Lab build", { false }, {}) {
            when (++calls) {
                1 -> "{}"
                2 -> plan
                3 -> "first-result"
                else -> error("simulated interruption")
            }
        }
        assertTrue(paused.contains("已保留进度"))
        val phases = mutableListOf<String>()
        var requests = 0
        val result = ProjectMission(isolated).run("/resume Lab", { false }, { phases.add(it) }) {
            assertTrue(it.contains("first-result"))
            if (++requests == 1) "second-result" else "delivered"
        }
        assertEquals(2, requests)
        assertTrue(phases.first().startsWith("复用"))
        assertEquals("delivered", result)
        assertTrue(local("/resume Lab").contains("没有待恢复"))
    }
}
