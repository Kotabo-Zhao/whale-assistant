package io.deepseekharness.mobile.companion

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 每日「鲸鱼日记」本地持久化引擎（100% 端侧本地生成与存储，零云端隐私外泄、零额外 Token 消耗）。
 *
 * 借鉴 Today AI 广受好评的「每日日记」体验：每天把鲸鱼记住的新事、推进中的关注事项与当天的互动氛围，
 * 沉淀成一条温暖、简短、可回溯的日记卡片，自然融入「记忆与资料 → 日记」页签。
 */
internal object WhaleDailyDiaryStore {

    private const val FILE_NAME = "whale_daily_diary_v1.json"
    private const val MAX_ENTRIES = 60

    data class DiaryEntry(
        val date: String,
        val title: String,
        val summary: String,
        val highlights: List<String>,
        val mood: String,
        val memoryCount: Int,
        val updatedAtMs: Long,
    ) {
        fun json(): JSONObject = JSONObject()
            .put("date", date)
            .put("title", title)
            .put("summary", summary)
            .put("highlights", JSONArray(highlights))
            .put("mood", mood)
            .put("memoryCount", memoryCount)
            .put("updatedAtMs", updatedAtMs)
    }

    private fun diaryFile(context: Context): File = File(context.applicationContext.filesDir, FILE_NAME)

    internal fun formatDate(tsMs: Long): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(tsMs))

    /**
     * 纯 JVM 可测试的日记提炼逻辑：根据当天新增记忆、近期活跃关注项与情感状态，生成温暖简洁的每日小结。
     */
    internal fun synthesizeEntry(
        date: String,
        todayMemories: List<String>,
        totalMemoryCount: Int,
        openWatchTitles: List<String>,
        doneWatchTitles: List<String>,
        moodLabel: String,
        nowMs: Long = System.currentTimeMillis(),
    ): DiaryEntry {
        val cleanMems = todayMemories.map { it.trim().replace(Regex("\\s+"), " ") }.filter(String::isNotEmpty)
        val cleanDone = doneWatchTitles.map(String::trim).filter(String::isNotEmpty)
        val cleanOpen = openWatchTitles.map(String::trim).filter(String::isNotEmpty)

        val highlights = buildList {
            cleanMems.take(3).forEach { add(it.take(26)) }
            cleanDone.take(2).forEach { add("已完成：$it".take(26)) }
            if (size < 3) {
                cleanOpen.take(2).forEach { add("跟进中：$it".take(26)) }
            }
        }.distinct().take(4)

        val title = when {
            cleanMems.isNotEmpty() && cleanDone.isNotEmpty() -> "记下 ${cleanMems.size} 件新事，也推进了手头安排"
            cleanMems.isNotEmpty() -> "今天记住了关于你的 ${cleanMems.size} 件事"
            cleanDone.isNotEmpty() -> "今天顺利完成了 ${cleanDone.size} 项安排"
            cleanOpen.isNotEmpty() -> "替你留意着 ${cleanOpen.size} 件进行中的事"
            totalMemoryCount > 0 -> "安静陪伴的一天 · 已为你留存 $totalMemoryCount 条记忆"
            else -> "新的开始 · 随时和我聊聊你的近况"
        }

        val summary = buildString {
            if (cleanMems.isNotEmpty()) {
                val lead = cleanMems.first().take(42)
                append("今天聊到并记下了「").append(lead).append("」")
                if (cleanMems.size > 1) append("等 ${cleanMems.size} 件事。") else append("。")
            }
            if (cleanDone.isNotEmpty()) {
                append("你已经搞定了「").append(cleanDone.first().take(28)).append("」。")
            } else if (cleanOpen.isNotEmpty()) {
                append("接下来我会继续帮你留心「").append(cleanOpen.first().take(28)).append("」，到期前轻声提醒你。")
            }
            if (isEmpty()) {
                append("今天没有额外新增琐碎记录，之前记住的 $totalMemoryCount 条偏好与习惯都好好收在本地记忆库里。")
            }
        }.trim()

        val safeMood = moodLabel.trim().ifEmpty { "平静陪伴" }
        return DiaryEntry(
            date = date,
            title = title,
            summary = summary,
            highlights = highlights,
            mood = safeMood,
            memoryCount = totalMemoryCount,
            updatedAtMs = nowMs,
        )
    }

    fun loadEntries(context: Context): List<DiaryEntry> {
        val file = diaryFile(context)
        if (!file.exists()) return emptyList()
        return runCatching {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            val out = ArrayList<DiaryEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val date = o.optString("date").trim()
                if (date.isEmpty()) continue
                val hl = mutableListOf<String>()
                val hArr = o.optJSONArray("highlights")
                if (hArr != null) {
                    for (j in 0 until hArr.length()) {
                        hArr.optString(j).trim().takeIf(String::isNotEmpty)?.let(hl::add)
                    }
                }
                out.add(
                    DiaryEntry(
                        date = date,
                        title = o.optString("title", ""),
                        summary = o.optString("summary", ""),
                        highlights = hl,
                        mood = o.optString("mood", "平静陪伴"),
                        memoryCount = o.optInt("memoryCount", 0),
                        updatedAtMs = o.optLong("updatedAtMs", 0L),
                    ),
                )
            }
            out.sortedByDescending { it.date }
        }.getOrDefault(emptyList())
    }

    private fun persist(context: Context, entries: List<DiaryEntry>) {
        val trimmed = entries.sortedByDescending { it.date }.take(MAX_ENTRIES)
        val arr = JSONArray()
        trimmed.forEach { arr.put(it.json()) }
        runCatching {
            diaryFile(context).writeText(arr.toString(), Charsets.UTF_8)
        }
    }

    /**
     * 刷新或生成今日日记，并返回完整日记列表 JSON。
     */
    fun refreshToday(context: Context, nowMs: Long = System.currentTimeMillis()): JSONObject {
        val today = formatDate(nowMs)
        val dayStartMs = nowMs - 24L * 3_600_000L
        val memoryEnabled = runCatching { CompanionMemoryStore(context).enabled }.getOrDefault(true)
        val allMemRows: List<JSONObject> = if (!memoryEnabled) emptyList() else runCatching {
            val rawArr = CompanionMemoryStore(context).listForUser()
            buildList {
                for (i in 0 until rawArr.length()) rawArr.optJSONObject(i)?.let(::add)
            }
        }.getOrDefault(emptyList())
        val todayMems = allMemRows
            .filter { row ->
                val ts = row.optLong("updatedAt", row.optLong("createdAt", 0L))
                ts >= dayStartMs || formatDate(ts) == today
            }
            .mapNotNull { it.optString("text").trim().takeIf(String::isNotEmpty) }

        val watchAll = runCatching { WhaleProactiveEngine.list(context, includeClosed = true) }.getOrDefault(emptyList())
        val openWatch = watchAll.filter { it.status == "open" || it.status == "snoozed" }.map { it.title }
        val doneToday = watchAll.filter { it.status == "done" && it.createdAtMs >= dayStartMs }.map { it.title }

        val moodLabel = runCatching {
            val card = CompanionPersonaStore(context).active()
            val pid = card?.optString("id")?.ifBlank { "default" } ?: "default"
            val pname = card?.optString("name")?.ifBlank { "鲸鱼娘" } ?: "鲸鱼娘"
            WhaleEmotionEngine.load(context, pid, pname).mood.label
        }.getOrDefault("温暖陪伴").ifBlank { "温暖陪伴" }

        val entry = synthesizeEntry(
            date = today,
            todayMemories = todayMems,
            totalMemoryCount = allMemRows.size,
            openWatchTitles = openWatch,
            doneWatchTitles = doneToday,
            moodLabel = moodLabel,
            nowMs = nowMs,
        )

        val existing = loadEntries(context).filterNot { it.date == today }.toMutableList()
        existing.add(0, entry)
        persist(context, existing)
        return listJson(context)
    }

    fun listJson(context: Context): JSONObject {
        val entries = loadEntries(context)
        val today = formatDate(System.currentTimeMillis())
        if (entries.none { it.date == today }) {
            return refreshToday(context)
        }
        val arr = JSONArray()
        entries.forEach { arr.put(it.json()) }
        return JSONObject()
            .put("ok", true)
            .put("count", entries.size)
            .put("entries", arr)
    }
}
