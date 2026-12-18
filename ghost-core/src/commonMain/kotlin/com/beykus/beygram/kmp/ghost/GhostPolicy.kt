package com.beykus.beygram.kmp.ghost

/**
 * Every privacy-observable action Ghost Mode can hold back.
 *
 * [READ_RECEIPTS] covers TDLib `ViewMessages` with both `forceRead=false` (history views) and `forceRead=true`
 * (explicit mark-as-read). [TYPING] covers `SendChatAction` and `ChatActionCancel`. [ONLINE] covers
 * `SetOption("online", ...)` and is account-wide. [OPEN_CONTENT] covers `OpenMessageContent`. [STORY_VIEW] covers
 * story open/close effects.
 */
enum class GhostEffect { READ_RECEIPTS, TYPING, ONLINE, OPEN_CONTENT, STORY_VIEW }

/**
 * Pure policy: decides whether [effect] is allowed for [chatId] under [config].
 *
 * Order of precedence mirrors BeyGram's Stealth 2.0 policy:
 * 1. [GhostModeConfig.failClosed] refuses everything, including per-chat [GhostChatException.Allow].
 * 2. [GhostEffect.ONLINE] is account-wide and ignores per-chat exceptions.
 * 3. A per-chat [GhostChatException.Allow] or [GhostChatException.Block] overrides the account switch for that chat.
 * 4. Otherwise the matching account switch decides; the default config allows every effect.
 */
object GhostPolicy {
    fun allows(config: GhostModeConfig, effect: GhostEffect, chatId: Long? = null): Boolean {
        if (config.failClosed) return false
        if (effect == GhostEffect.ONLINE) return !config.hideOnline
        if (chatId != null) {
            when (config.chats[chatId]) {
                GhostChatException.Allow -> return true
                GhostChatException.Block -> return false
                GhostChatException.Inherit, null -> Unit
            }
        }
        return when (effect) {
            GhostEffect.READ_RECEIPTS -> !config.hideReadReceipts
            GhostEffect.TYPING -> !config.hideTyping
            GhostEffect.ONLINE -> !config.hideOnline
            GhostEffect.OPEN_CONTENT -> !config.hideOpenContent
            GhostEffect.STORY_VIEW -> !config.hideStoryViews
        }
    }
}

/** Convenience form of [GhostPolicy.allows]. */
fun GhostModeConfig.allows(effect: GhostEffect, chatId: Long? = null): Boolean = GhostPolicy.allows(this, effect, chatId)
