package com.beykus.beygram.kmp.accounts

import io.xbot.tdlib.TdLib
import kotlinx.coroutines.CompletableDeferred
import kotlinx.serialization.json.*
import kotlin.time.Duration

/**
 * One wrapper/receiver for a serial Desktop account runtime. All client-id-bound
 * native send and create calls are synchronous enqueue operations protected by
 * the same JVM monitor as retirement. No response/network await holds it.
 * tdlib-kmp-client alpha05 synthesizes Closed on receive failure, so only a real
 * native JSON update releases the lease. A transport failure poisons the runtime.
 */
internal class SerialAccountTdLib(private val delegate: TdLib) : TdLib by delegate, SerialAccountNative {
    private sealed interface Lease {
        data object Idle : Lease
        data class Active(val clientId: Int) : Lease
        data class Retiring(val ticket: Retirement) : Lease
        data object Failed : Lease
    }
    private val gate = Any()
    private var lease: Lease = Lease.Idle
    // TdReceiver generates positive Long extras. Negative ids belong exclusively
    // to this wrapper's native cleanup acknowledgments, never to old callbacks.
    private var nextCleanupExtra = -1L
    override val nativeReleased: Boolean get() = synchronized(gate) { lease == Lease.Idle }

    override fun createClientId(): Int = synchronized(gate) {
        check(lease == Lease.Idle) { "Previous native account is not released" }
        try {
            val id = delegate.createClientId()
            check(id > 0)
            lease = Lease.Active(id)
            id
        } catch (e: Throwable) {
            failLocked()
            throw e
        }
    }

    override fun send(clientId: Int, request: String) = synchronized(gate) {
        // This is the final send boundary, not a check before a suspending wrapper
        // call. Even a retained callback issuing its own Close/LogOut is refused.
        check((lease as? Lease.Active)?.clientId == clientId) { "Native account is retired" }
        try {
            delegate.send(clientId, request)
        } catch (e: Throwable) {
            failLocked()
            throw e
        }
    }

    override fun beginRetirement(clientId: Int, logout: Boolean): AccountRetirement = synchronized(gate) {
        check((lease as? Lease.Active)?.clientId == clientId) { "Native account is not active" }
        check(nextCleanupExtra > Long.MIN_VALUE)
        val ticket = Retirement(clientId, logout, nextCleanupExtra--)
        lease = Lease.Retiring(ticket)
        ticket
    }

    private inner class Retirement(val clientId: Int, val logout: Boolean, val extra: Long) : AccountRetirement {
        val acknowledged = CompletableDeferred<Boolean>()
        val closed = CompletableDeferred<Unit>()
        var started = false // guarded by gate

        override suspend fun closeAndAwait() {
            try {
                synchronized(gate) {
                    check((lease as? Lease.Retiring)?.ticket === this && !started)
                    started = true
                    if (logout) {
                        // A spontaneous Closed cannot prove a logout which was never sent.
                        check(!closed.isCompleted)
                        delegate.send(clientId, buildJsonObject {
                            put("@type", "logOut")
                            put("@extra", extra)
                        }.toString())
                    } else if (!closed.isCompleted) {
                        delegate.send(clientId, """{"@type":"close"}""")
                    }
                }
                // Do not dispatch Close over an in-flight LogOut; confirm both
                // the dedicated request's actual Ok response and actual Closed.
                if (logout) check(acknowledged.await()) { "Native logout rejected" }
                closed.await()
                synchronized(gate) {
                    check((lease as? Lease.Retiring)?.ticket === this)
                    lease = Lease.Idle
                }
            } catch (e: Throwable) {
                synchronized(gate) {
                    if ((lease as? Lease.Retiring)?.ticket === this) failLocked()
                }
                throw e
            }
        }
    }

    // Call only under gate. Wake an in-flight retirement on actual transport failure.
    private fun failLocked() {
        (lease as? Lease.Retiring)?.ticket?.let { ticket ->
            val failure = IllegalStateException("Native account release not confirmed")
            ticket.acknowledged.completeExceptionally(failure)
            ticket.closed.completeExceptionally(failure)
        }
        lease = Lease.Failed
    }

    override suspend fun receive(timeout: Duration) = try {
        delegate.receive(timeout).also { raw ->
            if (raw != null) {
                val cleanupExtra = synchronized(gate) { (lease as? Lease.Retiring)?.ticket?.extra }
                // Avoid reparsing the ordinary high-volume native update stream.
                if (raw.contains("authorizationStateClosed") || (cleanupExtra != null &&
                        raw.contains(cleanupExtra.toString()) && raw.contains("\"@extra\""))) {
                    val obj = runCatching { Json.parseToJsonElement(raw).jsonObject }.getOrNull()
                    if (obj != null) synchronized(gate) {
                        val clientId = (obj["@client_id"] as? JsonPrimitive)?.intOrNull
                        val kind = (obj["@type"] as? JsonPrimitive)?.content
                        val extra = (obj["@extra"] as? JsonPrimitive)?.longOrNull
                        val closed = kind == "updateAuthorizationState" && obj["@extra"] == null &&
                            ((obj["authorization_state"] as? JsonObject)?.get("@type") as? JsonPrimitive)?.content == "authorizationStateClosed"
                        when (val current = lease) {
                            is Lease.Active -> if (closed && current.clientId == clientId) lease = Lease.Idle
                            is Lease.Retiring -> if (current.ticket.clientId == clientId) {
                                val ticket = current.ticket
                                if (closed) ticket.closed.complete(Unit)
                                if (ticket.logout && ticket.started && extra == ticket.extra &&
                                    (kind == "ok" || kind == "error"))
                                    ticket.acknowledged.complete(kind == "ok")
                            }
                            else -> Unit
                        }
                        Unit
                    }
                }
            }
        }
    } catch (e: Throwable) {
        synchronized(gate) { failLocked() }
        throw e
    }
}
