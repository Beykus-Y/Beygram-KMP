package com.beykus.beygram.kmp.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap

internal fun accountNotificationTag(accountId: String, groupId: Int): String {
    require(isValidNotificationAccountId(accountId))
    return if (accountId == "legacy") "beygram_message_$groupId"
    else "beygram_account_message_${accountId.length}_${accountId}_$groupId"
}

internal class AndroidNotificationRenderer(
    private val context: Context,
    private val preferences: AndroidNotificationPreferencesStore,
    private val accountId: String = "legacy",
) {
    @Volatile
    private var accountDisplayName: String = ""

    fun updateAccountDisplayName(name: String) {
        accountDisplayName = name.trim().take(80)
    }

    private val ownTagPrefix = if (accountId == "legacy") "beygram_message_"
    else "beygram_account_message_${accountId.length}_${accountId}_"
    private val previousTagPrefix = if (accountId == "legacy") ownTagPrefix else "beygram_message_${accountId}_"

    private fun ownsTag(tag: String?): Boolean = tag != null && listOf(ownTagPrefix,previousTagPrefix).any { prefix ->
        tag.startsWith(prefix) && tag.removePrefix(prefix).toIntOrNull()?.let { it > 0 } == true
    }

    private fun tag(id: Int) = accountNotificationTag(accountId, id)

    private val manager = context.getSystemService(NotificationManager::class.java)
    private val compat = NotificationManagerCompat.from(context)
    private val failedReplies = ConcurrentHashMap<Int, Int>()
    private val postedTags = ConcurrentHashMap.newKeySet<String>()

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) channels(context)
    }

    fun render(
        state: NotificationsState,
        config: NotificationPreferences,
        presentation: NotificationPresentation,
        authorized: Boolean,
        current: () -> Boolean = { true },
    ) {
        if (!state.initialized && authorized) return
        val shown = mutableSetOf<String>()
        val smallIcon = resolveSmallIcon(context)

        for (group in state.groups) {
            if (!current()) { cancelAllOwned(clearReplyFailures=false); return }
            val tag = tag(group.groupId)
            val maxId = group.notices.maxOfOrNull { it.id } ?: 0
            val fresh = group.alertId > preferences.handled(group.groupId)
            val failedAt = failedReplies[group.groupId]
            if (failedAt != null && maxId > failedAt) failedReplies.remove(group.groupId)
            val notices = group.notices.filter { it.id > preferences.dismissed(group.groupId) }
            if (!authorized || !config.enabled || (!presentation.foreground && !config.background) || !canNotify(context) || notices.isEmpty() ||
                (presentation.foreground && group.chatId in presentation.openedChats)
            ) {
                if (authorized) preferences.handled(group.groupId, maxId)
                continue
            }

            val hideContent = NotificationPreviewPolicy.hideTitle(group.isSecret, group.metadataReady)
            val hideSender = NotificationPreviewPolicy.hideSender(
                group.isSecret, group.metadataReady, group.hasProtectedContent,
            )
            val title = if (hideContent) "BeyGram" else group.title
            val style = NotificationCompat.MessagingStyle(
                Person.Builder().setName("Вы").build()
            )
                .setConversationTitle(title)
                .setGroupConversation(group.isGroup)

            notices.forEach { notice ->
                val preview = !NotificationPreviewPolicy.hideText(
                    config.previews, notice.previewAllowed, group.isSecret,
                    group.metadataReady, group.hasProtectedContent,
                )
                style.addMessage(
                    if (preview) notice.text else "Новое сообщение",
                    notice.dateSeconds * 1000L,
                    Person.Builder().setName(if (hideSender) "Telegram" else notice.sender.ifBlank { title }).build(),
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
                .setContentText("Новое сообщение")
                .build()

            val builder = NotificationCompat.Builder(context, MESSAGES)
                .setSmallIcon(smallIcon)
                .setContentTitle(title)
                .setContentText(if (latestPreview) latest.text else "Новое сообщение")
                .setStyle(style)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
                .setWhen(latest.dateSeconds * 1000L)
                .setShowWhen(true)
                .setNumber(group.totalCount)
                .setAutoCancel(true)
                .setContentIntent(
                    AndroidNotificationIntents.chat(
                        context, group.chatId, group.groupId, maxId, latest.topicId, accountId,
                    )
                )
                .setDeleteIntent(
                    AndroidNotificationIntents.dismiss(context, group.groupId, maxId, accountId)
                )
                .setSilent(!fresh || group.isMuted || (group.archived && !config.archiveSound))
                .setOnlyAlertOnce(!fresh)
                .setPriority(NotificationCompat.PRIORITY_HIGH)

            if (!hideContent) {
                decodeAvatarBitmap(group.avatarBytes)?.let { bmp ->
                    builder.setLargeIcon(bmp)
                }
            }

            if (!hideContent && group.replyable) {
                builder.addAction(
                    replyAction(group.chatId, group.groupId, maxId, latest.messageId, latest.topicId)
                )
            }

            val accountSubtitle = if (accountId == "legacy") null else accountDisplayName.ifBlank { accountId }
            val replyFailed = if (failedReplies.containsKey(group.groupId)) "Не удалось отправить ответ" else null
            val subtitle = listOfNotNull(accountSubtitle, replyFailed).joinToString(" · ")
            if (subtitle.isNotBlank()) builder.setSubText(subtitle)

            val notification = builder.build()
            try {
                if (!current()) { cancelAllOwned(clearReplyFailures=false); return }
                compat.notify(tag, 0, notification)
                if (!current()) { manager.cancel(tag,0); cancelAllOwned(clearReplyFailures=false); return }
                postedTags.add(tag)
                preferences.handled(group.groupId, maxId)
            } catch (_: SecurityException) {
            } catch (_: RuntimeException) {
            }
            shown.add(tag)
        }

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
                    ownsTag(it.tag) && it.tag !in shown && it.id == 0
                }
                .forEach { manager.cancel(it.tag, it.id) }
            failedReplies.keys.filter { id -> state.groups.none { it.groupId == id } }.forEach { failedReplies.remove(it) }
        }
    }

    fun cancelGroup(id: Int) {
        manager.cancel(tag(id), 0)
        if (previousTagPrefix != ownTagPrefix) manager.cancel("$previousTagPrefix$id",0)
        failedReplies.remove(id)
    }

    fun cancelAllOwned(clearReplyFailures: Boolean = true) {
        manager.activeNotifications
            .filter {
                ownsTag(it.tag) && it.id == 0
            }
            .forEach { manager.cancel(it.tag, it.id) }
        postedTags.clear()
        if (clearReplyFailures) failedReplies.clear()
    }

    fun markReplyFailed(id: Int, maxId: Int) {
        failedReplies[id] = maxId
    }

    private fun replyAction(
        chatId: Long,
        groupId: Int,
        maxId: Int,
        replyToMessageId: Long,
        topicId: Long,
    ): NotificationCompat.Action = NotificationCompat.Action.Builder(
        0,
        "Ответить",
        AndroidNotificationIntents.reply(context, chatId, groupId, maxId, replyToMessageId, topicId, accountId),
    )
        .addRemoteInput(
            RemoteInput.Builder(AndroidNotificationIntents.REPLY_TEXT)
                .setLabel("Сообщение")
                .build()
        )
        .setAllowGeneratedReplies(false)
        .build()

    private fun decodeAvatarBitmap(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
            var sampleSize = 1
            val maxSide = 256
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sampleSize * 2) >= maxSide) {
                sampleSize *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        }.getOrNull()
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

        fun channelBlocked(context: Context, channelId: String): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
            return context.getSystemService(NotificationManager::class.java)
                .getNotificationChannel(channelId)?.importance == NotificationManager.IMPORTANCE_NONE
        }

        fun messagesChannelBlocked(context: Context): Boolean = channelBlocked(context, MESSAGES)

        fun channels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            context.getSystemService(NotificationManager::class.java).createNotificationChannels(
                listOf(
                    NotificationChannel(
                        MESSAGES,
                        "Сообщения",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "Уведомления о входящих сообщениях"
                        lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                    },
                    NotificationChannel(
                        CONNECTION,
                        "Фоновое подключение",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "Поддерживает соединение с Telegram активным"
                        setSound(null, null)
                        enableVibration(false)
                        setShowBadge(false)
                    },
                )
            )
        }
    }
}
