package cn.ridge.mtb

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.*
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.*
import android.os.*
import androidx.compose.runtime.*
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.*
import java.util.concurrent.Executors
import kotlinx.coroutines.sync.withLock
import java.time.Instant

class RidgeApp:Application() {
    val store by lazy {Store(this)}
    val journal by lazy {Journal(this)}
    val tracker by lazy {Tracker(this)}
}

fun Context.precise()=ContextCompat.checkSelfPermission(this,Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
fun Context.gpsEnabled()=runCatching{
    getSystemService(LocationManager::class.java).isProviderEnabled(LocationManager.GPS_PROVIDER)
}.getOrDefault(false)

// A session identifies the owner of a *new* local ride, never permission to record.
internal fun LoginSession?.canOwnRide(now:Instant)=
    this!=null && !pendingLogout && account.expiresAt>now

class Tracker(private val app:RidgeApp) {
    val db=app.journal
    private var captureOwner:CaptureOwner?=null
    private val disk=Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var meter:Meter?=null
    private var counter:LapCounter?=null
    internal var liveLap by mutableStateOf(LiveLap())
        private set
    var current by mutableStateOf<Ride?>(null)
        private set
    var paused by mutableStateOf(false)
        private set
    var speed by mutableDoubleStateOf(0.0)
        private set
    private var approximate:Fix?=null
    private var guideCheck:DeviationCheck?=null
    internal var routeAlert by mutableStateOf<RouteAlert?>(null)
        private set
    var trackedPosition by mutableStateOf<Fix?>(null)
        private set
    var position by mutableStateOf<Fix?>(null)
        private set
    var recovered by mutableStateOf(false)
        private set
    var fault by mutableStateOf("")
        private set
    var busy by mutableStateOf(false)
        private set
    var ready by mutableStateOf(false)
        private set
    val trace=mutableStateListOf<Fix>()
    val history=mutableStateListOf<Ride>()
    private var saver:Job?=null
    private var lastWrite=0L

    init {
        scope.launch {
            runCatching {
                val (old,saved,points)=withContext(disk){
                    val pending=db.unfinished()
                    Triple(pending,db.saved(),pending?.let{db.points(it.id)}?:emptyList())
                }
                history.addAll(saved)
                scope.launch(disk) {
                    val links=db.links()
                    links.values.filter{it.state==SyncState.WAITING}.forEach{RideSync.schedule(app,it)}
                }
                if(old!=null){
                    captureOwner=withContext(disk){db.links()[old.id]?.let{link->link.owner?.let{CaptureOwner(it,link.generation)}}}
                    val restored=withContext(Dispatchers.Default) {
                        LapCounter(old,rideSeries(old,points).toMutableList(),old.comparisonRuns(saved)).apply { restore(old) }
                    }
                    counter=restored
                    liveLap=restored.live(old)
                    trace.addAll(points)
                    meter=Meter(old,SystemClock.elapsedRealtime(),true)
                    current=restored.decorated(old);paused=true
                    recovered=true
                }
            }.onFailure{app.hint("无法读取骑行记录，请检查手机存储空间")}
            ready=true
        }
    }
    private fun Ride.comparisonRuns(saved:List<Ride>)=saved.asSequence()
        .filter{it.trail==trail && it.setup.mode==setup.mode}
        .flatMap{it.laps.asSequence()}.filter{it.gates.size==9}.toList()

    fun begin(trail:Int) {
        if(trail in trails.indices)startRide(trail,app.store.rideSetup())
    }

    // The notification's pause action uses its own PendingIntent. Keep this
    // component-only intent for both starting and stopping the GPS service.
    private val gpsService=Intent(app,TrackService::class.java)
    internal suspend fun beginGps(setup:RideSetup,active:()->Boolean,started:()->Unit) {
        val owner=RideSync.capture(app)?.let{ if(BuildConfig.DEVICE_LAB) it.copy(generation=null) else it }
        if(active() && app.store.flag("gps-consent-v1") && !busy && ready && current==null) {
            startRide(-1,setup,owner)
            if(current!=null)started()
        }
    }

    private fun startRide(trail:Int, setup:RideSetup,owner:CaptureOwner?=null) {
        if(busy || !ready || current!=null)return
        val now=SystemClock.elapsedRealtime()
        captureOwner=owner
        var timestamp=System.currentTimeMillis()
        // An imported activity can be dated in the future. Never move the live clock to match it.
        while(history.any{it.id==timestamp})timestamp++
        val start=Ride(timestamp,trail,setup=setup)
        counter=LapCounter(start,previous=start.comparisonRuns(history))
        meter=Meter(start,now);current=start;paused=false;fault="";position=null;trace.clear()
        update(save=true)
        if(!start.isDemo) requestService()
        schedule()
    }
    private fun schedule(){
        saver?.cancel()
        saver=scope.launch{
            while(current!=null && !paused){
                delay(1000)
                update()
            }
        }
    }
    private fun requestService() {
        val ride=current?:return
        guideCheck=null
        routeAlert=null
        ride.setup.privateId?.let{id->
            scope.launch{
                val path=withContext(disk){db.route(id)?.let(::TrackGeometry)}
                if(path!=null && current?.id==ride.id && !paused)guideCheck=DeviationCheck(path)
            }
        }
        ride.setup.guideRoute?.let{route->
            scope.launch{
                val path=withContext(Dispatchers.IO){runCatching{app.bundledRoute(route)}.getOrNull()}
                if(path!=null && current?.id==ride.id && !paused)guideCheck=DeviationCheck(path)
            }
        }
        runCatching {
            check(app.precise() && app.gpsEnabled())
            ContextCompat.startForegroundService(app,gpsService)
        }.onFailure {fail("请开启手机定位，并允许获取精确位置。")}
    }
    private fun persist(snapshot:Ride,fix:Fix?){
        scope.launch {
            runCatching{withContext(disk){db.commit(snapshot,fix,owner=captureOwner?.id,generation=captureOwner?.generation)}}.onFailure{
                if(current?.id==snapshot.id && !paused)fail("记录已暂停，请检查手机剩余空间。")
            }
        }
    }
    private fun update(fix:Fix?=null,save:Boolean=false) {
        val m=meter?:return
        val now=SystemClock.elapsedRealtime()
        val snapshot=m.snapshot(now)
        val counts=counter?:return
        counts.advance(snapshot,fix,m.lastGood?.let{now-it.monoMs in 0L..4000L}==true)
        val r=counts.decorated(snapshot)
        liveLap=counts.live(r)
        current=r;paused=m.isPaused;speed=m.speedKph(now)
        trackedPosition=m.livePosition(now)
        routeAlert=guideCheck?.update(trackedPosition)
        approximate=if(m.isPaused || m.initial.isDemo)null else approximate.freshMapFix(now)
        position=trackedPosition?:approximate
        if(save || fix!=null || (!paused && now-lastWrite>5000L)){
            lastWrite=now
            persist(r,fix)
        }
    }
    fun onFix(location:Location){
        val m=meter?:return
        if(!location.hasAccuracy() || paused || busy || current?.isDemo!=false)return
        val t=location.elapsedRealtimeNanos/1_000_000L
        val now=SystemClock.elapsedRealtime()
        val gps=location.provider==LocationManager.GPS_PROVIDER
        if(!gps || location.accuracy>MAX_FIX_ERROR_M){
            // Network fixes and broad GPS circles are display-only. Never
            // write a network estimate to a ride.
            approximate=chooseMapFix(approximate,location.forMap(),now)
            position=m.livePosition(now)?:approximate
            return
        }
        if(now-t !in 0L..LIVE_FIX_AGE_MS)return
        val fix=location.rideFix()
        val accepted=m.accept(fix)
        if(m.lastGood===fix)approximate=null
        if(accepted!=null)trace.add(accepted)
        update(fix=accepted)
    }
    private fun Location.rideFix()=Fix(latitude,longitude,
        if(hasAltitude() && (!hasVerticalAccuracy() || verticalAccuracyMeters in 0f..12f))altitude else null,
        accuracy,time,elapsedRealtimeNanos/1_000_000L,if(hasSpeed())speed.toDouble() else null,
        speedErrorMps=if(hasSpeedAccuracy())speedAccuracyMetersPerSecond.toDouble() else null)

    @SuppressLint("MissingPermission")
    private fun collectPendingGps(m:Meter,cutoff:Long){
        if(m.initial.isDemo || m.lastGood==null || !app.precise())return
        val sample=runCatching {
            app.getSystemService(LocationManager::class.java).getLastKnownLocation(LocationManager.GPS_PROVIDER)
        }.getOrNull()?:return
        if(sample.provider!=LocationManager.GPS_PROVIDER || !sample.hasAccuracy())return
        val point=m.acceptAtPause(sample.rideFix(),cutoff)?:return
        trace.add(point)
        update(fix=point)
    }
    fun markLap(){
        if(paused || busy)return
        update()
        val ride=current?:return
        val message=counter?.mark(ride)?:return
        update(save=true)
        app.hint(message)
    }

    fun pause() = pauseRecording(collectGps=true)
    private fun pauseRecording(collectGps:Boolean) {
        val m=meter?:return
        if(paused||busy)return
        val cutoff=SystemClock.elapsedRealtime()
        if(collectGps)collectPendingGps(m,cutoff)
        m.pause(cutoff)
        saver?.cancel()
        counter?.advance(m.snapshot(SystemClock.elapsedRealtime()))
        counter?.pause()
        update(save=true)
        if(current?.isDemo==false)app.stopService(gpsService)
    }
    fun resume(){
        val m=meter?:return
        if(!paused || busy || (current?.isDemo==false && !app.store.flag("gps-consent-v1")))return
        fault="";recovered=false;m.resume(SystemClock.elapsedRealtime())
        update(save=true)
        if(current?.isDemo==false)requestService()
        schedule()
    }
    fun fail(reason:String){
        if(current==null)return
        pauseRecording(collectGps=false)
        fault=reason
    }
    fun attach(name:String) {
        if(current==null || busy)return
        val old=meter?.photo
        meter?.photo=name
        update(save=true)
        if(!old.isNullOrBlank() && old!=name)app.store.file(old).delete()
    }
    fun finish(save:Boolean,callback:(Ride)->Unit){
        if(busy)return
        pause()
        val ride=current?:return
        val r=if(save)counter?.finished(ride)?:ride else ride
        busy=true
        scope.launch{
            val result=runCatching{withContext(disk) {
                if(save) {
                    val owner=captureOwner
                    val consent=owner?.generation?.takeIf{it==RideSync.generation(app,owner.id)}
                    db.commit(r,finished=true,owner=owner?.id,generation=consent)
                    // A scheduling failure must not turn an already committed ride into a failed save.
                    runCatching { db.links()[r.id]?.let{RideSync.schedule(app,it)} }.onFailure { db.setSync(r.id,SyncState.FAILED) }
                    refreshLinks()
                } else db.remove(r.id)
            }}
            if(result.isSuccess){
                if(save)history.add(history.indexOfFirst{it.id<r.id}.let{if(it<0)history.size else it},r) else if(r.photo.isNotBlank())app.store.file(r.photo).delete()
                meter=null;counter=null;liveLap=LiveLap();current=null;trace.clear();speed=0.0;position=null;fault="";recovered=false
                paused=false
            } else fault="无法保存更改，请检查存储空间后重试。"
            busy=false
            if(result.isSuccess)callback(r)
        }
    }
    suspend fun reloadHistory(){
        val rows=withContext(disk){db.saved()}
        history.clear()
        history.addAll(rows)
        refreshLinks()
    }
    fun delete(r:Ride,done:()->Unit){
        if(busy)return
        busy=true
        scope.launch{
            val ok=runCatching{withContext(disk){db.remove(r.id)}}.isSuccess
            if(ok){
                history.remove(r)
                if(r.photo.isNotBlank())app.store.file(r.photo).delete()
            } else app.hint("删除未完成，请重试")
            busy=false
            if(ok)done()
        }
    }
    fun checkpoint(){if(current!=null && !busy) update(save=true)}
}

class TrackService:Service(), LocationListener {
    private val tracker get()=(application as RidgeApp).tracker
    private val manager get()=getSystemService(LocationManager::class.java)
    private var subscribed=false
    override fun onBind(intent:Intent?)=null
    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int{
        if(intent?.action=="pause"){
            tracker.pause();stopSelf();return START_NOT_STICKY
        }
        if(tracker.current?.isDemo!=false || tracker.paused){
            stopSelf();return START_NOT_STICKY
        }
        if(!precise() || !gpsEnabled()){
            tracker.fail("定位权限或 GPS 不可用，记录已暂停。");stopSelf();return START_NOT_STICKY
        }
        try{
            val nm=getSystemService(NotificationManager::class.java)
            val channel=NotificationChannel("record","骑行记录",NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(channel)
            val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java).setAction("record")
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val pause=PendingIntent.getService(this,1,Intent(this,TrackService::class.java).setAction("pause"),PendingIntent.FLAG_IMMUTABLE)
            val notification=NotificationCompat.Builder(this,"record")
                .setContentTitle("RIDGE · 正在记录骑行")
                .setContentText("点此查看骑行数据或结束记录")
                .setSmallIcon(R.drawable.ic_ridge).setContentIntent(open).setOnlyAlertOnce(true)
                .setOngoing(true).setCategory(Notification.CATEGORY_SERVICE).setShowWhen(false)
                .addAction(0,"暂停记录",pause).build()
            if(Build.VERSION.SDK_INT>=29) startForeground(117,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            else startForeground(117,notification)
            if(!subscribed) {
                // Keep a 1 Hz request while accepting slightly early deliveries.
                // A strict 1 s minimum can discard the sample at a bend or at a stop.
                if(Build.VERSION.SDK_INT>=31){
                    val request=LocationRequest.Builder(1000L)
                        .setQuality(LocationRequest.QUALITY_HIGH_ACCURACY)
                        .setMinUpdateIntervalMillis(400L).setMaxUpdateDelayMillis(0L).build()
                    manager.requestLocationUpdates(LocationManager.GPS_PROVIDER,request,mainExecutor,this)
                }else manager.requestLocationUpdates(LocationManager.GPS_PROVIDER,1000L,0f,this,Looper.getMainLooper())
                subscribed=true
                // Auxiliary locations can improve the display inside a valley.
                // onFix accepts only fresh GPS samples into the ride journal.
                for(provider in listOf(LocationManager.NETWORK_PROVIDER,"fused")){
                    runCatching{
                        if(manager.isProviderEnabled(provider)){
                            manager.requestLocationUpdates(provider,if(provider=="fused")2000L else 8000L,0f,this,Looper.getMainLooper())
                            manager.getLastKnownLocation(provider)?.let(tracker::onFix)
                        }
                    }
                }
            }
        }catch(_:Exception){
            tracker.fail("定位失败，请检查手机定位设置，再点「继续」。")
            stopSelf()
        }
        return START_NOT_STICKY
    }
    override fun onLocationChanged(location:Location){tracker.onFix(location)}
    override fun onProviderDisabled(provider:String){if(provider==LocationManager.GPS_PROVIDER)tracker.fail("手机定位已关闭，记录已暂停。")}
    override fun onProviderEnabled(provider:String){}
    @Deprecated("Legacy Android")
    override fun onStatusChanged(provider:String?,status:Int,extras:Bundle?){}
    override fun onDestroy(){
        if(subscribed)runCatching{manager.removeUpdates(this)}
        subscribed=false
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
