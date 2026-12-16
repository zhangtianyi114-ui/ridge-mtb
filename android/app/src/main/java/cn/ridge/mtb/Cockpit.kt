package cn.ridge.mtb

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import kotlin.math.*

internal fun lapTime(ms:Long):String {
    val s=(ms.coerceAtLeast(0)/1000).toInt()
    return if(s>=3600)hms(s) else hms(s).takeLast(5)
}

internal fun gapTime(ms:Long):String=when {
    ms==0L -> "持平"
    ms in -99L..99L -> "差距小于 0.1 秒"
    else -> (if(ms<0)"−" else "+")+decimal(abs(ms)/1000.0,if(abs(ms)%1000==0L)0 else 1)+" 秒"
}

internal fun gradeText(grade:Double?)=grade?.let{(if(it>.05)"+" else "")+decimal(it)+"%"}?:"—"

internal enum class Readout(val title:String,val unit:String,val icon:Ic){
    DROP("本趟下降","m",Ic.Down),ALT("当前海拔","m",Ic.Peak),SLOPE("实时坡度","%",Ic.Trail),
    AVERAGE("移动均速","km/h",Ic.Clock),MAX("最高速度","km/h",Ic.Turn),UP("累计爬升","m",Ic.Ahead),
    LENGTH("全程距离","km",Ic.Map),DURATION("骑行用时","",Ic.Clock),
    RUN("本趟距离","km",Ic.Flag),TOTAL_DROP("累计下降","m",Ic.Down);

    fun read(r:Ride,live:LiveLap)=when(this) {
        DROP->if(live.active && (r.isDemo || live.altitude!=null))live.descent.roundToInt().toString() else "—"
        ALT->live.altitude?.roundToInt()?.toString()?:"—"
        SLOPE->gradeText(live.grade).removeSuffix("%")
        AVERAGE->if(r.movingMs>0)decimal(r.movingAvg) else "—"
        MAX->r.peakText
        UP->r.upText
        LENGTH->r.kmText
        DURATION->hms(r.seconds)
        RUN->if(live.active)decimal(live.meters/1000,2) else "—"
        TOTAL_DROP->r.downText
    }
}

internal fun readoutOrder(mode:RideMode,stored:String):List<Readout> {
    val defaults=when(mode){
        RideMode.FREE,RideMode.LEISURE,RideMode.COMMUTE,RideMode.TOUR,RideMode.ROAD->"LENGTH,DURATION,AVERAGE,UP"
        RideMode.XC->"AVERAGE,SLOPE,UP,DURATION"
        RideMode.TRAIL->"ALT,SLOPE,TOTAL_DROP,UP"
        else->"DROP,ALT,MAX,TOTAL_DROP"
    }
    return (stored+","+defaults).split(',').mapNotNull { key->Readout.entries.find{it.name==key} }.distinct().take(4)
}

internal fun List<Readout>.withCell(index:Int,metric:Readout):List<Readout> = toMutableList().apply {
    val other=indexOf(metric)
    if(other>=0)set(other,get(index))
    set(index,metric)
}

// Keep the same tick geometry across speed changes. Only the needle moves.
private val dialDirections=List(71){ i->
    val angle=(153+234*i/70.0)*PI/180
    Offset(cos(angle).toFloat(),sin(angle).toFloat())
}

@Composable
private fun SpeedArc(kph:Double,modifier:Modifier) {
    val palette=LocalRidgeColors.current
    val active=remember(palette.accent){
        List(71){i->palette.accent.copy(alpha=.55f+.45f*i/70f)}
    }
    val animated=animateFloatAsState(kph.toFloat(),tween(450,easing=RidgeEase),label="Velocity arc")
    Canvas(modifier) {
        val center=Offset(size.width*.5f,size.height*.604f)
        val radius=min(size.width*.422f,size.height*.557f)
        val fill=(animated.value/65f).coerceIn(0f,1f)
        for(i in 0..70) {
            val f=i/70f
            val direction=dialDirections[i]
            val long=i%7==0
            drawLine(if(f<=fill)active[i] else palette.title.copy(if(long).23f else .12f),
                center+direction*(radius-(if(long)14.dp else 7.dp).toPx()),center+direction*radius,
                (if(long)2.7.dp else 1.7.dp).toPx(),StrokeCap.Round)
        }
        val a=(153+234*fill)*PI/180
        val pointer=center+Offset(cos(a).toFloat(),sin(a).toFloat())*(radius+5.dp.toPx())
        drawCircle(palette.accent.copy(.19f),7.dp.toPx(),pointer)
        drawCircle(palette.accent,3.dp.toPx(),pointer)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Cockpit(ride:Ride,live:LiveLap,kph:Double?,locked:Boolean,onLaps:()->Unit) {
    val db=LocalNav.current.store
    val haptic=LocalHapticFeedback.current
    val key="readouts-${ride.setup.mode.name}"
    val order=readoutOrder(ride.setup.mode,db.str(key))
    var editing by rememberSaveable{mutableIntStateOf(-1)}
    BoxWithConstraints(Modifier.fillMaxSize()){
        val small=maxHeight<520.dp
        val chart=(maxHeight-(if(small)257.dp else 302.dp)).coerceIn(160.dp,334.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=16.dp),
            verticalArrangement=Arrangement.Center) {
            Box(Modifier.fillMaxWidth().height(chart),contentAlignment=Alignment.Center) {
                SpeedArc(kph?:0.0,Modifier.matchParentSize())
                Column(horizontalAlignment=H,modifier=Modifier.padding(top=if(small)20.dp else 27.dp)) {
                    Label("实时速度",13,Body,true)
                    Num(kph?.let{decimal(it)}?:"—",min(101,(chart.value*.374).toInt()),Modifier.widthIn(max=238.dp))
                    Label("km/h",16,Accent,true)
                }
            }
            Column(Modifier.fillMaxWidth().panel(20)
                .then(if(locked)Modifier else Modifier.touch("查看分趟成绩",onLaps))
                .padding(horizontal=15.dp,vertical=if(small)10.dp else 14.dp)) {
                Row(verticalAlignment=V) {
                    Column(Modifier.weight(1f)) {
                        Label(if(live.active || !ride.setup.auto)"本趟用时" else "等待下坡",12,Body)
                        Num(if(live.active)lapTime(live.ms) else "—",if(small)30 else 36)
                    }
                    Box(Modifier.size(1.dp,42.dp).background(Rule))
                    Gap(14)
                    Column(Modifier.weight(1f)) {
                        Label("对比上趟",12,Body)
                        val gap=live.gapMs
                        Num(if(gap==null)"—" else (if(gap>0)"+" else if(gap<0)"−" else "")+lapTime(abs(gap)),
                            if(small)30 else 36,c=if(gap==null)Muted else if(gap<=0)Accent else Sunny)
                    }
                }
                Gap(8)
                val target=live.targetM
                if(target!=null) {
                    val pct=(live.meters/target).toFloat().coerceIn(0f,1f)
                    val smooth by animateFloatAsState(pct,tween(490),label="Run distance")
                    Box(Modifier.fillMaxWidth().height(5.dp).panel(3,Rule)){
                        Box(Modifier.fillMaxHeight().fillMaxWidth(smooth).panel(3,Accent))
                    }
                    Gap(7)
                }
                Row(Modifier.fillMaxWidth(),verticalAlignment=V) {
                    Label(when{
                        live.active->"第 ${live.number} 趟"
                        !ride.setup.auto->"手动分趟"
                        ride.laps.isEmpty()->"自动识别下坡"
                        else->"转场中 · 自动分趟"
                    },12,Body,mod=Modifier.weight(1f))
                    Label(if(!live.active)"已完成 ${ride.laps.size} 趟" else decimal(live.meters/1000,2)+
                        (target?.let{" / "+decimal(it/1000,2)}?:"")+" km",12,Paper,true)
                    Gap(5);Glyph(Ic.Arrow,13,Muted)
                }
            }
            repeat(2){row->
                Gap(8)
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    repeat(2){col->
                        val i=row*2+col
                        val metric=order[i]
                        val value=metric.read(ride,live)
                        val selected=editing==i
                        val edit={
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            editing=i
                        }
                        Column(Modifier.weight(1f).panel(17,if(selected)Moss else Near)
                            .then(if(locked)Modifier else Modifier.combinedClickable(
                                interactionSource=null,indication=PressMotion,onClickLabel="更换${metric.title}",onClick=edit,onLongClick=edit))
                            .padding(horizontal=13.dp,vertical=if(small)9.dp else 12.dp)){
                            Row(verticalAlignment=V) {
                                Glyph(metric.icon,14,Body);Gap(5)
                                Label(metric.title,12,Body,mod=Modifier.weight(1f))
                                if(!locked)Glyph(Ic.Edit,13,Muted)
                            }
                            Gap(3)
                            Num(value,if(small)25 else 30,c=if(selected)Accent else Paper,
                                unit=if(value=="—")"" else metric.unit,unitSize=13)
                        }
                    }
                }
            }
            Gap(4)
        }
    }
    if(editing in order.indices && !locked)Sheet("更换数据项",{editing=-1}){
        Column(Modifier.padding(horizontal=16.dp)) {
            TextBlock("为${ride.setup.mode.title}保存布局。选择已有读数会交换两个位置。",Muted,13)
            Gap(13)
            Readout.entries.chunked(2).forEach{ items->
                Row(horizontalArrangement=Arrangement.spacedBy(9.dp)) {
                    items.forEach { metric->
                        val active=metric==order[editing]
                        val fg=if(active)Accent else Body
                        Row(Modifier.weight(1f).heightIn(min=58.dp).panel(16,if(active)Moss else Soft)
                            .border(1.dp,if(active)Accent else Rule,RoundedCornerShape(16.dp)).touch {
                                if(editing in order.indices)db.set(key,order.withCell(editing,metric).joinToString(","){it.name})
                                editing=-1
                            }.padding(horizontal=11.dp),verticalAlignment=V) {
                            Glyph(metric.icon,17,fg);Gap(6);Label(metric.title,13,fg,true,Modifier.weight(1f))
                            if(active)Glyph(Ic.Check,16,Accent)
                        }
                    }
                }
                Gap(9)
            }
            Action("恢复默认布局",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){db.set(key,"");editing=-1}
        }
    }
}

@Composable
internal fun LiveResults(r:Ride,close:()->Unit) {
    Sheet("本次分趟成绩",close){
        Column(Modifier.padding(18.dp,6.dp)) {
            if(r.laps.isEmpty()){
                TextBlock(if(r.setup.auto)"下坡至少 80 米、净下降 10 米且满 8 秒，才会记为一趟。反爬、长平路、停车或暂停后结算到最低点。海拔信号差时，可点「起趟」手动计时。"
                    else "每次按「分趟」会记下一趟成绩。保存时结算最后一趟。",Muted,14)
            }
            r.laps.asReversed().forEachIndexed{i,lap->
                Row(Modifier.fillMaxWidth().padding(vertical=11.dp),verticalAlignment=V){
                    Column(Modifier.weight(1f)){
                        Label("第 ${r.laps.size-i} 趟"+if(lap.improved)" · 个人最佳" else "",15,if(lap.improved)Accent else Paper,true)
                        Gap(3)
                        Label("${decimal(lap.meters/1000,2)} km  ·  ↓ ${lap.descent.roundToInt()} m  ·  ${decimal(lap.top)} km/h",12,Muted)
                    }
                    Num(lapTime(lap.duration),24)
                }
                RuleLine()
            }
            Gap(12);Action("返回骑行",Modifier.fillMaxWidth(),action=close)
        }
    }
}
