package com.beykus.beygram.kmp.proxy.mihomo

/** Persist the credential pair atomically, never a partially encrypted or plaintext pair. */
internal fun persistEncryptedLoopbackCredentials(
    user: String,
    password: String,
    encrypt: (String) -> String?,
    isEncrypted: (String) -> Boolean,
    persist: (String, String) -> Boolean,
) {
    val failure = "Unable to securely store Mihomo loopback credentials"
    val encryptedUser = encrypt(user)?.takeIf(isEncrypted) ?: error(failure)
    val encryptedPassword = encrypt(password)?.takeIf(isEncrypted) ?: error(failure)
    check(persist(encryptedUser, encryptedPassword)) { failure }
}
