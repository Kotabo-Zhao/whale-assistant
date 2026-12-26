package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class AgentRemindersTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = Instant.parse("2026-12-26T15:59:10Z").toEpochMilli()

    private fun parse(fields: String, zoneId: ZoneId = zone) =
        ReminderRequest.parse(JSONObject(fields).put("text", "买牛奶"), now, zoneId)

    @Test fun relativeAndLocalTimesCrossMidnightOnTheDevice() {
        assertEquals(now + 90 * 60_000L, parse("""{"delayMinutes":"90"}""").at)
        val early = Instant.parse("2026-12-26T16:15:00Z").toEpochMilli()
        assertEquals(early, parse("""{"date":"tomorrow","time":"00:15"}""").at)
        assertEquals(early, parse("""{"date":"2026-12-27","time":"00:15"}""").at)
        assertEquals(early, parse("""{"repeat":"daily","time":"00:15"}""").at)
        assertEquals(early, parse("""{"repeat":"weekly","weekday":7,"time":"00:15"}""").at)
    }

    @Test fun missingConflictingOrUnsupportedConditionsNeverProduceAnAlarm() {
        for (input in listOf(
            """{}""", """{"time":"08:00"}""", """{"date":"tomorrow"}""",
            """{"time":"23:00","date":"today"}""", """{"date":"2027-02-29","time":"09:00"}""",
            """{"time":"24:00","date":"tomorrow"}""", """{"delayMinutes":0}""",
            """{"delayMinutes":"1.5"}""", """{"delayMinutes":12,"time":"08:00"}""",
            """{"delayMinutes":5,"place":"公司"}""", """{"repeat":"weekly","time":"09:00"}""",
            """{"repeat":"daily","time":"12:00","weekday":1}""", """{"delayMinutes":10,"ref":"wrong"}""",
        )) assertTrue(input, runCatching { parse(input) }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test fun ambiguousLocalTimesRequireClarification() {
        val dst = ZoneId.of("America/New_York")
        assertTrue(runCatching { parse("""{"date":"2027-03-14","time":"02:30"}""", dst) }.isFailure)
        assertTrue(runCatching { parse("""{"date":"2027-11-07","time":"01:30"}""", dst) }.isFailure)
    }

    @Test fun ordinaryReminderContentsDoNotImplySendingOrPaying() {
        val args = JSONObject().put("text", "核对支付记录").put("delayMinutes", 30).toString()
        assertEquals(WhaleConversationExperience.RiskTier.WRITE_LOCAL, WhaleConversationExperience.riskTier("whale_reminder_set", args))
        assertEquals(WhaleConversationExperience.RiskTier.READ, WhaleConversationExperience.riskTier("whale_reminder_list", args))
    }

    @Test fun modelLatencyDoesNotMoveTheUsersClockAndRelativeDatesSurviveMidnight() {
        val received = Instant.parse("2026-12-26T15:59:40Z").toEpochMilli()
        val dispatch = received + 28_000L
        val fields = JSONObject().put("text", "取书").put("delayMinutes", 1)
        assertEquals(received + 60_000, ReminderRequest.parse(fields, dispatch, zone, received).at)
        assertTrue(runCatching { ReminderRequest.parse(fields, received + 55_000, zone, received) }.isFailure)
        val date = JSONObject().put("text", "取书").put("date", "tomorrow").put("time", "09:00")
        assertEquals(Instant.parse("2026-12-27T01:00:00Z").toEpochMilli(),
            ReminderRequest.parse(date, dispatch, zone, received).at)
        assertTrue(runCatching { ReminderRequest.parse(fields.put("requestedAt", 1), dispatch, zone) }.isFailure)
    }
}
