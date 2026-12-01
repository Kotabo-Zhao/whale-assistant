package io.deepseekharness.mobile.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WhaleTodayUxEnhancementsTest {

    @Test
    fun dailyDiarySynthesizesWarmEntryFromLocalMemoriesAndWatchlist() {
        val entry = WhaleDailyDiaryStore.synthesizeEntry(
            date = "2026-11-30",
            todayMemories = listOf("喜欢分气泡短句聊天，节奏轻快", "近期重点优化鲸鱼助手用户体验"),
            totalMemoryCount = 18,
            openWatchTitles = listOf("确认新版本安装包体验"),
            doneWatchTitles = listOf("完成缓存命中率优化"),
            moodLabel = "开心期待",
            nowMs = 1_800_000_000_000L,
        )
        assertEquals("2026-11-30", entry.date)
        assertTrue(entry.title.contains("2"))
        assertTrue(entry.summary.contains("喜欢分气泡短句聊天"))
        assertTrue(entry.summary.contains("完成缓存命中率优化"))
        assertTrue(entry.highlights.isNotEmpty())
        assertEquals("开心期待", entry.mood)
        assertEquals(18, entry.memoryCount)
    }

    @Test
    fun proactiveInterveneBacksOffWhenUnansweredStreakIncreases() {
        // 正常状态下普通跟进（eventValue=55）允许触发
        assertTrue(
            WhaleProactiveEngine.shouldIntervene(
                eventValue = 55,
                isUserBusy = false,
                minutesSinceLastPrompt = 120L,
                dismissedStreak = 0,
                isQuietHours = false,
                unansweredStreak = 0,
            ),
        )
        // 连续 2 次推送用户未读/未回复后，普通跟进自动降频静默
        assertFalse(
            WhaleProactiveEngine.shouldIntervene(
                eventValue = 55,
                isUserBusy = false,
                minutesSinceLastPrompt = 120L,
                dismissedStreak = 0,
                isQuietHours = false,
                unansweredStreak = 2,
            ),
        )
        // 但高优先级紧急到期事项（eventValue=92）仍可提醒
        assertTrue(
            WhaleProactiveEngine.shouldIntervene(
                eventValue = 92,
                isUserBusy = false,
                minutesSinceLastPrompt = 120L,
                dismissedStreak = 0,
                isQuietHours = false,
                unansweredStreak = 2,
            ),
        )
    }

    @Test
    fun executionRouterKeepsLightweightCopyAndSpokenScriptsInDirectForeground() {
        val dec = WhaleExecutionRouter.route(
            userMessage = "帮我写一段60分钟能照着念的足球陪练口播方案",
            activeWorkers = emptyList(),
        )
        assertEquals(WhaleExecutionRouter.Mode.DIRECT_CHAT, dec.mode)
        assertEquals("lightweight_copy_guard", dec.reason)
    }
}
