package cn.ridge.mtb

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.ContextCompat
import kotlin.math.*
import java.util.UUID

@Composable
fun RecordStart() {
    val n=LocalNav.current
    val tracker=n.tracker
    val current=tracker.current
    val begin=rememberGpsStart(Tab.Start.name)
    var choice by rememberSaveable(n.store.str("simulation-trail")){mutableIntStateOf(n.store.str("simulation-trail").toIntOrNull()?.takeIf{it in trails.indices}?:0)}
    var choose by rememberSaveable{mutableStateOf(false)}
    Column{
        var appearance by rememberSaveable { mutableStateOf(false) }
        if(appearance)AppearancePicker(n.store){appearance=false}
        Bar("骑行记录"){
            ToolbarButton(Ic.Appearance,"外观"){appearance=true}
            Box(Modifier.heightIn(min=48.dp).touch("骑行历史"){n.open("history")}
                .padding(horizontal=4.dp),contentAlignment=Alignment.Center){
                Row(Modifier.panel(22).heightIn(min=38.dp).padding(horizontal=12.dp),verticalAlignment=V){
                    Glyph(Ic.Clock,19,Paper)
                    Gap(5)
                    Label("历史",14,Paper,true)
                }
            }
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())){
            if(current==null)RideSetupPanel(choice,{choose=true},begin)
            else Box(Modifier.padding(16.dp,7.dp).fillMaxWidth().heightIn(min=308.dp).panel(24)){
                PreferenceCover(current.setup.mode.cover,Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Night.copy(.25f),Night.copy(.33f),Night.copy(.97f)))))
                Column(Modifier.fillMaxWidth().padding(19.dp)) {
                    Row(verticalAlignment=V){
                        Tag(if(current.isDemo)"模拟试骑" else "定位记录",Lime,Ink.copy(.9f))
                        Spacer(Modifier.weight(1f))
                        Glyph(Ic.Trail,28,Lime)
                    }
                    Gap(89)
                    Label(if(tracker.paused)"骑行已暂停" else "正在记录",29,DarkColors.title,true)
                    Gap(3)
                    CompositionLocalProvider(LocalRidgeColors provides DarkColors){RideStats(current,25,linkClock=n.tab==Tab.Start)}
                    Gap(18)
                    Action("返回骑行",Modifier.fillMaxWidth(),Ic.Rec,enabled=tracker.ready){
                        n.ride()
                    }
                }
            }
            SectionHead("最近骑行")
            if(tracker.history.isEmpty()) TextBlock("保存骑行后，可在这里回看轨迹和数据。",Muted,14,Modifier.padding(20.dp,8.dp))
            else {
                val links=rememberRideLinks()
                tracker.history.take(3).forEach{RideRow(it,links[it.id])}
            }
            Spacer(Modifier.height(LocalDockSpace.current+12.dp))
        }
    }
    if(choose)Sheet("切换模拟路线",{choose=false}){
        trails.forEach{t->RowItem(if(t.id==choice)Ic.Check else Ic.Trail,t.name,"${t.city} · ${t.grade} · ${t.distance} km"){
            n.store.set("simulation-trail",t.id.toString());choice=t.id;choose=false
        }}
    }
}

@Composable
fun StartOptions(t:Trail,close:()->Unit) {
    val n=LocalNav.current
    val begin=rememberGpsStart("trail/${t.id}",close)
    Sheet("开始骑行",close){
        Column(Modifier.fillMaxWidth().padding(20.dp,10.dp)){
            Row(verticalAlignment=V){
                TinyRoute(t,Modifier.size(64.dp,52.dp));Gap(16)
                Column{Label(t.name,18,bold=true);Label("${t.grade} · ${t.distance} km · 爬升 ${t.up} m",13,Muted)}
            }
            Gap(15)
            TextBlock("在示例路线上体验转向提示和码表，无需定位。请勿用于实地导航。",Body,14)
            Gap(14)
            Action("开始模拟试骑",Modifier.fillMaxWidth(),Ic.Play){
                close();n.tracker.begin(t.id);n.ride()
            }
            Gap(17);RuleLine();Gap(16)
            TextBlock("${n.store.rideSetup().mode.title}将按实际位置记录轨迹。锁屏后继续记录，暂停或结束时停止定位。",Muted,14)
            Gap(12)
            Action("开始记录",Modifier.fillMaxWidth(),Ic.Locate,Soft,Paper,action=begin)
        }
    }
}

@Composable
internal fun rememberGpsStart(destination:String,dismiss:()->Unit={},routeId:Int?=null,privateId:Long?=null):()->Unit {
    val n=LocalNav.current
    val tracker=n.tracker
    val ctx=LocalContext.current
    var showSettings by rememberSaveable{mutableStateOf("")}
    var consent by rememberSaveable{mutableStateOf(false)}
    val onStart by rememberUpdatedState(dismiss)
    val scope=rememberCoroutineScope()
    var checking by remember{mutableStateOf(false)}
    fun run(){
        when{
            n.top!=destination->return
            !n.store.flag("gps-consent-v1")->consent=true
            !ctx.precise()->showSettings="permission"
            !ctx.gpsEnabled()->showSettings="location"
            tracker.current!=null->{
                if(tracker.paused)tracker.resume()
                onStart();n.ride()
            }
            else->scope.launch {
                if(checking)return@launch
                checking=true
                try {
                    tracker.beginGps(n.store.rideSetup().copy(guideRoute=routeId,privateId=privateId),{n.top==destination}){
                        onStart();n.ride()
                    }
                } finally { checking=false }
            }
        }
    }
    val notify=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){run()}
    val afterFix={
        if(Build.VERSION.SDK_INT>=33 && ContextCompat.checkSelfPermission(ctx,Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED &&
            !n.store.flag("notificationAsked")) {
            n.store.set("notificationAsked",true)
            notify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }else run()
    }
    val ask=rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()){
        if(n.top==destination){if(ctx.precise())afterFix() else showSettings="permission"}
    }
    if(showSettings!="" && n.top==destination){
        val denied=showSettings=="permission"
        AlertDialog(onDismissRequest={showSettings=""},containerColor=Near,
            title={Label(if(denied)"需要精确位置" else "请打开手机定位",20,Paper,true)},
            text={TextBlock(if(denied)"请在设置中允许 RIDGE 在使用期间获取精确位置，以便记录骑行轨迹。"
                else "当前无法使用 GPS。打开系统定位后，返回这里重新开始。")},
            dismissButton={TextButton(onClick={showSettings=""}){Label("取消",15,Muted)}},
            confirmButton={TextButton(onClick={
                showSettings=""
                runCatching{ctx.startActivity(if(denied)Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,Uri.parse("package:${ctx.packageName}"))
                else Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))}.onFailure{ctx.hint("请在手机设置中检查定位权限")}
            }){Label("前往设置",15,Accent,true)}})
    }
    fun begin(){
        if(n.top!=destination || !tracker.ready || tracker.busy || checking)return
        if(!n.store.flag("gps-consent-v1")){consent=true;return}
        val permissions={
            when{
                !ctx.precise()->ask.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION,Manifest.permission.ACCESS_FINE_LOCATION))
                !ctx.gpsEnabled()->showSettings="location"
                else->afterFix()
            }
        }
        if(tracker.current!=null)permissions()
        else if(ctx.precise() && ctx.gpsEnabled() && (Build.VERSION.SDK_INT<33 ||
            n.store.flag("notificationAsked") ||
            ContextCompat.checkSelfPermission(ctx,Manifest.permission.POST_NOTIFICATIONS)==PackageManager.PERMISSION_GRANTED))run()
        else permissions()
    }
    if(consent && n.top==destination){
        AlertDialog(onDismissRequest={consent=false},containerColor=Near,
            title={Label("允许记录精确骑行轨迹？",19,bold=true)},
            text={TextBlock("为了计算里程、用时和分段成绩，骑行中会持续记录精确位置、时间和海拔，包括锁屏期间。轨迹可能暴露住址和行程。默认仅保存在本机，云备份需另行同意。可在设置撤回，在骑行报告中导出或删除。")},
            dismissButton={TextButton(onClick={consent=false}){Label("暂不记录",15,Body)}},
            confirmButton={TextButton(onClick={
                consent=false;n.store.set("gps-consent-v1",true);begin()
            }){Label("同意并继续",15,Accent,true)}})
    }
    return ::begin
}

@Composable
internal fun RideStats(r:Ride,sz:Int=31,linkClock:Boolean=false,live:LiveLap?=null) {
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val small=maxWidth<325.dp
        val size=if(small)min(sz,24) else sz
        Row(Modifier.fillMaxWidth(),verticalAlignment=V) {
            @Composable fun cell(label:String,value:String,weight:Float,max:Int=size) {
                Column(Modifier.weight(weight),horizontalAlignment=H){
                    Label(label,12,Muted)
                    Gap(5)
                    Num(value,max,if(linkClock && label=="骑行时间")
                        Modifier.ridgeElement("ride-clock",order=3f) else Modifier)
                }
            }
            cell("距离 (km)",r.kmText,1.02f,if(r.km>=100)size-4 else size)
            Box(Modifier.size(1.dp,43.dp).background(Rule))
            cell("骑行时间",hms(r.seconds),1.35f)
            Box(Modifier.size(1.dp,43.dp).background(Rule))
            if(r.setup.mode.downhill && live!=null && live.active)
                cell("本趟下降 (m)",if(r.hasElevation)live.descent.roundToInt().toString() else "—",.96f)
            else cell("累计${r.verticalName} (m)",r.verticalText,.96f)
        }
    }
}


@Composable
fun LiveRide() {
    val n=LocalNav.current
    val tr=n.tracker
    val r=tr.current?:return
    val t=trails.getOrNull(r.trail)
    val privateGuide by produceState<TrackGeometry?>(null,r.id){
        r.setup.privateId?.let { id->value=withContext(Dispatchers.IO){tr.db.route(id)?.let(::TrackGeometry)} }
    }
    val guide=privateGuide?:mappedGeometry(r.setup.guideRoute)
    val app=LocalContext.current
    val view=LocalView.current
    var locked by rememberSaveable{mutableStateOf(false)}
    var confirm by rememberSaveable{mutableStateOf(false)}
    var discard by rememberSaveable{mutableStateOf(false)}
    var overview by rememberSaveable{mutableStateOf(false)}
    var browsing by remember(r.id){mutableStateOf(false)}
    var refit by remember(r.id){mutableIntStateOf(0)}
    var light by rememberSaveable{mutableStateOf(n.store.flag("map-light"))}
    var onlineSelected by rememberSaveable(r.id){mutableStateOf(!r.isDemo && BuildConfig.MAPBOX_AVAILABLE && (r.setup.guideRoute!=null || n.store.flag("mapbox-live",true)))}
    val online=n.store.mapAllowed(onlineSelected)
    var layers by remember{mutableStateOf(false)}
    var sound by rememberSaveable{mutableStateOf(false)}
    var unlock by remember{mutableStateOf(false)}
    var photoMenu by rememberSaveable{mutableStateOf(false)}
    var adding by remember{mutableStateOf(false)}
    val gps=rememberGpsStart("live")
    val scope=rememberCoroutineScope()
    val paused=tr.paused
    val currentColor by animateColorAsState(if(paused)Sunny else Accent,tween(150),label="Recording state")
    val haptic=LocalHapticFeedback.current
    val pager=rememberPagerState{2}
    val lap=tr.liveLap
    var showLaps by rememberSaveable(r.id){mutableStateOf(false)}
    var lastCount by rememberSaveable(r.id){mutableIntStateOf(r.laps.size)}
    var best by rememberSaveable(r.id){mutableStateOf(false)}
    LaunchedEffect(r.laps.size){
        if(r.laps.size>lastCount && !locked && !confirm && r.laps.last().improved){
            best=true
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }
        lastCount=r.laps.size
    }
    fun canFold()=n.top=="live" && !locked && !tr.busy && !confirm && !discard && !adding && !pager.isScrollInProgress
    fun fold(){
        if(n.top=="live" && !locked && !tr.busy && !adding)n.back()
    }
    val distanceToCue=(120-r.distance%480+480)%480
    val deviation=tr.routeAlert
    var locatePaused by rememberSaveable(r.id,paused){mutableStateOf(false)}
    val pauseMap=rememberMapLocation(enabled=paused && locatePaused && !r.isDemo)
    val position=if(paused && locatePaused)pauseMap.fix else tr.position
    val approximate=position!=null && tr.trackedPosition==null
    val signal=position?.accuracy?.let{ceil(it).toInt()}
    val signalColor=when{
        paused->Sunny
        r.isDemo->Accent
        approximate || signal==null || signal>15 || deviation!=null->Sunny
        else->Accent
    }
    val speed=tr.speed.takeIf{!paused && (r.isDemo || tr.trackedPosition!=null && r.hasDistance)}
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()){bmp->
        if(bmp!=null)scope.launch{
            adding=true
            val filename=withContext(Dispatchers.IO){
                runCatching{n.store.storeBitmap(bmp,"ride_${UUID.randomUUID()}.jpg")}.getOrNull()
            }
            if(filename!=null && tr.current?.id==r.id){tr.attach(filename);app.hint("照片已添加到骑行记录")}
            else app.hint("照片保存失败")
            adding=false
        }
    }
    val gallery=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){uri->
        if(uri!=null)scope.launch{
            adding=true
            val name=n.store.importPhoto(uri)
            if(name!=null && tr.current?.id==r.id){tr.attach(name);app.hint("照片已添加到骑行记录")}
            else app.hint("无法读取这张照片")
            adding=false
        }
    }
    DisposableEffect(view,paused){
        val before=view.keepScreenOn
        if(!paused)view.keepScreenOn=true
        onDispose{view.keepScreenOn=before}
    }
    LaunchedEffect(paused,tr.fault){
        if(paused)locked=false
        if(tr.fault.isNotEmpty()){confirm=false;discard=false}
    }
    val ping=remember(sound){if(sound)runCatching{ToneGenerator(AudioManager.STREAM_MUSIC,45)}.getOrNull() else null}
    DisposableEffect(ping){onDispose{ping?.release()}}
    LaunchedEffect(sound,distanceToCue<=30){
        if(sound && !paused)ping?.startTone(ToneGenerator.TONE_PROP_BEEP,150)
    }
    BackHandler(enabled=n.top=="live") {
        if(locked)unlock=true else if(pager.currentPage==1)scope.launch{pager.animateScrollToPage(0)} else fold()
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Base)){
        val compact=maxHeight<740.dp
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()){
            Row(Modifier.fillMaxWidth().heightIn(min=51.dp).pagePull(enabled=::canFold).padding(horizontal=9.dp),verticalAlignment=V) {
                if(!locked)RoundIcon(Ic.Down,"收起记录页",action=::fold)
                else Box(Modifier.size(44.dp),contentAlignment=Alignment.Center){Glyph(Ic.Lock,19,Accent)}
                Column(Modifier.weight(1f).then(if(locked)Modifier else Modifier.touch("分趟成绩"){showLaps=true})){
                    Label(r.setup.mode.label+" · "+when{
                        paused->"已暂停"
                        lap.active->"第 ${lap.number} 趟"
                        !r.setup.auto->"骑行中"
                        r.laps.isEmpty()->"等待下坡"
                        else->"转场中"
                    },16,currentColor,true)
                    Label((t?.name?:r.setup.guideRoute?.let{trailFor(it).name}?:r.setup.bike)+"  ·  已完成 ${r.laps.size} 趟",11,Muted)
                }
                if(!paused || r.isDemo){
                    Box(Modifier.size(15.dp).ridgeElement("ride-dot",order=3f).panel(8,signalColor.copy(.18f)),contentAlignment=Alignment.Center){Dot(signalColor,7)}
                    Gap(4)
                    Label(when{r.isDemo->"模拟试骑";signal==null->"定位中";else->"±${signal} m"},12,Body,true)
                }
                if(!locked && !r.isDemo && BuildConfig.PREVIEW_WEATHER)RideWeatherButton(position)
                if(!locked)Box{
                    RoundIcon(Ic.Camera,"添加骑行照片",tint=if(adding)Muted else Paper,iconSize=21){if(!adding)photoMenu=true}
                    if(r.photo.isNotEmpty())Box(Modifier.align(Alignment.TopEnd).padding(6.dp)){Dot(n=6)}
                }
            }
            if(tr.fault.isNotEmpty())TextBlock(tr.fault,Sunny,13,Modifier.padding(horizontal=17.dp,vertical=4.dp))
            HorizontalPager(pager,Modifier.weight(1f).fillMaxWidth(),userScrollEnabled=!locked && (!online || pager.currentPage==1)){ page->
                if(page==1)Cockpit(r,lap,speed,locked){showLaps=true}
                else RideMapSheet(r,lap,speed,locked,paused,n.top=="live" && pager.currentPage==0,{showLaps=true},{scope.launch{pager.animateScrollToPage(1)}}){bigMap,surfaceHeight,togglePanel->
            Box(Modifier.fillMaxSize().pagePull{canFold() && !online}){
                if(t!=null)DemoTerrain(t,r.distance,Modifier.fillMaxSize(),light,overview)
                else if(online){
                    // Use the immutable snapshot backing the state list. Comparing
                    // two full paths on the main thread is expensive on long rides.
                    val count=tr.trace.size
                    val data by produceState<TrackGeometry?>(null,r.id,count){
                        val sample=tr.trace.toList()
                        value=withContext(Dispatchers.Default){TrackGeometry(sample)}
                    }
                    // Leave the status card and sheet clear of the SDK's attribution.
                    data?.let{
                        TrackSurface(it,true,Modifier.fillMaxSize(),follow=!overview,request=refit,recording=true,position=position,
                            bright=light,guide=guide,immersive=true,surfaceHeight=surfaceHeight,
                            restoreDelay=recenterDelayMs(true,paused),
                            onRestore={if(!paused){browsing=false;refit++}},
                            onBrowse={browsing=true})
                    }
                    if(locked)Box(Modifier.fillMaxSize().pointerInput(Unit){
                        awaitPointerEventScope {while(true)awaitPointerEvent().changes.forEach{it.consume()}}
                    })
                }else {
                    val sample=remember(r.id,tr.trace.size){tr.trace.toList()}
                    TracePlot(sample,Modifier.fillMaxSize(),!overview,light,true,position=position,recording=true,guide=guide)
                }
                if(!online)Box(Modifier.fillMaxWidth().fillMaxHeight(.37f).background(Brush.verticalGradient(listOf(Night.copy(.61f),Color.Transparent))))
                val important=paused || approximate || signal==null || signal>15 || deviation!=null
                if(t==null && !important && guide!=null && !bigMap){
                    Row(Modifier.padding(12.dp,9.dp).panel(15,Night.copy(.85f)).padding(12.dp,7.dp),verticalAlignment=V){
                        Box(Modifier.size(14.dp,3.dp).background(Color(0xffc698ff)))
                        Gap(6);Label("计划",12,Snow,true);Gap(12)
                        Box(Modifier.size(14.dp,3.dp).background(Lime))
                        Gap(6);Label("已骑",12,Snow,true)
                    }
                }
                if(t!=null || important)Row(Modifier.padding(start=12.dp,end=if(t==null && !locked)72.dp else 12.dp,top=9.dp,bottom=9.dp)
                    .panel(18,Base.copy(.94f)).border(1.dp,Paper.copy(.12f),RoundedCornerShape(18.dp))
                    .padding(horizontal=13.dp,vertical=7.dp),
                    verticalAlignment=V){
                    if(t!=null){
                        Glyph(if(paused)Ic.Pause else Ic.Turn,37,Accent,paused,stroke=2.7f)
                        Gap(16)
                        Column(Modifier.weight(1f)){
                            if(paused)Label("模拟已暂停",18,Sunny,true)
                            else Num("${distanceToCue.roundToInt()}",34,c=Accent,unit="m",unitSize=20)
                            Label("模拟 · 右转进入${t.section}",14,Paper,true)
                        }
                        Box(Modifier.size(1.dp,37.dp).background(Rule))
                        Gap(5)
                        if(!locked)RoundIcon(if(sound)Ic.Speaker else Ic.Silent,"模拟转向提示音",iconSize=24){
                            sound=!sound;app.hint(if(sound)"已开启模拟转向提示音" else "已静音")
                        } else Glyph(Ic.Lock,22,Accent)
                    }else{
                        Glyph(Ic.Locate,22,signalColor)
                        Gap(13)
                        Column(Modifier.weight(1f)){
                            Label(when{
                                paused && locatePaused->"记录已暂停"
                                tr.recovered->"已恢复上次骑行" 
                                paused->"记录已暂停"
                                approximate->"大致位置"
                                signal==null && r.fixes>0->"定位信号中断"
                                signal==null->"正在定位"
                                signal>15->"定位精度较低"
                                deviation!=null->if(deviation.previouslyOnRoute)"已偏离路线" else "尚未进入路线"
                                browsing->"正在浏览地图"
                                overview->"全程轨迹"
                                else->"跟随当前位置"
                            },15,signalColor,true)
                            Gap(3)
                            Label(when{
                                paused && locatePaused->pauseMap.message.ifEmpty{"浏览地图不会写入里程"}
                                tr.recovered->"点「继续」接着记录"
                                paused->"继续骑行后将重新定位"
                                approximate->"等待 GPS 信号稳定，暂不计里程"
                                signal==null && r.fixes>0->"信号恢复后自动接着记录"
                                signal==null->"请在室外开阔处稍候"
                                signal>15->"位置误差约 $signal 米，轨迹可能有偏差"
                                deviation!=null->"距路线约 "+(if(deviation.metres<1000)"${deviation.metres} 米" else decimal(deviation.metres/1000.0)+" 公里")+"，按实际位置记录"
                                browsing->"点右下角定位按钮恢复跟随"
                                guide!=null->"紫色虚线为路线，绿色为已骑轨迹"
                                else->"${r.setup.mode.title} · ${r.fixes} 个轨迹点"
                            },13,Body)

                        }
                    }
                }
                if(!locked){
                    if(togglePanel!=null)Row(Modifier.align(Alignment.BottomStart).padding(start=13.dp,bottom=if(t==null)40.dp else 14.dp)
                        .panel(22,Night.copy(.89f)).touch(action=togglePanel).heightIn(min=44.dp).padding(horizontal=13.dp),verticalAlignment=V){
                        Glyph(if(bigMap)Ic.Ahead else Ic.Expand,17,Snow);Gap(6)
                        Label(if(bigMap)"展开数据" else "收起数据",13,Snow,true)
                    }
                    Column(Modifier.align(Alignment.BottomEnd).padding(end=16.dp,bottom=if(t==null)40.dp else 14.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                        RoundIcon(if(overview || browsing || r.fixes==0 && guide==null)Ic.Locate else Ic.Trail,
                            if(browsing)"恢复位置跟随" else if(overview || r.fixes==0 && guide==null)"跟随位置" else "全程视野",
                            bg=Night.copy(.91f),tint=if(browsing)Lime else Snow,size=44){
                            overview=if(browsing || r.fixes==0 && guide==null)false else !overview
                            if(paused && t==null && !overview){
                                locatePaused=true
                                pauseMap.locate()
                            }
                            browsing=false
                            refit++
                        }
                        RoundIcon(Ic.Layers,"切换图层",bg=Night.copy(.91f),tint=Snow,size=41){
                            if(t==null && BuildConfig.MAPBOX_AVAILABLE)layers=true else light=!light
                        }
                    }
                }
            }
                }
            }
            Column(Modifier.fillMaxWidth().ridePanel().padding(horizontal=16.dp),horizontalAlignment=H) {
                Row(Modifier.fillMaxWidth().heightIn(min=44.dp),verticalAlignment=V,horizontalArrangement=Arrangement.Center){
                    listOf("地图","码表").forEachIndexed{index,title->
                        val active=pager.currentPage==index
                        val tabColor by animateColorAsState(if(active)Moss else Color.Transparent,tween(165),label="Ride view")
                        Box(Modifier.height(44.dp).then(if(locked)Modifier else Modifier.touch("切换到$title"){
                            scope.launch{pager.animateScrollToPage(index)}
                        }),contentAlignment=Alignment.Center){
                            Row(Modifier.panel(16,tabColor).padding(horizontal=17.dp,vertical=6.dp),verticalAlignment=V){
                                Glyph(if(index==0)Ic.Map else Ic.Clock,15,if(active)Accent else Muted)
                                Gap(6);Label(title,13,if(active)Accent else Muted,active)
                            }
                        }
                    }
                }
                val buttonSize=if(compact)53 else 60
                if(locked) {
                    Action("解除防误触锁定",Modifier.fillMaxWidth(),Ic.Lock,Soft,Accent,height=buttonSize){unlock=true}
                }else Row(Modifier.fillMaxWidth(),verticalAlignment=V,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                    AnimatedVisibility(!paused,enter=expandHorizontally(tween(145))+fadeIn(tween(110)),
                        exit=shrinkHorizontally(tween(145))+fadeOut(tween(100))){
                        Box(Modifier.size(buttonSize.dp).panel(18,Soft).desc("防误触锁定").touch{
                            locked=true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        },contentAlignment=Alignment.Center){Glyph(Ic.Lock,23)}
                    }
                    Action(if(paused)"继续" else "暂停",Modifier.weight(1f),if(paused)Ic.Play else Ic.Pause,enabled=!tr.busy,height=buttonSize,textSize=19){
                        val before=tr.paused
                        when{!before->tr.pause();r.isDemo->tr.resume();else->gps()}
                        if(before!=tr.paused)haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    if(paused)Action("结束",Modifier.weight(1f),Ic.Stop,Soft,Alert,!tr.busy && !adding,buttonSize,18){
                        if(tr.paused)confirm=true
                    }else Action(if(lap.active)"分趟" else "起趟",Modifier.width(79.dp),bg=Soft,tint=Paper,
                        enabled=!tr.busy,height=buttonSize,textSize=16) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        tr.markLap()
                    }
                }
                Gap(if(compact)9 else 13)
            }
        }
    }
    if(showLaps)LiveResults(r){showLaps=false}
    if(best && !confirm && !showLaps) {
        val result=r.laps.lastOrNull()
        if(result!=null)Sheet("刷新个人最佳",{best=false}){
            Column(Modifier.fillMaxWidth().padding(18.dp),horizontalAlignment=H){
                Glyph(Ic.Badge,45,Accent)
                Gap(9);Label("第 ${r.laps.size} 趟 · 同一路段",15,Body)
                Num(lapTime(result.duration),58,c=Accent)
                result.priorBestMs?.let{Label("比此前最佳快 ${decimal((it-result.duration)/1000.0)} 秒",15,Body)}
                Gap(18)
                Action("查看分趟成绩",Modifier.fillMaxWidth(),Ic.List){best=false;showLaps=true}
                Gap(8)
                Action("返回骑行",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){best=false}
            }
        }
    }
    if(layers)MapLayers(online,{layers=false},{
        n.store.set("mapbox-live",false);onlineSelected=false;browsing=false
    }){
        n.store.set("mapbox-live",true);onlineSelected=true;browsing=false;refit++
    }
    if(unlock)Confirm("解除锁定？","解锁后可以暂停记录或切换地图。","解锁",{unlock=false}){locked=false;unlock=false}
    if(photoMenu)Sheet("骑行照片",{photoMenu=false}){
        if(r.photo!="")LocalPhoto(r.photo,Modifier.fillMaxWidth().padding(18.dp).height(179.dp).panel(14))
        TextBlock("每次骑行可添加一张照片。请停车后操作。",Muted,13,Modifier.padding(18.dp,8.dp))
        RowItem(Ic.Camera,"拍照","保存小尺寸照片"){
            photoMenu=false
            runCatching{camera.launch(null)}.onFailure{app.hint("未找到相机，请从相册选择")}
        }
        RowItem(Ic.Plus,"从相册选择"){
            photoMenu=false;runCatching{gallery.launch("image/*")}.onFailure{app.hint("无法打开相册")}
        }
        if(r.photo!="")RowItem(Ic.Trash,"移除照片",color=Alert){tr.attach("");photoMenu=false}
    }
    if(confirm)Sheet("结束这次骑行？",{if(!tr.busy)confirm=false}){
        Column(Modifier.padding(horizontal=19.dp,vertical=9.dp)){
            Gap(12);RideStats(r,26);Gap(16)
            Label("${r.setup.mode.title}  ·  ${r.setup.bike}  ·  已完成 ${r.laps.size} 趟",13,Body)
            Gap(7)
            when{
                r.isDemo->TextBlock("模拟记录会单独标记，不计入个人真实里程。",Muted,13)
                r.fixes==0->TextBlock("尚未获得轨迹点。可以保存计时结果，或返回后继续等待定位。",Sunny,13)
                else->TextBlock("轨迹和骑行数据将保存在这台手机上。",Muted,13)
            }
            Gap(17)
            var button by remember{mutableStateOf<Offset?>(null)}
            Action(if(tr.busy)"保存中…" else "保存骑行",Modifier.fillMaxWidth().onGloballyPositioned{
                button=it.positionInWindow()+it.size.toSize().center
            },Ic.Check,enabled=!tr.busy){
                tr.finish(true){ride->
                    n.savedRide=ride.id
                    n.saveOrigin=button
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    n.root(Tab.Start);n.report(ride.id)
                }
            }
            Gap(10)
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Action("放弃记录",Modifier.weight(1f),bg=Soft,tint=Alert,enabled=!tr.busy){confirm=false;discard=true}
                Action("返回",Modifier.weight(1f),bg=Soft,tint=Paper,enabled=!tr.busy){confirm=false}
            }
        }
    }
    if(discard)Confirm("放弃本次骑行？","未保存的记录、轨迹和本次骑行的照片将被删除。","确认放弃",{discard=false}){
        tr.finish(false){n.root(Tab.Start)}
    }
}

