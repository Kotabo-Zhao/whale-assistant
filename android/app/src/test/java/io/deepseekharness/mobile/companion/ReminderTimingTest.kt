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
}
