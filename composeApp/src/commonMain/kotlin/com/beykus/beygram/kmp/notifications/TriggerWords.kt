package com.beykus.beygram.kmp.notifications

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.*

internal enum class TriggerLiteralMode { WholeWord, Contains }
internal data class TriggerRule(val pattern: String,val mode: TriggerLiteralMode,val ignoreCase: Boolean = true,val enabled: Boolean = true)
internal data class TriggerIdentity(val account: Long,val epoch: Long,val probe: Long)
internal data class TriggerMessageKey(val chat: Long,val message: Long)
internal data class TriggerAlert(
    val identity: TriggerIdentity,
    val key: TriggerMessageKey,
    val date: Long,
    val privacyRevision: Long,
    val settingsRevision: Long,
    val ruleRevision: Long,
    val muteUntil: Long,
    val muteUntilMonoMs: Long,
    val generation: Long,
)
internal data class TriggerWordsState(
    val identity: TriggerIdentity? = null,
    val rules: List<TriggerRule> = emptyList(),
    val pending: List<TriggerAlert> = emptyList(),
    val recent: List<TriggerAlert> = emptyList(),
    val revision: Long = 0,
    val storageReady: Boolean = false,
)

internal interface TriggerDisk {
    fun read(account: Long): String?
    fun write(account: Long, value: String)
}

internal expect val triggerWordsSupported: Boolean
internal expect fun platformTriggerDisk(databaseDirectory: String): TriggerDisk
internal expect fun foldTriggerText(text: String, ignoreCase: Boolean): String
internal expect fun containsTriggerWord(text: String, pattern: String): Boolean

internal const val TRIGGER_MAX_RULES = 50
internal const val TRIGGER_MAX_PATTERN = 120
internal const val TRIGGER_MAX_AGE_SECONDS = 600L
internal const val TRIGGER_MAX_DISK_BYTES = 64 * 1024
internal const val TRIGGER_MAX_SEEN = 200
private const val MAX_ALERTS = 10

internal fun triggerRuleValid(rule: TriggerRule): Boolean =
    rule.pattern.trim().length in 1..TRIGGER_MAX_PATTERN &&
        foldTriggerText(rule.pattern,rule.ignoreCase).isNotBlank()

internal fun matchesTrigger(rule: TriggerRule, message: String): Boolean {
    if (!rule.enabled || !triggerRuleValid(rule)) return false
    val text = foldTriggerText(message,rule.ignoreCase)
    val pattern = foldTriggerText(rule.pattern,rule.ignoreCase)
    return when (rule.mode) {
        TriggerLiteralMode.Contains -> text.contains(pattern)
        TriggerLiteralMode.WholeWord -> containsTriggerWord(text,pattern)
    }
}

internal fun recentTrigger(date: Long, now: Long): Boolean =
    date > 0L && now >= date && now - date <= TRIGGER_MAX_AGE_SECONDS

private data class SeenTrigger(val key: TriggerMessageKey,val observedAt: Long)
private data class TriggerRecord(val rules: List<TriggerRule>,val seen: List<SeenTrigger>)

private fun encodeRecord(record: TriggerRecord): String = buildJsonObject {
    put("version",2)
    put("rules",buildJsonArray {
        record.rules.forEach { rule -> add(buildJsonObject {
            put("pattern",rule.pattern); put("mode",rule.mode.name)
            put("ignoreCase",rule.ignoreCase); put("enabled",rule.enabled)
        }) }
    })
    put("seen",buildJsonArray {
        record.seen.forEach { item -> add(buildJsonObject {
            put("chat",item.key.chat); put("message",item.key.message); put("observedAt",item.observedAt)
        }) }
    })
}.toString()

private fun decodeRecord(raw: String?): TriggerRecord {
    if (raw == null) return TriggerRecord(emptyList(),emptyList())
    require(raw.encodeToByteArray().size <= TRIGGER_MAX_DISK_BYTES)
    val json = Json.parseToJsonElement(raw).jsonObject
    require(json["version"]?.jsonPrimitive?.intOrNull == 2)
    val rules = json.getValue("rules").jsonArray.take(TRIGGER_MAX_RULES).map { item ->
        val obj = item.jsonObject
        TriggerRule(
            obj.getValue("pattern").jsonPrimitive.content,
            TriggerLiteralMode.valueOf(obj.getValue("mode").jsonPrimitive.content),
            obj.getValue("ignoreCase").jsonPrimitive.boolean,
            obj.getValue("enabled").jsonPrimitive.boolean,
        ).also { require(triggerRuleValid(it)) }
    }
    val rawSeen = json.getValue("seen").jsonArray
    require(rawSeen.size <= TRIGGER_MAX_SEEN)
    val seen = rawSeen.map { item ->
        val obj = item.jsonObject
        val key = TriggerMessageKey(obj.getValue("chat").jsonPrimitive.long,obj.getValue("message").jsonPrimitive.long)
            .also { require(it.chat != 0L && it.message > 0L) }
        SeenTrigger(key,obj.getValue("observedAt").jsonPrimitive.long.also { require(it > 0L) })
    }
    require(seen.map { it.key }.distinct().size == seen.size)
    return TriggerRecord(rules,seen)
}

/** Local, account-bound literal rules. No message content or matched text is retained on disk.
 * A failed dedup write fails closed instead of ringing repeatedly after restart.
 */
internal class TriggerWordsSession(
    private val disk: TriggerDisk,
    private val identityNow: () -> TriggerIdentity?,
    private val nowSeconds: () -> Long,
    private val supported: Boolean = triggerWordsSupported,
) {
    private val lock = Mutex()
    private var record = TriggerRecord(emptyList(),emptyList())
    private var loadedAccount: Long? = null
    private val _state = MutableStateFlow(TriggerWordsState())
    val state = _state.asStateFlow()

    fun currentIdentity(): TriggerIdentity? = if (supported) identityNow() else null

    suspend fun refreshIdentity() = lock.withLock {
        val owner = currentIdentity()
        if (owner == null) {
            _state.value = TriggerWordsState(revision = _state.value.revision + 1)
            loadedAccount = null
            record = TriggerRecord(emptyList(),emptyList())
            return@withLock
        }
        if (_state.value.identity == owner && _state.value.storageReady) return@withLock
        val stored = if (loadedAccount == owner.account) record else
            runCatching { decodeRecord(disk.read(owner.account)) }.getOrNull()
        if (currentIdentity() != owner) return@withLock
        if (stored == null) {
            loadedAccount = null
            record = TriggerRecord(emptyList(),emptyList())
            _state.value = TriggerWordsState(identity = owner,revision = _state.value.revision+1)
        } else {
            loadedAccount = owner.account
            record = stored
            _state.value = TriggerWordsState(owner,stored.rules,revision = _state.value.revision+1,storageReady = true)
        }
    }

    /** Caller passes the exact settings snapshot; stale editors cannot modify a replacement account. */
    suspend fun replaceRules(owner: TriggerIdentity, expectedRevision: Long, rules: List<TriggerRule>): Boolean = lock.withLock {
        val current = _state.value
        if (currentIdentity() != owner || current.identity != owner || !current.storageReady ||
            current.revision != expectedRevision || rules.size > TRIGGER_MAX_RULES) return@withLock false
        val normalized = rules.map { it.copy(pattern = it.pattern.trim()) }
        if (normalized.any { !triggerRuleValid(it) }) return@withLock false
        val next = record.copy(rules = normalized)
        if (!save(owner,next)) return@withLock false
        if (currentIdentity() != owner) return@withLock false
        _state.value = current.copy(rules = normalized,pending = emptyList(),recent = emptyList(),revision = current.revision+1)
        true
    }

    fun matchRevision(owner: TriggerIdentity, text: String): Long? {
        val snapshot = _state.value
        if (currentIdentity() != owner || snapshot.identity != owner || !snapshot.storageReady ||
            text.isBlank() || text.length > 16_384) return null
        val folded = mutableMapOf<Boolean,String>()
        return snapshot.revision.takeIf { snapshot.rules.any { rule ->
            if (!rule.enabled) false else {
                val pattern = foldTriggerText(rule.pattern,rule.ignoreCase)
                val variant = folded.getOrPut(rule.ignoreCase) { foldTriggerText(text,rule.ignoreCase) }
                pattern.isNotEmpty() && when (rule.mode) {
                    TriggerLiteralMode.Contains -> variant.contains(pattern)
                    TriggerLiteralMode.WholeWord -> containsTriggerWord(variant,pattern)
                }
            }
        } }
    }

    suspend fun offer(alert: TriggerAlert, ruleRevision: Long, stillEligible: () -> Boolean): Boolean = lock.withLock {
        val current = _state.value
        if (currentIdentity() != alert.identity || current.identity != alert.identity || !current.storageReady ||
            current.revision != ruleRevision || alert.ruleRevision != ruleRevision || !stillEligible()) return@withLock false
        val now = nowSeconds()
        if (!recentTrigger(alert.date,now) || now >= alert.muteUntil) return@withLock false
        // Never evict a still-live id to admit a different match. A clock rollback
        // keeps future observations live (fail closed) until normal time resumes.
        val seen = record.seen.filter { now < it.observedAt || now-it.observedAt <= TRIGGER_MAX_AGE_SECONDS }
        if (seen.any { it.key == alert.key } || seen.size >= TRIGGER_MAX_SEEN) return@withLock false
        val next = record.copy(seen = seen + SeenTrigger(alert.key,now))
        if (!save(alert.identity,next)) return@withLock false
        if (currentIdentity() != alert.identity || !stillEligible() || nowSeconds() >= alert.muteUntil) return@withLock false
        _state.value = current.copy(
            pending = (current.pending + alert).takeLast(MAX_ALERTS),
            recent = (listOf(alert) + current.recent).take(MAX_ALERTS),
        )
        true
    }

    /** At most once: suppressed notifications are consumed too; never replay historical alerts on toggles.
     * A host may defer a claim until its live binding is available. The guard must be
     * non-suspending and lock-free; recheck it under the session lock before draining.
     */
    suspend fun takePending(owner: TriggerIdentity, canClaim: () -> Boolean = { true }): List<TriggerAlert> = lock.withLock {
        val current = _state.value
        if (currentIdentity() != owner || current.identity != owner || !canClaim()) return@withLock emptyList()
        _state.value = current.copy(pending = emptyList())
        current.pending
    }

    private fun save(owner: TriggerIdentity,next: TriggerRecord): Boolean {
        if (currentIdentity() != owner || loadedAccount != owner.account) return false
        val success = runCatching {
            val encoded = encodeRecord(next)
            disk.write(owner.account,encoded)
            // AtomicFile.finishWrite may silently fail its rename/sync. Verify the
            // actual persisted bytes before treating a rule or dedup write as successful.
            // This does not claim power-loss durability.
            disk.read(owner.account) == encoded
        }.getOrDefault(false)
        if (success) record = next
        return success
    }
}

internal fun mayDeliverTrigger(
    alert: TriggerAlert,
    preferences: NotificationPreferences,
    presentation: NotificationPresentation,
    authorized: Boolean,
    stillAllowed: () -> Boolean,
): Boolean = authorized && preferences.enabled &&
    (presentation.foreground || preferences.background) &&
    !(presentation.foreground && alert.key.chat in presentation.openedChats) && stillAllowed()
