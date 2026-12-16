package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ReportBackupTest {
    @Test fun fullReportIsPrivateAndIntegrityChecked(){
        val ride=Ride(1760000000000, durationMs=5000, ascent=8.4, topKph=27.8, fixes=7,
            distance=123.456, photo="private.jpg", setup=RideSetup(RideMode.TOUR,"旅行车"),
            laps=listOf(Lap(0,4400,0.0,110.0,4.0,22.0,false,true)), movingMs=4875,elapsedMs=5900)
        val raw=ride.cloudReport()
        assertFalse(raw.decodeToString().contains("private"))
        val entry=BackupEntry(UUID.randomUUID().toString(),ride.id,123456,7,"0".repeat(64),
            UUID.randomUUID().toString(),backupSHA256(raw),raw.size)
        assertEquals(ride.copy(photo=""),restoreReport(entry,raw))
        raw[0]=42
        assertTrue(runCatching{restoreReport(entry,raw)}.isFailure)
    }
    @Test fun consentIsScopedToOwnerAndGeneration(){
        val link=RideLink(1,"key","gps","a","first",SyncState.WAITING,null,null)
        val owner=CaptureOwner("a","first")
        assertTrue(link.canSend(owner))
        assertFalse(link.canSend(null))
        assertFalse(link.canSend(owner.copy(id="b")))
        assertFalse(link.canSend(owner.copy(generation="second")))
        assertFalse(link.copy(source="legacy").canSend(owner))
        assertFalse(link.copy(source="fit").canSend(owner))
        assertFalse(link.copy(state=SyncState.SYNCED).canSend(owner))
    }
}
