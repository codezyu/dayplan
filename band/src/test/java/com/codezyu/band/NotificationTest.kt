package com.codezyu.band

import com.codezyu.band.alerts.*
import com.codezyu.band.ble.SessionGate
import com.codezyu.band.wire.HuaweiPacket
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class NotificationTest {
    @Test fun anExpiredLinkIsReplacedBeforeAnyUserOperation()=runBlocking {
        val events=mutableListOf<String>()
        val gate=SessionGate<String>(reusable={ it!="old" }) { events+="close $it" }
        gate.access({true}) { acquire { "old" } }
        gate.access({true}) {
            val fresh=acquire { events+="connect"; "new" }
            events+="use $fresh"
        }
        assertNull(gate.onSession("old") { events+="sent twice"; true })
        assertEquals(listOf("close old","connect","use new"),events)
    }
    private val messages="demo.messages"
    private val allowed=ForwardingOptions(enabled=true,packages=setOf(messages))
    private val details=allowed.copy(showContent=true)

    @Test fun onlyCurrentVisibleUnexpiredRemindersSurviveABriefDisconnect() {
        val queue=LocalReminders()
        fun item(label:String,slot:Int=1)=LocalReminders.Entry(slot,100,300,BandNotice("local","日序",label,""))
        val first=item("起身")
        val latest=item("暂停播放")
        val test=item("测试",2)
        queue.offer(first)
        assertSame(first,queue.next(130){true})
        // An update while waiting for the BLE write cannot be removed by its predecessor.
        queue.offer(latest)
        queue.finish(first)
        queue.offer(test)
        assertSame(latest,queue.next(180){true})
        queue.finish(latest)
        assertSame(test,queue.next(200){true})
        queue.finish(test)
        assertNull(queue.next(201){true})
        queue.offer(first)
        assertNull(queue.next(300){true})
        queue.offer(latest)
        assertNull(queue.next(200){false})
        queue.offer(latest)
        queue.cancel(1)
        assertNull(queue.next(220){true})
        queue.offer(test)
        queue.clear()
        assertNull(queue.next(220){true})
    }

    @Test fun defaultAndUnselectedApplicationsNeverReadText() {
        assertFalse(ForwardingOptions().enabled)
        assertFalse(ForwardingOptions().showContent)
        assertNull(ForwardingOptions().capture(messages,"应用"){error("must not read")})
        assertNull(details.capture("other","应用"){error("must not read")})
    }

    @Test fun hiddenNotificationExcludesBothTitleAndBody() {
        val notice=allowed.capture(messages,"测试应用"){error("private extras were read")}!!
        val packet=notice.asPacket(HuaweiPacket.ParamsProvider(),3,160,false,false)
        assertEquals(2,packet.serviceId.toInt())
        assertEquals(1,packet.commandId.toInt())
        assertEquals(messages,packet.tlv.getString(0x11))
        val fields=packet.tlv.getObject(0x84).getObject(0x8c).getObjects(0x8d)
        assertEquals("测试应用",fields[0].getString(0x10))
        assertFalse(fields[1].contains(0x10))
        assertEquals("收到新通知",fields[2].getString(0x10))
    }

    @Test fun changesToPrivacyAreAppliedAgainAtDelivery() {
        val notice=details.capture(messages,"应用"){"私密标题" to "私密正文"}!!
        assertEquals("私密正文",notice.forDelivery(details)?.text)
        assertEquals("",notice.forDelivery(allowed)?.text)
        assertEquals("",notice.forDelivery(allowed)?.title)
        assertNull(notice.forDelivery(ForwardingOptions()))
        assertNull(notice.forDelivery(details.copy(packages=emptySet())))
        val hidden=allowed.capture(messages,"应用"){error("must not read")}!!
        assertEquals("",hidden.forDelivery(details)?.text)
    }

    @Test fun chineseAndEmojiRespectTheByteBudget(){
        val params=HuaweiPacket.ParamsProvider().apply {secretKey=ByteArray(16){it.toByte()}}
        val packet=details.capture(messages,"应用"){"同事" to "会😀议"}!!
            .asPacket(params,7,7,true,true)
        val fields=packet.tlv.getObject(0x84).getObject(0x8c).getObjects(0x8d)
        assertEquals("同事",fields.first().getString(0x10))
        assertEquals("会😀",fields.last().getString(0x10))
        assertEquals("会","会😀议".fitUtf8(6))
        assertEquals(0x7f,packet.tlv.getAsInteger(2))
        assertTrue(packet.serialize().isNotEmpty())
    }

    @Test fun linkAndNotificationDefaultsAreIndependent() {
        val first=ConnectionState()
        assertTrue(first.maintain)
        assertFalse(first.wantsNotices)
        val onDemand=first.copy(keepConnected=false)
        assertFalse(onDemand.maintain)
        assertFalse(onDemand.copy(access=true).maintain)
        assertFalse(onDemand.copy(options=allowed).maintain)
        val active=onDemand.copy(access=true,options=allowed)
        assertTrue(active.maintain)
        assertTrue(active.wantsNotices)
        assertFalse(active.copy(options=allowed.copy(packages=emptySet())).maintain)
        assertTrue(active.copy(keepConnected=true,access=false).maintain)
    }

    @Test fun internalReminderUsesTheSameQueueButNeedsNoListenerAccess(){
        val active=ConnectionState(localReminders=true,keepConnected=false)
        val own=BandNotice("com.codezyu.dayplan","日序","看看远处","日序提醒")
        assertTrue(active.maintain)
        assertTrue(active.wantsNotices)
        assertSame(own,active.eligible(own,own.source))
        assertEquals("",active.copy(localBody=false).eligible(own,own.source)!!.text)
        assertNull(active.eligible(own.copy(source="other"),own.source))
        assertNull(active.copy(localReminders=false).eligible(own,own.source))
    }

    @Test fun pairingHandsOffTheOpenLinkToSettingsAndNotifications()=runBlocking {
        val log=mutableListOf<String>()
        val gate=SessionGate<String> { log.add("close $it") }
        val ready=CompletableDeferred<Unit>()
        val close=CompletableDeferred<Unit>()
        var enabled=true
        withTimeout(5000){
            gate.access({enabled}) { acquire { log.add("pair"); "same" } }
            val owner=launch {
                gate.maintain({enabled},{error("unnecessary handshake")},{}) {
                    assertEquals("same",it)
                    ready.complete(Unit)
                    close.await()
                }
            }
            ready.await()
            val started=CompletableDeferred<Unit>()
            val finish=CompletableDeferred<Unit>()
            val settings=launch {
                gate.access({enabled}) {
                    val link=acquire {error("reconnected")}
                    assertEquals("same",link)
                    log.add("write"); started.complete(Unit); finish.await(); log.add("ack")
                }
            }
            started.await()
            val notification=launch(start=CoroutineStart.UNDISPATCHED) {
                gate.onSession("same") { log.add("notify") }
            }
            close.complete(Unit)
            yield()
            assertEquals(listOf("pair","write"),log)
            finish.complete(Unit)
            joinAll(settings,notification)
            enabled=false
            owner.cancelAndJoin()
            assertEquals(listOf("pair","write","ack","notify","close same"),log)
            gate.access({false}) { assertNull(live) }
        }
    }

    @Test fun discardingAStalledUploadDoesNotCloseTheReplacementConnection()=runBlocking {
        val closed=mutableListOf<String>()
        val gate=SessionGate<String> { closed.add(it) }
        var enabled=true
        var connections=0
        withTimeout(2500) {
            gate.maintain({enabled},{"original"},{}) { session->
                if(++connections==1) {
                    gate.access({true}) {
                        assertEquals(session,live)
                        discard()
                        assertNull(live)
                        acquire { "replacement" }
                    }
                } else {
                    assertEquals("replacement",session)
                    enabled=false
                }
            }
        }
        assertEquals(listOf("original","replacement"),closed)
    }

    @Test fun radioLossReconnectsWithoutReplayingThePreviousAction()=runBlocking {
        val log=mutableListOf<String>()
        val gate=SessionGate<String> { log.add("close $it") }
        var attempt=0
        var enabled=true
        withTimeout(10000) {
            gate.maintain({enabled},{ "link-${++attempt}" },{log.add("retry")}) { session->
                log.add("ready $session")
                if(attempt==1) gate.onSession(session) { log.add("write") }
                else enabled=false
            }
            assertEquals(listOf("ready link-1","write","close link-1","retry",
                "ready link-2","close link-2"),log)
        }
    }

    @Test fun manualSyncDuringBackoffWakesTheServiceAndOnDemandClosesImmediately()=runBlocking {
        val closed=mutableListOf<String>()
        val gate=SessionGate<String> { closed.add(it) }
        val retry=CompletableDeferred<Unit>()
        val ready=CompletableDeferred<String>()
        val owner=launch {
            gate.maintain({true},{throw java.io.IOException("out of range")},{retry.complete(Unit)}) {
                ready.complete(it)
                awaitCancellation()
            }
        }
        withTimeout(2500) {
            retry.await()
            gate.access({true}) { acquire {"manual"} }
            assertEquals("manual",ready.await())
            owner.cancelAndJoin()
            gate.access({false}) { assertNull(live); acquire {"temporary"} }
            gate.access({false}) { assertNull(live) }
            assertEquals(listOf("manual","temporary"),closed)
        }
    }
}
