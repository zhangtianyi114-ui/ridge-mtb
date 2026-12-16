package cn.ridge.mtb

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlin.math.*

@Composable
internal fun ReportTabs(tab:Int,change:(Int)->Unit) {
    Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=V){
        listOf("总览","分趟","分析").forEachIndexed { i,title->
            val active=tab==i
            val tint by animateColorAsState(if(active)Paper else Muted,tween(160),label="Report section")
            val mark by animateDpAsState(if(active)26.dp else 0.dp,spring(.85f,730f),label="Report mark")
            Column(Modifier.weight(1f).fillMaxHeight().semantics{selected=active}.touch{change(i)},
                horizontalAlignment=H,verticalArrangement=Arrangement.Center) {
                Label(title,16,tint,active)
                Gap(5)
                Box(Modifier.size(mark,3.dp).panel(2,Accent))
            }
        }
    }
}

@Composable
internal fun ReportHeader(ride:Ride,source:String?=null) {
    val demo=ride.id==EXAMPLE_ID
    Box(Modifier.fillMaxWidth().height(if(demo || ride.photo.isNotBlank())157.dp else 103.dp)){
        if(ride.photo.isNotBlank())LocalPhoto(ride.photo,Modifier.fillMaxSize())
        else if(ride.isDemo)Thumb(if(demo)R.drawable.flow else trails[ride.trail].photo,Modifier.fillMaxSize())
        else Thumb(R.drawable.night,Modifier.fillMaxSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Base.copy(if(Daylight).68f else .12f),Base.copy(if(Daylight).8f else .42f),Base))))
        Column(Modifier.align(Alignment.BottomStart).padding(start=17.dp,end=16.dp,bottom=6.dp)){
            Row(verticalAlignment=V) {
                Label(ride.name(),22,Paper,true,Modifier.weight(1f))
                Tag(when{demo->"示例报告";ride.isDemo->"模拟试骑";source==LAB_RIDE->"内测模拟";source=="gpx"->"GPX 导入";source=="fit"->"FIT 导入";source=="cloud"->"云端恢复";else->"GPS 记录"})
            }
            Gap(5)
            Label(if(demo)"Enduro   /   杭州   /   3 趟下坡"
                else "${ride.fullDate()}  ·  ${ride.setup.bike}  ·  ${ride.laps.size} 趟",12,Body)
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=17.dp,vertical=12.dp)){
        DataPair("总距离",ride.kmText,25,"km",Modifier.weight(1.12f))
        DataPair("累计${ride.verticalName}",ride.verticalText,25,"m",Modifier.weight(1f))
        DataPair(if(ride.hasMetrics && ride.hasDistance)"移动时间" else "骑行时间",
            hms(if(ride.hasMetrics && ride.hasDistance)(ride.movingMs/1000).toInt() else ride.seconds),24,mod=Modifier.weight(1.28f))
    }
    RuleLine(Modifier.padding(horizontal=16.dp))
}

@Composable
internal fun OverviewNumbers(ride:Ride) {
    Column(Modifier.fillMaxWidth().panel(19).padding(15.dp)){
        Row(Modifier.fillMaxWidth()){
            DataPair("骑行时间",hms(ride.seconds),20,mod=Modifier.weight(1.23f))
            DataPair("平均速度",ride.averageText,20,"km/h",Modifier.weight(1.12f))
            DataPair("最高速度",ride.peakText,20,"km/h",Modifier.weight(1.06f))
        }
        if(ride.hasMetrics) {
            Gap(13);RuleLine();Gap(13)
            Row(Modifier.fillMaxWidth()){
                DataPair(if(ride.setup.mode.downhill)"累计爬升" else "累计下降",if(ride.setup.mode.downhill)ride.upText else ride.downText,21,"m",Modifier.weight(1.23f))
                DataPair("移动均速",if(ride.movingMs>0)decimal(ride.movingAvg) else "—",21,
                    if(ride.movingMs>0)"km/h" else "",Modifier.weight(1.12f))
                DataPair("分趟数",ride.laps.size.toString(),21,"趟",Modifier.weight(1.06f))
            }
            Gap(11)
            TextBlock("总用时 ${hms((ride.elapsedMs/1000).toInt())}  ·  暂停 ${lapTime(ride.elapsedMs-ride.durationMs)}",Muted,12)
            Gap(4)
            TextBlock("平均速度按骑行时间计算，扣除暂停时间。移动均速只计移动时间。",Muted,12)
        }else {
            Gap(10);TextBlock("较早的记录缺少分趟和移动时间，速度为估算值。",Muted,12)
        }
    }
}

@Composable
private fun RunSparkline(points:List<RidePoint>,tint:Color,mod:Modifier) {
    val data=remember(points){
        if(points.size<=1)emptyList() else {
            val low=points.minOf{it.kph}
            val span=(points.maxOf{it.kph}-low).coerceAtLeast(1.0)
            List(64){ i->
                val v=points.valueAt(points.last().meters*i/63.0).kph
                Offset(i/63f,1f-((v-low)/span).toFloat())
            }
        }
    }
    Canvas(mod){
        for(i in 1 until data.size){
            fun at(j:Int)=Offset(data[j].x*size.width,data[j].y*size.height)
            drawLine(tint,at(i-1),at(i),1.35.dp.toPx(),StrokeCap.Round)
        }
    }
}

@Composable
internal fun ReportLaps(ride:Ride,all:List<RidePoint>,select:(Int)->Unit) {
    val laps=ride.laps
    if(laps.isEmpty()) {
        Empty(Ic.Flag,"没有独立分趟",when {
            !ride.hasMetrics->"早期记录未保存分趟信息，仍可查看整次轨迹。"
            ride.setup.auto->"这次没有识别到完整下坡。自动分趟需要有效海拔，定位不稳定时可手动起趟。"
            else->"每趟至少需要 10 米有效距离和 2 秒骑行时间。"
        })
        return
    }
    val record=laps.lastOrNull{it.improved}
    if(record!=null) {
        Row(Modifier.fillMaxWidth().panel(20,Moss).touch{select(laps.indexOf(record))}.padding(15.dp),verticalAlignment=V){
            Box(Modifier.size(48.dp).panel(24,Lime),contentAlignment=Alignment.Center){Glyph(Ic.Badge,25,Ink)}
            Gap(11)
            Column(Modifier.weight(1f)){
                Label("个人最佳",13,Accent,true)
                Num(lapTime(record.duration),31)
            }
            Column(horizontalAlignment=Alignment.End){
                Label("第 ${laps.indexOf(record)+1} 趟",14,Paper,true)
                Gap(4)
                Label("快 ${decimal((record.priorBestMs!!-record.duration)/1000.0)} 秒",13,Accent,true)
            }
        }
        Gap(16)
    }
    Row(verticalAlignment=V) {
        Label("分趟成绩",17,Paper,true,Modifier.weight(1f))
        Label("时间差仅比较同一路段",12,Muted)
    }
    Gap(9)
    Column(Modifier.fillMaxWidth().panel(18)) {
        laps.forEachIndexed { index,lap->
            val prev=laps.getOrNull(index-1)?.takeIf{it.matches(lap)}
            val gap=prev?.let{lap.duration-it.duration}
            val color=if(lap==record)Accent else Paper
            val data=remember(all,lap){all.sliceLap(lap)}
            Column(Modifier.fillMaxWidth().touch("分析第 ${index+1} 趟"){select(index)}
                .padding(horizontal=13.dp,vertical=13.dp)) {
                Row(verticalAlignment=V) {
                    Label("第 ${index+1} 趟",14,color,true)
                    Gap(10)
                    RunSparkline(data,if(lap==record)Accent else Muted,Modifier.weight(1f).height(23.dp))
                    Gap(12)
                    Num(lapTime(lap.duration),22,c=color)
                    Gap(10)
                    Label(when{gap!=null->gapTime(gap);index==0->"首趟";lap.comparableTo(laps[index-1])->"可对比";else->"独立趟"},
                        12,when{gap==null->Muted;gap<0->Accent;else->Sunny},true)
                    Gap(4);Glyph(Ic.Arrow,14,Muted)
                }
                Gap(6)
                Label((if(lap.automatic)"自动" else "手动")+"  ·  ${decimal(lap.meters/1000,2)} km  ·  ↓ ${lap.descent.roundToInt()} m  ·  最高 ${decimal(lap.top)} km/h",12,Body)
                if(!lap.continuous)Label("轨迹不连续，跳过最佳成绩比较",12,Sunny)
            }
            if(index<laps.lastIndex)RuleLine(Modifier.padding(horizontal=15.dp))
        }
    }
    Gap(10)
    TextBlock("点选一趟查看分段曲线。个人最佳仅比较相同模式、同方向、轨迹连续且距离相近的路段。",Muted,12)
}
