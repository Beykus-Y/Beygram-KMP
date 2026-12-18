package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.ui.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

@Composable
fun App(
    gateway: Telegram,
    documentChooser: DocumentChooser? = null,
    appearanceStore: AppearanceStore? = null,
    onLightChrome: ((Boolean, Int) -> Unit)? = null,
) {
    val login by gateway.login.collectAsState(LoginStep.Loading)
    AppearanceHost(appearanceStore, onLightChrome) { openAppearance ->
        key(gateway) {
            MusicFrame(login == LoginStep.Ready, openAppearance) { TelegramSurface(gateway, documentChooser, login) }
        }
    }
}
@Composable private fun TelegramSurface(gateway: Telegram, documentChooser: DocumentChooser?, login: LoginStep) {
    var nativeVersion by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<ChatRow?>(null) }
    var rows by remember { mutableStateOf(emptyList<ChatRow>()) }
    var messages by remember { mutableStateOf(emptyList<TextRow>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val timeline = remember(selected?.id) { ChatTimeline() }
    val visibleTimeline by rememberUpdatedState(timeline)
    var paging by remember(selected?.id) { mutableStateOf(false) }
    var canPage by remember(selected?.id) { mutableStateOf(false) }
    var pageError by remember(selected?.id) { mutableStateOf(false) }
    var readThrough by remember(selected?.id) { mutableStateOf<Long?>(null) }
    fun operation(job: suspend () -> Unit) {
        if (busy) return
        busy = true; error = ""
        scope.launch {
            try { job() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Request failed. Check your input or connection, then retry." }
            finally { busy = false }
        }
    }
    val allowEmbeddedIdentity = AllowEmbeddedTelegramIdentity.current
    val appIdentity = remember(allowEmbeddedIdentity) {
        if (allowEmbeddedIdentity) embeddedTelegramIdentity() else null
    }
    var triedIdentity by remember(gateway) { mutableStateOf(false) }
    var applyingIdentity by remember(gateway) { mutableStateOf(false) }
    LaunchedEffect(gateway, login) {
        if (login != LoginStep.AppKeys || appIdentity == null || triedIdentity) return@LaunchedEffect
        applyingIdentity = true
        triedIdentity = true
        try {
            withTimeout(8_000L) {
                gateway.configure(appIdentity.id, appIdentity.hash)
                gateway.login.first { it != LoginStep.AppKeys && it != LoginStep.Loading }
            }
        } catch (_: TimeoutCancellationException) {
            error = "Could not use this build’s Telegram app identity. Enter your own below."
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "Could not use this build’s Telegram app identity. Enter your own below."
        } finally {
            applyingIdentity = false
        }
    }
    LaunchedEffect(gateway) {
        try { nativeVersion = gateway.start() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "Unable to start TDLib." }
    }
    LaunchedEffect(gateway, login, selected?.id) {
        val chatId = selected?.id ?: return@LaunchedEffect
        if (login != LoginStep.Ready) return@LaunchedEffect
        gateway.removedTimelineRows.collect { (id,removed) ->
            if (id == chatId && visibleTimeline === timeline) {
                timeline.remove(removed)
                messages = timeline.rows
                canPage = gateway.supportsOlderHistory && timeline.olderAnchor() != null
            }
        }
    }
    LaunchedEffect(gateway, login, selected?.id) {
        val chatId = selected?.id ?: return@LaunchedEffect
        if (login != LoginStep.Ready) return@LaunchedEffect
        gateway.changedTimelineRows.collect { (id,message,contentRevision) ->
            if (id == chatId && visibleTimeline === timeline) {
                val revision = timeline.beginEdit(message,contentRevision)
                if (revision != null) {
                    messages = timeline.rows
                    launch {
                        val updated = try { gateway.timelineRow(id,message) }
                        catch (e: CancellationException) { throw e }
                        catch (_: Exception) { null }
                        if (visibleTimeline === timeline) {
                            timeline.completeEdit(message,revision,updated)
                            messages = timeline.rows
                            canPage = gateway.supportsOlderHistory && timeline.olderAnchor() != null
                        }
                    }
                }
            }
        }
    }
    LaunchedEffect(gateway, login, selected, reload) {
        if (login != LoginStep.Ready) { messages = emptyList(); rows = emptyList(); selected = null; return@LaunchedEffect }
        val current = selected
        loading = true
        try {
            if (current == null) { rows = gateway.chats(); loading = false }
            else {
                gateway.open(current.id)
                try {
                    gateway.observeHistory(current.id).collect {
                        if (selected?.id == current.id) {
                            timeline.refresh(it); messages = timeline.rows; readThrough = timeline.outboxReadThrough
                            canPage = gateway.supportsOlderHistory && timeline.olderAnchor() != null
                            loading = false
                        }
                    }
                } finally { withContext(NonCancellable) { gateway.leave(current.id) } }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { loading = false; error = "Could not load this view. Tap Refresh to retry." }
    }
    if (login == LoginStep.Ready) {
        val chat = selected
        run {
            Column(Modifier.fillMaxSize()) {
                if (error.isNotEmpty()) TextButton(onClick = { error = ""; reload++ }) { Text("Refresh") }
                val workspace: @Composable ((() -> Unit)?) -> Unit = { attach ->
                    val chatMedia = remember(gateway) { mediaLoader(gateway) }
                    ChatVoiceScope(gateway, chat?.id) {
                        CompositionLocalProvider(LocalChatMediaLoader provides chatMedia) {
                            ChatWorkspace(
                                state = ChatWorkspaceState(
                                    chats = rows.map { UiChat(it.id, it.title, avatar = it.avatar?.workspaceRef()) },
                                    selectedChatId = chat?.id,
                                    messages = messages.map { row ->
                                        UiMessage(row.id, row.body, row.outgoing, status = when (row.status) {
                                            TextStatus.Sent -> UiMessageStatus.Sent
                                            TextStatus.Pending -> UiMessageStatus.Pending
                                            TextStatus.Failed -> UiMessageStatus.Failed
                                        }, media = row.media?.workspaceMedia(), timeLabel = chatTime(row.sentAtEpochSeconds),
                                            read = row.outgoing && row.status == TextStatus.Sent && row.id > 0 &&
                                                readThrough?.let { row.id <= it } == true)
                                    },
                                    sendEnabled = !loading, loading = loading, errorText = error.takeIf { it.isNotEmpty() },
                                    canLoadOlder = canPage, loadingOlder = paging, paginationError = pageError,
                                ),
                                actions = ChatWorkspaceActions(
                                    openChat = { id ->
                                        val target = rows.firstOrNull { it.id == id }
                                        if (target != null && target.id != selected?.id) {
                                            error = ""; messages = emptyList(); selected = target
                                        }
                                    },
                                    closeChat = { error = ""; selected = null; messages = emptyList() },
                                    sendMessage = { id, body ->
                                        check(id == selected?.id)
                                        gateway.send(id, body)
                                        if (id == selected?.id) reload++
                                    },
                                    attachDocument = attach,
                                    loadOlder = {
                                        val before = timeline.olderAnchor()
                                        if (!paging && chat != null && before != null) {
                                            paging = true; pageError = false
                                            scope.launch {
                                                try {
                                                    val older = gateway.olderHistoryPage(chat.id,before)
                                                    if (selected?.id == chat.id && visibleTimeline === timeline) {
                                                        pageError = !timeline.prepend(before,older); messages = timeline.rows
                                                        canPage = timeline.olderAnchor() != null
                                                    }
                                                } catch (e: CancellationException) { throw e }
                                                catch (_: Exception) { pageError = true }
                                                finally { paging = false }
                                            }
                                        }
                                    },
                                ),
                            )
                        }
                    }
                }
                val chooseAttachment = if (chat != null && documentChooser != null) {
                    rememberAttachmentActions(chat.id,documentChooser) { document ->
                        check(chat.id == selected?.id)
                        gateway.sendDocument(chat.id, document)
                        if (chat.id == selected?.id) reload++
                    }
                } else null
                workspace(chooseAttachment)
            }
        }
        return
    }
    run {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("BeyGram KMP", style = MaterialTheme.typography.h5)
                if (nativeVersion.isNotEmpty()) Text("TDLib " + nativeVersion)
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colors.error)
                key(login) {
                    var field by remember { mutableStateOf("") }
                    var hash by remember { mutableStateOf("") }
                    val label = when (login) {
                        LoginStep.AppKeys -> "Telegram API ID"
                        LoginStep.Phone -> "Phone number with country code"
                        LoginStep.Code -> "Login code"
                        LoginStep.Password -> "Two-step verification password"
                        LoginStep.Loading -> "Starting TDLib"
                        LoginStep.Closed -> "Session closed"
                        else -> "This sign-in step is not supported yet"
                    }
                    val preparing = login == LoginStep.AppKeys && appIdentity != null &&
                        (!triedIdentity || applyingIdentity)
                    if (preparing) Text("Preparing Telegram sign-in")
                    else if (login in setOf(LoginStep.AppKeys, LoginStep.Phone, LoginStep.Code, LoginStep.Password)) {
                        OutlinedTextField(field, { field = it }, label = { Text(label) }, singleLine = true,
                            visualTransformation = if (login == LoginStep.Code || login == LoginStep.Password) PasswordVisualTransformation() else VisualTransformation.None)
                        if (login == LoginStep.AppKeys) OutlinedTextField(hash, { hash = it },
                            label = { Text("Telegram API hash") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                        Button(enabled = !busy && field.isNotBlank() &&
                            (login != LoginStep.AppKeys || ((field.toIntOrNull() ?: 0) > 0 && hash.isNotBlank())),
                            onClick = { operation { if (login == LoginStep.AppKeys) gateway.configure(field.toInt(), hash)
                                else gateway.authenticate(login, field) } }) { Text("Continue") }
                    } else Text(label)

                }
            }
        }
    }
}

private fun chatTime(epochSeconds: Long): String {
    if (epochSeconds <= 0) return ""
    val localTime = Instant.fromEpochSeconds(epochSeconds).toLocalDateTime(TimeZone.currentSystemDefault())
    return localTime.hour.toString().padStart(2, '0') + ":" + localTime.minute.toString().padStart(2, '0')
}
