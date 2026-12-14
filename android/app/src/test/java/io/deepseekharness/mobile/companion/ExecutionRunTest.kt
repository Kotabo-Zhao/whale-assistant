package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExecutionRunTest {
    private val all = setOf("status", "settings", "clock", "save")
    private val save = setOf("save")
    private fun plan(vararg actions: String) = JSONObject().put("actions", org.json.JSONArray(actions.toList())).toString()

    @Test fun rejectUnauthorizedAndMalformedPlans() {
        val valid = plan("settings", "save")
        assertEquals(listOf("settings", "save"), ExecutionPlanner.parse(valid, all, save))
        for (bad in listOf("", "{}", valid + "x", plan("clock","save"), plan("save","status"),
            plan("settings"), plan("status","status","save"), plan("delete","save"),
            """{"actions":["save"],"path":"other"}""", """{"actions":[false,"save"]}""")) {
            assertThrows(IllegalArgumentException::class.java) { ExecutionPlanner.parse(bad, all - "clock", save) }
        }
    }

    private val calls = mutableListOf<String>()
    private val phases = mutableListOf<String>()
    private var content = ""
    private var corrupt = false
    private var loseTap = false
    private var selected = false
    private var battery = 50
    private var stop = false

    private fun run(vararg answers: String, goal: String = "@timer check"): String {
        val queue = answers.iterator()
        return ExecutionRun({ name, args ->
            calls.add(args.optString("action", name))
            val result = when (name) {
                "whale_device_status" -> JSONObject().put("batteryPercent", battery).put("charging", true).put("volumePercent", 20)
                "whale_app_settings_get" -> JSONObject().put("style","cute").put("theme","dark").put("language","zh")
                "whale_phone_launch" -> JSONObject().put("launched", "com.android.deskclock")
                "whale_phone_action" -> {
                    if (args.getString("action") == "clock_select") selected = true
                    JSONObject().put("packageName","com.android.deskclock").put("tab","timer").put("selected", selected)
                }
                "whale_code_write" -> { content = args.getString("content"); JSONObject() }
                "whale_code_read" -> {
                    val lines = content.lines()
                    JSONObject().put("project","WhaleReports").put("path",args.getString("path"))
                        .put("totalLines", lines.size).put("content", if (corrupt) "wrong" else
                            lines.mapIndexed { i, line -> "${i+1}: $line" }.joinToString("\n"))
                }
                else -> throw AssertionError(name)
            }
            WhaleNativeToolRegistry.ToolOutcome(name, name, !(loseTap && calls.last() == "clock_select"), result.toString())
        }, { stop }, { phases.add(it) }, { queue.next() }, delay = {}).run(goal, "{}")
    }

    @Test fun lostClickAcknowledgementUsesObservationInsteadOfSecondTap() {
        loseTap = true
        assertTrue(run(plan("clock","save"), "report").startsWith("已执行并验证"))
        assertEquals(listOf("whale_phone_launch","clock_check","clock_select","clock_check","clock_check","whale_code_write","whale_code_read"), calls)
    }

    @Test fun invalidReadingRetriedAndReplannedWithoutReplayingSuccess() {
        battery = -1
        val result = run(plan("settings","status","clock","save"), plan("clock","save"), "partial")
        assertTrue(result.startsWith("部分完成"))
        assertEquals(2, calls.count { it == "whale_device_status" })
        assertEquals(1, calls.count { it == "whale_app_settings_get" })
        assertTrue(phases.any { it.startsWith("重新规划") })
        assertTrue(content.contains("两次读取"))
    }

    @Test fun deliveryStatusComesFromNativeReadback() {
        val result = run(plan("status","save"),"电量 50%\n报告尚未保存",goal="battery")
        assertTrue(result.contains("已回读文件"))
        assertFalse(result.contains("尚未保存"))
        assertFalse(content.contains("尚未保存"))
        assertTrue(content.contains("设备 · 电量 50%"))
    }

    @Test fun transientSelectionAndTimeoutKeepOnlyVerifiedPrefix() {
        val states = listOf(true, null, false, true, true).iterator()
        val taps = mutableListOf<String>()
        val delays = mutableListOf<Long>()
        val result = ClockRoute.follow(listOf("timer","stopwatch","timer"), true,
            { if (states.hasNext()) states.next() else false }, { taps.add(it) }, { delays.add(it) })
        assertEquals(listOf("timer"), result)
        assertEquals(listOf("timer","stopwatch"), taps)
        assertEquals(150L, delays.first())
        assertEquals(13, delays.size)
    }

    @Test fun rejectUnsafeRoutesBeforePlanning() {
        for (goal in listOf("@timer+timer test", "@timer+alarm test", "@stopwatch+timer+stopwatch+timer test")) {
            assertTrue(run(goal = goal).startsWith("用法"))
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun badReadbackDoesNotRewriteOrClaimSuccess() {
        corrupt = true
        assertTrue(run(plan("status","save"),"report",goal="battery").startsWith("执行未完成"))
        assertEquals(1, calls.count { it == "whale_code_write" })
        assertEquals(2, calls.count { it == "whale_code_read" })
    }

    @Test fun malformedPlansStopAtBudgetAndCancellationHasNoSideEffects() {
        assertTrue(run("{}", "{}", "{}").startsWith("执行未完成"))
        assertEquals(2, phases.count { it.startsWith("重新规划") })
        stop = true
        assertTrue(run().contains("已停止"))
        assertTrue(calls.isEmpty())
    }

    @Test fun quickModeObservesWithRetryWithoutInferenceFileWriteOrProgress() {
        var statusReads = 0
        val result = ExecutionRun({ name, _ ->
            calls.add(name)
            if (name == "whale_device_status") {
                statusReads += 1
                val b = if (statusReads == 1) -1 else 82
                WhaleNativeToolRegistry.ToolOutcome(
                    name, name, true,
                    JSONObject().put("batteryPercent", b).put("charging", false).put("volumePercent", 35).toString(),
                )
            } else {
                throw AssertionError("unexpected tool $name")
            }
        }, { false }, { phases.add(it) }, { throw AssertionError("quick mode must not infer") }, delay = {}).run("~quick:status", "{}")

        assertEquals(listOf("whale_device_status", "whale_device_status"), calls)
        assertTrue(phases.isEmpty())
        assertTrue(result.contains("82%"))
        assertTrue(result.contains("未充电"))
        assertFalse(result.contains("已执行并验证"))
    }

    @Test fun quickBothHandlesIndependentFailureWithoutInferenceOrWrite() {
        battery = -1
        val result = ExecutionRun({ name, _ ->
            calls.add(name)
            val payload = when (name) {
                "whale_device_status" -> JSONObject().put("batteryPercent", battery).put("charging", false).put("volumePercent", 20)
                "whale_app_settings_get" -> JSONObject().put("style", "cute").put("theme", "dark").put("language", "zh")
                else -> throw AssertionError("unexpected tool $name")
            }
            WhaleNativeToolRegistry.ToolOutcome(name, name, true, payload.toString())
        }, { false }, { phases.add(it) }, { throw AssertionError("quick mode must not infer") }, delay = {}).run("~quick:both", "{}")

        assertEquals(2, calls.count { it == "whale_device_status" })
        assertEquals(1, calls.count { it == "whale_app_settings_get" })
        assertTrue(phases.isEmpty())
        assertTrue(result.contains("两次读取均无有效数据"))
        assertTrue(result.contains("cute"))
    }

    @Test fun reportModeEnforcesRequestedActionsAndHidesLongDraft() {
        val result = run(
            plan("status", "save"),
            plan("status", "settings", "clock", "save"),
            plan("status", "settings", "save"),
            "模型生成的完整长正文",
            goal = "~report:both",
        )
        assertTrue(result.startsWith("已执行并验证"))
        assertEquals(2, phases.count { it.startsWith("重新规划") })
        assertTrue(result.contains("已回读文件"))
        assertTrue(result.contains("电量 50%"))
        assertTrue(result.contains("风格 cute"))
        assertFalse(result.contains("模型生成的完整长正文"))
        assertTrue(content.contains("模型生成的完整长正文"))
    }

    @Test fun quickBatteryOnlyReportsBatteryAndChargingWithoutVolume() {
        val result = ExecutionRun({ name, _ ->
            calls.add(name)
            if (name == "whale_device_status") {
                WhaleNativeToolRegistry.ToolOutcome(
                    name, name, true,
                    JSONObject().put("batteryPercent", 100).put("charging", true).put("volumePercent", 0).toString(),
                )
            } else {
                throw AssertionError("unexpected tool $name")
            }
        }, { false }, { phases.add(it) }, { throw AssertionError("quick mode must not infer") }, delay = {}).run("~quick:battery", "{}")

        assertEquals(listOf("whale_device_status"), calls)
        assertTrue(phases.isEmpty())
        assertEquals("还剩 100% 电量，正在充电。", result)
        assertFalse(result.contains("音量"))
    }

    @Test fun quickVolumeOnlyReportsVolumeWithoutBattery() {
        val result = ExecutionRun({ name, _ ->
            calls.add(name)
            if (name == "whale_device_status") {
                WhaleNativeToolRegistry.ToolOutcome(
                    name, name, true,
                    JSONObject().put("batteryPercent", 100).put("charging", true).put("volumePercent", 0).toString(),
                )
            } else {
                throw AssertionError("unexpected tool $name")
            }
        }, { false }, { phases.add(it) }, { throw AssertionError("quick mode must not infer") }, delay = {}).run("~quick:volume", "{}")

        assertEquals(listOf("whale_device_status"), calls)
        assertTrue(phases.isEmpty())
        assertEquals("媒体音量为 0%。", result)
        assertFalse(result.contains("电量"))
        assertFalse(result.contains("充电"))
    }
}
