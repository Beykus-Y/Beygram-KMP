package com.beykus.beygram.kmp

import com.beykus.beygram.kmp.accounts.*
import io.xbot.tdlib.NativeTdLib
import io.xbot.tdlib.TdLib
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Platform-owned slot persistence. No credentials or TDLib data are stored here. */
internal interface SerialAccountStorage {
    fun load(): AccountRegistry
    fun save(state: AccountRegistry)
    fun allocate(state: AccountRegistry): String
    fun databaseDirectory(id: String): String
}

internal sealed interface SerialAccountState {
    val registry: AccountRegistry
    data class Active(override val registry: AccountRegistry, val gateway: TdGateway, val notice: String? = null) : SerialAccountState
    data class Switching(override val registry: AccountRegistry) : SerialAccountState
    data class Dormant(override val registry: AccountRegistry) : SerialAccountState
    data class Blocked(override val registry: AccountRegistry, val reason: String) : SerialAccountState
}

/** One foreground native client at a time. Inactive slots retain their native data,
 * but don't receive background requests or notifications in this partial port.
 */
internal class SerialAccountManager(
    private val storage: SerialAccountStorage,
    native: TdLib = NativeTdLib,
    private val closeTimeoutMs: Long = 15_000L,
) {
    private val serial = SerialAccountTdLib(native)
    private val lock = Mutex()
    private var registry = storage.load()
    private var current: TdGateway? = create(registry.active)
    private val _state = MutableStateFlow<SerialAccountState>(SerialAccountState.Active(registry, checkNotNull(current)))
    val state: StateFlow<SerialAccountState> = _state.asStateFlow()

    private fun create(id: String): TdGateway {
        check(serial.nativeReleased)
        return TdGateway(storage.databaseDirectory(id), serial)
    }

    suspend fun switchTo(expected: TdGateway, id: String, canSwitch: () -> Boolean = { true }) = change(expected) { old, _ ->
        if (!canSwitch()) null else old.select(id).takeIf { old.active != id }?.let { Transition(it) }
    }
    suspend fun add(expected: TdGateway, canSwitch: () -> Boolean = { true }) = change(expected) { old, _ ->
        if (!canSwitch() || old.slots.size >= MAX_ACCOUNT_SLOTS) null else Transition(old.add(storage.allocate(old)))
    }
    suspend fun logout(expected: TdGateway) = change(expected) { old, gateway ->
        if (gateway.login.first() != LoginStep.Ready || gateway.verifiedDocumentOwner.value == null) null
        else Transition(old, logout = true, discardDrafts = true)
    }
    suspend fun remove(expected: TdGateway) = change(expected) { old, gateway ->
        if (old.active == LEGACY_ACCOUNT_ID) null else when (gateway.login.first()) {
            LoginStep.Ready -> if (gateway.verifiedDocumentOwner.value == null) null
                else Transition(old.removeActive(), logout = true, discardDrafts = true)
            LoginStep.Phone -> Transition(old.removeActive(), discardDrafts = true)
            else -> null // Do not discard an active QR/code/password/uncertain session.
        }
    }

    /** Android last finishing host: release the real native client, but keep the
     * committed slot. Never discard an unsettled draft merely to stop the UI. */
    suspend fun pauseWhenUnhosted(stillUnhosted: () -> Boolean) = change(null) { old, _ ->
        if (stillUnhosted()) Transition(old,pause = true) else null
    }

    /** Reopen only an explicitly dormant, already released serial client. */
    suspend fun resumeWhenHosted(stillHosted: () -> Boolean) = withContext(Dispatchers.IO + NonCancellable) {
        lock.withLock {
            if (_state.value !is SerialAccountState.Dormant || !stillHosted()) return@withLock
            try {
                check(serial.nativeReleased)
                val fresh = create(registry.active)
                current = fresh
                _state.value = SerialAccountState.Active(registry,fresh)
            } catch (_: Exception) {
                _state.value = SerialAccountState.Blocked(registry,
                    "Не удалось безопасно открыть сохранённый аккаунт. Перезапустите приложение. Данные не удалены.")
            }
        }
    }

    private data class Transition(val next: AccountRegistry, val logout: Boolean = false, val discardDrafts: Boolean = false, val pause: Boolean = false)

    private suspend fun change(expected: TdGateway?, plan: suspend (AccountRegistry, TdGateway) -> Transition?) =
        withContext(Dispatchers.IO + NonCancellable) {
            lock.withLock {
                val active = _state.value as? SerialAccountState.Active ?: return@withLock
                if (expected != null && active.gateway !== expected) return@withLock
                val transition = try { plan(registry, active.gateway) }
                    catch (_: Exception) {
                        _state.value = active.copy(notice = "Не удалось подготовить изменение списка аккаунтов. Данные не изменены.")
                        return@withLock
                    } ?: return@withLock
                var retirementStarted = false
                try {
                    val retired = withTimeout(closeTimeoutMs) {
                        active.gateway.closeForAccountSwitch(transition.logout,preserveDrafts = !transition.discardDrafts) {
                            // Only after the atomic draft/native fence succeeds;
                            // a refused switch keeps the same App/editor mounted.
                            retirementStarted = true
                            _state.value = SerialAccountState.Switching(registry)
                        }
                    }
                    if (!retired) {
                        _state.value = active.copy(notice = "Есть несохранённые или неподтверждённые черновики. Дождитесь синхронизации, повторите её или сохраните текст вручную, затем переключите аккаунт.")
                        return@withLock
                    }
                    check(serial.nativeReleased)
                } catch (_: Exception) {
                    _state.value = if (retirementStarted) SerialAccountState.Blocked(registry,
                        "Не подтверждено завершение старого клиента TDLib. Перезапустите приложение. Данные не удалены.")
                    else active.copy(notice = "Не удалось безопасно начать переключение аккаунта. Текущий редактор и данные сохранены. Повторите попытку.")
                    return@withLock
                }
                current = null
                try {
                    // Only a proven release can commit the next active slot.
                    // A storage error prevents opening another client; startup reloads the committed registry.
                    if (transition.next != registry) {
                        storage.save(transition.next)
                        registry = transition.next
                    }
                    if (transition.pause) {
                        _state.value = SerialAccountState.Dormant(registry)
                        return@withLock
                    }
                    val fresh = create(registry.active)
                    current = fresh
                    _state.value = SerialAccountState.Active(registry, fresh)
                } catch (_: Exception) {
                    _state.value = SerialAccountState.Blocked(registry,
                        "Не удалось безопасно сохранить или открыть аккаунт. Перезапустите приложение. Данные не удалены.")
                }
            }
        }

    suspend fun shutdown() = lock.withLock {
        val gateway = current
        current = null
        if (gateway != null) gateway.shutdown()
    }
}
