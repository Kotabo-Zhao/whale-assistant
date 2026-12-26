package io.deepseekharness.mobile

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri

/** Launcher entries open existing pages only. No text, app name or action is taken from extras. */
internal object WhaleShortcuts {
    private data class Entry(val key: String, val title: Int, val icon: Int) {
        val id get() = "whale-open-$key"
        fun action(context: Context) = "${context.packageName}.open.$key"
    }

    private val entries = listOf(
        Entry("remind", R.string.quick_remind, R.drawable.shortcut_remind),
        Entry("note", R.string.quick_note, R.drawable.shortcut_note),
        Entry("guide", R.string.quick_guide, R.drawable.shortcut_guide),
        Entry("agenda", R.string.quick_agenda, R.drawable.shortcut_agenda),
    )

    private val reminderRoute = Regex("whale-reminder-view://local/(reminders|routines|tasks)/([0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12})")

    fun reminder(context: Context, id: String?, recurring: Boolean, linked: Boolean = false): Intent {
        val section = when {
            linked -> "tasks"
            recurring -> "routines"
            else -> "reminders"
        }
        val uri = "whale-reminder-view://local/$section/$id"
        return Intent(context, MainActivity::class.java)
            .setAction("${context.packageName}.open.agenda")
            .apply { if (reminderRoute.matches(uri)) data = Uri.parse(uri) }
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

    fun destination(context: Context, intent: Intent?): String? {
        if (intent == null || intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
        val key = entries.firstOrNull { it.action(context) == intent.action }?.key ?: return null
        if (key == "agenda") {
            val target = reminderRoute.matchEntire(intent.dataString.orEmpty())
            if (target != null) return "$key/${target.groupValues[1]}/${target.groupValues[2]}"
        }
        return key
    }

    /** Run on a worker. Preserve other published shortcuts and avoid charging the platform
     * update quota on every resume. Pinned mini-tools are managed by their own activity. */
    @Synchronized
    fun publish(context: Context) {
        try {
            val manager = context.getSystemService(ShortcutManager::class.java) ?: return
            val localized = AppLanguage.localizedContext(context)
            val existing = manager.dynamicShortcuts.associateBy { it.id }
            val own = entries.map { it.id }.toSet()
            val free = manager.maxShortcutCountPerActivity - manager.manifestShortcuts.size -
                existing.keys.count { it !in own }
            if (free <= 0 || manager.isRateLimitingActive) return
            val changed = entries.take(free).mapIndexedNotNull { index, entry ->
                val previous = existing[entry.id]
                val label = localized.getString(entry.title)
                val action = entry.action(context)
                if (previous != null && previous.shortLabel?.toString() == label &&
                    previous.rank == index && previous.intent?.action == action) return@mapIndexedNotNull null
                val open = Intent(context, MainActivity::class.java).setAction(action)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                ShortcutInfo.Builder(context, entry.id).setShortLabel(label).setRank(index)
                    .setIcon(Icon.createWithResource(context, entry.icon)).setIntent(open).build()
            }
            if (changed.isNotEmpty()) manager.addDynamicShortcuts(changed)
        } catch (_: RuntimeException) {
            // The launcher can be unavailable while the profile is locked. Retry on next launch.
        }
    }
}
