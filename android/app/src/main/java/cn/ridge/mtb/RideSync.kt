package cn.ridge.mtb

import android.content.Context
import androidx.work.*
import java.io.IOException
import java.time.Instant
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

internal data class CaptureOwner(val id:String,val generation:String?)
internal fun RideLink.canSend(owner:CaptureOwner?) =
    (source=="gps" || (BuildConfig.DEVICE_LAB && source==LAB_RIDE)) && state==SyncState.WAITING && owner!=null && owner.id==this.owner &&
        generation!=null && owner.generation==generation

internal object RideSync {
    private const val tag="ride-private-backup"
    private fun prefs(ctx:Context)=ctx.getSharedPreferences("ride-consent",Context.MODE_PRIVATE)
    fun generation(ctx:Context,owner:String):String? {
        val p=prefs(ctx)
        return if(p.getString("owner",null)==owner) p.getString("generation",null) else null
    }
    suspend fun capture(ctx:Context):CaptureOwner? = withContext(Dispatchers.IO) {
        accountLock.withLock {
            val session=try { SessionVault(ctx).read() } catch(_:Exception){ null }
            if(session.canOwnRide(Instant.now())) {
                val id=session!!.account.id.toString()
                CaptureOwner(id,generation(ctx,id))
            } else null
        }
    }
    suspend fun allow(ctx:Context,owner:UUID)=withContext(Dispatchers.IO){
        accountLock.withLock {
            val current=SessionVault(ctx).read()
            if(!current.canOwnRide(Instant.now()) || current?.account?.id!=owner)throw BackupFailure(401)
            check(prefs(ctx).edit().putString("owner",owner.toString()).putString("generation",UUID.randomUUID().toString()).commit())
        }
    }
    // Change the generation before cancellation so even a delayed task cannot run under a new account.
    fun stop(ctx:Context) {
        prefs(ctx).edit().clear().commit()
        WorkManager.getInstance(ctx).cancelAllWorkByTag(tag)
        (ctx.applicationContext as RidgeApp).journal.writableDatabase.execSQL(
            "UPDATE ride_link SET state='LOCAL' WHERE state='WAITING'")
        refreshLinks()
    }
    fun schedule(ctx:Context,link:RideLink) {
        if(link.state!=SyncState.WAITING)return
        val task=OneTimeWorkRequestBuilder<RideBackupWorker>().addTag(tag)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,30,TimeUnit.SECONDS)
            .setInputData(workDataOf("ride" to link.localId,"key" to link.key))
            .build()
        WorkManager.getInstance(ctx).enqueueUniqueWork("ride-"+link.key,ExistingWorkPolicy.KEEP,task)
    }
}

class RideBackupWorker(context:Context,params:WorkerParameters):CoroutineWorker(context,params) {
    override suspend fun doWork():Result=withContext(Dispatchers.IO) {
        val app=applicationContext as RidgeApp
        val db=app.journal
        val id=inputData.getLong("ride",-1)
        val meta=db.links()[id]?:return@withContext Result.success()
        if(meta.key!=inputData.getString("key") || meta.state!=SyncState.WAITING)return@withContext Result.success()
        val owner=RideSync.capture(app)
        if(!meta.canSend(owner)){
            db.setSync(id,SyncState.LOCAL)
            return@withContext Result.success()
        }
        try {
            val ride=db.saved().firstOrNull{it.id==id}?:return@withContext Result.success()
            RideBackupApi(app).uploadConfirmed(UUID.fromString(owner!!.id),db,ride,automatic=true)
            Result.success()
        } catch(e:CancellationException){ throw e }
        catch(e:Exception){
            val transient=if(e is BackupFailure)e.status==429 || e.status in 500..599 else e is IOException
            if(transient && runAttemptCount<6)Result.retry() else {
                db.setSync(id,SyncState.FAILED)
                Result.failure()
            }
        }
    }
}
