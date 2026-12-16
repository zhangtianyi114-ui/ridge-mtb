package cn.ridge.mtb

import android.content.Context
import androidx.core.database.sqlite.transaction
import java.util.UUID
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal const val LAB_RIDE = "lab-sample"

// A 10-minute synthetic road ride in the Pacific, independent of GPS and the rider's settings.
internal fun sampleRide(start:Long):ImportedTrack {
    val points=List(121) { i ->
        Fix(1.0 + i*0.00016, -140.0 + sin(i/15.0)*0.003, 15.0 + minOf(i,120-i)*0.5,
            0f,start+i*5000L, i*5000L, startSegment=i==0)
    }
    val track=importTrack(points,LAB_RIDE)
    val ride=requireNotNull(track.ride)
    val laps=List(2){ i -> Lap(i*300000L,(i+1)*300000L,ride.distance*i/2,ride.distance*(i+1)/2,
        if(i==0)0.0 else ride.descent,ride.topKph,false,true) }
    return track.copy(ride=ride.copy(setup=RideSetup(RideMode.ROAD,"公路车"),laps=laps))
}

internal fun matchesSample(ride:Ride,packet:ByteArray):Boolean {
    val sample=sampleRide(ride.id)
    val expected=requireNotNull(sample.ride)
    return packet.contentEquals(encodeBackup(expected,sample.points)) &&
        ride.setup==expected.setup && ride.durationMs==expected.durationMs &&
        ride.laps.all { it.gates.isEmpty() } && ride.photo.isEmpty()
}

internal suspend fun saveLabRide(context:Context,db:Journal,owner:UUID):Ride=withContext(Dispatchers.IO) {
    check(BuildConfig.DEVICE_LAB)
    val sample=sampleRide(System.currentTimeMillis()-600000)
    val ride=requireNotNull(sample.ride)
    accountLock.withLock {
        val login=SessionVault(context).read()
        if(!login.canOwnRide(java.time.Instant.now()) || login?.account?.id!=owner)throw BackupFailure(401)
        val generation=RideSync.generation(context,owner.toString())
        db.writableDatabase.transaction {
            check(db.saveExternal(ride,sample.points,LAB_RIDE,owner))
            if(generation!=null)execSQL("UPDATE ride_link SET generation=?,state='WAITING' WHERE ride=? AND source=?",
                arrayOf(generation,ride.id,LAB_RIDE))
        }
        refreshLinks()
        runCatching { db.links()[ride.id]?.let{RideSync.schedule(context,it)} }
            .onFailure { db.setSync(ride.id,SyncState.FAILED) }
    }
    ride
}
