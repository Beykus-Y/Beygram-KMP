package com.beykus.beygram.kmp.replies

import com.beykus.beygram.kmp.ghost.canEnterGhostArchive
import com.beykus.beygram.kmp.previewText
import com.beykus.beygram.kmp.hasConcealedDisplayText
import io.xbot.tdlib.api.*
import io.xbot.tdlib.client.TdException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

internal const val REPLY_TITLE_FALLBACK = "Ответ на сообщение"

private fun Message.replyEligible(): Boolean =
    id > 0L && chatId != 0L && canEnterGhostArchive() &&
        autoDeleteIn == 0.0 && selfDestructIn == 0.0 &&
        schedulingState == null && sendingState == null &&
        when (val value = content) {
            is MessagePhoto -> !value.hasSpoiler
            is MessageVideo -> !value.hasSpoiler
            is MessageAnimation -> !value.hasSpoiler
            else -> true
        }

/** Timeline rows carry just the verified-shape local target id, not an
 * embedded quote/content payload from a possibly foreign or deleted message. */
internal fun Message.localReplyTarget(): Long? {
    if (!replyEligible()) return null
    val reply = replyTo as? MessageReplyToMessage ?: return null
    return reply.messageId.takeIf {
        it > 0L && it != id && (reply.chatId == 0L || reply.chatId == chatId)
    }
}

private fun MessageContent.formattedReplyText(): FormattedText? = when (this) {
    is MessageText -> text
    is MessagePhoto -> caption
    is MessageVideo -> caption
    is MessageAnimation -> caption
    is MessageVoiceNote -> caption
    is MessageDocument -> caption
    is MessageAudio -> caption
    else -> null
}

private fun bounded(value: String, limit: Int): String =
    value.take(limit).trimEnd { it.isHighSurrogate() }

internal class ReplyViewChanged : IllegalStateException("Reply view changed")

internal class TdTimelineReplySession(
    private val chatId: Long,
    override val changes: Flow<ReplyViewRevision>,
    private val revision: () -> ReplyViewRevision,
    private val current: () -> Boolean,
    private val stable: (Long) -> Boolean,
    private val dispatch: suspend (TdFunction<out TdObject>, Long) -> TdObject,
    private val chatAllowed: suspend (Chat) -> Boolean,
    private val rowAllowed: (Message, Long) -> Boolean,
    private val keyAllowed: (Long) -> Boolean,
    private val rowRevision: (Long) -> Long,
    private val denyRow: suspend (Long, Long) -> Unit,
    private val proofAllowed: (ReplyQuoteProof) -> Boolean,
    private val commit: suspend (Long, () -> ReplyPreviewFetch) -> ReplyPreviewFetch,
    private val release: suspend () -> Unit,
) : TimelineReplySession {
    private val token = Any()
    // Only the composed timeline asks for previews, and concurrent native
    // metadata requests are bounded across that chat view.
    private val permits = Semaphore(4)
    override fun revisionNow() = revision()
    override fun isCurrent() = current()
    override fun isStable() = stable(revision().receipt)
    override fun retains(quote: TimelineReplyQuote) = quote.proof.token === token && current() && proofAllowed(quote.proof)
    override suspend fun close() = release()

    private suspend fun <T : TdObject> request(function: TdFunction<T>, version: Long): T {
        @Suppress("UNCHECKED_CAST")
        return dispatch(function, version) as T
    }

    override suspend fun preview(source: Long, target: Long): ReplyPreviewFetch = permits.withPermit {
        if (source <= 0L || target <= 0L || source == target || !current() || !keyAllowed(source) || !keyAllowed(target)) return@withPermit ReplyPreviewFetch.Omit
        val version = revision().receipt
        if (!stable(version)) return@withPermit ReplyPreviewFetch.Retry
        val initial = revision()
        val floor = initial.media
        try {
            val chat = request(GetChat(chatId = chatId), version)
            if (chat.id != chatId || !chat.canEnterGhostArchive() || !chatAllowed(chat))
                return@withPermit ReplyPreviewFetch.Omit
            val original = request(GetMessage(chatId = chatId, messageId = source), version)
            if (original.id != source || original.chatId != chatId) return@withPermit ReplyPreviewFetch.Omit
            if (original.localReplyTarget() != target || !rowAllowed(original, floor)) {
                denyRow(source, version)
                return@withPermit ReplyPreviewFetch.Omit
            }
            val sourceRevision = rowRevision(source)
            val targetRevision = rowRevision(target)
            fun finish(title: String, text: String): suspend () -> ReplyPreviewFetch = {
                val proof = ReplyQuoteProof(token, source, target, sourceRevision, targetRevision, initial.sharedDenials)
                commit(version) {
                    if (!proofAllowed(proof)) ReplyPreviewFetch.Omit
                    else ReplyPreviewFetch.Found(TimelineReplyQuote(title.ifBlank { REPLY_TITLE_FALLBACK }, text, proof))
                }
            }
            // Original hydrates GetRepliedMessage. Exact GetMessage on the
            // validated same-chat id is intentionally narrower: no implicit
            // cross-chat reference may direct a new native fetch.
            val replied = try { request(GetMessage(chatId = chatId, messageId = target), version) }
            catch (e: TdException) {
                if (e.code == 404) {
                    denyRow(target, version)
                    return@withPermit ReplyPreviewFetch.Omit
                } else throw e
            }
            if (replied.chatId != chatId || replied.id != target) return@withPermit ReplyPreviewFetch.Omit
            if (!replied.replyEligible() || !rowAllowed(replied, floor)) {
                denyRow(target, version)
                return@withPermit ReplyPreviewFetch.Omit
            }

            val ref = original.replyTo as MessageReplyToMessage
            val formatted = replied.content.formattedReplyText()
            // Never disclose a spoiler's text through this secondary surface.
            if (formatted?.hasConcealedDisplayText() == true) {
                denyRow(target, version)
                return@withPermit ReplyPreviewFetch.Omit
            }
            val nativeQuote = ref.quote
            if (nativeQuote?.text?.hasConcealedDisplayText() == true) return@withPermit ReplyPreviewFetch.Omit
            val quoteText = nativeQuote?.text?.text?.takeIf { it.isNotBlank() }
            val text = if (quoteText != null) {
                val actual = formatted?.text ?: return@withPermit ReplyPreviewFetch.Omit
                val position = nativeQuote?.position ?: return@withPermit ReplyPreviewFetch.Omit
                // TDLib quote positions use UTF-16. Never expose a stale or
                // forged inline payload merely because the source carries it.
                if (position < 0 || position.toLong() + quoteText.length > actual.length ||
                    !actual.regionMatches(position, quoteText, 0, quoteText.length))
                    return@withPermit ReplyPreviewFetch.Omit
                bounded(quoteText, 180)
            } else bounded(replied.previewText(), 180).ifBlank { "Сообщение" }

            val title = when (val sender = replied.senderId) {
                is MessageSenderUser -> {
                    // Name only, from the exact sender of the revalidated row.
                    // No profile, avatar, phone or media grant.
                    val user = try { request(GetUser(userId = sender.userId), version) }
                    catch (e: CancellationException) { throw e }
                    catch (e: ReplyViewChanged) { throw e }
                    catch (_: Exception) { null }
                    if (user != null && user.id == sender.userId && user.haveAccess)
                        bounded(listOf(user.firstName, user.lastName).filter { it.isNotBlank() }.joinToString(" "), 128)
                    else ""
                }
                is MessageSenderChat -> if (sender.chatId == chat.id) bounded(chat.title, 128) else ""
                else -> ""
            }
            finish(title, text)()
        } catch (e: CancellationException) { throw e }
        catch (_: ReplyViewChanged) { if (current()) ReplyPreviewFetch.Retry else ReplyPreviewFetch.Omit }
        catch (_: Exception) { ReplyPreviewFetch.Omit }
    }
}
