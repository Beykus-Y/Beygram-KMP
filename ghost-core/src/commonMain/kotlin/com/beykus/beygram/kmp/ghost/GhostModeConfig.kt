package com.beykus.beygram.kmp.ghost

/**
 * Per-chat exception overriding the account-wide Ghost Mode switches.
 *
 * [Inherit] means "no exception": the chat follows the account switches. It is removed from
 * [GhostModeConfig.chats] by normalization and is never stored there.
 *
 * [Allow] lets chat-scoped effects through even when the account switch hides them.
 * [Block] suppresses chat-scoped effects even when the account switch allows them.
 * Presence ([GhostEffect.ONLINE]) is account-wide in Telegram and is never overridden per chat.
 */
enum class GhostChatException { Inherit, Allow, Block }

/**
 * Named protection presets plus [Custom] for any combination of the signal switches that matches none of them.
 * A preset only covers the five privacy signal switches; chat exceptions, archive flags and [GhostModeConfig.failClosed]
 * are never part of a preset, matching BeyGram's Stealth 2.0 presets.
 */
enum class GhostPreset { Normal, HiddenReading, Maximum, Custom }

/**
 * Pure Ghost Mode configuration.
 *
 * The default value is [Normal]: every switch is off, the application behaves exactly as without Ghost Mode and
 * nothing is archived. All flags can be changed at runtime through [GhostModeController]; [GhostPolicy] decides
 * whether a privacy effect may be sent to TDLib.
 *
 * @property hideReadReceipts suppress `ViewMessages` (both passive history views with `forceRead=false` and explicit
 *   mark-as-read with `forceRead=true`) and the read receipts they produce.
 * @property hideTyping suppress `SendChatAction` (typing, recording, uploading) and its cancel action.
 * @property hideOnline keep TDLib offline (`SetOption("online", false)`) and refuse `online=true`. Account-wide only.
 * @property hideOpenContent suppress `OpenMessageContent` (view-once/voice/video open receipts).
 * @property hideStoryViews suppress `OpenStory`/`CloseStory` story view effects. Policy-only in KMP for now: the
 *   shared UI has no stories surface yet, so no transport route is wired.
 * @property preserveDeletedMessages Chat Memory-style archive: keep incoming messages deleted by the other side in
 *   `history()` with [com.beykus.beygram.kmp.ghost.GhostArchivedMessage.deleted].
 * @property preserveEditedMessages keep the earlier text of edited messages and expose it as `originalBody`.
 * @property chats per-chat [GhostChatException] overrides (see [GhostChatException]); [GhostChatException.Inherit]
 *   entries are dropped by the controller.
 * @property failClosed refuse every privacy effect regardless of switches and exceptions, e.g. after unreadable
 *   stored settings. Going offline is still allowed because it is the privacy-safe direction.
 */
data class GhostModeConfig(
    val hideReadReceipts: Boolean = false,
    val hideTyping: Boolean = false,
    val hideOnline: Boolean = false,
    val hideOpenContent: Boolean = false,
    val hideStoryViews: Boolean = false,
    val preserveDeletedMessages: Boolean = false,
    val preserveEditedMessages: Boolean = false,
    val chats: Map<Long, GhostChatException> = emptyMap(),
    val failClosed: Boolean = false,
    /** Positive native GetMe id of the account that configured [chats]. */
    val chatExceptionOwner: Long? = null,
) {
    /** True when anything suppresses effects or a chat is blocked; archive-only flags do not count. */
    val protectionActive: Boolean
        get() = failClosed || hideReadReceipts || hideTyping || hideOnline || hideOpenContent || hideStoryViews ||
            chats.values.any { it == GhostChatException.Block }

    /** The named preset matching the signal switches, or [GhostPreset.Custom]. Exceptions and archive flags are ignored. */
    val preset: GhostPreset
        get() = when {
            matchesSignalSwitches(Normal) -> GhostPreset.Normal
            matchesSignalSwitches(HiddenReading) -> GhostPreset.HiddenReading
            matchesSignalSwitches(Maximum) -> GhostPreset.Maximum
            else -> GhostPreset.Custom
        }

    /**
     * Applies the five signal switches of [preset] and keeps everything else (chat exceptions, archive flags,
     * [failClosed]). [GhostPreset.Custom] names no preset, so the config is returned unchanged.
     */
    fun withPreset(preset: GhostPreset): GhostModeConfig = when (preset) {
        GhostPreset.Normal -> copy(
            hideReadReceipts = false, hideTyping = false, hideOnline = false,
            hideOpenContent = false, hideStoryViews = false,
        )
        GhostPreset.HiddenReading -> copy(
            hideReadReceipts = true, hideTyping = true, hideOnline = false,
            hideOpenContent = true, hideStoryViews = true,
        )
        GhostPreset.Maximum -> copy(
            hideReadReceipts = true, hideTyping = true, hideOnline = true,
            hideOpenContent = true, hideStoryViews = true,
        )
        GhostPreset.Custom -> this
    }

    /** Drops [GhostChatException.Inherit] entries so that equal exception states are equal. */
    fun sanitized(): GhostModeConfig =
        if (chats.values.any { it == GhostChatException.Inherit }) copy(chats = chats.filterValues { it != GhostChatException.Inherit })
        else this

    /** Call only with a positively confirmed account. Legacy Block is a
     * conservative restriction, never implicit permission or a chat identity grant. */
    fun chatExceptionsFor(owner: Long): Map<Long, GhostChatException> = when {
        owner <= 0L -> emptyMap()
        chatExceptionOwner == owner -> chats
        chatExceptionOwner == null -> chats.filterValues { it == GhostChatException.Block }
        else -> emptyMap()
    }

    private fun matchesSignalSwitches(other: GhostModeConfig): Boolean =
        hideReadReceipts == other.hideReadReceipts && hideTyping == other.hideTyping && hideOnline == other.hideOnline &&
            hideOpenContent == other.hideOpenContent && hideStoryViews == other.hideStoryViews

    companion object {
        /** Everything off: identical to the client without Ghost Mode. */
        val Normal = GhostModeConfig()

        /** Hides read receipts, typing and content-open/story effects; presence stays normal. */
        val HiddenReading = GhostModeConfig(
            hideReadReceipts = true, hideTyping = true, hideOpenContent = true, hideStoryViews = true,
        )

        /** [HiddenReading] plus forced offline presence. */
        val Maximum = GhostModeConfig(
            hideReadReceipts = true, hideTyping = true, hideOnline = true, hideOpenContent = true, hideStoryViews = true,
        )

        /** All effects refused after unreadable stored settings; [GhostPolicy] refuses everything while set. */
        val FailClosed = Maximum.copy(failClosed = true)
    }
}
