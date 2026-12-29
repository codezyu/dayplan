package com.codezyu.band.alerts

import kotlinx.coroutines.channels.Channel

/** The same two slots as the phone. Only the current reminder and a separate manual test can
 * wait for Bluetooth. The buffer lives across links, never across devices or application restarts. */
internal class LocalReminders {
    class Entry(
        val slot:Int, val posted:Long, val expires:Long, val notice:BandNotice
    )
    private val pending=linkedMapOf<Int,Entry>()
    val ready=Channel<Unit>(Channel.CONFLATED)

    @Synchronized fun offer(entry:Entry) {
        pending[entry.slot]=entry
        ready.trySend(Unit)
    }

    @Synchronized fun cancel(slot:Int) { pending.remove(slot) }
    @Synchronized fun clear() { pending.clear() }
    @Synchronized fun signal() { if(pending.isNotEmpty()) ready.trySend(Unit) }

    @Synchronized fun next(now:Long,visible:(Entry)->Boolean):Entry? {
        val iterator=pending.values.iterator()
        while(iterator.hasNext()){
            val entry=iterator.next()
            if(now<entry.expires && visible(entry)) return entry
            iterator.remove()
        }
        return null
    }

    /** A new notification can take the same slot while the previous write is in progress. */
    @Synchronized fun finish(entry:Entry) {
        if(pending[entry.slot]===entry) pending.remove(entry.slot)
        signal()
    }
}
