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

    @Test fun aShiftUsesTheOriginalInstantAndItsExactRevision() {
        val row = JSONObject().put("id", "single").put("text", "取书").put("state", "scheduled")
            .put("at", now + 80 * 60_000L)
        val args = JSONObject().put("ref", ReminderRequest.reference(row)).put("text", "模型重写的标题").put("shiftMinutes", 30)
        val moved = ReminderRequest.shifted(args, row, now, zone)
        assertEquals(now + 110 * 60_000L, moved.at)
        assertEquals("取书", moved.text)
        assertTrue(runCatching { ReminderRequest.shifted(JSONObject(args.toString()).put("time", "09:30"), row, now, zone) }.isFailure)
        assertTrue(runCatching { ReminderRequest.shifted(args, JSONObject(row.toString()).put("at", moved.at), now, zone) }.isFailure)
        for (delta in listOf("0", "-80", "-90", "1.5", "525601", "-525601")) {
            assertTrue(delta, runCatching { ReminderRequest.shifted(args.put("shiftMinutes", delta), row, now, zone) }.isFailure)
        }
        assertTrue(runCatching { ReminderRequest.parse(args.put("shiftMinutes", 30), now, zone) }.isFailure)
        val linked = row.put("linkedItem", true)
        assertTrue(runCatching { ReminderRequest.shifted(args.put("ref", ReminderRequest.reference(linked)), linked, now, zone) }.isFailure)
    }

    @Test fun weeklyMidnightRollsTheWeekdayAndDailyStaysDaily() {
        fun shifted(day: Int, h: Int, m: Int, delta: Int): ReminderRequest {
            val row = JSONObject().put("id", "recurring").put("text", "读书").put("state", "scheduled")
                .put("nextAt", CompanionRecurringPolicy.next(now, h, m, day, zone))
                .put("weekday", day).put("hour", h).put("minute", m)
            val args = JSONObject().put("ref", ReminderRequest.reference(row)).put("shiftMinutes", delta)
            return ReminderRequest.shifted(args, row, now, zone)
        }
        val monday = shifted(7, 23, 45, 30)
        assertEquals(1, monday.weekday)
        assertEquals("00:15", monday.time.toString())
        val sunday = shifted(1, 0, 10, -20)
        assertEquals(7, sunday.weekday)
        assertEquals("23:50", sunday.time.toString())
        val daily = shifted(0, 0, 0, -15)
        assertEquals(0, daily.weekday)
        assertEquals("23:45", daily.time.toString())
        assertTrue(runCatching { shifted(0, 8, 0, 1440) }.isFailure)
        assertTrue(runCatching { shifted(7, 8, 0, -10080) }.isFailure)
    }
}
