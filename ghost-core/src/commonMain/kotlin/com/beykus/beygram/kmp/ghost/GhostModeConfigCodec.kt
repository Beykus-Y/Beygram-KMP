package com.beykus.beygram.kmp.ghost

/**
 * Pure, platform-independent text codec for [GhostModeConfig].
 *
 * The format is a small line-oriented key/value document with a fixed header so it can be stored in a plain file
 * on every KMP target without extra serialization dependencies:
 *
 * ```
 * beygram-ghost-mode-v1
 * hide_read_receipts=true
 * ...
 * chat:-100123=Block
 * ```
 *
 * Decoding is strict: an unknown header, duplicate key, malformed boolean, unknown enum or unparsable chat id
 * throws [IllegalArgumentException]. Callers treat any decode error as unreadable stored settings and switch
 * Ghost Mode to fail-closed ([GhostModeConfig.FailClosed]).
 */
object GhostModeConfigCodec {
    const val HEADER = "beygram-ghost-mode-v1"

    fun encode(config: GhostModeConfig): String = buildString {
        append(HEADER).append('\n')
        line("hide_read_receipts", config.hideReadReceipts)
        line("hide_typing", config.hideTyping)
        line("hide_online", config.hideOnline)
        line("hide_open_content", config.hideOpenContent)
        line("hide_story_views", config.hideStoryViews)
        line("preserve_deleted", config.preserveDeletedMessages)
        line("preserve_edited", config.preserveEditedMessages)
        line("fail_closed", config.failClosed)
        config.chatExceptionOwner?.takeIf { it > 0L && config.chats.isNotEmpty() }?.let {
            append("chat_owner=").append(it).append('\n')
        }
        for ((chatId, exception) in config.chats.entries.sortedBy { it.key }) {
            if (exception != GhostChatException.Inherit) {
                append("chat:").append(chatId).append('=').append(exception.name).append('\n')
            }
        }
    }

    private fun StringBuilder.line(key: String, value: Boolean) {
        append(key).append('=').append(value).append('\n')
    }

    fun decode(text: String): GhostModeConfig {
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        require(lines.isNotEmpty() && lines.first() == HEADER) { "Unsupported Ghost Mode config header" }
        val seen = HashSet<String>()
        var hideReadReceipts = false
        var hideTyping = false
        var hideOnline = false
        var hideOpenContent = false
        var hideStoryViews = false
        var preserveDeleted = false
        var preserveEdited = false
        var failClosed = false
        var chatExceptionOwner: Long? = null
        val chats = LinkedHashMap<Long, GhostChatException>()
        for (raw in lines.drop(1)) {
            val separator = raw.indexOf('=')
            require(separator > 0 && separator < raw.lastIndex) { "Malformed Ghost Mode config line" }
            val key = raw.substring(0, separator).trim()
            val value = raw.substring(separator + 1).trim()
            require(seen.add(key)) { "Duplicate Ghost Mode config key" }
            if (key.startsWith("chat:")) {
                val chatId = key.removePrefix("chat:").toLongOrNull()
                    ?: throw IllegalArgumentException("Malformed Ghost Mode chat id")
                val exception = enumValueOf<GhostChatException>(value)
                require(exception != GhostChatException.Inherit) { "Inherit exceptions must not be persisted" }
                chats[chatId] = exception
            } else if (key == "chat_owner") {
                chatExceptionOwner = value.toLongOrNull()?.takeIf { it > 0L }
                    ?: throw IllegalArgumentException("Malformed Ghost Mode chat owner")
            } else {
                val flag = parseBoolean(value)
                when (key) {
                    "hide_read_receipts" -> hideReadReceipts = flag
                    "hide_typing" -> hideTyping = flag
                    "hide_online" -> hideOnline = flag
                    "hide_open_content" -> hideOpenContent = flag
                    "hide_story_views" -> hideStoryViews = flag
                    "preserve_deleted" -> preserveDeleted = flag
                    "preserve_edited" -> preserveEdited = flag
                    "fail_closed" -> failClosed = flag
                    else -> throw IllegalArgumentException("Unknown Ghost Mode config key")
                }
            }
        }
        return GhostModeConfig(
            hideReadReceipts = hideReadReceipts,
            hideTyping = hideTyping,
            hideOnline = hideOnline,
            hideOpenContent = hideOpenContent,
            hideStoryViews = hideStoryViews,
            preserveDeletedMessages = preserveDeleted,
            preserveEditedMessages = preserveEdited,
            chats = chats,
            failClosed = failClosed,
            chatExceptionOwner = chatExceptionOwner?.takeIf { chats.isNotEmpty() },
        ).sanitized()
    }

    private fun parseBoolean(raw: String): Boolean = when (raw) {
        "true" -> true
        "false" -> false
        else -> throw IllegalArgumentException("Malformed Ghost Mode boolean")
    }
}
