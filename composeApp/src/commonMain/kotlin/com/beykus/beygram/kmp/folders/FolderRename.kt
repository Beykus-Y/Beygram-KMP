package com.beykus.beygram.kmp.folders

import io.xbot.tdlib.api.ChatFolder
import io.xbot.tdlib.api.ChatFolderInfo
import io.xbot.tdlib.api.ChatFolderName
import io.xbot.tdlib.api.EditChatFolder
import io.xbot.tdlib.api.FormattedText
import io.xbot.tdlib.api.GetChatFolder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Optional real server mutation capability. The Main tab and local-only lists are not folders. */
interface ChatFolderRenameGateway {
    val folderRenameIdentityVerified: StateFlow<Boolean>
    val folderRenameOwnerRevision: StateFlow<Long>
    fun openFolderRenameSession(ownerRevision: Long, folderId: Int): FolderRenameSession?
}

class FolderRenameDraft internal constructor(val title: String)

enum class FolderRenameResult { Accepted, Unchanged, Invalid, ChangedExternally, Unconfirmed, Retired }

interface FolderRenameSession {
    fun isCurrent(): Boolean
    suspend fun load(currentRoute: () -> Boolean): FolderRenameDraft?
    suspend fun save(baseline: FolderRenameDraft, title: String, currentRoute: () -> Boolean): FolderRenameResult
    /** Read-only reconciliation; never sends an EditChatFolder. */
    suspend fun check(baseline: FolderRenameDraft, currentRoute: () -> Boolean): FolderRenameResult
}

/** Original Stable editor validates trimmed 1–12 Unicode code points and no line feeds. */
internal fun validFolderRename(title: String): Boolean {
    val clean = title.trim()
    if (clean.isEmpty() || '\n' in clean || '\r' in clean) return false
    var i = 0
    var count = 0
    while (i < clean.length) {
        val c = clean[i++]
        if (c in '\uD800'..'\uDBFF') {
            if (i >= clean.length || clean[i++] !in '\uDC00'..'\uDFFF') return false
        } else if (c in '\uDC00'..'\uDFFF') return false
        if (++count > 12) return false
    }
    return true
}

/** Single captured owner/client/probe. Full native data, not a reconstruction from folder summaries. */
internal class NativeFolderRenameSession(
    private val id: Int,
    private val access: ArchiveAccess,
    private val member: () -> Boolean,
    private val receipt: StateFlow<Long>,
    private val openedRevision: Long,
    private val pendingUpdate: StateFlow<Any?>,
    private val mutationLock: Mutex,
    private val publish: suspend (ChatFolder, Long, () -> Boolean) -> Boolean,
) : FolderRenameSession {
    private data class Read(val folder: ChatFolder, val revision: Long)
    private var original: Read? = null
    private var draft: FolderRenameDraft? = null
    private var attempted: ChatFolder? = null
    private var finished = false

    override fun isCurrent() = access.current() && member()

    private fun active(route: () -> Boolean) = isCurrent() && route()
    private fun stable(revision: Long, route: () -> Boolean) =
        active(route) && pendingUpdate.value == null && receipt.value == revision

    private suspend fun read(route: () -> Boolean): Read? = try {
        withTimeout(7_500) {
            pendingUpdate.first { it == null }
            val revision = receipt.value
            val folder = access.dispatchChecked(GetChatFolder(chatFolderId = id)) {
                stable(revision, route)
            } as? ChatFolder
            folder?.takeIf { stable(revision, route) }?.let { Read(it, revision) }
        }
    } catch (_: TimeoutCancellationException) { null }
      catch (e: CancellationException) { throw e }
      catch (_: Exception) { null }

    override suspend fun load(currentRoute: () -> Boolean): FolderRenameDraft? = mutationLock.withLock {
        if (!active(currentRoute) || finished || draft != null) return@withLock null
        val read = read(currentRoute) ?: return@withLock null
        if (read.revision != openedRevision || !stable(read.revision, currentRoute)) return@withLock null
        original = read
        FolderRenameDraft(read.folder.name.text.text.trim()).also { draft = it }
    }

    override suspend fun save(
        baseline: FolderRenameDraft, title: String, currentRoute: () -> Boolean,
    ): FolderRenameResult {
        val caller = currentCoroutineContext()[Job]
        return withContext(NonCancellable) {
            // Keep this reservation through readback even if the UI is disposed after
            // native dispatch. Before sending, the captured currentRoute still must agree.
            mutationLock.withLock {
                fun retired() = caller?.isActive == false || !active(currentRoute) || finished || draft !== baseline
                if (retired()) return@withLock FolderRenameResult.Retired
                if (attempted != null) return@withLock FolderRenameResult.Unconfirmed
                if (!validFolderRename(title)) return@withLock FolderRenameResult.Invalid
                val start = original ?: return@withLock FolderRenameResult.Invalid
                val clean = title.trim()
                // Never replace an unchanged name: it may contain custom emoji entities.
                if (clean == baseline.title) return@withLock FolderRenameResult.Unchanged
                val before = read(currentRoute) ?: return@withLock (if (retired()) FolderRenameResult.Retired else FolderRenameResult.Unconfirmed)
                if (retired()) return@withLock FolderRenameResult.Retired
                // A complete folder Update while the form was open may include
                // removal/replacement with an equal visible title. Do not rebase silently.
                if (before.revision != start.revision || before.folder != start.folder)
                    return@withLock FolderRenameResult.ChangedExternally
                // The original replaces only a changed folder name with plain text.
                // Every other typed property, list order and sharing flag is exact.
                val desired = before.folder.copy(name = ChatFolderName(
                    text = FormattedText(text = clean, entities = emptyList()), animateCustomEmoji = false,
                ))
                val matchingAck = try {
                    withTimeout(7_500) {
                        val result = access.dispatchChecked(EditChatFolder(chatFolderId = id, folder = desired)) {
                            val allowed = !retired() && stable(before.revision, currentRoute) && attempted == null
                            if (allowed) attempted = desired
                            allowed
                        } as? ChatFolderInfo
                        result != null && result.id == id && result.name.text.text == clean
                    }
                } catch (_: TimeoutCancellationException) { false }
                  catch (e: CancellationException) { throw e }
                  catch (_: Exception) { false }
                if (attempted == null) return@withLock (if (retired()) FolderRenameResult.Retired else FolderRenameResult.ChangedExternally)
                // Even a positive acknowledgement is not proof of full server state.
                // Finish a bounded read of the already-dispatched edit under its captured
                // native authority even if the UI has retired, but never publish to it.
                val after = if (isCurrent()) read { true } else null
                if (retired()) return@withLock FolderRenameResult.Retired
                if (matchingAck && after != null && after.folder == desired &&
                    publish(after.folder, after.revision, currentRoute)) {
                    finished = true
                    return@withLock FolderRenameResult.Accepted
                }
                FolderRenameResult.Unconfirmed
            }
        }
    }

    override suspend fun check(baseline: FolderRenameDraft, currentRoute: () -> Boolean): FolderRenameResult =
        mutationLock.withLock {
            fun retired() = !active(currentRoute) || finished || draft !== baseline
            if (retired()) return@withLock FolderRenameResult.Retired
            val start = original ?: return@withLock FolderRenameResult.Invalid
            val after = read(currentRoute) ?: return@withLock (if (retired()) FolderRenameResult.Retired else FolderRenameResult.Unconfirmed)
            if (retired()) return@withLock FolderRenameResult.Retired
            val desired = attempted
            when {
                desired != null && after.folder == desired &&
                    publish(after.folder, after.revision, currentRoute) -> {
                    finished = true
                    FolderRenameResult.Accepted
                }
                after.folder == start.folder && after.revision == start.revision -> {
                    // Confirmed unchanged baseline permits a separate, explicit Save.
                    attempted = null
                    FolderRenameResult.Unchanged
                }
                else -> FolderRenameResult.ChangedExternally
            }
        }
}
