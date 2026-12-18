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
    val appIdentity = remember { embeddedTelegramIdentity() }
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
    LaunchedEffect(gateway, login, selected, reload) {
        if (login != LoginStep.Ready) { messages = emptyList(); rows = emptyList(); selected = null; return@LaunchedEffect }
        val current = selected
        loading = true
        try {
            if (current == null) { rows = gateway.chats(); loading = false }
            else {
                gateway.open(current.id)
                try {
                    gateway.observeHistory(current.id).collect { messages = it; loading = false }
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
                if (chat != null && documentChooser != null) key(chat.id) {
                    AttachmentActions(documentChooser) { document ->
                        check(chat.id == selected?.id)
                        gateway.sendDocument(chat.id, document)
                        if (chat.id == selected?.id) reload++
                    }
                }
                val chatMedia = remember(gateway) { mediaLoader(gateway) }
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
                                }, media = row.media?.workspaceMedia())
                            },
                            sendEnabled = !loading, loading = loading, errorText = error.takeIf { it.isNotEmpty() },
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
                        )
                    )
                }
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
