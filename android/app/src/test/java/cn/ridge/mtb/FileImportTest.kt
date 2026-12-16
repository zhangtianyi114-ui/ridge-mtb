package cn.ridge.mtb

import com.garmin.fit.*
import org.junit.Assert.*
import org.junit.Test
import java.util.Date

class FileImportTest {
    private val xml="""<gpx><trk><trkseg>
        <trkpt lat="30.1" lon="120.2"><time>2026-12-08T00:00:00Z</time></trkpt>
        <trkpt lat="30.101" lon="120.2"><time>2026-12-08T00:00:30Z</time></trkpt>
        </trkseg></trk></gpx>"""
    @Test fun activityOrPrivateGeometry(){
        val track=parseFile(xml.byteInputStream())
        assertEquals(30000,track.ride!!.durationMs)
        assertEquals(111.2,track.meters,.1)
        val plain=parseFile(xml.replace(Regex("<time>.*?</time>"),"").byteInputStream())
        assertNull(plain.ride)
        assertTrue(routePoints(routeBytes(track.points)).all{it.whenMs==0L})
        assertArrayEquals(routeBytes(plain.points),routeBytes(track.points))
        assertTrue(runCatching{parseFile(xml.dropLast(5).byteInputStream())}.isFailure)
        assertTrue(runCatching{parseFile(xml.replace("00:00:30Z","bad").byteInputStream())}.isFailure)
    }
    private fun fit(timed:Boolean,sport:Sport=Sport.CYCLING):ByteArray {
        val encoder=BufferEncoder()
        encoder.open()
        encoder.write(FileIdMesg().apply{type=com.garmin.fit.File.ACTIVITY})
        repeat(3){i->
            encoder.write(RecordMesg().apply{
                positionLat=348000000+i*500
                positionLong=1400000000
                if(timed)timestamp=DateTime(Date(1760000000000L+i*3000L))
            })
        }
        encoder.write(SessionMesg().apply{setSport(sport)})
        return encoder.close()
    }
    @Test fun scheduledCoursesAndOtherActivitiesCannotCreateRideResults(){
        val plan=xml.replace("<trk><trkseg>","<rte>").replace("</trkseg></trk>","</rte>").replace("trkpt","rtept")
        assertNull(parseFile(plan.byteInputStream()).ride)
        assertNull(parseFile(fit(true,Sport.RUNNING).inputStream()).ride)
        assertNotNull(parseFile(fit(true,Sport.E_BIKING).inputStream()).ride)
    }
    @Test fun realFitEncoderAndCorruption(){
        val bytes=fit(true)
        val ride=parseFile(bytes.inputStream()).ride!!
        assertEquals(3,ride.fixes)
        assertEquals(6000,ride.durationMs)
        assertNull(parseFile(fit(false).inputStream()).ride)
        bytes[bytes.lastIndex]=(bytes.last()+1).toByte()
        assertTrue(runCatching{parseFile(bytes.inputStream())}.isFailure)
    }
}
