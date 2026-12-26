package io.deepseekharness.mobile.companion

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import io.deepseekharness.mobile.AppForeground
import io.deepseekharness.mobile.MainActivity
import io.deepseekharness.mobile.R
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 所有要打扰主人的系统通知都从这里出去。
 * 旧渠道（任务完成、后台提问、提醒、候选事项）保留不删，避免升级后用户已经调过的重要性丢失；
 * 新通知写到合并后的三个渠道。若调用方还要自己加快捷回复，用 [submit] 的 poster。
 */
internal object InterruptionBroker {
    const val EXTRA_OPENED = "whale_interruption_opened"
    const val ACTION_DISMISS = "io.deepseekharness.mobile.ACTION_INTERRUPTION_DISMISS"
    const val EXTRA_SOURCE = "source"

    private const val PREFS = "whale_interruption_broker_v1"
    private const val KEY_RECENT = "recent"
    private const val KEY_DIGEST = "digest"
    private const val KEY_DIGEST_BUCKET = "digest_bucket"

    fun submit(
        context: Context,
        request: InterruptionPolicy.Request,
        nowMs: Long = System.currentTimeMillis(),
        poster: ((InterruptionPolicy.Decision) -> Unit)? = null,
    ): InterruptionPolicy.Decision {
        val app = context.applicationContext
        val decision = InterruptionPolicy.decide(request, world(app, nowMs))
        remember(app, request.dedupeKey, nowMs, decision.kind)
        if (decision.kind == InterruptionPolicy.Kind.NOTIFY) {
            QuietMetricsStore.recordNotification(app, request.source, decision.countsAgainstCap, nowMs)
            if (poster != null) poster(decision) else post(app, request, decision)
        } else if (decision.kind == InterruptionPolicy.Kind.DEFER_TO_DIGEST) {
            enqueueDigest(app, request, nowMs)
        }
        ActivityLogStore.append(
            app,
            ActivityLogPolicy.Entry(
                id = "int-${request.dedupeKey.hashCode().toUInt()}-$nowMs",
                at = nowMs,
                actor = request.source.ifBlank { "agent" },
                what = when (decision.kind) {
                    InterruptionPolicy.Kind.NOTIFY -> "通知了你：${request.title}"
                    InterruptionPolicy.Kind.IN_APP_ONLY -> "你正在看对话，所以没响铃：${request.title}"
                    InterruptionPolicy.Kind.DEFER_TO_DIGEST -> "先放进摘要，没有响铃：${request.title}"
                    InterruptionPolicy.Kind.DROP -> "同一件事刚说过，这次没再打扰：${request.title}"
                },
                interrupted = decision.kind == InterruptionPolicy.Kind.NOTIFY,
            ),
        )
        return decision
    }

    fun onAppForeground(context: Context, nowMs: Long = System.currentTimeMillis()) {
        flushDigest(context.applicationContext, nowMs)
    }

    fun noteOpened(context: Context, intent: Intent?) {
        val key = intent?.getStringExtra(EXTRA_OPENED)?.trim().orEmpty()
        if (key.isEmpty()) return
        QuietMetricsStore.recordOpened(context)
    }

    fun pendingDigestCount(context: Context): Int = readDigest(context).size

    private fun world(app: Context, nowMs: Long): InterruptionPolicy.World {
        val calendar = Calendar.getInstance().apply { timeInMillis = nowMs }
        val minute = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)
        val store = runCatching { CompanionStore(app) }.getOrNull()
        val quiet = InterruptionPolicy.quietForUnsolicited(
            enabled = store?.quietHoursEnabled == true,
            start = store?.quietHoursStart ?: 22 * 60,
            end = store?.quietHoursEnd ?: 8 * 60,
            minuteOfDay = minute,
        )
        val chat = io.deepseekharness.mobile.AppForeground.isForeground() && ChatPresence.isViewing(nowMs)
        return InterruptionPolicy.World(
            nowMs = nowMs,
            chatVisible = chat,
            quietHours = quiet,
            dndActive = dndActive(app),
            nonUrgentSentToday = QuietMetricsStore.nonUrgentSent(app, nowMs),
            recentKeys = recentKeys(app, nowMs),
            isUserBusy = AppForeground.isForeground() && !chat,
            minutesSinceLastPrompt = WhaleProactiveEngine.minutesSinceLastPrompt(app, nowMs),
            dismissedStreak = WhaleProactiveEngine.dismissedStreak(app),
            unansweredStreak = WhaleProactiveEngine.unansweredStreak(app),
        )
    }

    private fun dndActive(app: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return false
        return runCatching {
            val nm = app.getSystemService(NotificationManager::class.java) ?: return false
            nm.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALL
        }.getOrDefault(false)
    }

    private fun recentKeys(app: Context, nowMs: Long): Set<String> =
        readRecent(app, nowMs).map { it.first }.toSet()

    private fun readRecent(app: Context, nowMs: Long): List<Pair<String, Long>> {
        val raw = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_RECENT, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val parsed = ArrayList<Pair<String, Long>>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val key = o.optString("key")
            if (key.isNotBlank()) parsed += key to o.optLong("at", 0L)
        }
        return InterruptionPolicy.pruneRecent(parsed, nowMs)
    }

    private fun remember(app: Context, key: String, nowMs: Long, kind: InterruptionPolicy.Kind) {
        if (key.isBlank() || kind == InterruptionPolicy.Kind.DROP) return
        val next = readRecent(app, nowMs).filterNot { it.first == key } + (key to nowMs)
        val arr = JSONArray()
        next.takeLast(40).forEach { (k, at) ->
            arr.put(JSONObject().put("key", k).put("at", at))
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_RECENT, arr.toString()).apply()
    }

    private fun enqueueDigest(app: Context, request: InterruptionPolicy.Request, nowMs: Long) {
        val item = InterruptionPolicy.DigestItem(request.dedupeKey, request.title, request.body, nowMs)
        val next = InterruptionPolicy.addDigest(readDigest(app), item)
        writeDigest(app, next)
    }

    private fun readDigest(app: Context): List<InterruptionPolicy.DigestItem> {
        val raw = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_DIGEST, "[]") ?: "[]"
        val arr = runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
        val out = ArrayList<InterruptionPolicy.DigestItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out += InterruptionPolicy.DigestItem(
                dedupeKey = o.optString("dedupeKey"),
                title = o.optString("title"),
                body = o.optString("body"),
                atMs = o.optLong("atMs"),
            )
        }
        return out
    }

    private fun writeDigest(app: Context, items: List<InterruptionPolicy.DigestItem>) {
        val arr = JSONArray()
        items.forEach { item ->
            arr.put(JSONObject().put("dedupeKey", item.dedupeKey).put("title", item.title).put("body", item.body).put("atMs", item.atMs))
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_DIGEST, arr.toString()).apply()
    }

    private fun flushDigest(app: Context, nowMs: Long) {
        val items = readDigest(app)
        val calendar = Calendar.getInstance().apply { timeInMillis = nowMs }
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(nowMs))
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val bucket = InterruptionPolicy.digestBucket(
            hour = calendar.get(Calendar.HOUR_OF_DAY),
            today = today,
            lastBucket = prefs.getString(KEY_DIGEST_BUCKET, "").orEmpty(),
            pending = items.size,
        ) ?: return
        val title = if (bucket.endsWith("evening")) "晚间摘要" else "早间摘要"
        val body = InterruptionPolicy.summarizeDigest(items).ifBlank { "有 ${items.size} 件事等你看" }
        post(
            app,
            InterruptionPolicy.Request("digest", "digest:$bucket", InterruptionPolicy.Urgency.DIGEST, title = title, body = body),
            InterruptionPolicy.Decision(
                InterruptionPolicy.Kind.NOTIFY,
                false,
                InterruptionPolicy.CHANNEL_DIGEST,
                InterruptionPolicy.DIGEST_NOTIFICATION_ID,
            ),
            silent = true,
        )
        QuietMetricsStore.recordNotification(app, "digest", countsAgainstCap = false, nowMs)
        writeDigest(app, emptyList())
        prefs.edit().putString(KEY_DIGEST_BUCKET, bucket).apply()
    }

    private fun post(
        app: Context,
        request: InterruptionPolicy.Request,
        decision: InterruptionPolicy.Decision,
        silent: Boolean = false,
    ) {
        runCatching {
            val nm = app.getSystemService(NotificationManager::class.java) ?: return
            ensureChannels(nm)
            val open = Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                .putExtra(EXTRA_OPENED, request.dedupeKey)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            val openPi = PendingIntent.getActivity(app, decision.notificationId, open, flags)
            val dismiss = Intent(app, InterruptionDismissReceiver::class.java)
                .setAction(ACTION_DISMISS)
                .putExtra(EXTRA_SOURCE, request.source)
            val dismissPi = PendingIntent.getBroadcast(app, decision.notificationId + 1, dismiss, flags)
            val notif = NotificationCompat.Builder(app, decision.channel.ifBlank { InterruptionPolicy.CHANNEL_NORMAL })
                .setSmallIcon(R.drawable.ic_overlay_ball)
                .setContentTitle(request.title.take(36))
                .setContentText(request.body.take(80))
                .setContentIntent(openPi)
                .setDeleteIntent(dismissPi)
                .setAutoCancel(true)
                .setOnlyAlertOnce(true)
                .setSilent(silent || decision.channel == InterruptionPolicy.CHANNEL_DIGEST)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .build()
            nm.notify(decision.notificationId, notif)
        }.onFailure { error ->
            ActivityLogStore.append(
                app,
                ActivityLogPolicy.Entry(
                    id = "int-fail-${request.dedupeKey.hashCode().toUInt()}",
                    at = System.currentTimeMillis(),
                    actor = request.source,
                    what = "通知没有发出去（${error.javaClass.simpleName}）：${request.title}",
                    interrupted = false,
                ),
            )
        }
    }

    private fun ensureChannels(nm: NotificationManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (nm.getNotificationChannel(InterruptionPolicy.CHANNEL_URGENT) == null) {
            nm.createNotificationChannel(NotificationChannel(
                InterruptionPolicy.CHANNEL_URGENT,
                "需要你处理的提醒",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply { description = "到点提醒，以及后台任务需要你确认时" })
        }
        if (nm.getNotificationChannel(InterruptionPolicy.CHANNEL_NORMAL) == null) {
            nm.createNotificationChannel(NotificationChannel(
                InterruptionPolicy.CHANNEL_NORMAL,
                "任务与监控",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = "后台任务完成、监控触发。正在看对话时不会响。" })
        }
        if (nm.getNotificationChannel(InterruptionPolicy.CHANNEL_DIGEST) == null) {
            nm.createNotificationChannel(NotificationChannel(
                InterruptionPolicy.CHANNEL_DIGEST,
                "早晚摘要",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "静默时段和超出每日上限的非紧急事项，合并成早晚各一条"
                setSound(null, null)
                enableVibration(false)
            })
        }
    }
}
