package com.xrero.office.files

/**
 * The request that waits behind the account wall (port of iOS DocumentOpener.walled / accountReady).
 *
 * A request is delivered only when the gate is open (signed in) AND a sink is attached (the Home screen that opens
 * editors is up). Until then it is held; a newer request replaces the held one (iOS: "one request per window, the
 * newest wins"). Delivery happens outside the lock, at most once per request. Pure Kotlin: unit-tested on the JVM.
 */
class OpenQueue<T : Any>(private val gateOpen: () -> Boolean) {
    private val lock = Any()
    private var pending: T? = null
    private var sink: ((T) -> Unit)? = null

    /** What waits now (null when nothing does). */
    val held: T? get() = synchronized(lock) { pending }

    /** A new request: delivered at once when possible, else held (replacing an older held one). */
    fun submit(request: T) {
        synchronized(lock) { pending = request }
        drain()
    }

    /** The gate may have opened (sign-in): the held request goes now. */
    fun gateChanged() = drain()

    fun attach(s: (T) -> Unit) {
        synchronized(lock) { sink = s }
        drain()
    }

    fun detach(s: (T) -> Unit) {
        synchronized(lock) { if (sink === s) sink = null }
    }

    /** Drops the held request (e.g. the user signed out and back in as someone else: nothing old opens). */
    fun clear(): T? = synchronized(lock) { pending.also { pending = null } }

    private fun drain() {
        val (s, r) = synchronized(lock) {
            val s = sink ?: return
            val r = pending ?: return
            if (!gateOpen()) return
            pending = null
            s to r
        }
        s(r)
    }
}
