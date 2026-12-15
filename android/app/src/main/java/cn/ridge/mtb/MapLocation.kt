package cn.ridge.mtb

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Build
import android.os.CancellationSignal
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.delay
import kotlin.math.ceil

private fun Context.canLocate()=precise() || ContextCompat.checkSelfPermission(this,
    Manifest.permission.ACCESS_COARSE_LOCATION)==PackageManager.PERMISSION_GRANTED

internal fun Location.forMap()=if(hasAccuracy())Fix(latitude,longitude,null,accuracy,time,
    elapsedRealtimeNanos/1_000_000L) else null

@Stable
internal class MapLocation {
    var fix by mutableStateOf<Fix?>(null)
    var following by mutableStateOf(false)
    var browsing by mutableStateOf(false)
        private set
    private var restoreFollow=false
    fun pan(){
        if(!browsing)restoreFollow=following
        browse()
        browsing=true
    }
    // A pan pauses a requested camera mode. Do not ask for fresh permissions,
    // resume a cancelled cold start, or use a stale fix when the timer fires.
    fun recenter(now:Long=SystemClock.elapsedRealtime()){
        if(!browsing)return
        fix=fix.freshMapFix(now)
        if(restoreFollow && fix!=null){
            seek()
            observe(null,now)
        }else overview()
    }
    var request by mutableIntStateOf(0)
    var seeking by mutableStateOf(false)
        private set
    private var timedOut by mutableStateOf(false)
    val wantsPosition get()=seeking || timedOut || following
    var blocked by mutableStateOf("")
    var message by mutableStateOf("")
    var locate:()->Unit={}
    fun seek(){
        browsing=false
        timedOut=false
        seeking=true
        message="正在定位…"
    }
    fun unavailable(){
        fix=null
        if(seeking || following || timedOut)message="手机定位已关闭"
    }
    fun timeout(){
        if(!seeking)return
        seeking=false
        timedOut=true
        message=timeoutHint
    }
    fun overview(){
        browse()
        request++
    }
    fun browse(){
        browsing=false
        following=false
        seeking=false
        timedOut=false
        message=""
    }
    // A slow first fix can arrive after the timeout. Keep the request alive,
    // unless a drag or an explicit overview has cancelled it.
    private val timeoutHint="暂时无法定位，请到开阔处重试"
    fun observe(next:Fix?,now:Long=SystemClock.elapsedRealtime()){
        fix=chooseMapFix(fix,next,now)
        if((seeking || timedOut) && fix!=null){
            seeking=false
            timedOut=false
            following=true
            request++
        }
        val f=fix
        message=when {
            seeking->"正在定位…"
            timedOut->timeoutHint
            !following->""
            f==null->"位置已过期，正在重新定位"
            f.accuracy>MAX_FIX_ERROR_M->"大致位置 · 误差约 "+ceil(f.accuracy).toInt()+" 米"
            else->"当前位置 · ±"+ceil(f.accuracy).toInt()+" 米"
        }
    }
}

// A short-lived foreground subscription for browsing. Recording has its own
// service and continues with the screen off. No coordinates go into saved state.
@SuppressLint("MissingPermission")
@Composable
internal fun rememberMapLocation(enabled:Boolean=true,autoCenter:Boolean=false):MapLocation {
    val ctx=LocalContext.current
    val manager=remember(ctx){ctx.getSystemService(LocationManager::class.java)}
    val loc=remember{MapLocation()}
    var epoch by remember{mutableIntStateOf(0)}
    var resumed by remember{mutableStateOf(false)}
    var delayed by remember{mutableStateOf(false)}
    var subscribed by remember{mutableStateOf(false)}
    fun start(){
        if(!LocationManagerCompat.isLocationEnabled(manager)){
            loc.blocked="location";return
        }
        loc.seek()
        epoch++
    }
    val ask=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){
        if(ctx.canLocate())start() else loc.blocked="permission"
    }
    SideEffect {
        loc.locate={
            if(!ctx.canLocate())ask.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.ACCESS_FINE_LOCATION))
            else start()
        }
    }
    LifecycleResumeEffect(enabled,epoch){
        resumed=true
        if(delayed && ctx.canLocate() && LocationManagerCompat.isLocationEnabled(manager)){
            loc.seek()
            delayed=false
        }
        val listening=enabled && ctx.canLocate() && LocationManagerCompat.isLocationEnabled(manager)
        subscribed=listening
        if(!listening)loc.unavailable()
        if(!enabled)loc.browse()
        var active=true
        val signals=mutableListOf<CancellationSignal>()
        val listener=object:LocationListener{
            override fun onLocationChanged(location:Location){if(active)loc.observe(location.forMap())}
            override fun onProviderEnabled(provider:String){epoch++}
            override fun onProviderDisabled(provider:String){
                if(!LocationManagerCompat.isLocationEnabled(manager)){
                    loc.unavailable()
                }
            }
            @Deprecated("Legacy Android")
            override fun onStatusChanged(provider:String?,status:Int,extras:Bundle?){}
        }
        if(listening){
            val providers=listOf(LocationManager.GPS_PROVIDER,"fused",LocationManager.NETWORK_PROVIDER)
                .filter{runCatching{manager.isProviderEnabled(it)}.getOrDefault(false)}
            // Query all caches before choosing. A network callback can be newer
            // by a few ms than a much sharper satellite observation.
            val cached=providers.mapNotNull{provider->
                runCatching{manager.getLastKnownLocation(provider)?.forMap()}.getOrNull()
            }
            val now=SystemClock.elapsedRealtime()
            loc.observe(preferredMapFix(cached,now),now)
            val registered=providers.filter{provider->
                runCatching{manager.requestLocationUpdates(provider,
                    if(provider==LocationManager.NETWORK_PROVIDER)5000L else 1000L,0f,listener,Looper.getMainLooper())}.isSuccess
            }
            // Some devices provide no initial callback until the user moves.
            // A foreground request also works for a stationary cold start.
            if(Build.VERSION.SDK_INT>=30 && (loc.seeking || loc.following || loc.fix==null)){
                providers.firstOrNull{it=="fused"}?.let{provider->
                    val signal=CancellationSignal()
                    signals+=signal
                    runCatching{manager.getCurrentLocation(provider,signal,ctx.mainExecutor){p->
                        if(active && p!=null)loc.observe(p.forMap())
                    }}
                }
            }
            if(registered.isEmpty() && loc.fix==null)loc.timeout()
        }
        onPauseOrDispose{
            active=false
            signals.forEach{it.cancel()}
            resumed=false
            runCatching{manager.removeUpdates(listener)}
        }
    }
    LaunchedEffect(autoCenter){if(autoCenter)loc.locate()}
    LaunchedEffect(resumed,enabled,epoch){
        if(resumed && enabled && ctx.canLocate()){
            var waits=0
            while(true){
                delay(1000)
                val available=LocationManagerCompat.isLocationEnabled(manager)
                if(available!=subscribed){
                    // A quick-settings toggle may not invoke a disabled provider.
                    epoch++
                    break
                }
                if(!available){
                    loc.unavailable()
                }else{
                    loc.observe(null)
                    if(loc.fix!=null)waits=0
                    else if(++waits==15 && loc.seeking)loc.timeout()
                    // Re-register stalled providers after 30 seconds. Dragging
                    // cancels follow, so a late fix cannot steal the camera.
                    if(waits>=30 && loc.wantsPosition){
                        epoch++
                        break
                    }
                }
            }
        }
    }
    if(loc.blocked!=""){
        val denied=loc.blocked=="permission"
        AlertDialog(onDismissRequest={loc.blocked=""},containerColor=Near,
            title={Label(if(denied)"允许获取位置" else "手机定位已关闭",19,Paper,true)},
            text={TextBlock(if(denied)"在设置中允许使用期间获取位置，即可在地图上找到自己。" else "请开启手机定位，返回地图后会重新定位。")},
            dismissButton={TextButton(onClick={loc.blocked=""}){Label("取消",15,Muted)}},
            confirmButton={TextButton(onClick={
                loc.blocked=""
                delayed=true
                runCatching{ctx.startActivity(if(denied)Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:"+ctx.packageName)) else Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))}
                    .onFailure{ctx.hint("请在手机设置中开启定位")}
            }){Label("前往设置",15,Accent,true)}})
    }
    return loc
}

@Composable
internal fun MapLocationHint(location:MapLocation,mod:Modifier){
    if(location.message.isNotEmpty())Label(location.message,12,Snow,true,
        mod.panel(16,Night.copy(.88f)).padding(11.dp,7.dp),lines=2)
}
