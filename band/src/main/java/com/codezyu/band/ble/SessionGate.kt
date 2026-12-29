package com.codezyu.band.ble

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** One owner for the long-lived connection, one exchange at a time on the wire.
 * A session opened by pairing, sync or a queued edit can be adopted without reconnecting.
 */
internal class SessionGate<T:Any>(
    private val reusable:suspend (T)->Boolean={true},
    private val close:suspend (T)->Unit
) {
    private val io=Mutex()
    private val owner=Mutex()
    private val current=MutableStateFlow<T?>(null)

    inner class Exchange internal constructor() {
        val live get()=current.value
        suspend fun acquire(open:suspend ()->T):T {
            live?.let { if(reusable(it)) return it else drop() }
            return open().also { current.value=it }
        }
        suspend fun discard() = drop()
    }

    private suspend fun drop() {
        val session=current.value ?: return
        current.value=null
        withContext(NonCancellable) { close(session) }
    }

    suspend fun <R> access(keep:()->Boolean,block:suspend Exchange.()->R):R=io.withLock {
        try { Exchange().block() }
        finally { if(!keep()) drop() }
    }

    suspend fun <R> onSession(session:T,block:suspend T.()->R):R?=io.withLock {
        when {
            current.value!==session -> null
            !reusable(session) -> { drop(); null }
            else -> session.block()
        }
    }

    /** An explicit request can reconnect while the owner is waiting. Adopt that link immediately.
     * Only the connection is restored. The preceding operation is never replayed here.
     */
    suspend fun maintain(enabled:()->Boolean,open:suspend ()->T,waiting:()->Unit,
                         connected:suspend (T)->Unit) {
        owner.withLock {
            var pause=3000L
            try {
                while(currentCoroutineContext().isActive && enabled()){
                    var owned:T?=null
                    try {
                        val session=io.withLock { Exchange().acquire(open) }
                        owned=session
                        pause=3000L
                        connected(session)
                    } catch(e:CancellationException){ throw e }
                    catch(_:Exception){ /* Link failure. Release it before the next attempt. */ }
                    // An interrupted upload may already have released this link and opened another.
                    finally { withContext(NonCancellable){ io.withLock { if(current.value===owned) drop() } } }
                    if(!enabled()) break
                    waiting()
                    withTimeoutOrNull(pause){ current.first { it!=null } }
                    pause=minOf(60000L,pause*2)
                }
            } finally {
                // A manual connection may have arrived just as the service was stopped.
                withContext(NonCancellable){ io.withLock { drop() } }
            }
        }
    }
}
