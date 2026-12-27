package com.beykus.beygram.kmp.folders

import com.beykus.beygram.kmp.ChatMediaRef
import io.xbot.tdlib.api.Chat
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import kotlinx.coroutines.flow.StateFlow

/** An account-bound view; archived membership comes only from native TDLib positions. */
interface ChatArchiveGateway {
    val archivedChats: StateFlow<List<FolderChatItem>>
    val archiveLoadState: StateFlow<ChatFolderLoadState>
    val archiveIdentityVerified: StateFlow<Boolean>
    val archiveOwnerRevision: StateFlow<Long>
    val archivePendingMoves: StateFlow<Set<Long>>
    val archiveReconciliationError: StateFlow<Boolean>
    suspend fun openArchiveSession(ownerRevision: Long): ChatArchiveSession?
}

interface ChatArchiveSession {
    fun isCurrent(): Boolean
    suspend fun loadMore(limit: Int = 50): Result<Unit>
    suspend fun retryPendingMoves(): Result<Unit>
    suspend fun setArchived(chatId: Long, archived: Boolean): Result<Unit>
}

internal class ArchiveOwnerChanged : IllegalStateException("Telegram account changed")

/** Receipt-time list authority; never resolve a newer native client underneath an old update/request. */
internal class ArchiveAccess(
    val current: () -> Boolean,
    val dispatch: suspend (TdFunction<out TdObject>) -> TdObject,
    val acceptChat: suspend (Chat) -> ChatMediaRef?,
    // A pin action supplies a last-moment, operation-specific guard, run by
    // TdGateway inside its existing native identity dispatch lock.
    val dispatchChecked: suspend (TdFunction<out TdObject>, suspend () -> Boolean) -> TdObject =
        { request, guard -> check(guard()); dispatch(request) },
) {
    fun requireCurrent() { if (!current()) throw ArchiveOwnerChanged() }
}
