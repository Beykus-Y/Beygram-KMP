package com.beykus.beygram.kmp.ghost

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet

/**
 * In-memory Ghost Mode state and the single hook for the settings UI and the TDLib adapter.
 *
 * The controller is pure Kotlin and owns no persistence: a settings layer may load a [GhostModeConfig] from
 * platform storage, pass it as [initial], call [markFailClosed] when stored data cannot be read, and persist every
 * state emitted by [state]. All updates are atomic through [MutableStateFlow.updateAndGet], so the TDLib
 * interceptor can read [config] right before each request without locks. Default state is [GhostModeConfig.Normal].
 */
class GhostModeController(initial: GhostModeConfig = GhostModeConfig.Normal) {
    private val _state = MutableStateFlow(initial.sanitized())
    val state: StateFlow<GhostModeConfig> = _state.asStateFlow()

    /** Current snapshot; cheap and safe to call from any coroutine. */
    val config: GhostModeConfig get() = _state.value

    /** Applies [transform], drops [GhostChatException.Inherit] entries and returns the resulting config. */
    fun update(transform: (GhostModeConfig) -> GhostModeConfig): GhostModeConfig =
        _state.updateAndGet { transform(it).sanitized() }

    /** Applies the signal switches of [preset]; chat exceptions, archive flags and fail-closed state are kept. */
    fun setPreset(preset: GhostPreset): GhostModeConfig = update { it.withPreset(preset) }

    /**
     * Master switch for the settings UI: `true` applies [GhostPreset.Maximum], `false` applies [GhostPreset.Normal].
     * Per-chat exceptions and archive flags are kept, as with [setPreset].
     */
    fun setEnabled(enabled: Boolean): GhostModeConfig =
        setPreset(if (enabled) GhostPreset.Maximum else GhostPreset.Normal)

    /** Marks stored settings unreadable: [GhostPolicy] refuses every effect until the flag is cleared. */
    fun markFailClosed(): GhostModeConfig = update { it.copy(failClosed = true) }

    fun clearFailClosed(): GhostModeConfig = update { it.copy(failClosed = false) }

    /** Sets or clears ([GhostChatException.Inherit]) a per-chat exception. */
    fun setChatException(chatId: Long, exception: GhostChatException): GhostModeConfig = update { current ->
        val chats = if (exception == GhostChatException.Inherit) current.chats - chatId
        else current.chats + (chatId to exception)
        current.copy(chats = chats)
    }

    fun clearChatException(chatId: Long): GhostModeConfig = setChatException(chatId, GhostChatException.Inherit)

    fun clearChatExceptions(): GhostModeConfig = update { it.copy(chats = emptyMap()) }

    fun setHideReadReceipts(hidden: Boolean): GhostModeConfig = update { it.copy(hideReadReceipts = hidden) }

    fun setHideTyping(hidden: Boolean): GhostModeConfig = update { it.copy(hideTyping = hidden) }

    fun setHideOnline(hidden: Boolean): GhostModeConfig = update { it.copy(hideOnline = hidden) }

    fun setHideOpenContent(hidden: Boolean): GhostModeConfig = update { it.copy(hideOpenContent = hidden) }

    fun setHideStoryViews(hidden: Boolean): GhostModeConfig = update { it.copy(hideStoryViews = hidden) }

    fun setPreserveDeletedMessages(enabled: Boolean): GhostModeConfig = update { it.copy(preserveDeletedMessages = enabled) }

    fun setPreserveEditedMessages(enabled: Boolean): GhostModeConfig = update { it.copy(preserveEditedMessages = enabled) }

    /** Whether [effect] is allowed for [chatId] under the current snapshot. */
    fun allows(effect: GhostEffect, chatId: Long? = null): Boolean = GhostPolicy.allows(config, effect, chatId)
}
