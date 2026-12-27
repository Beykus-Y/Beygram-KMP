package com.beykus.beygram.kmp.notifications

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.util.UUID

/** Separate local muted-chat channel; does not allocate or dismiss ordinary TDLib groups. */
internal class AndroidTriggerAlerts(private val context: Context, private val accountId: String = "legacy") {
    init { require(isValidNotificationAccountId(accountId)) }
    private val prefix = if (accountId == "legacy") PREFIX else "$PREFIX${accountId}_"
    private fun ownsTag(tag: String?): Boolean = tag != null && tag.startsWith(prefix) &&
        TAG_UUID.matches(tag.removePrefix(prefix))
    private val manager get() = context.getSystemService(NotificationManager::class.java)
    // Only opaque tags are exposed to Android; the local map is bounded and
    // stores notification authority (no message, title, sender or matched word).
    private val posted = LinkedHashMap<String,TriggerAlert>()
    fun cancelAll() {
        runCatching { manager?.activeNotifications?.filter { ownsTag(it.tag) }
            ?.forEach { manager?.cancel(it.tag,it.id) } }
        posted.clear()
    }

    /** A retired host may retract only the UUIDs it actually posted, never the
     * whole slot prefix now owned by a newer composition. */
    fun cancelOwnPosted() {
        posted.keys.toList().forEach { tag -> runCatching { manager?.cancel(tag,0) } }
        posted.clear()
    }

    fun cancelInvalid(stillAllowed: (TriggerAlert) -> Boolean) {
        val invalid = posted.filterValues { !stillAllowed(it) }.keys.toList()
        invalid.forEach { tag ->
            val cancelled = runCatching { manager?.let { it.cancel(tag,0); true } ?: false }.getOrDefault(false)
            if (cancelled) posted.remove(tag)
        }
    }

    fun post(alert: TriggerAlert, stillAllowed: () -> Boolean) {
        if (!AndroidNotificationRenderer.canNotify(context) || !stillAllowed()) return
        val nm = manager ?: return
        val icon = context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.stat_notify_chat
        val channel = "trigger_words_v1"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(NotificationChannel(channel,"Триггер-слова",NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Совпадения в заглушённых чатах"
                lockscreenVisibility = Notification.VISIBILITY_PRIVATE
            })
        }
        val title = "BeyGram"
        val body = "Совпадение триггер-слова в заглушённом чате"
        val generic = NotificationCompat.Builder(context,channel).setSmallIcon(icon)
            .setContentTitle("BeyGram").setContentText(body).build()
        val builder = NotificationCompat.Builder(context,channel)
            .setSmallIcon(icon).setContentTitle(title).setContentText(body)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(generic)
            .setWhen(System.currentTimeMillis()).setAutoCancel(true)
        context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { launch ->
            builder.setContentIntent(PendingIntent.getActivity(context,0,launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        }
        try {
            if (!stillAllowed() || !AndroidNotificationRenderer.canNotify(context)) return
            nm.activeNotifications.filter { ownsTag(it.tag) }
                .sortedByDescending { it.postTime }.drop(9)
                .forEach { nm.cancel(it.tag,it.id); it.tag?.let(posted::remove) }
            while (posted.size >= 10) {
                val oldest = posted.keys.first()
                nm.cancel(oldest,0)
                posted.remove(oldest)
            }
            val tag = prefix + UUID.randomUUID().toString()
            val notification = builder.build()
            if (!AndroidNotificationRenderer.canNotify(context) || !stillAllowed()) return
            NotificationManagerCompat.from(context).notify(tag,0,notification)
            posted[tag] = alert
        } catch (_: SecurityException) {
        } catch (_: RuntimeException) {
        }
    }

    private companion object {
        const val PREFIX = "beygram_trigger_"
        val TAG_UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
    }
}
