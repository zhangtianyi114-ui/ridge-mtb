@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
package cn.ridge.mtb

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

private val mistWhite=Color(0xffd4e1e4)
private val pineGlass=Color(0xff1c2d31)
private val routeLime=Color(0xffcefa78)
private val localTime=DateTimeFormatter.ofPattern("HH:mm")

@Composable
internal fun TrailWeatherHome(name:String,city:String,localTrail:Trail?,track:TrackGeometry,profile:ElevationProfile?,
    position:MutableFloatState,scroll:ScrollState,sites:List<Float>,readings:Map<ForecastCell,RouteForecast>,
    forecast:RouteForecast?,selection:MutableIntState,mode:WeatherMode,setMode:(WeatherMode)->Unit,
    playing:Boolean,play:(Boolean)->Unit,error:String?,loading:Boolean,retry:()->Unit,close:()->Unit){
    var along by rememberSaveable{mutableStateOf(false)}
    // Keep the map under the scrim still during a seek. Update it on close.
    val backdrop=remember(along){forecast to position.floatValue}
    val display=if(along)backdrop.first else forecast
    val fraction=if(along)backdrop.second else position.floatValue
    val hours=display?.hours.orEmpty()
    val index=selection.intValue.coerceIn(0,hours.lastIndex.coerceAtLeast(0))
    val hour=hours.getOrNull(index)
    var large by rememberSaveable{mutableStateOf(false)}
    var layer by rememberSaveable{mutableStateOf(WeatherMode.Wind)}
    val sceneVisible by remember{derivedStateOf{scroll.value<1250}}
    val haptics=LocalHapticFeedback.current
    fun select(i:Int){
        play(false)
        selection.intValue=i
    }
    fun openTrip(){
        play(false)
        layer=if(mode==WeatherMode.Rain)mode else WeatherMode.Wind
        along=true
    }
    val active=LocalWeatherMotion.current
    BoxWithConstraints(Modifier.fillMaxSize().background(Ocean)){
        val small=maxHeight<825.dp || maxWidth<360.dp
        val mapHeight=(maxHeight.value*.24f).roundToInt().coerceIn(158,242)
        WeatherLandscape(hour?.night==true,(hour?.rain?:0.0)>0.0,false,hour?.sky,
            Modifier.fillMaxWidth().height(if(small)339.dp else 383.dp).graphicsLayer{
                translationY=-scroll.value*.75f
            },active && sceneVisible && !along && !large,
            showDisk=hour?.night!=null && hour.sky in listOf(Sky.Clear,Sky.Fair,Sky.Cloud))
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()){
            Row(Modifier.fillMaxWidth().padding(horizontal=13.dp),verticalAlignment=V){
                RoundIcon(Ic.Back,"返回路线",tint=Snow,bg=Ocean.copy(.42f),iconSize=19,size=40,action=close)
                Row(Modifier.weight(1f).height(46.dp).touch("选择沿途位置"){openTrip()},
                    verticalAlignment=V,horizontalArrangement=Arrangement.Center){
                    Label(name,18,Snow,true,Modifier.weight(1f,fill=false))
                    Gap(4);Glyph(Ic.Down,14,Snow)
                }
                ForecastInfo()
            }
            Column(Modifier.weight(1f).verticalScroll(scroll).padding(horizontal=13.dp).padding(bottom=24.dp),
                horizontalAlignment=H,verticalArrangement=Arrangement.spacedBy(10.dp)){
                val alt=profile?.altitudeAt(track,fraction)?.roundToInt()
                val place=city+" · "+pinName(track,fraction)+(alt?.let{"   $it m"}?:"")
                Column(Modifier.fillMaxWidth().touch("选择沿途位置"){openTrip()}.padding(top=4.dp,bottom=10.dp),
                    horizontalAlignment=H){
                    Label(place,14,Snow,true)
                    Text(hour?.temperature?.let{"${it.roundToInt()}°"}?:"—",fontSize=if(small)70.sp else 74.sp,
                        lineHeight=if(small)75.sp else 85.sp,color=Snow,fontFamily=InterfaceFont,
                        fontWeight=FontWeight.Normal,letterSpacing=(-2).sp,modifier=Modifier.padding(start=15.dp),
                        style=TextStyle(shadow=Shadow(Color.Black.copy(.18f),Offset(0f,3f),13f)))
                    if(hour!=null){
                        Row(verticalAlignment=V){
                            RouteHourIcon(hour,25);Gap(5);Label(hour.condition,18,Snow,true)
                        }
                        val temps=remember(hours){hours.mapNotNull{it.temperature}}
                        val range=if(temps.size>=2)"未来 ${hours.size} 小时   最高 ${temps.max().roundToInt()}°    最低 ${temps.min().roundToInt()}°" else "气温范围暂缺"
                        Label(range,13,Snow,true,Modifier.padding(top=3.dp))
                    }else if(loading || error==null){
                        CircularProgressIndicator(Modifier.size(21.dp),color=Ice,strokeWidth=2.dp)
                    }
                }
                if(!along && error!=null && !loading){
                    ForecastShell{
                        Row(Modifier.fillMaxWidth().padding(horizontal=15.dp),verticalAlignment=V){
                            Label(error,14,Snow,true,Modifier.weight(1f))
                            Label("重试",14,Drip,true,Modifier.touch{retry()}.padding(14.dp))
                        }
                    }
                }
                if(hour!=null && display!=null){
                    ForecastShell{
                        WeatherTabs(mode,setMode)
                        ThinRule()
                        HourlyBand(hours,index,mode){i->
                            select(i)
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        }
                        ThinRule()
                        Row(Modifier.fillMaxWidth().heightIn(min=41.dp).padding(horizontal=13.dp),verticalAlignment=V){
                            val slot=if(index==0)"现在" else hour.at.localLabel(hours.first().at)
                            Label(slot,12,Ice,true,Modifier.touch("返回当前小时"){select(0)}.padding(vertical=10.dp))
                            Gap(8)
                            val chance=hour.chance?.let{"降水 $it%"}
                            val speed=hour.wind?.let{hour.direction+" "+decimal(it)+" km/h"}
                            val text=when(mode){
                                WeatherMode.Sky->listOfNotNull(hour.condition,chance,speed)
                                WeatherMode.Rain->listOfNotNull(hour.condition,chance,hour.rain?.let{rainText(it)+" mm"})
                                WeatherMode.Wind->listOfNotNull(speed,hour.gust?.let{"阵风 "+decimal(it)+" km/h"})
                            }
                            Label(text.joinToString(" · "),12,Snow,true,Modifier.weight(1f),lines=2)
                            if(index!=0)RoundIcon(Ic.Clock,"返回当前小时",size=32,iconSize=16,tint=Drip){select(0)}
                        }
                    }
                    ForecastShell{
                        Row(Modifier.fillMaxWidth().padding(start=14.dp,end=4.dp),verticalAlignment=V){
                            SmallWeatherIcon(mode,16,Snow)
                            Gap(6)
                            Label(when(mode){
                                WeatherMode.Sky->"沿线气温"
                                WeatherMode.Rain->"逐小时降水"
                                WeatherMode.Wind->"风向与风速"
                            },14,Snow,true,Modifier.weight(1f))
                            Row(Modifier.heightIn(min=42.dp).touch{openTrip()},verticalAlignment=V){
                                Row(Modifier.panel(18,routeLime.copy(.09f))
                                    .border(.7.dp,routeLime.copy(.25f),RoundedCornerShape(18.dp)).padding(11.dp,6.dp),verticalAlignment=V){
                                    Glyph(Ic.Map,14,routeLime);Gap(5);Label("沿途预报",13,routeLime,true)
                                    Gap(4);Glyph(Ic.Arrow,11,routeLime)
                                }
                            }
                            RoundIcon(Ic.Expand,"放大天气图",tint=Snow,iconSize=17){large=true}
                        }
                        CompositionLocalProvider(LocalWeatherMotion provides (active && !along && !large)){
                            ForecastFlow(track,fraction,hour,mode,false,sites,readings,height=mapHeight){position.floatValue=it}
                        }
                        TimePlayback(index,hours,playing,play,::select)
                    }
                    ForecastShell{
                        Gap(10)
                        WeatherTimeline(remember(hours,mode){WeatherPlot(hours,mode)},selection){play(false)}
                        Gap(10)
                    }
                    Label((if(error==null)"更新于 " else "上次更新 ")+display.retrieved.format(localTime)+" · 当地时间",12,Ice)
                }
            }
        }
        if(large && hour!=null){
            ModalBottomSheet(onDismissRequest={large=false},sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
                containerColor=Ocean,contentColor=Snow,dragHandle=null){
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal=9.dp).padding(bottom=16.dp)){
                    Row(Modifier.fillMaxWidth().padding(start=13.dp),verticalAlignment=V){
                        Label(name+"  ·  "+hour.at.localLabel(hours.first().at),17,Snow,true,Modifier.weight(1f))
                        RoundIcon(Ic.Close,"关闭大图",tint=Snow){large=false}
                    }
                    WeatherTabs(mode,setMode)
                    ForecastFlow(track,fraction,hour,mode,true,sites,readings){position.floatValue=it}
                    TimePlayback(index,hours,playing,play,::select)
                    WeatherTimeline(remember(hours,mode){WeatherPlot(hours,mode)},selection){play(false)}
                }
            }
        }
        if(along)PassagePanel(localTrail,track,profile,position,sites,readings,forecast,index,layer,{layer=it},
            loading,error,retry){along=false}
    }
}

@Composable
private fun HourlyBand(hours:List<RouteHour>,index:Int,mode:WeatherMode,select:(Int)->Unit){
    val state=rememberLazyListState()
    LaunchedEffect(index){
        if(index !in state.layoutInfo.visibleItemsInfo.map{it.index} || index==0)
            state.scrollToItem((index-2).coerceAtLeast(0))
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=7.dp)){
        val width=maxWidth/7
        LazyRow(state=state){
            itemsIndexed(hours){i,h->
                val on=i==index
                val fill by animateColorAsState(if(on)Snow.copy(.145f) else Color.Transparent,tween(135),label="Hour slot")
                Column(Modifier.width(width).panel(16,fill).semantics{selected=on}.touch{select(i)}
                    .padding(vertical=6.dp),horizontalAlignment=H){
                    Label(if(i==0)"现在" else if(h.at.hour==0)"0时" else "${h.at.hour}时",12,Snow,true)
                    Box(Modifier.height(31.dp),contentAlignment=Alignment.Center){
                        if(mode==WeatherMode.Wind)SmallWeatherIcon(mode,22,Breeze,h.downwindDegrees?.toFloat())
                        else RouteHourIcon(h,22)
                    }
                    val sub=when(mode){
                        WeatherMode.Sky->h.chance?.takeIf{it>=20}?.let{"$it%"}
                        WeatherMode.Wind->h.direction
                        WeatherMode.Rain->h.rain?.takeIf{it>0.0}?.let{rainText(it)+" mm"}
                    }
                    Label(sub.orEmpty(),10,if(mode==WeatherMode.Wind)Breeze else Drip,true)
                    val reading=if(mode==WeatherMode.Wind)h.wind?.let{decimal(it)}?:"—" else h.mapReading(mode,false)
                    Label(reading,if(mode==WeatherMode.Wind)13 else 15,Snow,true)
                }
            }
        }
    }
}

@Composable
private fun TimePlayback(index:Int,hours:List<RouteHour>,playing:Boolean,play:(Boolean)->Unit,select:(Int)->Unit){
    Row(Modifier.fillMaxWidth().padding(start=2.dp,end=13.dp),verticalAlignment=V){
        RoundIcon(if(playing)Ic.Pause else Ic.Play,if(playing)"暂停逐小时播放" else "按小时播放",
            tint=Snow,iconSize=16,filled=true,size=40){play(!playing)}
        Label(if(index==0)"现在" else hours[index].label,11,Ice,true)
        if(hours.size>1)ForecastSeek(index.toFloat(),{select(it.roundToInt())},Modifier.weight(1f).padding(horizontal=5.dp).desc("选择预报时间"),
            hours.lastIndex.toFloat(),Ice)
        Label("+${hours.lastIndex}h",11,Ice,true)
    }
}

@Composable
private fun PassagePanel(t:Trail?,track:TrackGeometry,profile:ElevationProfile?,position:MutableFloatState,
    sites:List<Float>,readings:Map<ForecastCell,RouteForecast>,forecast:RouteForecast?,index:Int,layer:WeatherMode,
    change:(WeatherMode)->Unit,loading:Boolean,error:String?,retry:()->Unit,close:()->Unit){
    val db=LocalNav.current.store
    var editing by rememberSaveable{mutableStateOf(false)}
    var fraction by position
    var choosing by rememberSaveable{mutableStateOf(false)}
    // Do not discard the departure selection while a drag crosses the boundary
    // into a grid that hasn't finished loading. Only the clock axis is shared.
    val timeline=forecast?:readings.values.firstNotNullOfOrNull{it.remaining(Instant.now())}
    val hours=timeline?.hours.orEmpty()
    var now by remember{mutableStateOf(Instant.now())}
    LaunchedEffect(Unit){
        while(true){
            kotlinx.coroutines.delay(60_000-now.toEpochMilli().mod(60_000L))
            now=Instant.now()
        }
    }
    // Park routes have no supplied duration. Compare the same time across
    // the route instead of inventing a pace or borrowing a local trail's ETA.
    val trips=remember(hours,now,t?.minutes){departureSlots(hours,now,t?.minutes?:0)}
    var hour by rememberSaveable{mutableIntStateOf(index)}
    LaunchedEffect(hours.firstOrNull()?.at){if(hours.isNotEmpty())hour=index}
    val trip=trips.getOrNull(hour)?:trips.lastOrNull()
    val arrival=trip?.arrival(fraction)
    val reading=trip?.at(forecast,fraction)
    val alt=profile?.altitudeAt(track,fraction)?.roundToInt()
    val reports by remember(db,t?.id){derivedStateOf{t?.let{db.reports(it.id)}.orEmpty()}}
    val recent=reports.firstOrNull()
    val scope=rememberCoroutineScope()
    val state=rememberModalBottomSheetState(skipPartiallyExpanded=true)
    ModalBottomSheet(onDismissRequest=close,sheetState=state,containerColor=pineGlass,contentColor=Snow,
        scrimColor=Color.Black.copy(.55f),dragHandle=null){
        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color(0xff23363b),Color(0xff111c1f))))
            .verticalScroll(rememberScrollState()).padding(horizontal=17.dp).padding(bottom=18.dp),horizontalAlignment=H){
            Gap(9)
            Box(Modifier.size(34.dp,4.dp).panel(2,mistWhite.copy(.38f)))
            Row(Modifier.fillMaxWidth().height(48.dp),verticalAlignment=V){
                Label("沿途预报",20,Snow,true,Modifier.weight(1f))
                RoundIcon(Ic.Close,"关闭沿途预报",tint=mistWhite,iconSize=16,size=34,bg=Snow.copy(.1f)){
                    scope.launch{state.hide();close()}
                }
            }
            Gap(5)
            Row(Modifier.fillMaxWidth().panel(22,Color(0xff142427)).padding(3.dp)){
                for(item in listOf(WeatherMode.Rain,WeatherMode.Wind,WeatherMode.Sky)){
                    val on=layer==item
                    val bg by animateColorAsState(if(on)Color(0xff496064) else Color.Transparent,tween(176),label="Along mode")
                    Row(Modifier.weight(1f).heightIn(min=36.dp).panel(18,bg).semantics{selected=on}.touch{change(item)},
                        verticalAlignment=V,horizontalArrangement=Arrangement.Center){
                        if(item==WeatherMode.Sky)Canvas(Modifier.size(15.dp)){
                            val w=size.width
                            drawRoundRect(mistWhite,Offset(.39f*w,.06f*w),androidx.compose.ui.geometry.Size(.22f*w,.65f*w),
                                androidx.compose.ui.geometry.CornerRadius(.11f*w),style=androidx.compose.ui.graphics.drawscope.Stroke(1.2.dp.toPx()))
                            drawCircle(mistWhite,.205f*w,Offset(.5f*w,.76f*w))
                            drawCircle(pineGlass,.106f*w,Offset(.5f*w,.76f*w))
                        }else SmallWeatherIcon(item,15,mistWhite)
                        Gap(5)
                        Label(when(item){WeatherMode.Rain->"降水";WeatherMode.Wind->"阵风";WeatherMode.Sky->"气温"},14,if(on)Snow else mistWhite,on)
                    }
                }
            }
            Gap(11)
            if(trip!=null && arrival!=null){
                val start=hours.first().at
                BoxWithConstraints(Modifier.fillMaxWidth()){
                    ForecastFlow(track,fraction,reading,layer,true,sites,readings,trip,
                        (maxWidth.value*.77f).roundToInt().coerceIn(185,310)){fraction=it}
                }
                Gap(11)
                Row(Modifier.fillMaxWidth(),verticalAlignment=V){
                    Column(Modifier.weight(1f)){
                        Label(pinName(track,fraction)+(alt?.let{" · $it m"}?:""),16,Snow,true)
                        Label(arrival.localLabel(start)+(if(t==null)" 预报" else " 抵达")+(reading?.let{" · "+it.condition}?:""),13,mistWhite,lines=2)
                    }
                    Label(reading.mapReading(layer,true),23,when(layer){WeatherMode.Wind->Color(0xffa2e2d4);WeatherMode.Sky->Color(0xffffdbaa);WeatherMode.Rain->Color(0xff9bd9ff)},true)
                }
                val detail=when{
                    reading==null->if(loading)"正在更新该路段的天气…" else error?:"该时段暂无预报"
                    layer==WeatherMode.Wind->listOfNotNull(reading.direction.takeIf{it!="—"},reading.wind?.let{"风速 "+decimal(it)+" km/h"},
                        reading.downwindDegrees?.let{"吹向"+windName(it).removeSuffix("风")}).joinToString(" · ")
                    layer==WeatherMode.Rain->reading.rain?.let{"小时降水量 "+rainText(it)+" mm"}?:"暂无降水量"
                    else->reading.chance?.let{"降水概率 $it%"}?:reading.condition
                }
                Row(Modifier.fillMaxWidth().heightIn(min=39.dp),verticalAlignment=V){
                    Label(detail,13,mistWhite,mod=Modifier.weight(1f),lines=2)
                    if(error!=null && !loading)Label("重试",14,Snow,true,Modifier.touch{retry()}.padding(9.dp))
                }
                HorizontalDivider(color=mistWhite.copy(.15f))
                Row(Modifier.fillMaxWidth().heightIn(min=46.dp).touch(if(t==null)"选择预报时间" else "选择出发时间"){choosing=!choosing},verticalAlignment=V){
                    Label((if(t==null)"预报 " else "出发 ")+trip.departure.localLabel(start),12,Snow,true)
                    Glyph(Ic.Down,13,mistWhite)
                    Spacer(Modifier.weight(1f))
                    Label(decimal(track.meters*fraction/1000,1)+" km",15,routeLime,true)
                    Spacer(Modifier.weight(1f))
                    if(t!=null)Label("结束 "+trip.finish.localLabel(start),12,mistWhite)
                }
                AnimatedVisibility(choosing){
                    Column(Modifier.fillMaxWidth()){
                        LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                            itemsIndexed(trips){i,p->
                                Label(if(i==0)"现在" else p.departure.localLabel(start),13,
                                    if(p==trip)routeLime else Snow,true,
                                    Modifier.panel(15,Snow.copy(if(p==trip).16f else .05f)).touch{hour=i;choosing=false}.padding(12.dp,10.dp))
                            }
                        }
                        Gap(10)
                        profile?.let{TrackElevation(track,it,position,overview=true,weather=true){fraction=it}}
                    }
                }
                ForecastSeek(fraction,{fraction=it},Modifier.fillMaxWidth().systemGestureExclusion().desc("沿途里程"),1f,routeLime)
                if(t!=null)Row(Modifier.fillMaxWidth().panel(17,Snow.copy(.05f)).padding(12.dp,9.dp),verticalAlignment=V){
                    Glyph(Ic.Trail,21,mistWhite);Gap(10)
                    Column(Modifier.weight(1f)){
                        Label(recent?.title?:"沿途路况",14,Snow,true)
                        Label(recent?.let{ago(it.observedAt)+(it.marker?.let{f->" · "+pinName(track,f)}?:"") }?:"暂无记录",12,mistWhite)
                    }
                    Label("我刚路过",13,routeLime,true,Modifier.panel(15,routeLime.copy(.09f)).touch{editing=true}.padding(12.dp,10.dp))
                }
                Gap(12)
                Label(if(t==null)"沿线各点显示同一时刻的预报" else "按预计抵达时间匹配各路段预报",12,mistWhite)
            }else{
                Label(if(loading)"正在查询沿途天气…" else error?:"暂无覆盖全程的预报",14,mistWhite,mod=Modifier.padding(18.dp))
                if(!loading)Label("重试",14,Snow,true,Modifier.touch{retry()}.padding(12.dp))
            }
        }
    }
    if(editing && t!=null)ReportEditor(t,initialPosition=fraction,fromForecast=true){editing=false}
}


@Composable
private fun ForecastSeek(value:Float,change:(Float)->Unit,modifier:Modifier,maximum:Float,tint:Color){
    // Keep Material's touch target, semantics and directional key handling.
    Slider(value=value,onValueChange=change,modifier=modifier,valueRange=0f..maximum,
        thumb={
            Box(Modifier.size(23.dp).panel(12,tint.copy(.19f)),contentAlignment=Alignment.Center){
                Box(Modifier.size(16.dp).panel(8,Snow))
            }
        },
        track={
            Canvas(Modifier.fillMaxWidth().height(4.dp)){
                val start=Offset(0f,center.y)
                val end=Offset(size.width,center.y)
                drawLine(Snow.copy(.23f),start,end,size.height,StrokeCap.Round)
                if(value>0f)drawLine(tint,start,Offset(size.width*(value/maximum),center.y),size.height,StrokeCap.Round)
            }
        })
}
