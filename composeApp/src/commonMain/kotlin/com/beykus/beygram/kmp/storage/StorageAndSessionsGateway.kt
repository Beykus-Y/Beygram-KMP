package com.beykus.beygram.kmp.storage

import com.beykus.beygram.kmp.sessions.SessionsRepository
import com.beykus.beygram.kmp.sessions.TdSessionsRepository
import io.xbot.tdlib.api.GetMe
import io.xbot.tdlib.api.User
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject
import kotlinx.coroutines.CoroutineScope

/** Isolated settings capability. No routes, analytics, filesystem traversal or policy scheduler. */
class StorageAndSessionsGateway internal constructor(
    lifetime: CoroutineScope,
    isAuthorized: () -> Boolean,
    send: suspend (TdFunction<out TdObject>) -> TdObject,
) {
    private val getAccountId: suspend () -> Long = { (send(GetMe) as User).id }
    val storage: StorageRepository = TdStorageRepository(ClientStorageTransport(send), lifetime, isAuthorized, getAccountId)
    val sessions: SessionsRepository = TdSessionsRepository(lifetime, isAuthorized, getAccountId, send)
}
