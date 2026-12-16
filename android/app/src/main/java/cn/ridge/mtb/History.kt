package cn.ridge.mtb

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

fun Ride.name()=when {
    id==EXAMPLE_ID->"青岚山 · 北坡林道"
    isDemo->trails[trail].name
    else->setup.guideRoute?.let{trailById(it)?.name}?:setup.mode.title
}
fun Ride.fullDate()=Instant.ofEpochMilli(id).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("yyyy.MM.dd  HH:mm"))
// Lab samples contain complete track data, unlike a simulated ride in the recorder.
// Keep their origin visible after a restore and in the recent rides list.
internal fun Ride.simulated(source:String?)=isDemo || source==LAB_RIDE

@Composable
internal fun rememberRideLinks():Map<Long,RideLink>{
    val tracker=LocalNav.current.tracker
    val revision by syncRevision.collectAsState()
    val links by produceState<Map<Long,RideLink>>(emptyMap(),revision,tracker.history.size) {
        value=withContext(Dispatchers.IO){tracker.db.links()}
    }
    return links
}

@Composable
internal fun RideRow(ride:Ride,link:RideLink?){
    val nav=LocalNav.current
    Row(Modifier.fillMaxWidth().touch{nav.report(ride.id)}.padding(horizontal=19.dp,vertical=13.dp),verticalAlignment=V){
        Box(Modifier.size(69.dp,62.dp).panel(15,Soft),contentAlignment=Alignment.Center){
            when{
                ride.photo!=""->RideImage(0,"骑行照片",Modifier.fillMaxSize(),file=ride.photo,maxEdge=320)
                ride.isDemo->{
                    Thumb(R.drawable.night,Modifier.fillMaxSize())
                    TinyRoute(trails[ride.trail],Modifier.size(52.dp,42.dp))
                }
                else->Glyph(Ic.Trail,31,Accent)
            }
        }
        Gap(13)
        Column(Modifier.weight(1f)){
            Label("${ride.name()} · ${if(ride.isDemo)"模拟" else when(link?.source){LAB_RIDE->"内测模拟";"gpx"->"GPX";"fit"->"FIT";"cloud"->"已恢复";"gps"->"GPS";else->"本机"}}",15,Paper,true)
            Gap(4)
            Label("${ride.kmText} km    ${hms(ride.seconds)}    ↑ ${ride.upText} m",13,Body)
            Gap(3);Label(ride.fullDate(),12,Muted)
            if(!ride.isDemo){
                val state=link?.state?:SyncState.LOCAL
                Label(state.label,13,if(state==SyncState.FAILED)Sunny else if(state==SyncState.SYNCED)Accent else Body,
                    mod=Modifier.touch{nav.open("backup")}.heightIn(min=44.dp).padding(top=10.dp))
            }
        }
        Glyph(Ic.Arrow,17,Muted)
    }
}

@Composable
fun History(){
    val n=LocalNav.current
    val links=rememberRideLinks()
    var filter by rememberSaveable{mutableIntStateOf(0)}
    Column {
        Bar("骑行历史",n::back){
            RoundIcon(Ic.File,"导入 GPX 或 FIT"){n.open("library")}
            Label("轨迹备份",15,Accent,true,Modifier.touch{n.open("backup")}.padding(14.dp))
        }
        Box(Modifier.fillMaxWidth().padding(16.dp,5.dp)){
            SegmentControl(listOf("全部","实骑","模拟试骑"),filter){filter=it}
        }
        FilterPages(filter){section->
            val rides=n.tracker.history.filter{r->
                section==0 || ((!BuildConfig.DEVICE_LAB || r.isDemo || r.id in links) &&
                    (section==2)==r.simulated(links[r.id]?.source))
            }
            LazyColumn(contentPadding=PaddingValues(bottom=LocalDockSpace.current)) {
                if(section!=2 && rides.any{!it.isDemo})item{
                    RowItem(Ic.Badge,"骑行分析","周报、月报与同路线对比"){n.open("insights")}
                    RuleLine()
                }
                if(rides.isEmpty())item{
                    Empty(Ic.Rec,"暂无骑行记录","开始并保存一次骑行，里程和轨迹就会显示在这里。","去记录"){
                        n.root(Tab.Start)
                    }
                }
                items(rides,key={it.id}){r->RideRow(r,links[r.id]);RuleLine(Modifier.padding(horizontal=19.dp))}
            }
        }
    }
}

@Composable
fun RideReport(id:Long){
    val n=LocalNav.current
    val tracker=n.tracker
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val example=id==EXAMPLE_ID
    val ride=if(example)exampleRide else tracker.history.firstOrNull{it.id==id}
    var tab by rememberSaveable(id){mutableIntStateOf(0)}
    var chosen by rememberSaveable(id){mutableIntStateOf(-1)}
    var delete by remember{mutableStateOf(false)}
    var writing by remember{mutableStateOf(false)}
    var warn by rememberSaveable{mutableStateOf(false)}
    var expanded by rememberSaveable{mutableStateOf(false)}
    val source by produceState<String?>(null,id,tracker.ready){
        if(!example && tracker.ready)value=withContext(Dispatchers.IO){tracker.db.links()[id]?.source}
    }
    val points by produceState<List<Fix>?>(null,id,tracker.ready){
        if(example)value=emptyList() else if(tracker.ready)value=runCatching{withContext(Dispatchers.IO){tracker.db.points(id)}}.getOrElse{ctx.hint("无法读取轨迹");emptyList()}
    }
    val series by produceState<List<RidePoint>?>(null,ride,points){
        val fixes=points
        if(ride!=null && fixes!=null)value=withContext(Dispatchers.Default){rideSeries(ride,fixes)}
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")){uri->
        if(uri!=null)scope.launch {
            writing=true
            val ok=withContext(Dispatchers.IO){
                runCatching{
                    val data=points?:tracker.db.points(id)
                    requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).bufferedWriter().use{writeGpx(it,data)}
                }.isSuccess
            }
            writing=false
            ctx.hint(if(ok)"已导出 GPX 轨迹" else "导出失败，请检查文件位置或剩余空间")
        }
    }
    Column{
        Bar("骑行报告",n::back) {
            if(ride!=null)RoundIcon(Ic.Share,"分享骑行数据"){
                ctx.sharePlain("RIDGE · ${ride.name()}${if(ride.simulated(source))"（模拟骑行）" else ""}\n骑行 ${ride.kmText} km · ${ride.verticalName} ${ride.verticalText} m\n用时 ${hms(ride.seconds)} · 均速 ${ride.averageText} km/h")
            }
        }
        if(ride==null){
            if(tracker.ready)Empty(Ic.Trail,"记录不可用","这条骑行可能已被删除。")
            return@Column
        }
        fun switch(page:Int) { tab=page }
        ReportTabs(tab){switch(it)}
        FilterPages(tab){page->
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            if(page!=2)ReportHeader(ride,source)
            Column(Modifier.fillMaxWidth().padding(horizontal=16.dp)) {
            Gap(9)
            if(page==0) {
            ReportMap(ride,points,expanded){expanded=!expanded}
            if(!ride.isDemo && !example)RowItem(Ic.Badge,"同路线对比","查看用时、均速和分段进步"){n.open("insights/$id")}
            if(!ride.isDemo && ride.fixes>0) {
                Row(Modifier.fillMaxWidth().touch("查看地图和回放"){n.open("tracks/$id")}
                    .padding(top=14.dp,bottom=4.dp),verticalAlignment=V){
                    Glyph(Ic.Map,19,Accent);Gap(8)
                    Label("回放骑行轨迹",15,Accent,true,Modifier.weight(1f))
                    Glyph(Ic.Arrow,17,Accent)
                }
            }
            if(!ride.isDemo)ride.setup.guideRoute?.let{id->
                SetupRow(Ic.Trail,"计划路线",trailFor(id).name){n.trail(id)}
            }
            if(ride.isDemo){
                Row(Modifier.fillMaxWidth().touch("打开示例路线"){n.trail(ride.trail)}.padding(top=13.dp,bottom=3.dp),verticalAlignment=V) {
                    Glyph(Ic.Trail,18,Accent);Gap(7)
                    Label("查看示例路线",14,Accent,true,Modifier.weight(1f))
                    Glyph(Ic.Arrow,17,Accent)
                }
            }
            Gap(14)
            OverviewNumbers(ride)
            if(ride.canBackUp())SetupRow(Ic.Save,"骑行备份","同步与恢复"){n.open("backup")}
            if(ride.laps.isNotEmpty()){
                Gap(11)
                SetupRow(Ic.Flag,"分趟成绩","${ride.laps.size} 趟"){switch(1)}
            }
            if(ride.isDemo){
                val t=trails[ride.trail]
                var point by rememberSaveable{mutableStateOf<Float?>(null)}
                Gap(15)
                Column(Modifier.fillMaxWidth().panel(19).padding(horizontal=14.dp,vertical=10.dp)){
                    Label("海拔变化 · 示例路线",14,Body,true)
                    Gap(10)
                    ElevationChart(t,point){point=it}
                }
            }
            Gap(13)
            if(ride.isDemo)TextBlock("模拟数据不计入真实里程，不生成 GPX 文件。",Muted,13)
            else TextBlock("轨迹保存在此设备。分享骑行摘要时不会附上位置坐标。",Muted,13)
            }else{
                val all=series
                if(all==null)Label("正在读取轨迹…",14,Muted)
                else if(page==1)ReportLaps(ride,all){chosen=it;switch(2)}
                else RideAnalysis(ride,all,chosen){chosen=it}
            }
            Gap(14)
            Action("写下骑行动态",Modifier.fillMaxWidth(),Ic.Plane){n.open("write/$id")}
            if(page==0){
            if(!ride.isDemo && ride.fixes>0) {
                Gap(12)
                Action("保存为私人路线",Modifier.fillMaxWidth(),Ic.Trail,Soft,Paper,enabled=(points?.size?:0)>=2) {
                    val path=points?:return@Action
                    scope.launch {
                        runCatching{withContext(Dispatchers.IO){tracker.db.storeRoute(ride.name()+" · "+ride.fullDate(),path)}}
                            .onSuccess{n.open("private/$it")}.onFailure{ctx.hint("路线不完整或设备空间不足")}
                    }
                }
                Gap(10)
                Action(if(writing)"正在导出…" else "导出 GPX 轨迹",Modifier.fillMaxWidth(),Ic.Download,Soft,Paper,
                    !points.isNullOrEmpty() && !writing){warn=true}
            }
            Gap(10)
            if(!example)RowItem(Ic.Trash,"删除这次骑行",color=Alert){delete=true}
            }
            Gap(20)
            }
        }
        }
    }
    if(delete && ride!=null)Confirm("删除骑行记录？","轨迹、骑行照片和统计会一并删除；已保存的动态不会删除。","删除",{delete=false}){
        tracker.delete(ride){n.back()}
    }
    if(warn)AlertDialog(onDismissRequest={warn=false},containerColor=Near,
        title={Label("导出 GPS 轨迹",20,Paper,true)},
        text={TextBlock("GPX 含精确坐标和时间，可能暴露家庭或工作地址。请妥善保存，谨慎分享。")},
        dismissButton={TextButton(onClick={warn=false}){Label("取消",15,Muted)}},
        confirmButton={TextButton(onClick={
            warn=false
            runCatching{export.launch("RIDGE-$id.gpx")}.onFailure{ctx.hint("系统文件选择器不可用")}
        }){Label("选择位置",15,Accent,true)}})
}

