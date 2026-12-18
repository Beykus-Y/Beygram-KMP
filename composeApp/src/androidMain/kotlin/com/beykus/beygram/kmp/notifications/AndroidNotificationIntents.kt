package com.beykus.beygram.kmp.notifications

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri

private data class NotificationIntentRoute(
    val chatId: Long,
    val groupId: Int,
    val maxId: Int,
    val topicId: Long,
) {
    fun path(open: Boolean): String =
        if (open) "chat/$chatId/$groupId/$maxId/$topicId" else "dismiss/$groupId/$maxId"
}

object AndroidNotificationIntents {
    const val OPEN_CHAT = "com.beykus.beygram.kmp.OPEN_NOTIFICATION_CHAT"
    const val DISMISS = "com.beykus.beygram.kmp.DISMISS_NOTIFICATION"
    private const val CHAT_ID = "notification_chat_id"
    private const val GROUP_ID = "notification_group_id"
    private const val MAX_ID = "notification_max_id"
    private const val TOPIC = "notification_topic"
    private const val TOKEN = "private_notification_session"

    /** A cold start or retired publisher cannot authorize a previous process's route. */
    fun parseChatOpenTarget(context: Context, intent: Intent?): NotificationOpenTarget? {
        val route = verifiedShape(context, intent, open = true) ?: return null
        return AndroidNotificationRuntime.get(context).open(
            intent?.getStringExtra(TOKEN) ?: return null,
            route.chatId, route.groupId, route.maxId, route.topicId,
        )
    }

    internal fun handleDismiss(context: Context, intent: Intent) {
        val route = verifiedShape(context, intent, open = false) ?: return
        val token = intent.getStringExtra(TOKEN) ?: return
        AndroidNotificationRuntime.get(context).dismissLocal(token, route.groupId, route.maxId)
    }

    internal fun chat(
        context: Context,
        sessionToken: String,
        chatId: Long,
        groupId: Int,
        maxId: Int,
        topicId: Long,
    ): PendingIntent? {
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName) ?: return null
        if (launch.component?.packageName != context.packageName) return null
        val route = NotificationIntentRoute(chatId, groupId, maxId, topicId)
        val intent = fill(context, launch, OPEN_CHAT, route, sessionToken)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    internal fun dismiss(context: Context, sessionToken: String, groupId: Int, maxId: Int): PendingIntent {
        val route = NotificationIntentRoute(0, groupId, maxId, 0)
        val intent = fill(context, Intent(context, NotificationDismissReceiver::class.java), DISMISS, route, sessionToken)
        return PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun fill(context: Context, intent: Intent, action: String, route: NotificationIntentRoute, token: String): Intent =
        intent.setAction(action)
            .setData(Uri.parse("beygram://${context.packageName}/notifications/$token/${route.path(action == OPEN_CHAT)}"))
            .putExtra(CHAT_ID, route.chatId)
            .putExtra(GROUP_ID, route.groupId)
            .putExtra(MAX_ID, route.maxId)
            .putExtra(TOPIC, route.topicId)
            .putExtra(TOKEN, token)

    private fun verifiedShape(context: Context, intent: Intent?, open: Boolean): NotificationIntentRoute? {
        if (intent?.action != (if (open) OPEN_CHAT else DISMISS)) return null
        val message = intent ?: return null
        val route = NotificationIntentRoute(
            message.getLongExtra(CHAT_ID, 0), message.getIntExtra(GROUP_ID, 0),
            message.getIntExtra(MAX_ID, 0), message.getLongExtra(TOPIC, 0),
        )
        if (route.groupId <= 0 || route.maxId <= 0 || route.topicId !in 0..Int.MAX_VALUE.toLong()) return null
        if ((open && route.chatId == 0L) || (!open && (route.chatId != 0L || route.topicId != 0L))) return null
        val token = message.getStringExtra(TOKEN)?.takeIf {
            it.length == 36 && it.all { c -> c in '0'..'9' || c in 'a'..'f' || c == '-' }
        } ?: return null
        val data = message.data ?: return null
        return route.takeIf {
            data.scheme == "beygram" && data.encodedAuthority == context.packageName &&
                data.encodedQuery == null && data.encodedFragment == null &&
                data.encodedPath == "/notifications/$token/${route.path(open)}"
        }
    }
}
