package com.beykus.beygram.kmp.folders

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import com.beykus.beygram.kmp.ui.UiChat
import com.beykus.beygram.kmp.ui.folders.FolderTabsBar
import com.beykus.beygram.kmp.ui.folders.UiChatFolderTab
import com.beykus.beygram.kmp.ui.folders.UiFolderTabLabels
import com.beykus.beygram.kmp.workspaceRef
import kotlinx.coroutines.Job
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

fun FolderChatItem.toUiChat(): UiChat = UiChat(
    id = id,
    title = title,
    lastMessage = lastMessage,
    unreadCount = unreadCount,
    avatar = avatar?.workspaceRef(),
)

/**
 * Drop-in Compose host connecting [ChatFoldersGateway] to [FolderTabsBar].
 * Selecting a tab switches the active TDLib chat list (`ChatListMain` vs `ChatListFolder`).
 */
@Composable
fun FoldersWorkspaceStrip(
    gateway: ChatFoldersGateway,
    modifier: Modifier = Modifier,
    labels: UiFolderTabLabels = UiFolderTabLabels.English,
    onFolderSelected: ((ChatListFilterTarget) -> Unit)? = null,
) {
    val snapshot by gateway.chatFolders.collectAsState()
    val activeList by gateway.activeChatList.collectAsState()
    val scope = rememberCoroutineScope()
    var selection by remember(gateway) { mutableStateOf<Job?>(null) }

    val tabs = remember(snapshot, labels.allChats) {
        snapshot.toUiFolderTabs(allChatsTitle = labels.allChats)
    }
    if (tabs.isEmpty()) return

    val selectedId = (activeList as? ChatListFilterTarget.Folder)?.folderId
    FolderTabsBar(
        tabs = tabs,
        selectedFolderId = selectedId,
        onSelectFolder = { folderId ->
            val target = if (folderId == null) ChatListFilterTarget.Main else ChatListFilterTarget.Folder(folderId)
            selection?.cancel()
            selection = scope.launch {
                if (gateway.selectChatList(target).isSuccess && gateway.activeChatList.value == target) {
                    onFolderSelected?.invoke(target)
                }
            }
        },
        modifier = modifier,
        labels = labels,
    )
}
