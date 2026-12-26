package com.beykus.beygram.kmp.ghost

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/** Platform file/preferences backing for the persisted Ghost Mode config. */
internal interface GhostModeStorage {
    /** Returns the stored document, or null when nothing has been saved yet. Throws on read failure. */
    fun read(): String?

    /** Persists [text]. Throws on write failure. */
    fun write(text: String)
}

internal expect fun platformGhostModeStorage(databaseDirectory: String): GhostModeStorage

/**
 * Loads and saves [GhostModeConfig] through [GhostModeStorage].
 *
 * Unreadable or corrupt stored settings never silently fall back to Normal: they switch Ghost Mode to
 * [GhostModeConfig.FailClosed] so every privacy effect is refused until the user explicitly changes settings.
 */
internal class GhostModePersistence(
    private val storage: GhostModeStorage,
    private val controller: GhostModeController,
) {
    /** Persists every distinct config emitted after the initial (loaded) snapshot. */
    fun attach(scope: CoroutineScope): Job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
        controller.state.drop(1).collect { config -> save(config) }
    }

    fun save(config: GhostModeConfig) {
        try {
            storage.write(GhostModeConfigCodec.encode(config))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Throwable) {
            // Persistence failures must not break live privacy controls; next change retries.
        }
    }

    companion object {
        fun fromStorage(storage: GhostModeStorage): GhostModeController {
            val loaded = try {
                val text = storage.read()
                if (text.isNullOrBlank()) GhostModeConfig.Normal else GhostModeConfigCodec.decode(text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                GhostModeConfig.FailClosed
            }
            return GhostModeController(loaded)
        }

        fun load(storage: GhostModeStorage): GhostModeController = fromStorage(storage)
    }
}
