package com.beykus.beygram.kmp.notifications

import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.GraphicsEnvironment
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class DesktopTrayLabels(
    val appName: String = "BeyGram",
    val open: String = "Открыть",
    val exit: String = "Выход",
    val unreadTooltip: (Int) -> String = { "BeyGram — непрочитанных: $it" },
    val newMessageFallback: String = "Новое сообщение",
)

/**
 * Native JVM/AWT system tray and OS notification presenter for Windows and Linux.
 * Gracefully degrades in headless/unsupported environments (e.g. unit tests) without throwing.
 */
class DesktopSystemTrayController(
    private val labels: DesktopTrayLabels = DesktopTrayLabels(),
    private val onOpenWindow: () -> Unit = {},
    private val onExitApplication: () -> Unit = {},
) {
    private val handledByGroup = ConcurrentHashMap<Int, Int>()
    private var trayIcon: TrayIcon? = null
    private var installed = false
    private var lastUnread = -1
    private var session: NotificationSession? = null
    private val isLinux = System.getProperty("os.name", "")
        .lowercase(Locale.ROOT)
        .contains("linux")

    @Synchronized
    fun install() {
        if (installed) return
        installed = true
        if (GraphicsEnvironment.isHeadless() || !SystemTray.isSupported()) return
        runCatching {
            val tray = SystemTray.getSystemTray()
            val popup = PopupMenu().apply {
                add(MenuItem(labels.open).apply { addActionListener { onOpenWindow() } })
                addSeparator()
                add(MenuItem(labels.exit).apply { addActionListener { onExitApplication() } })
            }
            val icon = TrayIcon(renderTrayBadgeImage(0), labels.appName, popup).apply {
                isImageAutoSize = true
                addActionListener { onOpenWindow() }
            }
            tray.add(icon)
            trayIcon = icon
            lastUnread = 0
        }
    }

    @Synchronized
    fun updateUnreadCount(unreadChats: Int) {
        val safeCount = unreadChats.coerceAtLeast(0)
        if (safeCount == lastUnread) return
        lastUnread = safeCount
        val icon = trayIcon ?: return
        runCatching {
            icon.image = renderTrayBadgeImage(safeCount)
            icon.toolTip = if (safeCount > 0) labels.unreadTooltip(safeCount) else labels.appName
        }
    }

    @Synchronized
    fun render(
        state: NotificationsState,
        preferences: NotificationPreferences,
        presentation: NotificationPresentation,
        authorized: Boolean,
        stillCurrent: () -> Boolean = { true },
    ) {
        if (!stillCurrent()) return
        val current = state.session?.takeIf { authorized && preferences.enabled }
        if (session != current) {
            handledByGroup.clear()
            session = current
        }
        updateUnreadCount(if (current != null) state.totalUnreadChats else 0)
        if (current == null || !state.initialized) return

        for (group in state.groups) {
            val maxId = group.notices.maxOfOrNull { it.id } ?: 0
            val fresh = group.alertId > (handledByGroup[group.groupId] ?: 0)
            val suppressed = !authorized ||
                !preferences.enabled ||
                group.isMuted ||
                (group.archived && !preferences.archiveSound) ||
                (presentation.foreground && group.chatId in presentation.openedChats) ||
                group.notices.isEmpty()

            if (suppressed) {
                if (authorized && maxId > (handledByGroup[group.groupId] ?: 0)) {
                    handledByGroup[group.groupId] = maxId
                }
                continue
            }
            if (!fresh) continue

            val latest = group.notices.last()
            val hideTitle = !preferences.previews || group.hasProtectedContent ||
                NotificationPreviewPolicy.hideTitle(group.isSecret, group.metadataReady)
            val hideSender = NotificationPreviewPolicy.hideSender(
                group.isSecret, group.metadataReady, group.hasProtectedContent,
            )
            val hideText = NotificationPreviewPolicy.hideText(
                preferences.previews, latest.previewAllowed, group.isSecret,
                group.metadataReady, group.hasProtectedContent,
            )
            val title = if (hideTitle) labels.appName else group.title
            val rawBody = if (hideText) labels.newMessageFallback else latest.text
            val body = if (!hideSender && group.isGroup && latest.sender.isNotBlank() && !hideText) {
                "${latest.sender}: $rawBody"
            } else {
                rawBody
            }

            if (!stillCurrent()) return
            if (postOsNotification(title, body)) {
                handledByGroup[group.groupId] = maxId
            }
        }
    }

    private fun postOsNotification(title: String, body: String): Boolean {
        val icon = trayIcon
        if (icon != null && !isLinux) {
            return runCatching {
                icon.displayMessage(title, body, TrayIcon.MessageType.INFO)
                true
            }.getOrDefault(false)
        }
        if (isLinux) {
            val sent = runCatching {
                ProcessBuilder(notificationCommand(labels.appName, title, body))
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
                true
            }.getOrDefault(false)
            if (sent) return true
        }
        if (icon != null) {
            return runCatching {
                icon.displayMessage(title, body, TrayIcon.MessageType.INFO)
                true
            }.getOrDefault(false)
        }
        return false
    }

    @Synchronized
    fun dispose() {
        val icon = trayIcon
        trayIcon = null
        installed = false
        session = null
        handledByGroup.clear()
        if (icon == null) return
        runCatching {
            if (SystemTray.isSupported()) SystemTray.getSystemTray().remove(icon)
        }
    }

    companion object {
        internal fun renderTrayBadgeImage(unreadCount: Int, size: Int = 32): BufferedImage {
            val img = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
            val g: Graphics2D = img.createGraphics()
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
                // Base BeyGram rounded circle
                g.color = Color(0x6A, 0x4F, 0xDC)
                g.fillOval(1, 1, size - 2, size - 2)
                // Monogram "B"
                g.color = Color.WHITE
                g.font = Font(Font.SANS_SERIF, Font.BOLD, (size * 0.56f).toInt())
                val fm = g.fontMetrics
                val letter = "B"
                val lx = (size - fm.stringWidth(letter)) / 2
                val ly = (size - fm.height) / 2 + fm.ascent
                g.drawString(letter, lx, ly)

                if (unreadCount > 0) {
                    val label = if (unreadCount > 99) "99+" else unreadCount.toString()
                    val badgeD = (size * 0.52f).toInt()
                    val bx = size - badgeD
                    val by = 0
                    g.color = Color(0xE5, 0x39, 0x35)
                    g.fillOval(bx, by, badgeD, badgeD)
                    g.color = Color.WHITE
                    g.font = Font(Font.SANS_SERIF, Font.BOLD, (size * 0.28f).toInt().coerceAtLeast(8))
                    val bfm = g.fontMetrics
                    val tx = bx + (badgeD - bfm.stringWidth(label)) / 2
                    val ty = by + (badgeD - bfm.height) / 2 + bfm.ascent
                    g.drawString(label, tx, ty)
                }
            } finally {
                g.dispose()
            }
            return img
        }
    }
}

/** Fixed executable, no shell; text does not become an option, template or command. */
internal fun notificationCommand(app: String, title: String, body: String): List<String> =
    listOf("notify-send", "-a", app.take(80), "--", plainNotificationText(title, 160), plainNotificationText(body, 1024))

private fun plainNotificationText(value: String, limit: Int): String =
    value.take(limit).filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
