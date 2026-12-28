package com.beykus.beygram.kmp.profiles

import io.xbot.tdlib.api.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout

/** Positive GetMe owner plus the exact authorization window. Never a chat id. */
internal data class SelfProfileEditIdentity(val owner: Long,val epoch: Long,val probe: Long)

internal data class SelfProfileNameSnapshot(
    val firstName: String,
    val lastName: String,
    val username: String,
    val phone: String,
    // A failed full-info request is unknown, not an empty bio we can overwrite.
    val bio: String?,
    val bioLimit: Int = 70,
) {
    val title get() = listOf(firstName,lastName).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "BeyGram" }
}
internal enum class SelfProfileNameResult { Accepted, Unchanged, Invalid, ChangedExternally, Unconfirmed, Retired }

internal fun validSelfProfileName(first: String,last: String): Boolean =
    first.trim().isNotEmpty() && first.length <= 64 && last.length <= 64

/** Telegram counts Unicode code points, not UTF-16 units (emoji count once).
 * Reject malformed UTF-16 rather than silently sending replacement characters. */
internal fun selfProfileBioCount(value: String): Int {
    var count = 0
    var i = 0
    while (i < value.length) {
        val high = value[i] in '\uD800'..'\uDBFF'
        i += if (high && i + 1 < value.length && value[i + 1] in '\uDC00'..'\uDFFF') 2 else 1
        count++
    }
    return count
}

internal fun validSelfProfileBio(value: String, limit: Int): Boolean {
    if (limit !in 1..4096 || value.length > limit * 2 || selfProfileBioCount(value) > limit) return false
    var i = 0
    while (i < value.length) {
        val ch = value[i++]
        if (ch in '\uD800'..'\uDBFF') {
            if (i >= value.length || value[i++] !in '\uDC00'..'\uDFFF') return false
        } else if (ch in '\uDC00'..'\uDFFF') return false
    }
    return true
}

/** One captured native client, owner, epoch and probe; no dynamic TdClient retarget.
 * Original TdProfiles.edit validates a mandatory first name, trims both names
 * and sends SetName/SetBio only for changed fields. Each explicit editor
 * dispatches one field mutation; username remains read-only.
 */
internal class SelfProfileNameSession(
    val identity: SelfProfileEditIdentity,
    private val current: () -> Boolean,
    private val mutationLock: Mutex,
    private val dispatch: suspend (TdFunction<out TdObject>, () -> Boolean) -> TdObject,
) {
    fun isCurrent() = current()

    private suspend fun me(canDispatch: () -> Boolean): User {
        val user = dispatch(GetMe,canDispatch) as User
        check(current() && canDispatch() && user.id == identity.owner && user.type is UserTypeRegular)
        return user
    }

    private suspend fun bioLimit(canDispatch: () -> Boolean): Int = try {
        withTimeout(5_000) {
            (dispatch(GetOption(name="bio_length_max"),canDispatch) as? OptionValueInteger)
                ?.value?.coerceIn(1L,4096L)?.toInt() ?: 70
        }
    } catch (_: TimeoutCancellationException) { 70 }
      catch (e: CancellationException) { throw e }
      catch (_: Exception) { 70 }

    /** Read actual self fields; no shared-media requests or additional photo download grants. */
    suspend fun load(): SelfProfileNameSnapshot? {
        if (!current()) return null
        return try {
            val baseline = withTimeout(15_000) {
                val user = me { true }
                val full = try {
                    // Bound independently so a missing full-info result
                    // doesn't remove the usable name editor or allow a blind bio edit.
                    withTimeout(5_000) { dispatch(GetUserFullInfo(userId=user.id)) { true } as UserFullInfo }
                } catch (_: TimeoutCancellationException) { null }
                  catch (e: CancellationException) { throw e }
                  catch (_: Exception) { null }
                check(current())
                SelfProfileNameSnapshot(user.firstName,user.lastName,
                    user.usernames?.activeUsernames.orEmpty().firstOrNull { it.isNotBlank() }.orEmpty(),
                    user.phoneNumber.takeIf { user.haveAccess }.orEmpty(),full?.bio?.text)
            }
            // Optional option lookup must not consume the old GetMe/full-info
            // deadline and erase an already verified profile. This phase is
            // separately bounded to 5s and keeps the original fallback (70).
            val limit = if (baseline.bio != null) bioLimit { true } else baseline.bioLimit
            check(current())
            baseline.copy(bioLimit=limit)
        } catch (_: TimeoutCancellationException) { null }
          catch (e: CancellationException) { throw e }
          catch (_: Exception) { null }
    }

    suspend fun saveName(
        baseline: SelfProfileNameSnapshot, first: String,last: String, canDispatch: () -> Boolean,
    ): SelfProfileNameResult = mutationLock.withLock {
        if (!current() || !canDispatch()) return@withLock SelfProfileNameResult.Retired
        if (!validSelfProfileName(first,last)) return@withLock SelfProfileNameResult.Invalid
        val normalizedFirst = first.trim()
        val normalizedLast = last.trim()
        if (normalizedFirst == baseline.firstName && normalizedLast == baseline.lastName)
            return@withLock SelfProfileNameResult.Unchanged

        try {
            withTimeout(20_000) {
                // Refuse to overwrite a name changed elsewhere since the edit
                // form appeared. Validate the actual self identity again before
                // the one native request; dispatch repeats the owner/UI guard
                // at the exact TDLib send boundary under identityLock.
                val fresh = me(canDispatch)
                if (fresh.firstName != baseline.firstName || fresh.lastName != baseline.lastName)
                    return@withTimeout SelfProfileNameResult.ChangedExternally
                check(dispatch(SetName(firstName=normalizedFirst,lastName=normalizedLast),canDispatch) is Ok)
                SelfProfileNameResult.Accepted
            }
        } catch (_: TimeoutCancellationException) {
            if (current() && canDispatch()) SelfProfileNameResult.Unconfirmed else SelfProfileNameResult.Retired
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) {
            if (current() && canDispatch()) SelfProfileNameResult.Unconfirmed else SelfProfileNameResult.Retired
        }
    }

    /** One explicit bio write. Never normalize whitespace, invent a baseline
     * on full-info failure, or retry a mutation after an uncertain response. */
    suspend fun saveBio(
        baseline: SelfProfileNameSnapshot, bio: String, canDispatch: () -> Boolean,
    ): SelfProfileNameResult = mutationLock.withLock {
        if (!current() || !canDispatch()) return@withLock SelfProfileNameResult.Retired
        val existing = baseline.bio ?: return@withLock SelfProfileNameResult.Invalid
        if (!validSelfProfileBio(bio,baseline.bioLimit)) return@withLock SelfProfileNameResult.Invalid
        if (bio == existing) return@withLock SelfProfileNameResult.Unchanged

        try {
            withTimeout(20_000) {
                val limit = bioLimit(canDispatch)
                if (!validSelfProfileBio(bio,limit)) return@withTimeout SelfProfileNameResult.Invalid
                val user = me(canDispatch)
                val full = dispatch(GetUserFullInfo(userId=user.id),canDispatch) as UserFullInfo
                check(current() && canDispatch())
                if (checkNotNull(full.bio).text != existing)
                    return@withTimeout SelfProfileNameResult.ChangedExternally
                check(dispatch(SetBio(bio=bio),canDispatch) is Ok)
                SelfProfileNameResult.Accepted
            }
        } catch (_: TimeoutCancellationException) {
            if (current() && canDispatch()) SelfProfileNameResult.Unconfirmed else SelfProfileNameResult.Retired
        } catch (e: CancellationException) { throw e }
          catch (_: Exception) {
            if (current() && canDispatch()) SelfProfileNameResult.Unconfirmed else SelfProfileNameResult.Retired
        }
    }
}
