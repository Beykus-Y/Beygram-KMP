package com.beykus.beygram.kmp.profiles

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

/** Whole-session and per-chat revisions. Overflow invalidates rather than recycling an old ticket. */
internal class ProfileAccessWindow {
    private data class Group(val chatId: Long, val visible: Boolean?)
    private data class State(
        val session: Long = 0L,
        val updates: Long = 0L,
        val chats: Map<Long, Long> = emptyMap(),
        val groups: Map<Long, Group> = emptyMap(),
    ) {
        fun revision(chatId: Long) = ProfileRevision(session, chats[chatId] ?: 0L)
        fun invalidate(chatId: Long): State {
            val next = updates + 1L
            val revisions = chats + (chatId to next)
            return if (revisions.size > 256) copy(session = session + 1L, updates = next, chats = emptyMap())
            else copy(updates = next, chats = revisions)
        }
    }

    private val state = MutableStateFlow(State())
    fun current(chatId: Long) = state.value.revision(chatId)
    fun revision(chatId: Long) = state.map { it.revision(chatId) }.distinctUntilChanged()
    fun reset() = state.update { State(session = it.session + 1L) }
    fun invalidateChat(chatId: Long) = state.update { it.invalidate(chatId) }

    fun bindGroup(chatId: Long, groupKey: Long) = state.update {
        if (it.groups[groupKey]?.chatId == chatId) it else {
            val next = it.groups + (groupKey to Group(chatId, null))
            if (next.size <= 256) it.copy(groups = next)
            else it.copy(session = it.session + 1L, chats = emptyMap(), groups = mapOf(groupKey to Group(chatId, null)))
        }
    }

    fun memberViewNotRevoked(groupKey: Long) = state.value.groups[groupKey]?.visible != false

    fun updateGroup(groupKey: Long, visible: Boolean) = state.update {
        val tracked = it.groups[groupKey] ?: return@update it
        if (tracked.visible == visible) return@update it
        val updated = it.copy(groups = it.groups + (groupKey to tracked.copy(visible = visible)))
        if (!visible || tracked.visible == false) updated.invalidate(tracked.chatId) else updated
    }
}
