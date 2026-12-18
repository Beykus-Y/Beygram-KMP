package com.beykus.beygram.kmp.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

data class ChatLabels(val chats:String, val back:String, val select:String, val noChats:String,
    val noMessages:String, val message:String, val send:String, val play:String, val pause:String,
    val loading:String, val failedSend:String, val pending:String, val failed:String, val unread:(Int)->String) {
    companion object {
        val English = ChatLabels("Chats","Back","Select a chat","No chats yet","No messages yet",
            "Message","Send","Play","Pause","Loading","Couldn’t send. Your text is still here; try again.","Sending…","Not sent") { "$it unread" }
        val Russian = ChatLabels("Чаты","Назад","Выберите чат","Чатов пока нет","Сообщений пока нет",
            "Сообщение","Отправить","Воспроизвести","Пауза","Загрузка","Не удалось отправить. Текст остался в поле.","Отправляется…","Не отправлено") { "Непрочитанных: $it" }
    }
}

@Composable
fun ChatWorkspace(
    state: ChatWorkspaceState,
    actions: ChatWorkspaceActions,
    modifier: Modifier = Modifier,
    labels: ChatLabels = ChatLabels.English,
    hooks: ChatWorkspaceHooks = ChatWorkspaceHooks(),
) {
    val p = workspacePalette.current
    val drafts = remember { mutableStateMapOf<Long,String>() }
    val pending = remember { mutableStateMapOf<Long,Boolean>() }
    val failed = remember { mutableStateMapOf<Long,Boolean>() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(hooks.draftOverride) {
        val override = hooks.draftOverride ?: return@LaunchedEffect
        drafts[override.first] = override.second
        failed.remove(override.first)
        hooks.onConsumeDraftOverride?.invoke()
    }
    BoxWithConstraints(modifier.fillMaxSize().background(p.background)) {
        val split = isTwoPane(maxWidth.value)
        val rail = (maxWidth * 0.34f).coerceIn(260.dp,396.dp)
        Column(Modifier.fillMaxSize()) {
            state.errorText?.let { Text(it, Modifier.fillMaxWidth().padding(12.dp)
                .semantics { liveRegion = LiveRegionMode.Polite }, color=MaterialTheme.colorScheme.error) }
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (split || state.selectedChatId == null) {
                    val listModifier = if (split) Modifier.width(rail) else Modifier.fillMaxWidth()
                    val override = hooks.chatListOverride
                    if (override != null) override(listModifier)
                    else ChatList(state, actions.openChat, actions.loadMoreChats, labels, listModifier, hooks)
                }
                if (split) Spacer(Modifier.fillMaxHeight().width(1.dp).background(p.line))
                val id = state.selectedChatId
                if (id != null) key(id) {
                    val draft = drafts[id].orEmpty()
                    val enabled = state.sendEnabled && pending[id] != true
                    ThreadPane(id, state, labels, !split, draft, enabled, failed[id] == true, hooks,
                        { drafts[id] = it; failed.remove(id) }, actions.closeChat, actions.attachDocument, actions.loadOlder) {
                        if (canSubmit(draft, enabled) && pending[id] != true) {
                            pending[id] = true
                            failed.remove(id)
                            scope.launch {
                                try {
                                    actions.sendMessage(id, draft)
                                    if (drafts[id] == draft) drafts.remove(id)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    if (drafts[id] == draft) failed[id] = true
                                } finally {
                                    pending.remove(id)
                                }
                            }
                        }
                    }
                } else if (split) {
                    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center) {
                        Text(labels.select,color=p.muted)
                    }
                }
            }
            state.track?.let { MiniPlayer(it, actions.togglePlayback, labels) }
        }
    }
}

@Composable
private fun ChatList(
    state: ChatWorkspaceState,
    open: (Long) -> Unit,
    loadMore: () -> Unit,
    labels: ChatLabels,
    modifier: Modifier,
    hooks: ChatWorkspaceHooks,
) {
    val p=workspacePalette.current
    val listState = rememberLazyListState()
    val autoLoad = state.canLoadMoreChats && !state.loadingMoreChats && !state.chatsPaginationError
    val nearEnd by remember(listState, state.chats.size, autoLoad) {
        derivedStateOf {
            if (!autoLoad || state.chats.isEmpty()) return@derivedStateOf false
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible >= state.chats.size - 3
        }
    }
    LaunchedEffect(nearEnd, autoLoad, state.chats.size) {
        if (nearEnd && autoLoad) loadMore()
    }
    Column(modifier.fillMaxHeight().background(p.surface)) {
        Row(
            Modifier.fillMaxWidth().workspaceBar().padding(start = 20.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                labels.chats,
                Modifier.weight(1f),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = p.text,
            )
            hooks.chatListHeaderTrailing?.invoke()
        }
        hooks.folderTabsSlot?.invoke()
        if (state.chats.isEmpty()) {
            when {
                state.chatsPaginationError -> TextButton(onClick = loadMore, modifier = Modifier.padding(12.dp)) {
                    Text(if (labels.chats == ChatLabels.Russian.chats) "Повторить" else "Retry")
                }
                state.loading || state.loadingMoreChats -> Text(labels.loading, Modifier.padding(20.dp), color = p.muted)
                else -> Text(labels.noChats, Modifier.padding(20.dp), color = p.muted)
            }
        }
        LazyColumn(state = listState, contentPadding=PaddingValues(horizontal=8.dp,vertical=4.dp)) {
            items(state.chats, key={it.id}, contentType = { "chat" }) { chat ->
                val active = chat.id==state.selectedChatId
                Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
                    .background(if(active) p.selection else p.surface)
                    .clickable { open(chat.id) }.semantics { selected=active }
                    .padding(10.dp),verticalAlignment=Alignment.CenterVertically) {
                    WorkspaceAvatar(chat.title, chat.avatar, 44.dp)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OneLine(chat.title, true, Modifier.weight(1f, fill = false))
                            if (chat.isPinned) {
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    "📌",
                                    fontSize = 11.sp,
                                    modifier = Modifier.semantics { contentDescription = "Pinned" },
                                )
                            }
                        }
                        if(chat.lastMessage.isNotBlank()) OneLine(chat.lastMessage,false)
                    }
                    if(chat.unreadCount>0) {
                        val unread=labels.unread(chat.unreadCount)
                        Text(if(chat.unreadCount>99) "99+" else chat.unreadCount.toString(),
                            Modifier.padding(start=6.dp).background(p.accent,CircleShape)
                                .clearAndSetSemantics {contentDescription=unread}
                                .padding(horizontal=7.dp,vertical=2.dp),color=p.onAccent,
                            style=MaterialTheme.typography.labelMedium)
                    }
                }
            }
            if (state.chats.isNotEmpty() && (state.loadingMoreChats || state.chatsPaginationError)) {
                item(key = "chats-pagination") {
                    Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                        if (state.loadingMoreChats) {
                            Text(labels.loading, color = p.muted, style = MaterialTheme.typography.labelMedium)
                        } else {
                            TextButton(onClick = loadMore) {
                                Text(if (labels.chats == ChatLabels.Russian.chats) "Повторить" else "Retry")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OneLine(text:String, emphasis:Boolean, modifier: Modifier = Modifier) {
    val p=workspacePalette.current
    Text(text,modifier=modifier,color=if(emphasis) p.text else p.muted,
        style=if(emphasis) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodySmall,
        maxLines=1,overflow=TextOverflow.Ellipsis)
}

@Composable
private fun ThreadPane(
    id: Long,
    state: ChatWorkspaceState,
    labels: ChatLabels,
    back: Boolean,
    draft: String,
    enabled: Boolean,
    failed: Boolean,
    hooks: ChatWorkspaceHooks,
    edit: (String) -> Unit,
    goBack: () -> Unit,
    attach: (() -> Unit)?,
    loadOlder: () -> Unit,
    send: () -> Unit,
) {
    val p=workspacePalette.current
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().workspaceBar().padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
            if(back) TextButton(onClick=goBack){ Text(labels.back, color=p.accentInk) }
            val chat = state.chats.firstOrNull { it.id == id }
            val openProfile = hooks.onOpenProfile
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clip(MaterialTheme.shapes.small)
                    .then(
                        if (openProfile != null) {
                            Modifier.clickable(role = Role.Button, onClickLabel = "Open profile") { openProfile(id) }
                        } else {
                            Modifier
                        },
                    )
                    .padding(horizontal = 4.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (chat != null) {
                    WorkspaceAvatar(chat.title, chat.avatar, 36.dp)
                    Spacer(Modifier.width(8.dp))
                }
                OneLine(chat?.title.orEmpty(), true)
            }
        }
        val scroll=rememberLazyListState()
        val reversed=remember(state.messages){state.messages.asReversed()}
        val atNewest = scroll.firstVisibleItemIndex==0
        LaunchedEffect(reversed.firstOrNull()?.id) { if(atNewest && reversed.isNotEmpty()) scroll.scrollToItem(0) }
        if(reversed.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
            Text(if(state.loading) labels.loading else labels.noMessages,color=p.muted)
        } else LazyColumn(Modifier.weight(1f).fillMaxWidth(),state=scroll,reverseLayout=true,
            contentPadding=PaddingValues(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)) {
            items(reversed,key={it.id}) { msg ->
                Box(Modifier.fillMaxWidth(),contentAlignment=if(msg.outgoing) Alignment.CenterEnd else Alignment.CenterStart) {
                    val bubbleContent: @Composable () -> Unit = {
                        Column(Modifier.widthIn(max=510.dp)
                            .background(if(msg.outgoing)p.outgoing else p.surface,MaterialTheme.shapes.medium)
                            .padding(horizontal=14.dp,vertical=9.dp)) {
                            val handledCustom = hooks.messageCustomMedia?.invoke(msg) ?: false
                            if (!handledCustom) {
                                msg.media?.let { WorkspaceMediaBubble(it) }
                            }
                            if (msg.text.isNotBlank() && (!handledCustom || msg.text != "[Media]")) {
                                Text(msg.text,color=p.text,style=MaterialTheme.typography.bodyLarge)
                            }
                            if (msg.deleted) {
                                Text("Deleted (preserved)", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                            } else if (msg.edited) {
                                Text(
                                    if (!msg.originalText.isNullOrBlank()) "Edited · original: ${msg.originalText}" else "Edited",
                                    color = p.muted,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            if(msg.outgoing && msg.status != UiMessageStatus.Sent) {
                                val wasRejected = msg.status==UiMessageStatus.Failed
                                Text(if(wasRejected) labels.failed else labels.pending,
                                    modifier=Modifier.semantics { liveRegion=LiveRegionMode.Polite },
                                    style=MaterialTheme.typography.labelSmall,
                                    color=if(wasRejected) MaterialTheme.colorScheme.error else p.muted)
                            }
                            WorkspaceMessageMeta(msg)
                            hooks.messageFooterSlot?.invoke(msg)
                        }
                    }
                    val decorator = hooks.messageBubbleDecorator
                    if (decorator != null) decorator(msg, bubbleContent) else bubbleContent()
                }
            }
            if (state.canLoadOlder || state.loadingOlder) item(key = "older") {
                Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) {
                    TextButton(onClick=loadOlder,enabled=!state.loadingOlder) {
                        Text(if(state.loadingOlder) "Loading older messages…" else if(state.paginationError) "Retry older messages" else "Load older messages")
                    }
                }
            }
        }
        hooks.composerTopSlot?.invoke()
        hooks.voiceRecorderSlot?.invoke()
        if (back && attach != null) {
            TextButton(onClick=attach,modifier=Modifier.padding(horizontal=8.dp)) { Text("Attach file", maxLines=1) }
        }
        if(failed) Text(labels.failedSend,Modifier.padding(horizontal=12.dp).semantics { liveRegion=LiveRegionMode.Polite },color=MaterialTheme.colorScheme.error)
        Row(Modifier.fillMaxWidth().workspaceBar().padding(8.dp),verticalAlignment=Alignment.CenterVertically) {
            if (!back && attach != null) TextButton(onClick=attach) { Text("Attach file", maxLines=1) }
            OutlinedTextField(value=draft,onValueChange=edit,modifier=Modifier.weight(1f).onPreviewKeyEvent {
                if(it.type==KeyEventType.KeyDown && it.key==Key.Enter && (it.isCtrlPressed || it.isMetaPressed)
                    && canSubmit(draft,enabled)) {send();true} else false
            },placeholder={Text(labels.message, color=p.text)},maxLines=5,shape=MaterialTheme.shapes.large)
            TextButton(onClick=send, enabled=canSubmit(draft,enabled)) {Text(labels.send)}
        }
    }
}

@Composable
fun MiniPlayer(track:UiTrack, toggle:()->Unit, labels:ChatLabels=ChatLabels.English) {
    val p=workspacePalette.current
    Row(Modifier.fillMaxWidth().workspaceChrome(WorkspaceChrome.Player).padding(horizontal=12.dp,vertical=6.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(44.dp).background(p.selection,MaterialTheme.shapes.small),contentAlignment=Alignment.Center) {
            Text("♫",color=p.accentInk)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) { OneLine(track.title,true);OneLine(track.artist,false) }
        TextButton(onClick=toggle) {Text(if(track.playing) labels.pause else labels.play, color=p.accentInk)}
    }
}
