package com.beykus.beygram.kmp.storage

import com.beykus.beygram.kmp.sessions.SessionsRepository
import com.beykus.beygram.kmp.sessions.TdSessionsRepository
import io.xbot.tdlib.api.TdFunction
import io.xbot.tdlib.api.TdObject

/**
 * Aggregated isolated gateway exposing TDLib storage/cache management and active sessions management.
 */
class StorageAndSessionsGateway internal constructor(
    databaseDirectory: String,
    send: suspend (TdFunction<out TdObject>) -> TdObject,
) {
    val storage: StorageRepository = TdStorageRepository(
        transport = ClientStorageTransport(send),
        measureUploadBytes = { computeLocalUploadBytes(databaseDirectory) },
    )

    val sessions: SessionsRepository = TdSessionsRepository(send)
}
