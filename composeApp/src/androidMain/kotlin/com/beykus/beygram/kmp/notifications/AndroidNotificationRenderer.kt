package com.beykus.beygram.kmp.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat

internal class AndroidNotificationRenderer(private val context: Context) {
    private val prefix = "beygram_message_"
    private fun tag(id: Int) = "$prefix$id"
    private val manager = context.getSystemService(NotificationManager::class.java)
    private val compat = NotificationManagerCompat.from(context)
    private val handled = mutableMapOf<Int, Int>()
    private val dismissed = mutableMapOf<Int, Int>()
    private val postedTags = mutableSetOf<String>()

    init {
        channels(context)
    }

    fun render(
        state: NotificationsState,
        config: NotificationPreferences,
        presentation: NotificationPresentation,
        sessionToken: String,
        current: () -> Boolean,
    ) {
        if (!current() || !state.initialized || state.session == null || !config.enabled) return
        val shown = mutableSetOf<String>()
        val smallIcon = resolveSmallIcon(context)

        for (group in state.groups) {
            if (!current()) return
            val tag = tag(group.groupId)
            val maxId = group.notices.maxOfOrNull { it.id } ?: 0
            if (group.groupId <= 0 || maxId <= 0) continue
            val fresh = group.alertId > (handled[group.groupId] ?: 0)
            val notices = group.notices.filter { it.id > (dismissed[group.groupId] ?: 0) }
            if (!canNotify(context) || notices.isEmpty() ||
                (presentation.foreground && group.chatId in presentation.openedChats)
            ) {
                handled[group.groupId] = maxOf(handled[group.groupId] ?: 0, maxId)
                continue
            }

            val hideContent = !config.previews || group.hasProtectedContent ||
                NotificationPreviewPolicy.hideTitle(group.isSecret, group.metadataReady)
            val title = if (hideContent) "BeyGram" else group.title
            val style = NotificationCompat.MessagingStyle(
                Person.Builder().setName("You").build()
            )
                .setConversationTitle(title)
                .setGroupConversation(!hideContent && group.isGroup)

            notices.forEach { notice ->
                val preview = !NotificationPreviewPolicy.hideText(
                    config.previews, notice.previewAllowed, group.isSecret,
                    group.metadataReady, group.hasProtectedContent,
                )
                style.addMessage(
                    if (preview) notice.text else "New message",
                    notice.dateSeconds * 1000L,
                    Person.Builder().setName(if (!preview || hideContent) "Telegram" else notice.sender.ifBlank { "Telegram" }).build(),
                )
            }

            val latest = notices.last()
            val latestPreview = !NotificationPreviewPolicy.hideText(
                config.previews, latest.previewAllowed, group.isSecret,
                group.metadataReady, group.hasProtectedContent,
            )
            val publicVersion = NotificationCompat.Builder(context, MESSAGES)
                .setSmallIcon(smallIcon)
                .setContentTitle("BeyGram")
                .setContentText("New message")
                .build()

            val builder = NotificationCompat.Builder(context, MESSAGES)
                .setSmallIcon(smallIcon)
                .setContentTitle(title)
                .setContentText(if (latestPreview) latest.text else "New message")
                .setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .setWhen(latest.dateSeconds * 1000L)
                .setShowWhen(true)
                .setNumber(group.totalCount)
                .setAutoCancel(true)
                .setDeleteIntent(AndroidNotificationIntents.dismiss(context, sessionToken, group.groupId, maxId))
                .setSilent(!fresh || group.isMuted || (group.archived && !config.archiveSound))
                .setOnlyAlertOnce(!fresh)
                .setPriority(NotificationCompat.PRIORITY_HIGH)

            state.openTarget(state.session, group.groupId, maxId, group.chatId, latest.topicId)?.let { target ->
                AndroidNotificationIntents.chat(context, sessionToken, target.chatId, group.groupId, maxId, target.topicId)
                    ?.let(builder::setContentIntent)
            }
            val notification = builder.build()
            if (!current()) return
            try {
                compat.notify(tag, 0, notification)
                postedTags.add(tag)
                handled[group.groupId] = maxOf(handled[group.groupId] ?: 0, maxId)
            } catch (_: SecurityException) {
            } catch (_: RuntimeException) {
            }
            shown.add(tag)
        }

        if (!current()) return
        if (!state.snapshot) {
            postedTags.filter { it !in shown }.forEach {
                manager.cancel(it, 0)
                postedTags.remove(it)
            }
        }
        if (state.snapshot) {
            postedTags.retainAll(shown)
            manager.activeNotifications
                .filter {
                    owns(it.tag) &&
                        it.tag !in shown
                }
                .forEach { manager.cancel(it.tag, it.id) }

        }
    }

    private fun owns(value: String?): Boolean =
        value?.startsWith(prefix) == true && value.removePrefix(prefix).toIntOrNull() != null

    fun dismissLocal(id: Int, maxId: Int) {
        dismissed[id] = maxOf(dismissed[id] ?: 0, maxId)
        manager.cancel(tag(id), 0)
        postedTags.remove(tag(id))
    }

    fun cancelAllOwned() {
        manager.activeNotifications.filter { owns(it.tag) }.forEach { manager.cancel(it.tag, it.id) }
        postedTags.clear()
        dismissed.clear()
        handled.clear()
    }

    private fun resolveSmallIcon(context: Context): Int =
        context.applicationInfo.icon.takeIf { it != 0 } ?: android.R.drawable.stat_notify_chat

    companion object {
        const val MESSAGES = "messages_v1"
        const val CONNECTION = "background_connection_v1"

        fun canNotify(context: Context): Boolean =
            (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED) && NotificationManagerCompat.from(context).areNotificationsEnabled()

        fun channelBlocked(context: Context, channelId: String): Boolean =
            context.getSystemService(NotificationManager::class.java)
                .getNotificationChannel(channelId)?.importance == NotificationManager.IMPORTANCE_NONE

        fun messagesChannelBlocked(context: Context): Boolean = channelBlocked(context, MESSAGES)

        fun channels(context: Context) {
            context.getSystemService(NotificationManager::class.java).createNotificationChannels(
                listOf(
                    NotificationChannel(
                        MESSAGES,
                        "Messages",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "Incoming message notifications"
                        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    },
                    NotificationChannel(
                        CONNECTION,
                        "Background connection",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "Keeps Telegram connection active"
                        setSound(null, null)
                        enableVibration(false)
                        setShowBadge(false)
                    },
                )
            )
        }
    }
}
