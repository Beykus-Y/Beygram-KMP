package com.beykus.beygram.kmp.folders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ui.UiChat
import com.beykus.beygram.kmp.ui.UiChatKind
import com.beykus.beygram.kmp.ui.folders.FolderRail
import com.beykus.beygram.kmp.ui.folders.FolderTabsBar
import com.beykus.beygram.kmp.ui.folders.UiChatFolderTab
import com.beykus.beygram.kmp.ui.folders.UiFolderTabLabels
import com.beykus.beygram.kmp.workspaceRef
import com.beykus.beygram.kmp.PreviewConcealmentSnapshot
import com.beykus.beygram.kmp.CONCEALED_MESSAGE_TEXT
import kotlinx.coroutines.launch

fun ChatFoldersSnapshot.toUiFolderTabs(allChatsTitle: String = ""): List<UiChatFolderTab> {
    if (!initialized) return emptyList()
    val folderMap = folders.associateBy { it.id }
    return orderedFolderTabs(this).mapNotNull { tab ->
        when (tab) {
            ChatFolderTab.Main -> UiChatFolderTab(
                id = null,
                title = allChatsTitle,
                unreadCount = null,
                isMain = true,
            )
            is ChatFolderTab.Folder -> {
                val folder = folderMap[tab.id] ?: return@mapNotNull null
                UiChatFolderTab(
                    id = folder.id,
                    title = folder.title,
                    unreadCount = folder.unreadChats,
                    isMain = false,
                )
            }
        }
    }
}

internal fun FolderChatItem.toUiChat(previews: PreviewConcealmentSnapshot): UiChat {
    val lastId = lastMessageId
    val visible = if (lastId != null && previews.masks(id, lastId, previewVersion))
        copy(lastMessage = CONCEALED_MESSAGE_TEXT) else this
    return visible.toUiChat()
}

fun FolderChatItem.toUiChat(): UiChat = UiChat(
    id = id,
    title = title,
    lastMessage = lastMessage,
    unreadCount = unreadCount,
    isMarkedAsUnread = isMarkedAsUnread,
    avatar = avatar?.workspaceRef(),
    isPinned = isPinned,
    kind = when {
        isChannel -> UiChatKind.Channel
        isGroup -> UiChatKind.Group
        title.contains("Saved", ignoreCase = true) || title.contains("Сохран", ignoreCase = true) -> UiChatKind.Saved
        else -> UiChatKind.Private
    },
    isOnline = isOnline,
    lastMessageTime = lastMessageTime,
    statusText = statusText,
    lastMessageOutgoing = lastMessageOutgoing,
    lastMessageRead = lastMessageRead,
    isSecret = isSecret,
)

/**
 * Drop-in Compose host connecting [ChatFoldersGateway] to [FolderTabsBar].
 * Selecting a tab switches the active TDLib chat list (`ChatListMain` vs `ChatListFolder`).
 */
@Composable
fun FoldersWorkspaceStrip(
    gateway: ChatFoldersGateway,
    modifier: Modifier = Modifier,
    labels: UiFolderTabLabels = UiFolderTabLabels.Russian,
    onFolderSelected: ((ChatListFilterTarget) -> Unit)? = null,
) {
    val snapshot by gateway.chatFolders.collectAsState()
    val activeList by gateway.activeChatList.collectAsState()
    val scope = rememberCoroutineScope()

    val tabs = remember(snapshot, labels.allChats) {
        snapshot.toUiFolderTabs(allChatsTitle = labels.allChats)
    }
    if (tabs.isEmpty()) return

    val selectedId = (activeList as? ChatListFilterTarget.Folder)?.folderId
    FolderManagementHost(gateway, snapshot) { manage ->
        FolderTabsBar(
            tabs = tabs,
            selectedFolderId = selectedId,
            onSelectFolder = { folderId ->
                val target = if (folderId == null) ChatListFilterTarget.Main else ChatListFilterTarget.Folder(folderId)
                scope.launch {
                    gateway.selectChatList(target)
                    onFolderSelected?.invoke(target)
                }
            },
            modifier = modifier,
            labels = labels,
            onLongPressFolder = manage,
        )
    }
}

/** Hosts the 68dp vertical desktop folder rail (items are rendered by [FolderRail]). */
@Composable
fun FoldersWorkspaceRail(
    gateway: ChatFoldersGateway,
    modifier: Modifier = Modifier,
    labels: UiFolderTabLabels = UiFolderTabLabels.Russian,
    onSelectionStarted: (() -> Unit)? = null,
    onFolderSelected: ((ChatListFilterTarget) -> Unit)? = null,
) {
    val snapshot by gateway.chatFolders.collectAsState()
    val activeList by gateway.activeChatList.collectAsState()
    val scope = rememberCoroutineScope()
    val tabs = remember(snapshot, labels.allChats) {
        snapshot.toUiFolderTabs(allChatsTitle = labels.allChats)
    }
    if (tabs.isEmpty()) return
    val selectedId = (activeList as? ChatListFilterTarget.Folder)?.folderId
    FolderManagementHost(gateway, snapshot) { manage ->
        FolderRail(
            tabs = tabs,
            selectedFolderId = selectedId,
            onSelectFolder = { folderId ->
                val target = if (folderId == null) ChatListFilterTarget.Main else ChatListFilterTarget.Folder(folderId)
                onSelectionStarted?.invoke()
                scope.launch {
                    gateway.selectChatList(target)
                    onFolderSelected?.invoke(target)
                }
            },
            modifier = modifier,
            labels = labels,
            onLongPressFolder = manage,
        )
    }
}
