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
) {
    val title get() = listOf(firstName,lastName).filter { it.isNotBlank() }.joinToString(" ").ifBlank { "BeyGram" }
}
internal enum class SelfProfileNameResult { Accepted, Unchanged, Invalid, ChangedExternally, Unconfirmed, Retired }

internal fun validSelfProfileName(first: String,last: String): Boolean =
    first.trim().isNotEmpty() && first.length <= 64 && last.length <= 64

/** One captured native client, owner, epoch and probe; no dynamic TdClient retarget.
 * Original TdProfiles.edit validates a mandatory first name, trims both names
 * and sends SetName only if changed. This slice intentionally changes ONLY
 * names (one native mutation). Bio/username remain read-only.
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

    /** Read actual self fields; no shared-media requests or additional photo download grants. */
    suspend fun load(): SelfProfileNameSnapshot? {
        if (!current()) return null
        return try {
            withTimeout(15_000) {
                val user = me { true }
                val full = try {
                    // Optional bio is read-only. Bound independently so a missing
                    // full-info result doesn't remove the usable name editor.
                    withTimeout(5_000) { dispatch(GetUserFullInfo(userId=user.id)) { true } as UserFullInfo }
                } catch (_: TimeoutCancellationException) { null }
                  catch (e: CancellationException) { throw e }
                  catch (_: Exception) { null }
                check(current())
                SelfProfileNameSnapshot(user.firstName,user.lastName,
                    user.usernames?.activeUsernames.orEmpty().firstOrNull { it.isNotBlank() }.orEmpty(),
                    user.phoneNumber.takeIf { user.haveAccess }.orEmpty(),full?.let { it.bio?.text.orEmpty() })
            }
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
}
