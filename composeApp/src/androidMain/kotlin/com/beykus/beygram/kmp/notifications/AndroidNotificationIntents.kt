package com.beykus.beygram.kmp.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.security.MessageDigest

private fun constantTimeEquals(expected: String?, actual: String?): Boolean {
    if (expected == null || actual == null) return false
    return MessageDigest.isEqual(expected.toByteArray(Charsets.UTF_8), actual.toByteArray(Charsets.UTF_8))
}

internal fun notificationChatPath(
    accountId: String,
    chatId: Long,
    groupId: Int,
    maxId: Int,
    topicId: Long,
): String {
    require(isValidNotificationAccountId(accountId))
    return if (accountId == "legacy") "chat/$chatId/$groupId/$maxId/$topicId"
    else "account/$accountId/chat/$chatId/$groupId/$maxId/$topicId"
}

internal fun notificationReplyPath(accountId: String, groupId: Int): String {
    require(isValidNotificationAccountId(accountId))
    require(groupId > 0)
    return if (accountId == "legacy") "reply/$groupId" else "account/$accountId/reply/$groupId"
}

object AndroidNotificationIntents {
    const val OPEN_CHAT = "com.beykus.beygram.kmp.OPEN_NOTIFICATION_CHAT"
    const val OPEN_SETTINGS = "com.beykus.beygram.kmp.OPEN_NOTIFICATION_SETTINGS"
    const val DISMISS = "com.beykus.beygram.kmp.DISMISS_NOTIFICATION"
    const val REPLY = "com.beykus.beygram.kmp.REPLY_NOTIFICATION"
    const val CHAT_ID = "notification_chat_id"
    const val ACCOUNT_ID = "notification_account_id"
    const val GROUP_ID = "notification_group_id"
    const val MAX_ID = "notification_max_id"
    const val REPLY_TEXT = "notification_reply_text"
    const val REPLY_TO = "notification_reply_to"
    const val TOPIC = "notification_reply_topic"
    private const val TOKEN = "notification_intent_token"
    private const val ROUTE_SESSION = "notification_route_session"

    internal fun intentToken(intent: Intent): String? = intent.getStringExtra(TOKEN)

    // PendingIntent identity includes a non-secret digest of the session token.
    // FLAG_UPDATE_CURRENT cannot silently re-authorize an old session's action.
    private fun sessionId(token: String): String = MessageDigest.getInstance("SHA-256")
        .digest(token.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    private fun sessionPath(path: String,token: String): String = "$path/session/${sessionId(token)}"
    private fun matchesPath(intent: Intent,path: String): Boolean {
        val route = intent.getStringExtra(ROUTE_SESSION) ?: return false
        return route.length == 64 && route.all { it in '0'..'9' || it in 'a'..'f' } &&
            intent.data?.path?.trimStart('/') == "$path/session/$route"
    }

    fun valid(context: Context,intent: Intent): Boolean {
        if (intent.data?.scheme != "beygram" || intent.data?.authority != context.packageName) return false
        val account = when (intent.action) {
            OPEN_CHAT -> accountForChatIntent(intent)
            DISMISS -> accountForDismissIntent(intent)
            else -> null
        } ?: return false
        val stored = AndroidNotificationRuntime.get(context).existingPreferencesForAccount(account)?.currentSession() ?: return false
        return constantTimeEquals(stored.intentToken,intentToken(intent)) &&
            constantTimeEquals(sessionId(stored.intentToken),intent.getStringExtra(ROUTE_SESSION))
    }

    fun replySession(context: Context, intent: Intent, accountId: String = "legacy"): String? {
        if (intent.data?.scheme != "beygram" || intent.data?.authority != context.packageName ||
            replyAccount(intent) != accountId) return null
        val stored = AndroidNotificationRuntime.get(context).existingPreferencesForAccount(accountId)?.currentSession() ?: return null
        val session = stored.replyToken
        if (!constantTimeEquals(sessionId(session),intent.getStringExtra(ROUTE_SESSION))) return null
        val routing = replyRoutingToken(
            secret = session,
            chatId = intent.getLongExtra(CHAT_ID, 0L),
            groupId = intent.getIntExtra(GROUP_ID, 0),
            maxId = intent.getIntExtra(MAX_ID, 0),
            replyToMessageId = intent.getLongExtra(REPLY_TO, 0L),
            topicId = intent.getLongExtra(TOPIC, 0L),
        )
        return session.takeIf { constantTimeEquals(routing, intent.getStringExtra(TOKEN)) }
    }

    fun replyAccount(intent: Intent): String? {
        val accountId = intent.getStringExtra(ACCOUNT_ID) ?: "legacy"
        if (!isValidNotificationAccountId(accountId)) return null
        val groupId = intent.getIntExtra(GROUP_ID, 0)
        val chatId = intent.getLongExtra(CHAT_ID, 0L)
        if (groupId <= 0 || chatId == 0L) return null
        val path = notificationReplyPath(accountId, groupId)
        return accountId.takeIf { matchesPath(intent,path) }
    }

    /** Extracts a verified [NotificationOpenTarget] from an activity launch intent, or null if invalid/untrusted. */
    fun parseChatOpenTarget(context: Context, intent: Intent?): NotificationOpenTarget? {
        if (intent == null || intent.action != OPEN_CHAT || !valid(context, intent)) return null
        val accountId = accountForChatIntent(intent) ?: return null
        val owner = AndroidNotificationRuntime.get(context).openOwner(accountId,intentToken(intent) ?: return null) ?: return null
        val chatId = intent.getLongExtra(CHAT_ID, 0L)
        if (chatId == 0L || intent.getIntExtra(GROUP_ID,0) <= 0 || intent.getIntExtra(MAX_ID,0) <= 0) return null
        val topicId = intent.getLongExtra(TOPIC, 0L)
        return NotificationOpenTarget(chatId = chatId, topicId = topicId, accountId = accountId, owner = owner)
    }

    fun chat(
        context: Context,
        chatId: Long,
        groupId: Int,
        maxId: Int,
        topicId: Long = 0L,
        accountId: String = "legacy",
    ): PendingIntent {
        require(isValidNotificationAccountId(accountId)) { "Некорректный аккаунт уведомлений" }
        val path = notificationChatPath(accountId, chatId, groupId, maxId, topicId)
        val token = AndroidNotificationRuntime.get(context).preferencesForAccount(accountId).intentToken()
        val launcherIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?: context.packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setPackage(context.packageName),
                0,
            ).firstOrNull()?.let { resolved ->
                Intent().setClassName(resolved.activityInfo.packageName, resolved.activityInfo.name)
            }
            ?: error("Не найдена активность запуска приложения")
        val launchIntent = launcherIntent
            .setAction(OPEN_CHAT)
            .setData(Uri.parse("beygram://${context.packageName}/${sessionPath(path,token)}"))
            .putExtra(CHAT_ID, chatId)
            .putExtra(ACCOUNT_ID, accountId)
            .putExtra(GROUP_ID, groupId)
            .putExtra(MAX_ID, maxId)
            .putExtra(TOPIC, topicId)
            .putExtra(TOKEN,token)
            .putExtra(ROUTE_SESSION,sessionId(token))
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun accountForChatIntent(intent: Intent): String? {
        val accountId = intent.getStringExtra(ACCOUNT_ID) ?: "legacy"
        if (!isValidNotificationAccountId(accountId)) return null
        val chatId = intent.getLongExtra(CHAT_ID, 0L)
        val groupId = intent.getIntExtra(GROUP_ID, 0)
        val maxId = intent.getIntExtra(MAX_ID, 0)
        val topicId = intent.getLongExtra(TOPIC, 0L)
        val expected = notificationChatPath(accountId, chatId, groupId, maxId, topicId)
        return accountId.takeIf { matchesPath(intent,expected) }
    }

    fun dismiss(context: Context, groupId: Int, maxId: Int, accountId: String = "legacy"): PendingIntent {
        require(isValidNotificationAccountId(accountId))
        val path = if (accountId == "legacy") "dismiss/$groupId/$maxId"
        else "account/$accountId/dismiss/$groupId/$maxId"
        val token = AndroidNotificationRuntime.get(context).preferencesForAccount(accountId).intentToken()
        return PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, NotificationDismissReceiver::class.java)
                .setAction(DISMISS)
                .setData(Uri.parse("beygram://${context.packageName}/${sessionPath(path,token)}"))
                .putExtra(ACCOUNT_ID, accountId)
                .putExtra(GROUP_ID, groupId)
                .putExtra(MAX_ID, maxId)
                .putExtra(TOKEN,token)
            .putExtra(ROUTE_SESSION,sessionId(token)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    fun accountForDismissIntent(intent: Intent): String? {
        val account = intent.getStringExtra(ACCOUNT_ID) ?: "legacy"
        if (!isValidNotificationAccountId(account)) return null
        val group = intent.getIntExtra(GROUP_ID, 0)
        val newest = intent.getIntExtra(MAX_ID, 0)
        if (group <= 0 || newest <= 0) return null
        val expected = if (account == "legacy") "dismiss/$group/$newest"
        else "account/$account/dismiss/$group/$newest"
        return account.takeIf { matchesPath(intent,expected) }
    }

    fun reply(
        context: Context,
        chatId: Long,
        groupId: Int,
        maxId: Int,
        replyToMessageId: Long,
        topicId: Long,
        accountId: String = "legacy",
    ): PendingIntent {
        require(isValidNotificationAccountId(accountId))
        val path = notificationReplyPath(accountId, groupId)
        val session = AndroidNotificationRuntime.get(context).preferencesForAccount(accountId).replyToken()
        return PendingIntent.getBroadcast(
            context,
            0,
            Intent(context, NotificationReplyReceiver::class.java)
                .setAction(REPLY)
                .setData(Uri.parse("beygram://${context.packageName}/${sessionPath(path,session)}"))
                .putExtra(ACCOUNT_ID, accountId)
                .putExtra(CHAT_ID, chatId)
                .putExtra(GROUP_ID, groupId)
                .putExtra(MAX_ID, maxId)
                .putExtra(REPLY_TO, replyToMessageId)
                .putExtra(TOPIC, topicId)
                .putExtra(TOKEN, replyRoutingToken(session, chatId, groupId, maxId, replyToMessageId, topicId))
                .putExtra(ROUTE_SESSION,sessionId(session)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_ONE_SHOT or mutability(),
        )
    }

    private fun mutability(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
}
