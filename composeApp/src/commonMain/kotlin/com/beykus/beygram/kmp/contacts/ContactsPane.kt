package com.beykus.beygram.kmp.contacts

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.beykus.beygram.kmp.ChatRow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

@Composable
internal fun ContactsHost(
    gateway: ContactDirectoryGateway?,
    onOpenChat: (ChatRow) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val verified = gateway?.contactIdentityVerified?.collectAsState()?.value == true
    val ownerRevision = gateway?.contactOwnerRevision?.collectAsState()?.value ?: 0L
    Column(modifier.testTag("contactsPane").padding(10.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Контакты", style = MaterialTheme.typography.h6, modifier = Modifier.weight(1f))
            TextButton(onClick = onClose, modifier = Modifier.testTag("contactsClose")) { Text("Назад") }
        }
        if (gateway == null) {
            Text("Адресная книга недоступна")
        } else if (!verified) {
            // Do not retain old rows, search state, or an edit dialog while a new identity is unverified.
            Text("Проверяем аккаунт Telegram…")
        } else {
            key(gateway, ownerRevision) {
                var session by remember { mutableStateOf<ContactAddressBook?>(null) }
                var loading by remember { mutableStateOf(true) }
                var attempt by remember { mutableIntStateOf(0) }
                LaunchedEffect(gateway, ownerRevision, attempt) {
                    loading = true
                    try { session = gateway.openAddressBook()?.takeIf { it.isCurrent() } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { session = null }
                    finally { loading = false }
                }
                val addressBook = session
                if (addressBook != null) {
                    AddressBookPane(addressBook, onOpenChat, Modifier.fillMaxSize())
                } else if (loading) {
                    CircularProgressIndicator()
                } else {
                    Text("Не удалось открыть адресную книгу")
                    TextButton(onClick = { attempt++ }) { Text("Повторить") }
                }
            }
        }
    }
}

private data class ContactForm(val entry: ContactEntry? = null)

@Composable
private fun AddressBookPane(book: ContactAddressBook, onOpenChat: (ChatRow) -> Unit, modifier: Modifier) {
    var contacts by remember(book) { mutableStateOf<List<ContactEntry>?>(null) }
    var query by remember(book) { mutableStateOf("") }
    var revision by remember(book) { mutableIntStateOf(0) }
    var loading by remember(book) { mutableStateOf(true) }
    var busy by remember(book) { mutableStateOf(false) }
    var loadError by remember(book) { mutableStateOf<String?>(null) }
    var actionError by remember(book) { mutableStateOf<String?>(null) }
    var form by remember(book) { mutableStateOf<ContactForm?>(null) }
    var deleting by remember(book) { mutableStateOf<ContactEntry?>(null) }
    var remote by remember(book, query, revision) { mutableStateOf<List<ContactEntry>>(emptyList()) }
    var searching by remember(book, query, revision) { mutableStateOf(false) }
    var searchError by remember(book, query, revision) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val currentOpen by rememberUpdatedState(onOpenChat)

    LaunchedEffect(book, revision) {
        loading = true
        loadError = null
        try {
            val result = book.load()
            coroutineContext.ensureActive()
            if (book.isCurrent()) contacts = result
        } catch (e: CancellationException) { throw e }
        catch (_: ContactOwnerChanged) { /* Owner lost; enclosing host closes old state. */ }
        catch (_: Exception) { if (book.isCurrent()) loadError = "Не удалось загрузить контакты" }
        finally { loading = false }
    }

    LaunchedEffect(book, query, revision) {
        if (query.isBlank()) return@LaunchedEffect
        searching = true
        try {
            delay(220)
            val found = book.search(query)
            coroutineContext.ensureActive()
            if (book.isCurrent()) remote = found.entries
        } catch (e: CancellationException) { throw e }
        catch (_: ContactOwnerChanged) {}
        catch (_: Exception) { if (book.isCurrent()) searchError = true }
        finally { searching = false }
    }

    fun operate(onSuccess: () -> Unit = {}, block: suspend () -> Unit) {
        if (busy || !book.isCurrent()) return
        busy = true
        actionError = null
        scope.launch {
            try {
                block()
                coroutineContext.ensureActive()
                if (book.isCurrent()) onSuccess()
            } catch (e: CancellationException) { throw e }
            catch (_: ContactOwnerChanged) {}
            catch (e: ContactInputError) { if (book.isCurrent()) actionError = e.message }
            catch (_: Exception) { if (book.isCurrent()) actionError = "Не удалось выполнить действие" }
            finally { busy = false }
        }
    }

    val visible = remember(contacts, remote, query) {
        if (query.isBlank()) contacts.orEmpty()
        else (remote + contacts.orEmpty().filter { it.matches(query) }).distinctBy { it.userId }
    }
    Column(modifier) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it }, singleLine = true,
                label = { Text("Имя, номер или @имя") },
                modifier = Modifier.weight(1f).testTag("contactsSearch"))
            TextButton(enabled = !busy, onClick = { actionError = null; form = ContactForm() },
                modifier = Modifier.testTag("contactsAdd")) { Text("Добавить") }
        }
        if (loading || searching || busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (searchError) Text("Поиск Telegram недоступен. Показаны совпадения из загруженной адресной книги.")
        loadError?.let {
            Text(it, color = MaterialTheme.colors.error)
            TextButton(onClick = { revision++ }, modifier = Modifier.testTag("contactsRetry")) { Text("Повторить") }
        }
        if (form == null && deleting == null) actionError?.let { Text(it, color = MaterialTheme.colors.error) }
        if (visible.isEmpty() && !loading && !searching && loadError == null) {
            Text(if (query.isBlank()) "Нет контактов" else "Ничего не найдено", Modifier.padding(vertical = 12.dp))
        }
        LazyColumn(Modifier.weight(1f).fillMaxWidth()) {
            items(visible, key = { it.userId }) { contact ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(32.dp).background(MaterialTheme.colors.onSurface.copy(alpha = 0.10f), CircleShape),
                        contentAlignment = Alignment.Center) {
                        val initials = contact.title.split(' ').filter { it.isNotBlank() }.take(2)
                            .mapNotNull { it.firstOrNull()?.uppercaseChar() }.joinToString("")
                        Text(initials, style = MaterialTheme.typography.caption)
                    }
                    Column(Modifier.weight(1f).clickable(enabled = !busy) {
                        operate {
                            val row = book.openPrivateChat(contact.userId)
                            coroutineContext.ensureActive()
                            if (book.isCurrent()) currentOpen(row)
                        }
                    }.testTag("contactRow-${contact.userId}").padding(8.dp)) {
                        Text(contact.title, style = MaterialTheme.typography.subtitle1)
                        val subtitle = contact.username.takeIf { it.isNotBlank() }?.let { "@$it" }
                            ?: contact.phone.takeIf { it.isNotBlank() }.orEmpty()
                        if (subtitle.isNotBlank()) Text(subtitle, style = MaterialTheme.typography.caption)
                    }
                    TextButton(enabled = !busy, onClick = { actionError = null; form = ContactForm(contact) },
                        modifier = Modifier.testTag("contactEdit-${contact.userId}")) { Text("Изм.") }
                    TextButton(enabled = !busy, onClick = { actionError = null; deleting = contact },
                        modifier = Modifier.testTag("contactDelete-${contact.userId}")) { Text("Удалить") }
                }
                Divider()
            }
        }
    }
    form?.let { current ->
        ContactEditor(
            entry = current.entry, busy = busy, error = actionError,
            onDismiss = { if (!busy) { actionError = null; form = null } },
            onSubmit = { first, last, phone ->
                operate(onSuccess = { form = null; revision++ }) {
                    if (current.entry == null) book.add(first, last, phone)
                    else book.update(current.entry.userId, first, last, phone)
                }
            },
        )
    }
    deleting?.let { entry ->
        AlertDialog(
            onDismissRequest = { if (!busy) { actionError = null; deleting = null } },
            title = { Text("Удалить контакт?") },
            text = { Column {
                Text("Контакт «${entry.title}» будет удалён из адресной книги Telegram. Чат и история останутся.")
                actionError?.let { Text(it, color = MaterialTheme.colors.error) }
            } },
            confirmButton = {
                Button(enabled = !busy, modifier = Modifier.testTag("contactDeleteConfirm"), onClick = {
                    operate(onSuccess = {
                        contacts = contacts?.filterNot { it.userId == entry.userId }
                        remote = remote.filterNot { it.userId == entry.userId }
                        deleting = null
                        revision++
                    }) { book.remove(entry.userId) }
                }) { Text("Удалить") }
            },
            dismissButton = { TextButton(enabled = !busy, onClick = { actionError = null; deleting = null }) { Text("Отмена") } },
        )
    }
}

@Composable
private fun ContactEditor(entry: ContactEntry?, busy: Boolean, error: String?,
    onDismiss: () -> Unit, onSubmit: (String, String, String) -> Unit) {
    var first by remember(entry) { mutableStateOf(entry?.firstName.orEmpty()) }
    var last by remember(entry) { mutableStateOf(entry?.lastName.orEmpty()) }
    var phone by remember(entry) { mutableStateOf(entry?.phone.orEmpty()) }
    val normalized = remember(first, last, phone, entry) {
        runCatching { normalizeContactFields(first, last, phone, entry != null) }.isSuccess
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (entry == null) "Новый контакт" else "Редактировать контакт") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (entry == null) Text("При подтверждении Telegram получит только введённые здесь имя, фамилию и номер. Контакты устройства не читаются.")
                OutlinedTextField(first, { first = it }, label = { Text("Имя") }, singleLine = true,
                    modifier = Modifier.testTag("contactFirstName"), enabled = !busy)
                OutlinedTextField(last, { last = it }, label = { Text("Фамилия") }, singleLine = true,
                    modifier = Modifier.testTag("contactLastName"), enabled = !busy)
                OutlinedTextField(phone, { phone = it }, label = { Text("Телефон") }, singleLine = true,
                    modifier = Modifier.testTag("contactPhone"), enabled = !busy)
                if (!normalized) Text(if (entry == null)
                    "Введите имя или фамилию (до 64 символов) и полный номер (не менее 7 цифр)."
                    else "Введите имя или фамилию (до 64 символов); если номер указан, в нём должно быть не менее 7 цифр.",
                    style = MaterialTheme.typography.caption)
                error?.let { Text(it, color = MaterialTheme.colors.error) }
            }
        },
        confirmButton = {
            Button(enabled = !busy && normalized, modifier = Modifier.testTag("contactSave"),
                onClick = { onSubmit(first, last, phone) }) { Text("Сохранить") }
        },
        dismissButton = { TextButton(enabled = !busy, modifier = Modifier.testTag("contactCancel"), onClick = onDismiss) { Text("Отмена") } },
    )
}
