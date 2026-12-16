package cn.ridge.mtb

import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal const val BACKUP_MAX_FIXES = 50_000
internal const val BACKUP_TRACK_LIMIT = 32
internal const val BACKUP_BYTE_LIMIT = 16 * 1024 * 1024
private const val BACKUP_TIME_END = 4_102_444_800_000L
private const val BACKUP_MAGIC = 0x52475431 // RGT1
internal fun backupSize(samples: Int) = 24 + 21 * samples

internal fun Ride.canBackUp() = !isDemo && id in 1 until BACKUP_TIME_END &&
    distance in 0.0..10_000_000.0 && fixes in 2..BACKUP_MAX_FIXES

internal class BackupEntry(val id: String, val startMs: Long, val distanceMm: Long,
                           val samples: Int, val sha256: String,
                           val recordId:String?=null,val reportHash:String?=null,val reportBytes:Int=0) {
    init {
        require(id.matches(Regex("[a-f0-9]{8}-[a-f0-9]{4}-4[a-f0-9]{3}-[89ab][a-f0-9]{3}-[a-f0-9]{12}")))
        require((recordId==null)==(reportHash==null))
        if(recordId!=null){
            require(java.util.UUID.fromString(recordId).version()==4 && reportHash!!.matches(Regex("[a-f0-9]{64}")))
            require(reportBytes in 1..262144)
        }
        require(startMs in 1 until BACKUP_TIME_END && distanceMm in 0..10_000_000_000L)
        require(samples in 2..BACKUP_MAX_FIXES && sha256.matches(Regex("[a-f0-9]{64}")))
    }
}

internal fun backupSHA256(data: ByteArray): String = buildString(64) {
    val hex = "0123456789abcdef"
    for (byte in MessageDigest.getInstance("SHA-256").digest(data)) {
        append(hex[(byte.toInt() ushr 4) and 15])
        append(hex[byte.toInt() and 15])
    }
}

// Only the fields written by the existing GPX exporter, with identical precision.
// The app never serializes a Ride or its attachments directly.
internal fun encodeBackup(ride: Ride, points: List<Fix>): ByteArray {
    require(ride.canBackUp() && points.size == ride.fixes)
    val buf = ByteBuffer.allocate(backupSize(points.size))
    buf.putInt(BACKUP_MAGIC).putLong(ride.id).putLong((ride.distance * 1000).roundToLong()).putInt(points.size)
    points.forEachIndexed { i, fix ->
        require(fix.lat in -90.0..90.0 && fix.lon in -180.0..180.0 && fix.whenMs in 1 until BACKUP_TIME_END)
        val altitude = fix.altitude?.let {
            require(it in -12000.0..10000.0)
            (it * 100).roundToInt()
        } ?: Int.MIN_VALUE
        buf.putInt((fix.lat * 1e7).roundToInt()).putInt((fix.lon * 1e7).roundToInt())
            .putInt(altitude).putLong(fix.whenMs).put(if (i == 0 || fix.startSegment) 1 else 0)
    }
    return buf.array()
}

internal fun decodeBackup(entry: BackupEntry, packet: ByteArray): List<Fix> {
    require(packet.size == backupSize(entry.samples) && backupSHA256(packet) == entry.sha256)
    val buf = ByteBuffer.wrap(packet)
    require(buf.int == BACKUP_MAGIC && buf.long == entry.startMs && buf.long == entry.distanceMm && buf.int == entry.samples)
    return List(entry.samples) { i ->
        val lat = buf.int / 1e7
        val lon = buf.int / 1e7
        val alt = buf.int.takeUnless { it == Int.MIN_VALUE }?.let { it / 100.0 }
        val at = buf.long
        val segment = buf.get().toInt()
        require(lat in -90.0..90.0 && lon in -180.0..180.0 && (alt == null || alt in -12000.0..10000.0))
        require(at in 1 until BACKUP_TIME_END && segment in 0..1 && (i > 0 || segment == 1))
        Fix(lat, lon, alt, 0f, at, 0L, startSegment = segment == 1)
    }
}
