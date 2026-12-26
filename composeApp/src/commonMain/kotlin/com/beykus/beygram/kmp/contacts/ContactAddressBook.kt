package com.beykus.beygram.kmp.contacts

import com.beykus.beygram.kmp.ChatRow
import kotlinx.coroutines.flow.StateFlow

/** An address-book record is a Telegram user, not a loaded chat. */
data class ContactEntry(
    val userId: Long,
    val title: String,
    val username: String,
    val firstName: String,
    val lastName: String,
    val phone: String,
) {
    override fun toString(): String = "ContactEntry(userId=$userId)"
}

data class ContactSearchPage(val entries: List<ContactEntry>, val total: Int)

interface ContactDirectoryGateway {
    val contactIdentityVerified: StateFlow<Boolean>
    /** Changes at any authorization update, including Ready-to-Ready probes. */
    val contactOwnerRevision: StateFlow<Long>
    suspend fun openAddressBook(): ContactAddressBook?
}

/** All operations on a session are bound to the exact TDLib/account owner that opened it. */
interface ContactAddressBook {
    fun isCurrent(): Boolean
    suspend fun load(): List<ContactEntry>
    suspend fun search(query: String, limit: Int = 100): ContactSearchPage
    suspend fun add(firstName: String, lastName: String, phone: String)
    suspend fun update(userId: Long, firstName: String, lastName: String, phone: String)
    suspend fun remove(userId: Long)
    suspend fun openPrivateChat(userId: Long): ChatRow
}

internal class ContactOwnerChanged : IllegalStateException("Аккаунт изменился")
internal class ContactInputError(message: String) : IllegalArgumentException(message)

internal fun normalizeContactFields(firstName: String, lastName: String, phone: String, allowEmptyPhone: Boolean): Triple<String, String, String> {
    val first = firstName.trim()
    val last = lastName.trim()
    if (first.isBlank() && last.isBlank()) throw ContactInputError("Введите имя или фамилию")
    if (first.length > 64 || last.length > 64) throw ContactInputError("Имя и фамилия: не более 64 символов")
    val raw = phone.trim()
    val digits = raw.filter { it.isDigit() }
    if (raw.isNotEmpty() && digits.isEmpty() || (digits.length < 7 && (digits.isNotEmpty() || !allowEmptyPhone))) {
        throw ContactInputError("Введите полный номер телефона")
    }
    val normalized = if (digits.isNotEmpty() && raw.startsWith('+')) "+$digits" else digits
    return Triple(first, last, normalized)
}

internal fun ContactEntry.matches(query: String): Boolean {
    val needle = query.trim()
    if (needle.isBlank()) return true
    val userNeedle = needle.removePrefix("@")
    if (title.contains(needle, ignoreCase = true) ||
        (userNeedle.isNotBlank() && username.contains(userNeedle, ignoreCase = true))) return true
    val digits = needle.filter { it.isDigit() }
    return digits.isNotEmpty() && phone.filter { it.isDigit() }.contains(digits)
}
