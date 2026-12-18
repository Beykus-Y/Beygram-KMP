package com.beykus.beygram.kmp

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collect

@Composable
fun App(gateway: Telegram) {
    val login by gateway.login.collectAsState(LoginStep.Loading)
    var nativeVersion by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<ChatRow?>(null) }
    var rows by remember { mutableStateOf(emptyList<ChatRow>()) }
    var messages by remember { mutableStateOf(emptyList<TextRow>()) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var reload by remember { mutableStateOf(0) }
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
    LaunchedEffect(gateway) {
        try { nativeVersion = gateway.start() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "Unable to start TDLib." }
    }
    LaunchedEffect(gateway, login, selected, reload) {
        if (login != LoginStep.Ready) { messages = emptyList(); rows = emptyList(); selected = null; return@LaunchedEffect }
        val current = selected
        try {
            if (current == null) rows = gateway.chats()
            else {
                gateway.open(current.id)
                try {
                    gateway.observeHistory(current.id).collect { messages = it }
                } finally { withContext(NonCancellable) { gateway.leave(current.id) } }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "Could not load this view. Tap Refresh to retry." }
    }
    MaterialTheme {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("BeyGram KMP", style = MaterialTheme.typography.h5)
                if (nativeVersion.isNotEmpty()) Text("TDLib " + nativeVersion)
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colors.error)
                if (login != LoginStep.Ready) key(login) {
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
                    if (login in setOf(LoginStep.AppKeys, LoginStep.Phone, LoginStep.Code, LoginStep.Password)) {
                        OutlinedTextField(field, { field = it }, label = { Text(label) }, singleLine = true,
                            visualTransformation = if (login == LoginStep.Code || login == LoginStep.Password) PasswordVisualTransformation() else VisualTransformation.None)
                        if (login == LoginStep.AppKeys) OutlinedTextField(hash, { hash = it },
                            label = { Text("Telegram API hash") }, visualTransformation = PasswordVisualTransformation(), singleLine = true)
                        Button(enabled = !busy && field.isNotBlank() &&
                            (login != LoginStep.AppKeys || ((field.toIntOrNull() ?: 0) > 0 && hash.isNotBlank())),
                            onClick = { operation { if (login == LoginStep.AppKeys) gateway.configure(field.toInt(), hash)
                                else gateway.authenticate(login, field) } }) { Text("Continue") }
                    } else Text(label)
                } else {
                    val chat = selected
                    Row {
                        if (chat != null) TextButton(onClick = { selected = null; messages = emptyList() }) { Text("Back") }
                        TextButton(onClick = { reload++ }) { Text("Refresh") }
                    }
                    if (chat == null) {
                        Text("Chats")
                        LazyColumn { items(rows, key = { it.id }) { row ->
                            TextButton(onClick = { messages = emptyList(); selected = row }) { Text(row.title) }
                        } }
                    } else key(chat.id) {
                        var draft by remember { mutableStateOf("") }
                        Text(chat.title)
                        LazyColumn(Modifier.weight(1f)) {
                            items(messages, key = { it.id }) { item ->
                                Text(item.body)
                                if (item.outgoing) when (item.status) {
                                    TextStatus.Pending -> Text("Sending…", style = MaterialTheme.typography.caption)
                                    TextStatus.Failed -> Text("Not sent", style = MaterialTheme.typography.caption,
                                        color = MaterialTheme.colors.error)
                                    TextStatus.Sent -> Unit
                                }
                            }
                        }
                        OutlinedTextField(draft, { draft = it }, label = { Text("Message") }, enabled = !busy)
                        Button(enabled = !busy && draft.isNotBlank() && draft.length <= 4096,
                            onClick = { val outgoing = draft; operation {
                                gateway.send(chat.id, outgoing); draft = ""; reload++
                            } }) { Text("Send") }
                    }
                }
            }
        }
    }
}
