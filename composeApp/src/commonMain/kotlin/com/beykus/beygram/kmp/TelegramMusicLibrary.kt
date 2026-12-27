package com.beykus.beygram.kmp

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal const val TELEGRAM_LIBRARY_PAGE_SIZE = 20
internal const val TELEGRAM_LIBRARY_QUERY_LIMIT = 256
internal const val TELEGRAM_LIBRARY_MAX_ROWS = 160
private const val TELEGRAM_LIBRARY_MAX_PAGES = 12
private const val TELEGRAM_LIBRARY_OFFSET_LIMIT = 2048
internal const val TELEGRAM_LIBRARY_DENIAL_LIMIT = 256

/** Sequence numbers preserve repeated negative observations, not just distinct scopes.
 * A search cannot prove completeness if its cursor precedes retained history. */
internal data class TelegramMusicDenialHistory(
    val sequence: Long = 0L,
    val events: List<TelegramMusicDenial> = emptyList(),
) {
    fun append(denial: TelegramMusicDenial): TelegramMusicDenialHistory =
        TelegramMusicDenialHistory(sequence + 1L, (events + denial).takeLast(TELEGRAM_LIBRARY_DENIAL_LIMIT))

    fun since(cursor: Long, identity: TelegramMusicIdentity): Set<TelegramMusicDenial>? {
        if (cursor < 0L || cursor > sequence || cursor < sequence - events.size) return null
        return events.drop((cursor - (sequence - events.size)).toInt()).filter { it.identity == identity }.toSet()
    }
}

private data class SearchDenialLedger(val scopes: Set<TelegramMusicDenial> = emptySet(), val overflow: Boolean = false) {
    fun add(denial: TelegramMusicDenial): SearchDenialLedger = when {
        overflow || denial in scopes -> this
        scopes.size >= TELEGRAM_LIBRARY_DENIAL_LIMIT -> copy(overflow = true)
        else -> copy(scopes = scopes + denial)
    }
}

/** Search metadata only. Never a path, a media grant, a token, or downloadable content. */
internal data class TelegramMusicLibraryMetadata(
    val fileId: Int,
    val title: String,
    val artist: String,
    val durationMs: Long?,
)

/** An issued row identity belongs only to its live, verified search session. */
internal class TelegramMusicLibraryRow(
    val origin: TelegramMusicOrigin,
    val metadata: TelegramMusicLibraryMetadata,
)

internal data class TelegramMusicLibraryRawPage(val origins: List<TelegramMusicOrigin>, val nextOffset: String)

internal sealed interface TelegramMusicLibraryValidation {
    data class Found(val metadata: TelegramMusicLibraryMetadata) : TelegramMusicLibraryValidation
    data class Denied(val chatWide: Boolean = false) : TelegramMusicLibraryValidation
    data object Unavailable : TelegramMusicLibraryValidation
}

internal sealed interface TelegramMusicLibraryResult {
    data class Page(val rows: List<TelegramMusicLibraryRow>, val hasMore: Boolean) : TelegramMusicLibraryResult
    data object Unavailable : TelegramMusicLibraryResult
    data object Invalidated : TelegramMusicLibraryResult
}

internal interface TelegramMusicLibrarySearch {
    val identity: TelegramMusicIdentity
    val query: String
    val validity: Flow<Boolean>
    fun isCurrent(): Boolean
    fun validRow(row: TelegramMusicLibraryRow): Boolean
    suspend fun loadNext(): TelegramMusicLibraryResult
    fun close()
}

/**
 * One explicit account/query. Server offsets are internal to this session (never arbitrary UI inputs).
 * A page is a bounded metadata read. Denied rows are omitted; a transient verification failure is
 * retryable at the same cursor, not silently reported as an empty successful page. No bulk downloads
 * or playable queue grants are created here.
 */
internal class OwnedTelegramMusicLibrarySearch(
    override val identity: TelegramMusicIdentity,
    override val query: String,
    private val ownerCurrent: () -> Boolean,
    ownerValidity: Flow<Boolean>,
    private val fetch: suspend (String, () -> Boolean) -> TelegramMusicLibraryRawPage?,
    private val validate: suspend (TelegramMusicOrigin, () -> Boolean) -> TelegramMusicLibraryValidation,
    private val sharedDenialsNow: () -> Set<TelegramMusicDenial>? = { emptySet() },
    // Native adapter uses the same identity lock as fresh denial receipt, so the
    // final proof and issued metadata are published in one short transaction.
    private val publish: suspend (() -> TelegramMusicLibraryResult) -> TelegramMusicLibraryResult = { it() },
    private val maxRows: Int = TELEGRAM_LIBRARY_MAX_ROWS,
) : TelegramMusicLibrarySearch {
    init { require(maxRows in 1..TELEGRAM_RECENT_LIMIT) }
    private val closed = MutableStateFlow(false)
    private val issued = MutableStateFlow<Set<TelegramMusicLibraryRow>>(emptySet())
    private val denied = MutableStateFlow(SearchDenialLedger())
    private val pageLock = Mutex()
    private val seenOrigins = mutableSetOf<TelegramMusicOrigin>()
    private val seenOffsets = mutableSetOf<String>()
    private var offset = ""
    private var pages = 0
    private var finished = false

    override val validity: Flow<Boolean> = combine(ownerValidity, closed, denied, issued) { valid, stopped, _, _ ->
        valid && !stopped && isCurrent()
    }.distinctUntilChanged()

    private fun currentDenials(): Set<TelegramMusicDenial>? {
        val local = denied.value
        if (local.overflow) return null
        val shared = sharedDenialsNow() ?: return null
        return local.scopes + shared
    }

    override fun isCurrent(): Boolean {
        val proof = currentDenials() ?: return false
        return !closed.value && ownerCurrent() && issued.value.none { row -> proof.any { it.matches(row.origin) } }
    }

    override fun validRow(row: TelegramMusicLibraryRow): Boolean =
        isCurrent() && row.origin.owner == identity.owner && row in issued.value

    private data class Checked(
        val origins: List<TelegramMusicOrigin>,
        val rows: List<TelegramMusicLibraryRow>,
        val nextOffset: String,
    )

    override suspend fun loadNext(): TelegramMusicLibraryResult = pageLock.withLock {
        if (!isCurrent()) return@withLock TelegramMusicLibraryResult.Invalidated
        if (finished) return@withLock TelegramMusicLibraryResult.Page(emptyList(), false)
        val requestedOffset = offset
        val checked = try {
            withTimeoutOrNull(20_000) {
                val raw = fetch(requestedOffset, ::isCurrent) ?: return@withTimeoutOrNull null
                if (!isCurrent()) return@withTimeoutOrNull null
                val origins = raw.origins.asSequence().take(TELEGRAM_LIBRARY_PAGE_SIZE)
                    .filter { it.valid && it.owner == identity.owner && it !in seenOrigins }
                    .distinct().toList()
                val limit = Semaphore(6)
                val results = coroutineScope {
                    origins.map { origin ->
                        async { limit.withPermit {
                            if (!isCurrent()) TelegramMusicLibraryValidation.Unavailable
                            else validate(origin, ::isCurrent).also { result ->
                                if (result is TelegramMusicLibraryValidation.Denied) {
                                    denied.update { it.add(TelegramMusicDenial(identity,origin.chat,if (result.chatWide) null else origin.message)) }
                                }
                            }
                        } }
                    }.awaitAll()
                }
                if (!isCurrent() || results.any { it == TelegramMusicLibraryValidation.Unavailable }) {
                    return@withTimeoutOrNull null
                }
                val proof = currentDenials() ?: return@withTimeoutOrNull null
                val rows = origins.zip(results).mapNotNull { (origin, result) ->
                    if (proof.any { it.matches(origin) }) return@mapNotNull null
                    val metadata = (result as? TelegramMusicLibraryValidation.Found)?.metadata
                        ?.takeIf { it.fileId > 0 && it.title.isNotBlank() } ?: return@mapNotNull null
                    TelegramMusicLibraryRow(origin, metadata)
                }
                Checked(origins, rows, raw.nextOffset)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        if (!isCurrent()) {
            close()
            return@withLock TelegramMusicLibraryResult.Invalidated
        }
        if (checked == null) return@withLock TelegramMusicLibraryResult.Unavailable

        publish publishResult@{
            if (!isCurrent()) { close(); return@publishResult TelegramMusicLibraryResult.Invalidated }
            // Bounded in-memory search, no files or persisted result history.
            val proof = currentDenials() ?: run { close(); return@publishResult TelegramMusicLibraryResult.Invalidated }
            val nextRows = checked.rows.filterNot { row -> proof.any { it.matches(row.origin) } }
                .take((maxRows - issued.value.size).coerceAtLeast(0))
            seenOrigins.addAll(checked.origins)
            seenOffsets.add(requestedOffset)
            pages++
            offset = checked.nextOffset.takeIf {
                it.isNotBlank() && it.length <= TELEGRAM_LIBRARY_OFFSET_LIMIT &&
                    it !in seenOffsets
            }.orEmpty()
            issued.value = issued.value + nextRows
            finished = offset.isEmpty() || pages >= TELEGRAM_LIBRARY_MAX_PAGES ||
                issued.value.size >= maxRows
            if (!isCurrent()) {
                close()
                TelegramMusicLibraryResult.Invalidated
            } else TelegramMusicLibraryResult.Page(nextRows, !finished)
        }
    }

    override fun close() {
        closed.value = true
        issued.value = emptySet()
    }
}
