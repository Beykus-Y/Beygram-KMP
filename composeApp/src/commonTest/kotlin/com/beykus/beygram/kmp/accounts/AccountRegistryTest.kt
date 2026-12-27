package com.beykus.beygram.kmp.accounts

import kotlin.test.*

class AccountRegistryTest {
    private val id = "a-01234567-89ab-cdef-0123-456789abcdef"

    @Test fun codecRetainsSelectionAndRejectsUnsafeOrAmbiguousMetadata() {
        val registry = AccountRegistry.initial().add(id)
        assertEquals(registry, AccountRegistry.decode(registry.encode()))
        assertEquals(AccountRegistry.initial(), registry.removeActive())
        assertFails { AccountRegistry.initial().removeActive() }
        assertFails { registry.add(id) }
        assertFails { registry.select("not-registered") }
        assertFails { AccountRegistry.decode(registry.encode().replace(id, "../tdlib")) }
        assertFails { AccountRegistry.decode(registry.encode().replace("active=$id", "active=unknown")) }
        assertFails { AccountRegistry.decode(registry.encode() + "unexpected") }
    }
}
