package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID
import kotlin.math.roundToLong

class LabRideTest {
    @Test fun labSampleIsSimulatedEvenThoughItHasRealReportFields(){
        val r=sampleRide(1790000000123L).ride!!
        assertTrue(r.simulated(LAB_RIDE))
        assertTrue(r.copy(trail=0).simulated(null))
        for(source in listOf("gps","gpx","fit","cloud"))assertFalse(r.simulated(source))
    }
    @Test fun simulatedRideSurvivesCloudRoundTripAndRejectsRealCoordinates() {
        val sample=sampleRide(1790000000123L)
        val r=requireNotNull(sample.ride)
        val packet=encodeBackup(r,sample.points)
        val report=r.cloudReport()
        val saved=BackupEntry(UUID.randomUUID().toString(),r.id,(r.distance*1000).roundToLong(),
            r.fixes,backupSHA256(packet),UUID.randomUUID().toString(),backupSHA256(report),report.size)
        val recovered=restoreReport(saved,report)
        val points=decodeBackup(saved,packet)
        assertEquals(RideMode.ROAD,recovered.setup.mode)
        assertEquals("公路车",recovered.setup.bike)
        assertEquals(600000L,recovered.durationMs)
        assertEquals(30.0,recovered.ascent,0.01)
        assertEquals(2,recovered.laps.size)
        assertEquals(r.laps,recovered.laps)
        assertTrue(matchesSample(recovered,encodeBackup(recovered,points)))
        assertFalse(matchesSample(r,encodeBackup(r,points.map{it.copy(lat=it.lat+0.0001)})))
        assertFalse(matchesSample(r.copy(photo="private"),packet))
        assertFalse(matchesSample(r.copy(setup=RideSetup(RideMode.XC,"个人车辆")),packet))
        assertFalse(matchesSample(r.copy(laps=listOf(r.laps.first().copy(gates=listOf(Gate(0.0,0.0))))),packet))
    }
}
