package io.deepseekharness.mobile.companion

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QuietAmbientTest {
    private fun world(
        chatVisible: Boolean = false,
        quietHours: Boolean = false,
        dndActive: Boolean = false,
        nonUrgentSentToday: Int = 0,
        recentKeys: Set<String> = emptySet(),
    ) = InterruptionPolicy.World(
        nowMs = 0L,
        chatVisible = chatVisible,
        quietHours = quietHours,
        dndActive = dndActive,
        nonUrgentSentToday = nonUrgentSentToday,
        recentKeys = recentKeys,
        minutesSinceLastPrompt = 10_000L,
    )

    private fun request(source: String, key: String, urgency: InterruptionPolicy.Urgency, value: Int = 80) =
        InterruptionPolicy.Request(source, key, urgency, value, "标题", "正文")

    @Test
    fun nightTaskDoneGoesToDigest() {
        val decision = InterruptionPolicy.decide(request("worker_done", "worker:a:done", InterruptionPolicy.Urgency.NORMAL), world(quietHours = true))
        assertEquals(InterruptionPolicy.Kind.DEFER_TO_DIGEST, decision.kind)
        assertFalse(decision.countsAgainstCap)
    }

    @Test
    fun viewingChatSuppressesEvenUrgent() {
        val decision = InterruptionPolicy.decide(request("reminder", "reminder:1", InterruptionPolicy.Urgency.URGENT, 96), world(chatVisible = true))
        assertEquals(InterruptionPolicy.Kind.IN_APP_ONLY, decision.kind)
    }

    @Test
    fun duplicateKeyIsDropped() {
        val decision = InterruptionPolicy.decide(request("worker_done", "worker:a:done", InterruptionPolicy.Urgency.NORMAL), world(recentKeys = setOf("worker:a:done")))
        assertEquals(InterruptionPolicy.Kind.DROP, decision.kind)
    }

    @Test
    fun fourthNonUrgentIsDeferred() {
        val decision = InterruptionPolicy.decide(request("candidate", "candidate:4", InterruptionPolicy.Urgency.NORMAL), world(nonUrgentSentToday = 3))
        assertEquals(InterruptionPolicy.Kind.DEFER_TO_DIGEST, decision.kind)
    }

    @Test
    fun urgentReminderRingsDuringQuietHours() {
        val decision = InterruptionPolicy.decide(request("reminder", "reminder:night", InterruptionPolicy.Urgency.URGENT, 96), world(quietHours = true))
        assertEquals(InterruptionPolicy.Kind.NOTIFY, decision.kind)
        assertFalse(decision.countsAgainstCap)
        assertEquals(InterruptionPolicy.CHANNEL_URGENT, decision.channel)
    }

    @Test
    fun doNotDisturbDefersNormal() {
        val decision = InterruptionPolicy.decide(request("worker_done", "worker:b:done", InterruptionPolicy.Urgency.NORMAL), world(dndActive = true))
        assertEquals(InterruptionPolicy.Kind.DEFER_TO_DIGEST, decision.kind)
    }

    @Test
    fun digestFlushesAtEightAndNotBefore() {
        assertEquals("2026-12-07-morning", InterruptionPolicy.digestBucket(8, "2026-12-07", "", 2))
        assertEquals("2026-12-07-evening", InterruptionPolicy.digestBucket(20, "2026-12-07", "2026-12-07-morning", 1))
        assertNull(InterruptionPolicy.digestBucket(7, "2026-12-07", "", 2))
        assertNull(InterruptionPolicy.digestBucket(9, "2026-12-07", "2026-12-07-morning", 2))
    }

    @Test
    fun notificationIdsDifferPerTask() {
        val left = InterruptionPolicy.notificationIdFor("worker:alpha:done")
        val right = InterruptionPolicy.notificationIdFor("worker:beta:done")
        assertNotEquals(left, right)
        assertTrue(left >= 43_000 && right >= 43_000)
        assertNotEquals(42089, left)
    }

    @Test
    fun digestSummaryKeepsAFewTitles() {
        val items = listOf(
            InterruptionPolicy.DigestItem("a", "机票", "降了", 1L),
            InterruptionPolicy.DigestItem("a", "机票", "又降了", 2L),
            InterruptionPolicy.DigestItem("b", "天气", "下雨", 3L),
        )
        val merged = InterruptionPolicy.addDigest(emptyList(), items[0]).let { InterruptionPolicy.addDigest(it, items[1]) }
        assertEquals(1, merged.size)
        assertTrue(InterruptionPolicy.summarizeDigest(InterruptionPolicy.addDigest(merged, items[2])).contains("机票"))
    }

    @Test
    fun metricsRollAndPercentile() {
        val day = QuietMetricsPolicy.empty("2026-12-07").copy(ackSamples = listOf(100L, 400L, 900L))
        assertEquals(400L, QuietMetricsPolicy.percentile(day.ackSamples, 50.0))
        assertEquals("2026-12-08", QuietMetricsPolicy.roll("2026-12-07", "2026-12-08", day).day)
        assertTrue(QuietMetricsPolicy.roll("2026-12-08", "2026-12-08", day).ackSamples.isNotEmpty())
    }

    @Test
    fun legacyApprovalDropsSharePaymentAndDelete() {
        val now = 1_000L
        val live = ApprovalCache.migrateLegacy(
            setOf(
                "s|whale_share_text|{}",
                "s|whale_phone_action|{\"target\":\"确认支付\"}",
                "s|whale_knowledge_delete|{}",
                "s|whale_py_install|{}",
            ),
            now,
        )
        assertEquals(1, live.size)
        assertEquals("whale_py_install", ApprovalCache.toolName(live.single().fingerprint))
        assertEquals(now + WhaleConversationExperience.APPROVAL_TTL_MS, live.single().expiresAtMs)
        assertFalse(ApprovalCache.isLive(live.single().expiresAtMs, now + WhaleConversationExperience.APPROVAL_TTL_MS))
        assertTrue(ApprovalCache.isLive(live.single().expiresAtMs, now + 1_000L))
    }

    @Test
    fun memoryTrashExpires() {
        val now = 50_000L
        val entry = MemoryTrashPolicy.stash("""{"id":"abc"}""", "abcdefgh-1234", now)
        assertTrue(entry.token.startsWith("mf-abcdefgh-"))
        val (kept, rest) = MemoryTrashPolicy.take(listOf(entry), entry.token, now + 1_000L)
        assertEquals(entry.token, kept?.token)
        assertTrue(rest.isEmpty())
        val (gone, _) = MemoryTrashPolicy.take(listOf(entry), entry.token, now + MemoryTrashPolicy.TTL_MS)
        assertNull(gone)
    }

    @Test
    fun monitorAlertsOnceWhileConditionStaysTrue() {
        var state = MonitorEdge.State()
        var alerts = 0
        repeat(5) {
            val tick = MonitorEdge.onTick("价格 80", "lt", "100", state, it.toLong(), fetchFailed = false, allowModel = false)
            if (tick.alert) alerts += 1
            state = tick.next
            assertFalse(tick.runModel)
        }
        assertEquals(1, alerts)
        val dropped = MonitorEdge.onTick("价格 120", "lt", "100", state, 6L, false, false)
        assertFalse(dropped.alert)
        val again = MonitorEdge.onTick("价格 70", "lt", "100", dropped.next, 7L, false, false)
        assertTrue(again.alert)
    }

    @Test
    fun monitorFetchFailureNotesDigestWithoutAModel() {
        var state = MonitorEdge.State()
        var notes = 0
        repeat(3) {
            val tick = MonitorEdge.onTick("", "contains", "到货", state, it.toLong(), fetchFailed = true, allowModel = true)
            if (tick.digestNote != null) notes += 1
            assertFalse(tick.alert)
            assertFalse(tick.runModel)
            state = tick.next
        }
        assertEquals(1, notes)
        assertEquals(3, state.failures)
    }

    @Test
    fun unmetConditionDoesNotAlert() {
        val tick = MonitorEdge.onTick("价格 200", "lt", "100", MonitorEdge.State(), 1L, false, false)
        assertFalse(tick.alert)
        assertFalse(tick.next.lastMet!!)
    }

    @Test
    fun thinJavascriptPageMayRunTheModelOnce() {
        val first = MonitorEdge.onTick("<script>javascript</script>", "contains", "到货", MonitorEdge.State(), 1L, false, true)
        assertTrue(first.runModel)
        val second = MonitorEdge.onTick("<script>javascript</script>", "contains", "到货", first.next, 2L, false, true)
        assertFalse(second.runModel)
    }

    @Test
    fun offlineQueueCapsAndPollsOne() {
        var items = emptyList<OfflineQueuePolicy.Item>()
        repeat(10) { index ->
            items = OfflineQueuePolicy.enqueue(items, "天气 $index", index.toLong(), "id-$index")
        }
        assertEquals(OfflineQueuePolicy.CAP, items.size)
        assertEquals("天气 2", items.first().text)
        val (polled, rest) = OfflineQueuePolicy.poll(items)
        assertEquals("天气 2", polled?.text)
        assertEquals(OfflineQueuePolicy.CAP - 1, rest.size)
        assertTrue(OfflineQueuePolicy.shouldQueue(false, "查天气"))
        assertFalse(OfflineQueuePolicy.shouldQueue(true, "查天气"))
    }

    @Test
    fun budgetsPauseOnTimeOrTokens() {
        assertEquals(TaskBudgetPolicy.Verdict.CONTINUE, TaskBudgetPolicy.evaluate(1_000L, 100L))
        assertEquals(TaskBudgetPolicy.Verdict.PAUSE, TaskBudgetPolicy.evaluate(TaskBudgetPolicy.TIME_CAP_MS, 1L))
        assertEquals(TaskBudgetPolicy.Verdict.PAUSE, TaskBudgetPolicy.evaluate(1L, TaskBudgetPolicy.TOKEN_CAP))
    }

    @Test
    fun activityLogKeepsTheNewestEighty() {
        var items = emptyList<ActivityLogPolicy.Entry>()
        repeat(90) { index ->
            items = ActivityLogPolicy.append(items, ActivityLogPolicy.Entry("id-$index", index.toLong(), "monitor", "检查了 $index"))
        }
        assertEquals(80, items.size)
        assertEquals("id-10", items.first().id)
        assertEquals("id-89", items.last().id)
    }

    @Test
    fun offerAppearsOnceAndDeclineStopsIt() {
        var signal: OfferRoutinePolicy.Signal? = null
        repeat(3) { hour ->
            signal = OfferRoutinePolicy.observe(signal, "帮我查一下杭州天气", 8, hour.toLong())
        }
        assertTrue(OfferRoutinePolicy.shouldOffer(signal!!))
        val offered = OfferRoutinePolicy.markOffered(signal!!, 10L)
        assertFalse(OfferRoutinePolicy.shouldOffer(offered))
        val declined = OfferRoutinePolicy.decline(offered)
        val again = OfferRoutinePolicy.observe(declined, "再查杭州天气", 8, 20L)
        assertFalse(OfferRoutinePolicy.shouldOffer(again!!))
        assertNull(OfferRoutinePolicy.fingerprint("随便聊聊"))
    }

    @Test
    fun offerAcceptPhraseIsNotAFingerprint() {
        assertNull(OfferRoutinePolicy.fingerprint(OfferRoutinePolicy.ACCEPT))
        assertNull(OfferRoutinePolicy.fingerprint(OfferRoutinePolicy.DECLINE))
    }

    @Test
    fun provenanceKeepsInferredAwayFromExternalActions() {
        val now = 10_000L
        val inferred = MemoryProvenance.explain(JSONObject().put("source", "auto_understanding").put("status", "confirmed"), now)
        assertEquals("inferred", inferred.origin)
        assertEquals("unverified", inferred.confidence)
        assertFalse(inferred.allowsExternalAction)
        val said = MemoryProvenance.explain(JSONObject().put("source", "user_edit").put("status", "confirmed").put("confirmedAt", 1), now)
        assertEquals("user_said", said.origin)
        assertTrue(said.allowsExternalAction)
        val captured = MemoryProvenance.explain(JSONObject().put("source", "auto_notification"), now)
        assertEquals("captured", captured.origin)
        assertFalse(captured.allowsExternalAction)
        val expired = MemoryProvenance.explain(JSONObject().put("source", "user_edit").put("expiresAt", 5), now)
        assertTrue(expired.isExpired)
        assertFalse(expired.allowsExternalAction)
    }

    @Test
    fun foregroundStartClassifiesBackgroundBlocks() {
        assertEquals(
            ForegroundStartPolicy.Outcome.BLOCKED_FROM_BACKGROUND,
            ForegroundStartPolicy.classify("android.app.ForegroundServiceStartNotAllowedException"),
        )
        assertEquals(ForegroundStartPolicy.Outcome.DECLINED, ForegroundStartPolicy.classify("java.lang.SecurityException"))
        assertEquals(ForegroundStartPolicy.Outcome.STARTED, ForegroundStartPolicy.classify(null))
        assertTrue(RecoveryHintPolicy.shouldPrompt(1, false))
        assertFalse(RecoveryHintPolicy.shouldPrompt(3, true))
    }

    @Test
    fun heavyWorkPausesMonitorsAndWaitsToCharge() {
        assertTrue(HeavyWorkPolicy.monitorPaused(15, false))
        assertTrue(HeavyWorkPolicy.monitorPaused(80, true))
        assertFalse(HeavyWorkPolicy.monitorPaused(40, false))
        assertTrue(HeavyWorkPolicy.modelAllowed(true, true))
        assertFalse(HeavyWorkPolicy.modelAllowed(false, true))
    }

    @Test
    fun defaultQuietWindowCoversLateNight() {
        assertTrue(InterruptionPolicy.quietForUnsolicited(false, 0, 0, 23 * 60))
        assertFalse(InterruptionPolicy.quietForUnsolicited(false, 0, 0, 12 * 60))
    }
}
