package com.beykus.beygram.kmp.contacts

import com.beykus.beygram.kmp.ChatRow
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/** Typed TDLib requests; no chat-list snapshot, Android system address book, or fabricated users. */
internal class TdAddressBook(
    private val current: () -> Boolean,
    private val dispatch: suspend (TdFunction<out TdObject>) -> TdObject,
) : ContactAddressBook {
    override fun isCurrent(): Boolean = current()
    private fun assertCurrent() { if (!current()) throw ContactOwnerChanged() }

    override suspend fun load(): List<ContactEntry> {
        val users = call(GetContacts) as Users
        return resolve(users.userIds).sortedBy { it.title.lowercase() }
    }

    override suspend fun search(query: String, limit: Int): ContactSearchPage {
        val users = call(SearchContacts(query = query.trim(), limit = limit.coerceIn(1, 1000))) as Users
        return ContactSearchPage(resolve(users.userIds), users.totalCount)
    }

    override suspend fun add(firstName: String, lastName: String, phone: String) {
        val contact = imported(firstName, lastName, phone, allowEmptyPhone = false)
        val result = call(ImportContacts(contacts = listOf(contact))) as ImportedContacts
        if (result.userIds.none { it > 0L }) throw ContactInputError("Этот номер не зарегистрирован в Telegram")
    }

    override suspend fun update(userId: Long, firstName: String, lastName: String, phone: String) {
        require(userId > 0)
        val contact = imported(firstName, lastName, phone, allowEmptyPhone = true)
        // Editing never shares our account's phone number with the contact.
        call(AddContact(userId = userId, contact = contact, sharePhoneNumber = false))
    }

    override suspend fun remove(userId: Long) {
        require(userId > 0)
        // Delete this single address-book entry, not its chat, messages, or account.
        call(RemoveContacts(userIds = listOf(userId)))
    }

    override suspend fun openPrivateChat(userId: Long): ChatRow {
        require(userId > 0)
        val chat = call(CreatePrivateChat(userId = userId, force = false)) as Chat
        check(chat.id != 0L && (chat.type as? ChatTypePrivate)?.userId == userId) { "Не удалось открыть личный чат" }
        return ChatRow(chat.id, chat.title.ifBlank { "Пользователь $userId" })
    }

    private fun imported(firstName: String, lastName: String, phone: String, allowEmptyPhone: Boolean): ImportedContact {
        val (first, last, normalized) = normalizeContactFields(firstName, lastName, phone, allowEmptyPhone)
        return ImportedContact(phoneNumber = normalized, firstName = first, lastName = last,
            note = FormattedText(text = "", entities = emptyList()))
    }

    private suspend fun call(request: TdFunction<out TdObject>): TdObject {
        assertCurrent()
        return try {
            dispatch(request).also { assertCurrent() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TdException) {
            assertCurrent()
            val reason = e.message.orEmpty()
            throw ContactInputError(when {
                "PHONE_NUMBER_INVALID" in reason -> "Неверный номер телефона"
                "PHONE_NUMBER_OCCUPIED" in reason -> "Этот номер уже занят"
                "PHONE_NUMBER_NOT_OCCUPIED" in reason || "PHONE_NUMBER_UNOCCUPIED" in reason -> "Этот номер не зарегистрирован в Telegram"
                "USER_NOT_FOUND" in reason || "USER_ID_INVALID" in reason -> "Контакт не найден"
                else -> "Не удалось выполнить запрос к Telegram"
            })
        }
    }

    private suspend fun resolve(ids: List<Long>): List<ContactEntry> = coroutineScope {
        val unique = ids.filter { it > 0 }.distinct()
        val entries = mutableListOf<ContactEntry>()
        // Keep the native relevance order and a bounded number of simultaneous GetUser requests.
        for (chunk in unique.chunked(8)) {
            entries += chunk.map { id ->
                async {
                    try {
                        val user = call(GetUser(userId = id)) as User
                        check(user.id == id)
                        val username = user.usernames?.activeUsernames.orEmpty().firstOrNull().orEmpty()
                        val title = listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" ")
                            .ifBlank { "Пользователь ${user.id}" }
                        ContactEntry(user.id, title, username, user.firstName, user.lastName,
                            user.phoneNumber.takeIf { user.haveAccess }.orEmpty())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: ContactOwnerChanged) {
                        throw e
                    } catch (_: Exception) {
                        assertCurrent()
                        null
                    }
                }
            }.awaitAll().filterNotNull()
        }
        assertCurrent()
        if (unique.isNotEmpty() && entries.isEmpty()) throw ContactInputError("Не удалось загрузить контакты")
        entries
    }
}
