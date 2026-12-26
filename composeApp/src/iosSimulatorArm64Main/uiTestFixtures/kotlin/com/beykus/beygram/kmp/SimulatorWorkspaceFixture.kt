package com.beykus.beygram.kmp

import androidx.compose.ui.window.ComposeUIViewController
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import platform.UIKit.UIViewController

/**
 * Disposable offline workspace for XCUI only. Not a TdGateway, never reads or
 * creates an account directory, never starts TDLib, never performs auth/sends.
 * Included only in the explicitly opted-in Debug simulator framework.
 */
private class SimulatorWorkspaceTelegram : Telegram {
    override val login = MutableStateFlow(LoginStep.Ready)
    override val changedChats = MutableSharedFlow<Long>(extraBufferCapacity = 1)
    override suspend fun start() = "offline-simulator-fixture"
    override suspend fun configure(apiId: Int, apiHash: String): Unit = error("Offline fixture")
    override suspend fun authenticate(step: LoginStep, value: String): Unit = error("Offline fixture")
    override suspend fun chats() = listOf(ChatRow(9001, "Offline workspace fixture"))
    override suspend fun selfProfile() = SelfProfile("Offline fixture")
    override suspend fun open(chat: Long) { require(chat == 9001L) }
    override suspend fun history(chat: Long): List<TextRow> {
        require(chat == 9001L)
        return listOf(TextRow(1, "Offline fixture message", false))
    }
    override suspend fun leave(chat: Long) { require(chat == 9001L) }
    override suspend fun send(chat: Long, text: String): Unit = error("Offline fixture")
    override suspend fun shutdown() {}
    override fun close() {}
}

fun createBeyGramSimulatorWorkspaceFixture(): Telegram = SimulatorWorkspaceTelegram()

fun BeyGramSimulatorFixtureViewController(gateway: Telegram): UIViewController {
    require(gateway is SimulatorWorkspaceTelegram)
    // The full production workspace and AppleAudioHost are exercised. No
    // account preferences, notification presenter or real database is attached.
    return ComposeUIViewController { App(gateway, enableNotifications = false) }
}
