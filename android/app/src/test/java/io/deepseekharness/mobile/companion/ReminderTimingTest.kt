package io.deepseekharness.mobile.companion

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ReminderTimingTest {
    private val delay = """{"delayMinutes":"40"}"""
    private val clock = """{"date":"tomorrow","time":"09:00"}"""
    private fun quote(json: String, value: String) = JSONObject(json).put("timeQuote", value).toString()
    private fun at(user: String, previous: String = "", role: String = "assistant") =
        ReminderTiming(user, JSONArray().put(JSONObject().put("role", role).put("content", previous)))

    @Test fun vagueConditionsAndCurrentDeviceTimeAreNotUserTimes() {
        for (message in listOf("提醒我吃药", "我下午要出门，提醒我带上东西", "明天早上叫我", "到家后提醒我开窗",
            "天黑了就提醒我", "Remind me sometime", "when I get home")) {
            val timing = at(message, "09:00")
            assertFalse(message, timing.supports(clock))
            assertFalse(message, timing.supports(delay))
            assertFalse(message, timing.supports(quote(clock, "09:00")))
        }
        assertFalse(at("明早九点出发").supports(quote(clock, "晚上八点")))
        assertFalse(at("明天早上八点半叫我").supports(delay))
        assertFalse(at("过四十分钟叫我").supports(clock))
    }

    @Test fun literalUserTimeAcrossWritingSystems() {
        for (whenText in listOf("明早九点", "09:15", "20：15", "下午三点半", "at 2 pm", "noon", "at nine")) {
            assertTrue(whenText, at("提醒我 $whenText 出发").supports(quote(clock, whenText)))
        }
        for (duration in listOf("四十分钟", "一个钟头", "半小时", "1 个小时", "一刻钟", "40 min", "an hour", "half an hour")) {
            assertTrue(duration, at("等 $duration 叫我").supports(quote(delay, duration)))
        }
    }

    @Test fun anAffirmativeReplyOnlyAdoptsAnAdjacentProposal() {
        val prompt = "每天早上九点叫你起床，可以吗？"
        assertTrue(at("好的", prompt).supports(quote(clock, "早上九点")))
        assertTrue(at("Yes", "Should I remind you at nine?").supports(clock))
        assertFalse(at("不要", prompt).supports(clock))
        assertFalse(at("好", prompt, "tool").supports(clock))
        assertFalse(at("好", "早上九点已经过了。").supports(clock))
        assertFalse(at("好的", "几点？<!--whale_next:[\"09:00\"]-->").supports(clock))
    }

    @Test fun aCorrectionReplacesThePreviousTimeSource() {
        val timing = at("四十分钟后提醒我")
        assertTrue(timing.supports(quote(delay, "四十分钟")))
        timing.add(listOf("改到下午三点"))
        assertFalse(timing.supports(quote(delay, "四十分钟")))
        assertTrue(timing.supports(quote(clock, "下午三点")))
    }

    @Test fun aSingleUserDurationOverridesModelArithmeticButNotAnExistingReminder() {
        val initial = at("我怕等会儿忘记关窗，过四十分钟叫我一声")
        val result = JSONObject(initial.prepare("""{"text":"关窗","date":"today","timeQuote":"四十分钟以后"}""")!!)
        assertEquals(40, result.getInt("delayMinutes"))
        assertFalse(result.has("date"))
        assertFalse(result.has("timeQuote"))
        assertEquals("关窗", result.getString("text"))
        assertEquals(40, JSONObject(initial.prepare("""{"delayMinutes":"30"}""")!!).getInt("delayMinutes"))
        assertNull(initial.prepare("""{"date":"today","ref":"original"}"""))
        assertNull(initial.prepare("""{"repeat":"daily","time":"20:00"}"""))
    }

    @Test fun recognizesCompleteDurationsWithoutMistakingAnActivityLengthForATimer() {
        mapOf("等一刻钟" to 15, "一个半小时后叫我" to 90, "两个钟头以后出门" to 120, "半个小时就好" to 30,
            "过 1 小时 5 分钟来一下" to 65, "等二十五分钟" to 25, "再过三分钟" to 3).forEach { (text, minutes) ->
            assertEquals(text, minutes, ReminderDuration.minutes(text))
        }
        for (text in listOf("提醒我读书三十分钟", "半小时后打球，一小时后回家", "0分钟后", "一小时六十分钟后", "1.5小时后")) {
            assertNull(text, ReminderDuration.minutes(text))
        }
    }

    @Test fun directionalChangesNeedAReferenceAndAreNotNewTimers() {
        for ((query, expected) in mapOf("取书那条提醒帮我往后挪半个小时，别再建一条。" to 30,
            "把明天的会推迟一刻钟" to 15, "每周的交接提前二十五分钟" to -25,
            "把那条提醒延后一个半小时" to 90, "往前调 1 小时 10 分钟" to -70,
            "Move my pickup reminder 30 minutes later" to 30,
            "Move the reminder half an hour earlier" to -30, "postpone my alarm by an hour" to 60)) {
            val timing = at(query)
            assertEquals(query, expected, timing.shiftMinutes())
            assertNull(query, timing.prepare(delay))
            val args = JSONObject(timing.prepare("""{"ref":"R1","delayMinutes":"4","text":"wrong","time":"09:20"}""")!!)
            assertEquals(query, expected, args.getInt("shiftMinutes"))
            assertEquals("R1", args.getString("ref"))
            assertEquals(2, args.length())
        }
    }

    @Test fun neverMistakeAnActivityDurationOrArbitraryLatinWordForATimer() {
        for (query in listOf("提醒我练习 English 三十分钟", "提醒我读 PDF 半小时", "Remind me to walk for 30 minutes",
            "Do not move my reminder 10 minutes later", "别把它往后挪半小时", "过十分钟不要提醒我",
            "Don't set a timer for 15 minutes", "十分钟后别叫我", "下班后半小时叫我", "提前五分钟还是十分钟？")) {
            val timing = at(query)
            assertNull(query, timing.prepare(delay))
            assertNull(query, timing.prepare("""{"shiftMinutes":"30","ref":"anything"}"""))
        }
        assertNull(at("不要把提醒改到九点").prepare(clock))
        assertNull(at("Don’t move the reminder to 4pm").prepare(clock))
        assertEquals(30, JSONObject(at("Remind me in half an hour").prepare(delay)!!).getInt("delayMinutes"))
        assertEquals(5, JSONObject(at("remind me in five minutes to call").prepare(delay)!!).getInt("delayMinutes"))
    }

    @Test fun onlyThisTurnsReminderLookupResolvesAnAlias() {
        val packet = PersonalContext.select("取书", emptyList(), JSONObject())
        val ref = "a".repeat(20)
        val query = JSONObject().put("items", JSONArray().put(JSONObject().put("text", "取书").put("ref", ref)))
        val wire = packet.toolResult("whale_reminder_list", query.toString())
        assertTrue(wire.contains("R1"))
        assertFalse(wire.contains(ref))
        val edit = """{"ref":"R1","shiftMinutes":15}"""
        assertEquals(ref, JSONObject(packet.arguments("whale_reminder_set", edit)).getString("ref"))
        val other = PersonalContext.select("取书", emptyList(), JSONObject())
        assertEquals("unavailable", JSONObject(other.arguments("whale_reminder_set", edit)).getString("ref"))
    }

    @Test fun anExplicitTimerCanRecoverFromAStatusOnlyToolRound() {
        assertEquals(1, at("帮我查一下手机电量，一分钟后提醒我给兰花喷水。").requestedDelay())
        assertEquals(10, at("Call up the battery and remind me in ten minutes to water the plants").requestedDelay())
        for (input in listOf("谁能在一分钟后提醒我吗？", "如果要在一分钟后提醒我，你会怎么做", "一分钟后天气怎么样",
            "翻译“一分钟后提醒我给花喷水”", "不用在一分钟后提醒我", "Remind me to read for five minutes",
            "Tell me how to remind me in 10 minutes", "明天起床后五分钟叫我")) {
            assertNull(input, at(input).requestedDelay())
        }
        val retry = PersonalTurn.recheck(JSONArray(), delay = 12).getJSONObject(0).getString("content")
        assertTrue(retry.contains("whale_reminder_set") && retry.contains("delayMinutes=12"))
    }

    @Test fun aSingleOccurrenceMustNeverRewriteTheSeries() {
        for (input in listOf("闹钟只改今天这次，往后挪半小时", "把提醒改到九点，其他时间不变", "Move my alarm 10 minutes later for today only")) {
            val timing = at(input)
            assertTrue(input, timing.onlyOccurrence())
            assertNull(input, timing.prepare("""{"ref":"R1","repeat":"daily","time":"09:00"}"""))
            assertNull(input, timing.prepare("""{"date":"today","time":"09:00"}"""))
        }
        assertFalse(at("把每天的提醒都提前半小时").onlyOccurrence())
        assertNull(at("如果把取书提醒提前半小时会是几点？").shiftMinutes())
        assertNull(at("What if we move this reminder 30 minutes later?").shiftMinutes())
        assertNull(at("What if we move this reminder 30 minutes later?").prepare(delay))
        assertNull(at("昨晚十分钟的事").shiftMinutes())
    }

    @Test fun priorScheduleLookupsNeverReplayAnAliasOrAnOutdatedAppointment() {
        for (tool in listOf("whale_reminder_list", "whale_secretary_list")) {
            val call = JSONObject().put("id", "c").put("function", JSONObject().put("name", tool).put("arguments", "{}"))
            val query = JSONObject().put("role", "assistant").put("tool_calls", JSONArray().put(call))
            val reply = JSONObject().put("role","tool").put("tool_call_id", "c").put("content", "取书 R1")
            val history = PersonalContext.forHistory(JSONArray().put(query).put(reply))
            assertTrue(history.getJSONObject(1).getString("content").contains("previous_lookup"))
            assertFalse(history.toString().contains("R1"))
            assertEquals("取书 R1", reply.getString("content"))
        }
    }
}
