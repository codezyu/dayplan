package com.codezyu.band

import com.codezyu.band.ble.AlarmSlot
import com.codezyu.band.ble.Face
import com.codezyu.band.ble.Setting
import com.codezyu.band.ble.SettingValue
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalTime

class DeviceEditsTest {
    @Test fun replacingAnOperationClearsOnlyTheSameScreenAndOldHexCodesCanBeResolved() {
        val edits=DeviceEdits(failures=mapOf(
            "读取表盘" to "手环拒绝读取已安装的表盘（27/02 · 186A4）",
            "安装表盘" to "手环拒绝开始安装（28/02 · 100004）",
            "读取闹钟" to "手环拒绝指令（08/03 · 186A4）",
            "抬腕亮屏" to "未响应",
        ))
        assertTrue(BandState(edits=edits).needsControlAccess)
        assertEquals(setOf("读取闹钟","抬腕亮屏"),edits.enqueue(DeviceEdit.ReadFaces).failures.keys)
        assertEquals(setOf("读取闹钟","抬腕亮屏"),edits.checked(false,true).failures.keys)
        assertFalse(BandState(edits=edits.checked(true,true)).needsControlAccess)
        assertTrue(com.codezyu.band.ble.BandOwner.valid("12345678901234567"))
        for(text in listOf("","12345678901","not-your-identity","123456789012345678"))
            assertFalse(com.codezyu.band.ble.BandOwner.valid(text))
    }
    private val sleep=DeviceEdit.Write(Setting.SLEEP,SettingValue(true))
    private val off=sleep.copy(value=SettingValue(false))
    private val high=DeviceEdit.Write(Setting.HIGH,SettingValue(true,120))
    private val alarm=AlarmSlot(3,LocalTime.of(8,15),31,"工作 | 起床",true)
    private val face=Face("123","2.0",false,false)

    @Test fun latestUnsentValueWinsWithoutDroppingOtherCommands(){
        val queue=DeviceEdits().enqueue(sleep).enqueue(high).enqueue(off)
        assertEquals(listOf(high,off),queue.pending)
        assertEquals(off,queue.latest(Setting.SLEEP))
    }

    @Test fun replacingWhileSendingDoesNotAcknowledgeNewerValue(){
        val running=DeviceEdits().enqueue(sleep).copy(running=true)
        val next=running.enqueue(off)
        assertEquals(sleep,next.active)
        assertEquals(off,next.latest(Setting.SLEEP))
        assertEquals(listOf(off),next.finished(null).pending)
        assertEquals(listOf(sleep),next.enqueue(sleep).pending)
    }

    @Test fun failedRequestDoesNotEraseTheRestOfTheQueue(){
        val q=DeviceEdits().enqueue(sleep).enqueue(high).finished("设备未响应")
        assertEquals("设备未响应",q.failures[sleep.label])
        assertEquals(listOf(high),q.pending)
        assertTrue(q.finished(null).enqueue(sleep).failures.isEmpty())
        assertTrue(DeviceEdits().enqueue(sleep).copy(running=true).enqueue(off).finished("timeout").failures.isEmpty())
    }

    @Test fun actionsRoundTripWithoutAnActivity(){
        val edits=listOf(sleep,high,DeviceEdit.Write(Setting.DND,SettingValue(true,0,LocalTime.of(23,20),LocalTime.of(6,15))),
            DeviceEdit.ReadAlarms,DeviceEdit.Alarm(null,alarm),DeviceEdit.Alarm(alarm,null),
            DeviceEdit.Alarm(alarm,alarm.copy(repeat=127)),DeviceEdit.ReadFaces,
            DeviceEdit.ChangeFace(face,true),DeviceEdit.ChangeFace(face,false),DeviceEdit.Install("content://local/dial.hwt"))
        val q=DeviceEdits(edits,failures=mapOf("测试" to "未确认"))
        assertEquals(q,DeviceEdits.decode(q.encode()))
        assertTrue(q.alarmsBusy)
        assertTrue(q.facesBusy)
        assertTrue(BandState(edits=q).occupied)
    }

    @Test fun interruptedCommandsDoNotDuplicateAlarmCreationOrReplayStaleWrites(){
        for(edit in listOf(DeviceEdit.Alarm(null,alarm),DeviceEdit.ChangeFace(face,true),DeviceEdit.Install("content://x"))){
            val before=DeviceEdits(listOf(edit,high),running=true)
            val after=DeviceEdits.decode(before.encode())
            assertEquals(listOf(high),after.pending)
            assertTrue(after.failures.containsKey(edit.label))
        }
        val before=DeviceEdits(listOf(sleep,high,off),running=true)
        val restored=DeviceEdits.decode(before.encode())
        assertEquals(listOf(high,off),restored.pending)
        assertFalse(restored.running)
    }
}
