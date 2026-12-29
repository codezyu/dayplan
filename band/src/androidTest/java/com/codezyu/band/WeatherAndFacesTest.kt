package com.codezyu.band

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.codezyu.band.ble.*
import com.codezyu.band.data.*
import com.codezyu.band.weather.*
import com.codezyu.band.wire.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class WeatherAndFacesTest {
    private val app get()=InstrumentationRegistry.getInstrumentation().targetContext

    private class PeripheralFixture:BandLink {
        val identity=PairIdentity("00:00:00:00:00:01","FF:FF:FF:01:02:03","fixture",null)
        private val peer=HuaweiPacket.ParamsProvider().apply {secretKey=ByteArray(16){it.toByte()}}
        private val frames=Frames(peer)
        val sent=mutableListOf<HuaweiPacket>()
        var weatherStart=0x186a3
        var weatherCapabilities=0x79
        var weatherReceipt: Int?=100000
        val listErrors=mutableMapOf<Int,Int>()
        var rejectNames=false
        var locked=false
        var rejectOwner=false
        var differentOwner=false
        var expired=false
        var initialCapabilities=true
        var alarmError:Int?=null
        val listModes get()=sent.filter { it.serviceId.toInt()==0x27 && it.commandId.toInt()==2 }
            .map { it.tlv.getByte(6).toInt() }
        val session=Session(this,identity) {}
        init { identity.params.secretKey=peer.secretKey }
        override suspend fun send(bytes:ByteArray,maxBlock:Int) { sent.addAll(frames.accept(bytes)) }
        override suspend fun read():ByteArray {
            val command=sent.last()
            val pair=command.serviceId.toInt() to command.commandId.toInt()
            val fields=if(expired || locked && pair in setOf(8 to 3,39 to 2,55 to 1,40 to 2)) HuaweiTLV().put(127,100004)
            else when(pair){
                1 to 0x37 -> if(initialCapabilities) HuaweiTLV().put(1,ByteArray(10).apply { this[9]=0x80.toByte() })
                    else HuaweiTLV().put(127,100003)
                1 to 7 -> HuaweiTLV().put(7,"firmware").put(10,"HUAWEI Band 8")
                1 to 5 -> HuaweiTLV().put(1,10000)
                1 to 8 -> HuaweiTLV().put(1,76.toByte())
                1 to 2 -> HuaweiTLV().put(2,ByteArray(DeviceConfig.SupportedServices.knownSupportedServices.size))
                1 to 3 -> {
                    val ids=DeviceConfig.SupportedCommands.commandsPerService.getValue(1)
                    HuaweiTLV().put(0x81,HuaweiTLV().put(2,1.toByte()).put(4,
                        ByteArray(ids.size) { if(ids[it].toInt()==0x37 && initialCapabilities) 1 else 0 }))
                }
                0x1a to 5 -> {
                    if(!rejectOwner && !differentOwner) locked=false
                    HuaweiTLV().put(127,if(rejectOwner) 100004 else 100000)
                        .put(2,(if(differentOwner)1 else 0).toByte())
                }
                8 to 3 -> alarmError?.let { HuaweiTLV().put(127,it) }
                    ?: HuaweiTLV().put(0x81,HuaweiTLV().put(0x82,
                        Alarms.EventAlarm(1,true,7,30,31,"起床").asTlv()))
                15 to 9 -> HuaweiTLV().put(127,weatherStart)
                15 to 2 -> HuaweiTLV().put(1,weatherCapabilities.toByte())
                15 to 6 -> HuaweiTLV().put(1,7.toShort())
                15 to 1 -> weatherReceipt?.let { HuaweiTLV().put(127,it) } ?: HuaweiTLV().put(1)
                39 to 1 -> HuaweiTLV().put(1,"2.0").put(2,194).put(3,368)
                    .put(4,1.toByte()).put(5,1.toByte())
                39 to 2 -> listErrors[command.tlv.getByte(6).toInt()]?.let { HuaweiTLV().put(127,it) }
                    ?: HuaweiTLV().put(0x81,HuaweiTLV().put(0x82,
                        HuaweiTLV().put(3,"000002345").put(4,"1.0.0").put(5,3.toByte())))
                39 to 6 -> if(rejectNames) HuaweiTLV().put(127,0x186a4) else HuaweiTLV().put(0x82,HuaweiTLV().put(0x83,
                    HuaweiTLV().put(4,"000002345").put(5,"测试表盘")))
                else -> HuaweiTLV().put(127,100000)
            }
            return HuaweiPacket(peer).apply {
                serviceId=command.serviceId
                commandId=command.commandId
                setTlv(fields)
            }.serialize().single()
        }
        override fun close()=Unit
    }

    @Test fun existingPairingIsCheckedWithoutSendingAnOwnerOrReplayingEdits()=runBlocking {
        val device=PeripheralFixture().apply { locked=true }
        val s=device.session
        s.extensions=ByteArray(10).apply { this[9]=0x80.toByte() }
        val check=s.checkControls()
        assertTrue(check.denied)
        assertFalse(check.verified)
        assertEquals("闹钟 · 无权限（100004）\n表盘 · 无权限（100004）",check.description)
        val locate=runCatching { s.locate(1500) }.exceptionOrNull()
        assertTrue(locate is CommandRejected && locate.status==NO_PERMISSION)
        assertTrue(device.sent.all { it.serviceId.toInt() in setOf(8,39,55) })
        assertEquals(1,device.sent.count { it.serviceId.toInt()==55 })
        assertTrue(device.sent.none { it.serviceId.toInt()==8 && it.commandId.toInt()==1 })
    }

    @Test fun negotiateExtendedCapabilitiesFirstWithoutOwnerOrDuplicateProbes()=runBlocking {
        val device=PeripheralFixture()
        val session=device.session
        session.identify()
        val commands=device.sent.map { it.serviceId.toInt() to it.commandId.toInt() }
        assertEquals(1 to 0x37,commands.first())
        assertEquals(1,commands.count { it==(1 to 0x37) })
        assertTrue(session.hasExtension(79))
        assertTrue(session.reusable())
        assertEquals(commands.size,device.sent.size)
        assertTrue(commands.none { it.first==0x1a })
        assertEquals(76,session.power)
        device.locked=true
        val refusal=session.checkControls()
        assertTrue(refusal.denied)
        // A single restricted feature does not imply the whole link needs replacing.
        assertTrue(session.reusable())
        assertEquals(8,device.sent.last().commandId.toInt())
        device.expired=true
        assertTrue(session.checkControls().denied)
        assertFalse(session.reusable())
    }

    @Test fun oldFirmwareStillConnectsAndOwnerMismatchStopsBeforeOtherSetup()=runBlocking {
        val d=PeripheralFixture().apply { initialCapabilities=false }
        d.session.identify()
        assertEquals(76,d.session.power)
        assertTrue(d.session.extensions.isEmpty())
        d.sent.clear()
        d.session.commands[26]=setOf(5,6)
        d.session.commands[1]=setOf(0x30)
        d.differentOwner=true
        val error=runCatching { d.session.setupOwner(BandOwner("12345678901234567",true),"band") }.exceptionOrNull()
        assertTrue(error is BandError && error.message.orEmpty().contains("不一致"))
        assertEquals(listOf(26 to 5),d.sent.map { it.serviceId.toInt() to it.commandId.toInt() })
    }

    @Test fun ownerSetupUsesAdvertisedCapabilitiesAndExplicitConsentThenVerifiesActualReads()=runBlocking {
        val device=PeripheralFixture().apply { locked=true }
        val s=device.session
        s.commands[26]=setOf(5,6)
        s.commands[1]=setOf(0x30)
        s.extensions=ByteArray(22).apply { this[13]=0x20; this[21]=0x10 }
        val owner=BandOwner("12345678901234567",false)
        s.setupOwner(owner,"HUAWEI Band 8")
        assertEquals(listOf(26 to 5,1 to 62),device.sent.map {it.serviceId.toInt() to it.commandId.toInt()})
        assertEquals(owner.number,device.sent.first().tlv.getString(1))
        assertEquals(1,device.sent.first().tlv.getAsInteger(3))
        val check=s.checkControls()
        assertTrue(check.verified)
        assertFalse(check.denied)
        assertEquals("起床",check.alarms!!.single().name)
        assertEquals("测试表盘",check.faces!!.single().title)
        device.sent.clear()
        s.setupOwner(BandOwner(owner.number,true),"HUAWEI Band 8")
        assertEquals(listOf(26 to 5,1 to 48,1 to 62),device.sent.map {it.serviceId.toInt() to it.commandId.toInt()})
    }

    @Test fun rejectionDoesNotContinueSetupAndPartialReadsRemainSeparate()=runBlocking {
        val device=PeripheralFixture().apply { rejectOwner=true }
        val s=device.session
        val owner=BandOwner("12345678901234567",true)
        assertTrue(runCatching { s.setupOwner(owner,"band") }.exceptionOrNull() is BandError)
        assertTrue(device.sent.isEmpty())
        s.commands[26]=setOf(5,6)
        s.commands[1]=setOf(0x30)
        val failure=runCatching { s.setupOwner(owner,"band") }.exceptionOrNull()
        assertTrue(failure is CommandRejected && failure.status==NO_PERMISSION)
        assertFalse(failure!!.message.orEmpty().contains(owner.number))
        assertEquals(1,device.sent.size)
        device.alarmError=100004
        val partial=s.checkControls()
        assertTrue(partial.denied)
        assertNull(partial.alarms)
        assertNotNull(partial.faces)
    }

    @Test fun weatherNegotiatesCapabilitiesAndSendsOnlyWhenEnabled()=runBlocking {
        val device=PeripheralFixture()
        val report=Forecast(HourForecast(1798351200,-2,sky(61)),
            listOf(DayForecast(-4,3,sky(71))),emptyList(),8.0,0,55,-3)
        val weather=WeatherSync(object:ContextWrapper(app){
            override fun getSharedPreferences(name:String,mode:Int)=
                baseContext.getSharedPreferences("test-weather-$name",mode)
        })
        weather.enable(false)
        assertNull(weather.load(false))
        assertEquals("",weather.push(device.session,report))
        assertTrue(device.sent.isEmpty())
        weather.enable(true)
        try {
            assertTrue(weather.push(device.session,report).contains("没有报告"))
            assertTrue(device.sent.isEmpty())
            device.session.commands[15]=setOf(1,5,6,8)
            assertEquals("已更新手环天气",weather.push(device.session,report))
            assertEquals(listOf(9,5,2,6,1,8),device.sent.map {it.commandId.toInt()})
            val current=device.sent[4].tlv
            assertEquals(-2,current.getByte(9).toInt())
            assertEquals(0,current.getAsInteger(0x0a))
            assertEquals("当前位置",current.getString(8))
            assertEquals(1,device.sent[5].tlv.getObject(0x90).getObjects(0x91).size)
        }finally { weather.enable(false) }
    }

    private val weatherSample=Forecast(HourForecast(1798351200,21,sky(1)),
        listOf(DayForecast(15,24,sky(2))),emptyList(),8.0,0,55,20)

    @Test fun rejectedWeatherStartStillChecksSupportAndRequiresCurrentWeatherAck()=runBlocking {
        val device=PeripheralFixture()
        device.session.commands[15]=setOf(1,5,6,8)
        device.weatherStart=0x186a4
        assertEquals("已更新手环天气",device.session.sendWeather(weatherSample){true})
        assertEquals(listOf(9,5,2,6,1,8),device.sent.map { it.commandId.toInt() })
        assertEquals(21,device.sent[4].tlv.getAsInteger(9))
        device.sent.clear()
        device.weatherReceipt=0x186a4
        val refused=runCatching { device.session.sendWeather(weatherSample){true} }.exceptionOrNull()
        assertTrue(refused is CommandRejected && refused.command==1 && refused.status==0x186a4)
        assertEquals(listOf(9,5,2,6,1),device.sent.map { it.commandId.toInt() })
        device.weatherReceipt=null
        assertTrue(device.session.sendWeather(weatherSample){true}.contains("未确认"))
    }

    @Test fun weatherFallbackDoesNotIgnoreOtherErrorsOrPretendToSendUnsupportedTemperature()=runBlocking {
        val device=PeripheralFixture()
        device.session.commands[15]=setOf(1)
        device.weatherStart=0x186a1
        val error=runCatching { device.session.sendWeather(weatherSample){true} }.exceptionOrNull()
        assertTrue(error is CommandRejected && error.command==9)
        assertEquals(1,device.sent.size)
        device.weatherStart=0x186a4
        device.weatherCapabilities=9
        assertTrue(device.session.sendWeather(weatherSample){true}.contains("高低温"))
        assertFalse(device.sent.last().tlv.contains(9))
    }

    @Test fun nameLookupKeepsTheIdentifierAndDeviceFlags()=runBlocking {
        val device=PeripheralFixture()
        val face=device.session.faces().single()
        assertEquals(listOf(3),device.listModes)
        assertEquals("000002345",face.name)
        assertEquals("测试表盘",face.title)
        assertTrue(face.current && face.factory)
        assertEquals("000002345",device.sent.last().tlv.getObject(0x82).getObject(0x83).getString(4))
    }

    @Test fun rejectedFaceListUsesOtherProductionModeOnlyForThisSession()=runBlocking {
        val device=PeripheralFixture()
        device.session.commands[0x27]=setOf(1)
        device.listErrors[3]=0x186a4
        repeat(2) {
            val face=device.session.faces().single()
            assertEquals("测试表盘",face.title)
            assertTrue(face.current && face.factory)
        }
        assertTrue(device.sent.all { it.serviceId.toInt()==0x27 })
        assertEquals(listOf(1,2,2,6,2,6),device.sent.map { it.commandId.toInt() })
        assertEquals(listOf(3,1,1),device.listModes)
        val next=PeripheralFixture()
        next.session.faces()
        assertEquals(listOf(3),next.listModes)
    }

    @Test fun listRefusalDoesNotLoopOrMasqueradeAsAnEmptyList()=runBlocking {
        val device=PeripheralFixture()
        device.listErrors[3]=0x186a4
        device.listErrors[1]=0x186a4
        val error=runCatching { device.session.faces() }.exceptionOrNull()
        assertTrue(error is CommandRejected && error.status==NO_PERMISSION && error.message.orEmpty().contains("27/02 · 100004"))
        assertEquals(listOf(3,1),device.listModes)
        assertEquals(2,device.sent.size)
    }

    @Test fun otherErrorsAndOptionalNameFailuresDoNotRetryTheList()=runBlocking {
        val device=PeripheralFixture()
        device.listErrors[3]=0x186a3
        val error=runCatching { device.session.faces() }.exceptionOrNull()
        assertTrue(error is CommandRejected && error.status==0x186a3)
        assertEquals(1,device.sent.size)
        device.listErrors.clear()
        device.rejectNames=true
        val face=device.session.faces().single()
        assertEquals("000002345",face.name)
        assertNull(face.title)
        assertTrue(face.current && face.factory)
        assertEquals(listOf(3,3),device.listModes)
    }

    @Test fun endfieldStagesShareOneInstallableFacePerTheme(){
        val library=testLibrary(app)
        for(face in fixtureThemes().filter { it.stages.isNotEmpty() }){
            val original=library.read(face.uri)
            assertFalse(face.editable)
            assertTrue(original.data.size in 1..819200)
            val scenes=library.stageImages(face)
            assertEquals(4,scenes.size)
            assertEquals(4,face.stages.size)
            for((i,scene) in scenes.withIndex()){
                assertEquals(194,scene.width)
                assertEquals(368,scene.height)
                assertTrue(scenes.take(i).none { it.sameAs(scene) })
            }
            assertArrayEquals(original.data,library.read(face.uri).data)
        }
    }

    @Test fun downloadedFacesHaveRealCoversAndEmbeddedThumbnailsAndCanBeRemembered(){
        val context=object:ContextWrapper(app){
            override fun getNoBackupFilesDir()=File(baseContext.cacheDir,"test-face")
            override fun getSharedPreferences(name:String,mode:Int)=
                baseContext.getSharedPreferences("test-face-$name",mode)
        }
        val library=testLibrary(context)
        for(item in fixtureThemes()) {
            val pack=library.read(item.uri)
            val preview=pack.preview("unknown")
            assertEquals(item.title,preview.title)
            assertEquals("HWHD07",preview.screen)
            assertEquals(506,preview.image?.width)
            assertEquals(960,preview.image?.height)
            val embedded=pack.copy(cover=null).preview("none").image
            assertEquals(126,embedded?.width)
            assertEquals(238,embedded?.height)
        }
        val preview=library.read(fixtureThemes().first { it.id=="Frontier" }.uri).preview("unknown")
        assertNull(embeddedThumbnail(byteArrayOf(1,2,3)))
        val face=Face("000012345","1.0.0",false,false)
        try {
            library.save(face,preview)
            val saved=FaceLibrary(context).installed(face.copy(current=true))
            assertEquals("终末地",saved.title)
            assertNotNull(saved.image)
            assertNull(library.installed(face.copy(version="1.0.1")).image)
        } finally { library.remove(face) }
        assertNull(library.installed(face).image)
    }
}
