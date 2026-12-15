package cn.ridge.mtb

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import kotlin.math.*

@Composable
internal fun AlongWeatherSheet(
    initial:Forecast,mode:WeatherMode,select:(WeatherMode)->Unit,
    hour:Int,setHour:(Int)->Unit,km:Double,setKm:(Double)->Unit,close:()->Unit
) {
    val db=LocalNav.current.store
    val model=remember(initial){AlongForecast(initial)}
    val t=initial.trail
    val depart=initial.start.plusHours(hour.toLong())
    val result=model.at(km,depart)
    var chooseTime by rememberSaveable{mutableStateOf(false)}
    var editing by rememberSaveable{mutableStateOf(false)}
    var remove by rememberSaveable{mutableStateOf<Long?>(null)}
    val pos=(result.km/t.km).toFloat()
    if(editing){
        ReportEditor(t,close={editing=false},initialPosition=pos,fromForecast=true)
        return
    }
    val reports by remember(db,t.id){derivedStateOf{db.reports(t.id)}}
    val nearby=nearbyConditions(reports+sampleCondition(t),result.km,t.km)
    val h=result.reading
    Sheet("沿途预报",close){
        Column(Modifier.fillMaxWidth().padding(horizontal=16.dp)){
            Row(Modifier.fillMaxWidth().panel(19,Base).padding(3.dp),verticalAlignment=V){
                listOf(WeatherMode.Rain,WeatherMode.Wind,WeatherMode.Sky).forEach { item->
                    val on=mode==item
                    val tint by animateColorAsState(if(on) Accent else Muted,tween(165),label="Forecast selection")
                    val bg by animateColorAsState(if(on) Moss else Base,tween(165),label="Forecast tab")
                    Row(Modifier.weight(1f).height(40.dp).panel(17,bg).touch{select(item)},
                        horizontalArrangement=Arrangement.Center,verticalAlignment=V) {
                        SmallWeatherIcon(item,17,tint)
                        Gap(6)
                        Label(when(item){ WeatherMode.Rain->"降水"; WeatherMode.Wind->"阵风"; WeatherMode.Sky->"气温"},14,tint,on)
                    }
                }
            }
            Gap(10)
            Box(Modifier.fillMaxWidth().height(174.dp).panel(18)){
                ConditionMap(t,pos,Modifier.fillMaxSize(),change={f->setKm((f*t.km*10).roundToInt()/10.0)})
                Label(t.name,12,Snow,true,Modifier.align(Alignment.TopStart).padding(9.dp)
                    .panel(15,Night.copy(.74f)).padding(10.dp,5.dp))
                Label("${decimal(result.km)} km",13,Snow,true,Modifier.align(Alignment.BottomEnd).padding(9.dp)
                    .panel(15,Night.copy(.78f)).padding(10.dp,5.dp))
            }
            Row(Modifier.fillMaxWidth().padding(top=10.dp),verticalAlignment=V){
                Column(Modifier.weight(1f)){
                    val here=if(abs(result.km-result.place.km)>.05)"附近" else ""
                    Label("${result.place.name}$here · ${model.elevation(result.place.site)} m",16,Paper,true)
                    Label("预计 ${result.arrival.routeClock(initial.start)} 经过",13,Body)
                }
                if(h!=null)when(mode){
                    WeatherMode.Sky->Num("${h.temp}°",29,c=Blue)
                    WeatherMode.Rain->Num("${h.probability}%",29,c=Blue)
                    WeatherMode.Wind->Num(h.gust.toString(),28,c=Accent,unit="km/h")
                }
            }
            Gap(4)
            if(h!=null){
                val details=when(mode){
                    WeatherMode.Sky->"${h.condition} · 体感 ${h.apparent}°"
                    WeatherMode.Rain->"小时雨量 ${rainText(h.mm)} mm · ${h.condition}"
                    WeatherMode.Wind->"${h.direction} ${h.speed} km/h · 阵风 ${h.gust} km/h"
                }
                Label("参考 ${h.at.routeClock(initial.start)} · $details",12,Muted,lines=2)
            }else Label("该时段暂无预报",13,Muted)
            Slider(pos,{setKm((it*t.km*10).roundToInt()/10.0)},Modifier.fillMaxWidth()
                .systemGestureExclusion().desc("沿途里程，${decimal(result.km)} 公里"),
                colors=SliderDefaults.colors(thumbColor=Accent,activeTrackColor=Accent,inactiveTrackColor=Rule))
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                model.stops.forEach{p->Chip(p.name,p==result.place){setKm(p.km)}}
            }
            Row(Modifier.fillMaxWidth().heightIn(min=46.dp).touch("选择出发时间"){chooseTime=!chooseTime},verticalAlignment=V){
                Glyph(Ic.Clock,16,Accent);Gap(6)
                Label("出发 ${depart.routeClock(initial.start)}",13,Accent,true)
                Gap(3);Glyph(Ic.Down,14,Accent)
                Spacer(Modifier.weight(1f))
                Label("预计结束 ${depart.plusMinutes(t.minutes.toLong()).routeClock(initial.start)}",12,Body)
            }
            AnimatedVisibility(chooseTime){
                Column(Modifier.fillMaxWidth().padding(bottom=9.dp)){
                    Label("从当前整点起 24 小时 · 北京时间",12,Muted)
                    val scroll=rememberScrollState()
                    Row(Modifier.horizontalScroll(scroll),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        initial.next.forEachIndexed{i,item->
                            Chip(item.at.routeClock(initial.start),i==hour){setHour(i);chooseTime=false}
                        }
                    }
                }
            }
            RuleLine()
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=V){
                Label("附近路况",14,Paper,true,Modifier.weight(1f))
                Row(Modifier.heightIn(min=44.dp).touch{editing=true},verticalAlignment=V) {
                    Glyph(Ic.Plus,16,Accent);Gap(5);Label("我刚路过",14,Accent,true)
                }
            }
            if(nearby.isEmpty())Label("此处暂无反馈",13,Muted)
            nearby.take(4).forEach{report->
                val marker=report.marker?:return@forEach
                Row(Modifier.fillMaxWidth().panel(14,Soft).padding(start=12.dp,end=4.dp,top=8.dp,bottom=8.dp),verticalAlignment=V){
                    Column(Modifier.weight(1f).touch("查看路况位置"){setKm(marker*t.km)}){
                        val whenSeen=if(report.whenMs==0L)"示例" else ago(report.observedAt)
                        Label("${report.title}  ·  ${decimal(marker*t.km)} km  ·  $whenSeen",13,conditionColor(report.title),true)
                        if(report.copy.isNotEmpty())Label(report.copy,12,Body,lines=2)
                    }
                    if(report.whenMs>0L && report.postId==null)
                        RoundIcon(Ic.Trash,"撤回这条路况",iconSize=16,tint=Muted){remove=report.whenMs}
                }
                Gap(6)
            }
            Gap(9)
            TextBlock("示例天气不代表实际情况，出发前请查看当地预报。",Muted,12)
        }
    }
    remove?.let{time->Confirm("撤回这条路况？","这条反馈也会从路线详情移除。","撤回",{remove=null}){
        db.removeLocalReport(t.id,time)
        remove=null
    }}
}
