package com.codezyu.band

import com.codezyu.band.ble.*
import com.codezyu.band.data.directFaceUrl
import com.codezyu.band.ui.*
import org.junit.Assert.*
import org.junit.Test

class FaceInstallTest {
    private val edit=DeviceEdit.Install("face:GlowPool")
    private val queue=DeviceEdits().enqueue(edit)

    @Test fun theTransferNeverClaimsSuccessBeforeTheBandReturnsItsIdentifier(){
        val queued=BandState(edits=queue)
        assertTrue(queued.installNotice()!!.inProgress)
        for(stage in TransferStage.entries) {
            val p=if(stage==TransferStage.CHECKING)100 else 31
            val state=queued.copy(edits=queue.copy(running=true),
                installation=FaceInstallation("辉光池",FaceTransfer(stage,p)))
            val notice=state.installNotice()!!
            assertTrue(notice.inProgress)
            assertNull(notice.installed)
            assertFalse(notice.title.contains("已安装"))
            assertFalse(state.statusFor(Page.FACES).first.contains("待确认"))
            if(stage==TransferStage.REPLAY) assertEquals(31,notice.percent)
        }
        val pending=FaceInstallation("辉光池",FaceTransfer(TransferStage.WAITING,100))
        val sent=queued.copy(edits=queue.copy(running=true),installation=pending)
        assertTrue(sent.installNotice()!!.inProgress)
        val error=sent.copy(edits=sent.edits.finished("手环未确认接收（28/07）"))
        assertTrue(error.installNotice()!!.title.contains("待核对"))
        assertFalse(error.statusFor(Page.FACES).first.contains("28/07"))
        val ok=sent.copy(edits=sent.edits.finished(null),message="已安装辉光池",
            installation=pending.copy(installed=Face("123","1",true,false)))
        assertTrue(ok.statusFor(Page.FACES).first.contains("辉光池」已安装"))
        assertFalse(ok.installNotice()!!.inProgress)
    }

    @Test fun githubHtmlLinksAreConvertedToFilesAndReleaseLinksAreKept(){
        assertEquals("https://raw.githubusercontent.com/example/faces/main/sample.hwt",
            directFaceUrl("https://github.com/example/faces/blob/main/sample.hwt"))
        val release="https://github.com/example/faces/releases/download/v1/sample.hwt"
        assertEquals(release,directFaceUrl(release))
    }
}
