package cn.ridge.mtb

import java.io.StringWriter
import org.junit.Assert.*
import org.junit.Test

class RideBackupTest {
    private val ride = Ride(1760000000000, distance = 12.5, fixes = 4, photo = "private.jpg")
    private val points = List(4) { i ->
        Fix(30.2 + i * .0000001, 120.18, null, 10f, ride.id + i * 1000, 55, startSegment = i == 3)
    }
    private fun descriptor(bytes: ByteArray) = BackupEntry("12345678-1234-4444-88ab-123456789abc",
        ride.id, 12500, points.size, backupSHA256(bytes))

    @Test fun preservesSegmentsAndWallClockWithoutPhotoOrTelemetry() {
        val encoded = encodeBackup(ride, points)
        assertEquals(108, encoded.size)
        assertEquals("d0c3982c2eac67f0d11186a51708fa635a83fb9442faf0a230c5dd71b3b554b6", backupSHA256(encoded))
        assertArrayEquals(encoded, encodeBackup(ride.copy(photo = ""), points.map { it.copy(deviceMps = 1.0) }))
        val result = decodeBackup(descriptor(encoded), encoded)
        assertTrue(result.first().startSegment)
        assertTrue(result.last().startSegment)
        assertNull(result.first().altitude)
        val text = StringWriter().apply { writeGpx(this, result) }.toString()
        assertEquals(2, text.split("<trkseg>").size - 1)
        assertTrue(text.contains("2025-10-09T08:53:20Z"))
        assertFalse(text.contains("private.jpg"))
        assertEquals(30.2000001, result[1].lat, 1e-9)
    }

    @Test fun rejectsChangedPacketsAndInvalidSource() {
        val packet = encodeBackup(ride, points)
        val meta = descriptor(packet)
        packet[30] = (packet[30] + 1).toByte()
        assertTrue(runCatching { decodeBackup(meta, packet) }.isFailure)
        assertFalse(ride.copy(trail = 0).canBackUp())
        assertFalse(ride.copy(fixes = 50001).canBackUp())
        assertFalse(ride.copy(fixes = 1).canBackUp())
        assertTrue(runCatching { encodeBackup(ride, points.drop(1)) }.isFailure)
        assertTrue(runCatching { encodeBackup(ride, points.map { it.copy(lat = 92.0) }) }.isFailure)
    }

    @Test fun negativeAltitudeAndCoordinatesRoundTripAtGpxPrecision() {
        val packet = encodeBackup(ride, points.map { it.copy(altitude = -42.398, lat = -36.21, lon = -178.33) })
        val first = decodeBackup(descriptor(packet), packet).first()
        assertEquals(-42.4, first.altitude!!, .001)
        assertEquals(-36.21, first.lat, 1e-8)
        assertEquals(-178.33, first.lon, 1e-8)
    }
}
