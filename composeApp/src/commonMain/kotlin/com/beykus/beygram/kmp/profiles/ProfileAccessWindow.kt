package com.beykus.beygram.kmp.profiles

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Whole-session and per-chat revisions. Overflow invalidates rather than recycling an old ticket. */
internal class ProfileAccessWindow {
    private data class State(
        val session: Long = 0L,
        val updates: Long = 0L,
        val groups: Long = 0L,
        val chats: Map<Long, Long> = emptyMap(),
        val visibility: Map<Long, Boolean> = emptyMap(),
    ) {
        fun revision(chatId: Long) = ProfileRevision(session, chats[chatId] ?: 0L, groups)
    }

    private val state = MutableStateFlow(State())
    fun current(chatId: Long) = state.value.revision(chatId)
    fun revision(chatId: Long) = state.map { it.revision(chatId) }.distinctUntilChanged()

    fun reset() = state.update { State(session = it.session + 1L) }

    fun invalidateChat(chatId: Long) = state.update {
        val next = it.updates + 1L
        val chats = it.chats + (chatId to next)
        if (chats.size > 256) it.copy(session = it.session + 1L, updates = next, chats = emptyMap())
        else it.copy(updates = next, chats = chats)
    }

    fun updateGroup(groupId: Long, visible: Boolean) = state.update {
        val previous = it.visibility[groupId]
        val next = it.visibility + (groupId to visible)
        val changed = previous != visible && (previous != null || !visible)
        it.copy(
            groups = if (changed) it.groups + 1L else it.groups,
            visibility = if (next.size <= 256) next else next.entries.toList().takeLast(256).associate { e -> e.toPair() },
        )
    }
}
