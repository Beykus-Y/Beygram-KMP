package com.beykus.beygram.kmp.accounts

/** A platform serial account transport that can fence actual native dispatch. */
internal interface SerialAccountNative {
    val nativeReleased: Boolean
    /** Synchronously retire the exact client before any later native send can start. */
    fun beginRetirement(clientId: Int, logout: Boolean): AccountRetirement
}

/** Only this capability can dispatch the explicitly authorized native cleanup. */
internal interface AccountRetirement {
    suspend fun closeAndAwait()
}
