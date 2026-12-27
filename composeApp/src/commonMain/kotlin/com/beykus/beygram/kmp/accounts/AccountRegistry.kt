package com.beykus.beygram.kmp.accounts

internal const val LEGACY_ACCOUNT_ID = "legacy"
internal const val MAX_ACCOUNT_SLOTS = 10
private const val REGISTRY_FORMAT = "beygram-kmp-accounts-v1"
private val secondaryIdPattern = Regex("a-[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

internal fun validSecondaryAccountId(id: String): Boolean = secondaryIdPattern.matches(id)

/** Only opaque installed slot IDs and the selected slot. No phone, token, or native DB data. */
internal data class AccountRegistry(val slots: List<String>, val active: String) {
    init {
        require(slots.size in 1..MAX_ACCOUNT_SLOTS && slots.first() == LEGACY_ACCOUNT_ID &&
            slots.distinct().size == slots.size && slots.drop(1).all(::validSecondaryAccountId) && active in slots)
    }
    fun select(id: String) = copy(active = id)
    fun add(id: String) = AccountRegistry(slots + id, id)
    fun removeActive(): AccountRegistry {
        require(active != LEGACY_ACCOUNT_ID)
        return AccountRegistry(slots - active, LEGACY_ACCOUNT_ID)
    }
    fun label(id: String): String = if (id == LEGACY_ACCOUNT_ID) "Основной аккаунт"
        else "Аккаунт ${slots.indexOf(id) + 1}"

    fun encode(): String = "$REGISTRY_FORMAT\nactive=$active\nslots=${slots.joinToString(",")}\n"

    companion object {
        fun initial() = AccountRegistry(listOf(LEGACY_ACCOUNT_ID), LEGACY_ACCOUNT_ID)
        fun decode(record: String): AccountRegistry {
            val lines = record.trimEnd('\n').split('\n')
            require(lines.size == 3 && lines[0] == REGISTRY_FORMAT &&
                lines[1].startsWith("active=") && lines[2].startsWith("slots="))
            return AccountRegistry(lines[2].removePrefix("slots=").split(','), lines[1].removePrefix("active="))
        }
    }
}
