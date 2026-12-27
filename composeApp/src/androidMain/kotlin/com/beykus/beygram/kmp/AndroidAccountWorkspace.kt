package com.beykus.beygram.kmp

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.beykus.beygram.kmp.accounts.AndroidAccountRegistry
import com.beykus.beygram.kmp.accounts.AccountUiWorkFence
import com.beykus.beygram.kmp.accounts.LocalAccountUiWorkFence
import com.beykus.beygram.kmp.accounts.LEGACY_ACCOUNT_ID
import com.beykus.beygram.kmp.accounts.MAX_ACCOUNT_SLOTS
import com.beykus.beygram.kmp.notifications.AndroidNotificationRuntime
import com.beykus.beygram.kmp.notifications.NotificationPreferences
import com.beykus.beygram.kmp.ui.BeyGramTheme
import com.beykus.beygram.kmp.ui.BeyGramThemeMode
import io.xbot.tdlib.NativeTdLib
import io.xbot.tdlib.TdLib
import java.io.File
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel

/** Slot identity is supplied only by the actual committed account manager. */
internal data class AndroidAccountSlot(
    val id: String, val home: File?,
    val hostToken: Any? = null,
    val hostCurrent: () -> Boolean = { true },
)
internal val LocalAndroidAccountSlot = staticCompositionLocalOf { AndroidAccountSlot(LEGACY_ACCOUNT_ID,null) }

/** Opaque Activity lifecycle lease; detach can release only its own host. */
class AndroidActivityLease internal constructor()

/**
 * Process-owned Android account runtime. Activity recreation/finish must not
 * start a second native receiver while the previous client is still alive.
 * Exactly one selected client can be live; inactive accounts are never opened.
 * Last finishing Activity requests the same raw-close fence, and later hosts
 * reopen only a successfully released slot. Rotation keeps the owner intact.
 */
class AndroidAccountSession private constructor(
    private val context: Context,
    root: File,
    native: TdLib,
    private val processOwned: Boolean,
) {
    internal val allowEmbeddedIdentity get() = processOwned
    internal val storage = AndroidAccountRegistry(root)
    internal val manager = SerialAccountManager(storage,native)
    internal val notifications = AndroidNotificationRuntime.get(context)
    private val lifecycleGate = Any()
    private val lifecycleScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hosts = mutableSetOf<AndroidActivityLease>()

    // Exactly one App/notification/trigger composition may own this process
    // session. Other Activity instances wait; never replace the first host's
    // live composer merely because another window tried to open.
    private val uiGate = Any()
    private val uiHosts = linkedSetOf<Any>()
    private val _uiOwner = MutableStateFlow<Any?>(null)
    internal val uiOwner = _uiOwner.asStateFlow()
    internal val uiFence = AccountUiWorkFence()
    private var handoffQueued = false
    private var switchOwner: Any? = null

    internal fun isUiHost(token: Any): Boolean = _uiOwner.value === token

    internal fun registerUiHost(token: Any) {
        synchronized(uiGate) {
            check(uiHosts.add(token))
            if (_uiOwner.value == null && !handoffQueued && switchOwner == null) _uiOwner.value = token
        }
    }

    internal fun unregisterUiHost(token: Any) {
        synchronized(uiGate) {
            if (!uiHosts.remove(token)) return
            if (_uiOwner.value !== token) return
            _uiOwner.value = null
            handoffQueued = true
        }
        postUiHandoff()
    }

    private fun postUiHandoff() {
        // Post the grant to the main event queue so the departing host's
        // subtree gets its disposal turn first. Do not mount another editor
        // while a user-confirmed serial transition is still in flight.
        lifecycleScope.launch(Dispatchers.Main) {
            synchronized(uiGate) {
                if (switchOwner != null) return@synchronized
                handoffQueued = false
                if (_uiOwner.value == null) _uiOwner.value = uiHosts.firstOrNull()
            }
        }
    }

    internal fun beginUiSwitch(token: Any): Boolean = synchronized(uiGate) {
        if (_uiOwner.value !== token || switchOwner != null) false
        else { switchOwner = token; true }
    }
    internal fun isUiSwitchCurrent(token: Any): Boolean = synchronized(uiGate) {
        _uiOwner.value === token && switchOwner === token
    }
    internal fun endUiSwitch(token: Any) {
        val handoff = synchronized(uiGate) {
            if (switchOwner !== token) return
            switchOwner = null
            handoffQueued && _uiOwner.value == null
        }
        if (handoff) postUiHandoff()
    }

    fun attachActivity(): AndroidActivityLease {
        val lease = AndroidActivityLease()
        synchronized(lifecycleGate) { hosts += lease }
        lifecycleScope.launch { manager.resumeWhenHosted { synchronized(lifecycleGate) { hosts.isNotEmpty() } } }
        return lease
    }

    fun detachActivity(lease: AndroidActivityLease, finishing: Boolean) {
        val pause = synchronized(lifecycleGate) {
            if (!hosts.remove(lease)) return
            hosts.isEmpty() && finishing
        }
        if (pause) lifecycleScope.launch {
            manager.pauseWhenUnhosted { synchronized(lifecycleGate) { hosts.isEmpty() } }
            // A new Activity may arrive between the check and the raw native
            // Close. Resume only after the manager's serialized release.
            manager.resumeWhenHosted { synchronized(lifecycleGate) { hosts.isNotEmpty() } }
        }
    }

    /** Only isolated injectable test/embedding sessions can be closed explicitly.
     * The production Activity never destroys a shared process owner on rotation. */
    suspend fun closeIsolated() {
        check(!processOwned)
        check(synchronized(lifecycleGate) { hosts.isEmpty() })
        manager.shutdown()
        lifecycleScope.cancel()
    }

    companion object {
        private var process: Result<AndroidAccountSession>? = null

        fun forProcess(context: Context): AndroidAccountSession {
            val app = context.applicationContext
            return synchronized(this) {
                // Latch initialization failure too: do not retry an uncertain
                // native creation and accidentally create another client.
                (process ?: runCatching {
                    AndroidAccountSession(app,app.noBackupFilesDir.canonicalFile,NativeTdLib,true)
                }.also { process = it }).getOrThrow()
            }
        }

        /** Injected protocol fixture only: never use the production data root or
         * a second real NativeTdLib. This lives under a dedicated app-private dir. */
        fun isolated(context: Context, root: File, native: TdLib): AndroidAccountSession {
            val app = context.applicationContext
            val base = app.noBackupFilesDir.canonicalFile
            require(app.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0 &&
                native !== NativeTdLib && root.isDirectory &&
                root.parentFile?.canonicalFile == base &&
                root.canonicalFile == File(base,root.name))
            return AndroidAccountSession(app,root.canonicalFile,native,false)
        }
    }
}

/** Real selected-account selector, available even while a newly added slot has
 * not completed login. No delete, remote logout, or background account project
 * is exposed in this minimal Android serial slice. */
@Composable
fun AndroidAccountWorkspace(
    session: AndroidAccountSession,
    lightChrome: Boolean,
    content: @Composable (TdGateway, File, StateFlow<NotificationPreferences>, (NotificationPreferences) -> Unit) -> Unit,
) {
    val token = remember(session) { Any() }
    DisposableEffect(session,token) {
        session.registerUiHost(token)
        onDispose { session.unregisterUiHost(token) }
    }
    val owner by session.uiOwner.collectAsState()
    if (owner !== token) {
        BeyGramTheme(mode = if (lightChrome) BeyGramThemeMode.Light else BeyGramThemeMode.Dark) {
            Surface(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp).testTag("androidAccountsHostWaiting"),
                    contentAlignment = Alignment.Center) {
                    Text("BeyGram уже открыт в другом окне. Вернитесь в него или закройте его, чтобы продолжить здесь.")
                }
            }
        }
        return
    }

    val state by session.manager.state.collectAsState()
    val active = state as? SerialAccountState.Active
    val registry = state.registry
    val scope = rememberCoroutineScope()
    var picker by remember(active?.gateway) { mutableStateOf(false) }
    var requesting by remember(active?.gateway) { mutableStateOf(false) }
    var blockedMedia by remember(active?.gateway) { mutableStateOf(false) }
    val uiFence = session.uiFence

    fun execute(block: suspend (() -> Boolean) -> Unit) {
        val expected = active?.gateway ?: return
        if (!session.isUiHost(token) || requesting || (session.manager.state.value as? SerialAccountState.Active)?.gateway !== expected) return
        if (uiFence.blocked()) {
            blockedMedia = true
            return
        }
        // Maintain the modal input fence while IO starts; an unsaved-text
        // refusal leaves the exact old App/editor mounted and usable again.
        if (!session.beginUiSwitch(token)) return
        requesting = true
        blockedMedia = false
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { block { session.isUiSwitchCurrent(token) } }
            finally { session.endUiSwitch(token); requesting = false; picker = false }
        }
    }

    BeyGramTheme(mode = if (lightChrome) BeyGramThemeMode.Light else BeyGramThemeMode.Dark) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))) {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { if (session.isUiHost(token)) picker = true }, enabled = active != null,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("androidAccounts"),
                    ) { Text("Аккаунты · ${registry.label(registry.active)}") }
                    Spacer(Modifier.weight(1f))
                    if (state is SerialAccountState.Switching) Text("Переключение…", style = MaterialTheme.typography.labelMedium)
                }
            }
            active?.notice?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 10.dp).testTag("androidAccountsNotice"))
            }
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when (val current = state) {
                    is SerialAccountState.Active -> key(current.gateway) {
                        val id = current.registry.active
                        val home = remember(current.gateway,id) { session.storage.accountHome(id) }
                        val prefs = remember(session,id) { session.notifications.preferencesForAccount(id) }
                        CompositionLocalProvider(
                            LocalAndroidAccountSlot provides AndroidAccountSlot(id,home,token) { session.isUiHost(token) },
                            LocalAccountUiWorkFence provides uiFence,
                            AllowEmbeddedTelegramIdentity provides session.allowEmbeddedIdentity,
                        ) {
                            content(current.gateway,home,prefs.state,prefs::update)
                        }
                    }
                    is SerialAccountState.Switching, is SerialAccountState.Dormant -> Box(Modifier.fillMaxSize().testTag("androidAccountsSwitching"), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                    is SerialAccountState.Blocked -> Column(
                        Modifier.align(Alignment.Center).widthIn(max = 440.dp).padding(20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(current.reason, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("androidAccountsBlocked"))
                    }
                }
            }
        }

        if (picker && active != null) Dialog(onDismissRequest = { if (!requesting) picker = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                Surface(
                    Modifier.widthIn(max = 420.dp).fillMaxWidth().heightIn(max = 620.dp),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Аккаунты Telegram", style = MaterialTheme.typography.titleLarge)
                        Text("Подключён только выбранный аккаунт. Остальные сессии сохранены, но не работают в фоне.",
                            style = MaterialTheme.typography.bodySmall)
                        registry.slots.forEachIndexed { index,id ->
                            val selected = id == registry.active
                            OutlinedButton(
                                onClick = { execute { guard -> session.manager.switchTo(active.gateway,id,guard) } },
                                enabled = !selected && !requesting,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("androidAccountSlot-$index"),
                            ) { Text(registry.label(id) + if (selected) " · выбран" else "") }
                        }
                        Button(
                            onClick = { execute { guard -> session.manager.add(active.gateway,guard) } },
                            enabled = registry.slots.size < MAX_ACCOUNT_SLOTS && !requesting,
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("androidAccountAdd"),
                        ) { Text("Добавить аккаунт") }
                        if (blockedMedia) Text("Завершите или отмените запись и выбранные вложения перед переключением.",
                            color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("androidAccountsMediaBlocked"))
                        Text("Оформление, внешние музыкальные провайдеры и общие параметры прокси остаются общими.",
                            style = MaterialTheme.typography.bodySmall)
                        TextButton(enabled = !requesting, onClick = { picker = false }, modifier = Modifier.align(Alignment.End)) { Text("Закрыть") }
                    }
                }
            }
        }
    }
}


@Composable
fun AndroidAccountStartupError(lightChrome: Boolean) {
    BeyGramTheme(mode = if (lightChrome) BeyGramThemeMode.Light else BeyGramThemeMode.Dark) {
        Surface(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp),contentAlignment = Alignment.Center) {
                Text("Не удалось безопасно открыть список аккаунтов. Данные не изменены. Перезапустите приложение.")
            }
        }
    }
}
