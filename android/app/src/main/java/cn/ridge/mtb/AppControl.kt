package cn.ridge.mtb

import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal const val CHECK_AUTOMATICALLY="release-auto-v1"
private const val INSTALLATION="count-installation-v1"
private const val LAST_DAY="count-day-v1"
private const val LAST_TRY="count-attempt-v1"
private val cacheKey="release-cache-v1-"+BuildConfig.DISTRIBUTION
private val defaultFeatures=AppFeatures()

// Configuration and statistics are independent. The empty string is the
// opt-out state. Installing, checking or reading settings never creates an ID.
internal fun Store.sharingUse()=str(INSTALLATION).isNotEmpty()
internal fun Store.shareUse(enabled:Boolean){
    if(enabled==sharingUse())return
    set(INSTALLATION,if(enabled)UUID.randomUUID().toString() else "")
    set(LAST_DAY,"")
    set(LAST_TRY,"")
}

private fun businessDay(now:Long)=Instant.ofEpochMilli(now).atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().toString()
internal fun shouldPulse(id:String,lastDay:String,lastAttempt:Long,now:Long):Boolean {
    if(id.isBlank() || lastDay==businessDay(now))return false
    return lastAttempt<=0L || lastAttempt>now || now-lastAttempt>=15*60_000L
}

// Keep in-process throttling independent of changes to the phone clock.
// The first check must work even in the first 15 minutes after boot.
internal fun automaticDue(last:Long?,now:Long)=last==null || now<last || now-last>=15*60_000L

// State is only written from the main thread. The only automatic work here
// runs from the foreground host. A service recording in the background or
// a paused ride does not start an update check or contribute to the count.
internal object ReleaseState {
    private var saved by mutableStateOf<CheckedRelease?>(null)
    var checking by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var automaticAttempt:Long?=null
    private var loaded=false

    val current get()=saved?.takeIf{it.fresh(System.currentTimeMillis())}
    val expiry get()=saved?.let{it.checkedAt+it.config.ttlSeconds*1000L}

    suspend fun restore(store:Store){
        if(loaded)return
        val raw=store.str(cacheKey)
        val restored=withContext(Dispatchers.Default){
            restoredRelease(raw,BuildConfig.DISTRIBUTION,System.currentTimeMillis())
        }
        if(saved==null && restored!=null && restored.fresh(System.currentTimeMillis()))saved=restored
        loaded=true
    }

    fun expire(){
        if(current==null)saved=null
    }

    suspend fun check(store:Store,automatic:Boolean=false){
        if(checking)return
        if(automatic){
            val now=android.os.SystemClock.elapsedRealtime()
            if(!store.flag(CHECK_AUTOMATICALLY) || current!=null || !automaticDue(automaticAttempt,now))return
            automaticAttempt=now
        }
        checking=true
        failed=false
        try{
            val (checked,cache)=fetchRelease(BuildConfig.DISTRIBUTION)
            if(automatic && !store.flag(CHECK_AUTOMATICALLY))return
            // Do not replace a usable response with an older replica.
            val previous=current
            require(previous==null || checked.config.revision>=previous.config.revision)
            saved=checked
            store.set(cacheKey,cache)
        }catch(e:CancellationException){
            throw e
        }catch(_:Exception){
            failed=true
            expire()
        }finally{
            checking=false
        }
    }
}

@Composable
internal fun currentFeatures():AppFeatures=ReleaseState.current?.config?.features?:defaultFeatures

@Composable
internal fun AppControlHost(){
    val nav=LocalNav.current
    val db=nav.store
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val foreground=state==Lifecycle.State.RESUMED
    val idle by remember(nav){derivedStateOf{nav.tracker.ready && nav.tracker.current==null}}
    val automatic=db.flag(CHECK_AUTOMATICALLY)
    val installation=db.str(INSTALLATION)
    val expiry=ReleaseState.expiry

    LaunchedEffect(db,foreground,expiry){
        if(!foreground)return@LaunchedEffect
        ReleaseState.restore(db)
        ReleaseState.expire()
        while(isActive && ReleaseState.current!=null){
            val due=ReleaseState.expiry?:break
            delay((due-System.currentTimeMillis()).coerceIn(1L,60_000L))
            ReleaseState.expire()
        }
    }
    LaunchedEffect(db,foreground,idle,automatic,expiry){
        if(automatic && foreground && idle && expiry==null){
            delay(2400)
            ReleaseState.check(db,automatic=true)
        }
    }
    LaunchedEffect(db,foreground,idle,installation){
        if(!foreground || !idle || installation.isEmpty())return@LaunchedEffect
        delay(3400)
        val now=System.currentTimeMillis()
        if(installation!=db.str(INSTALLATION) ||
            !shouldPulse(installation,db.str(LAST_DAY),db.str(LAST_TRY).toLongOrNull()?:0L,now))return@LaunchedEffect
        db.set(LAST_TRY,now.toString())
        try{
            sendPulse(BuildConfig.DISTRIBUTION,BuildConfig.VERSION_CODE,installation)
            if(db.str(INSTALLATION)==installation)db.set(LAST_DAY,businessDay(now))
        }catch(e:CancellationException){
            throw e
        }catch(_:Exception){
            // No background retries and no durable queue of usage events.
        }
    }
}
