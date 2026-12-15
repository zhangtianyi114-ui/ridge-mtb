package cn.ridge.mtb

import android.animation.ValueAnimator
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*
import androidx.compose.ui.window.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.time.Instant
import java.time.format.DateTimeFormatter
import kotlin.math.*

private val updatedAt=DateTimeFormatter.ofPattern("HH:mm")
private fun Double?.reading(suffix:String="")=this?.let{decimal(it)+suffix}?:"—"
internal fun weatherSites(track:TrackGeometry):List<Float>{
    if(track.meters<=0)return listOf(0f)
    // A loop's start and finish often share an identical forecast grid.
    return listOf(0f,.25f,.5f,.75f,1f).distinctBy{track.cursor(it)?.forecastCell()}
}
internal fun RouteForecast.hourAt(time:Instant):RouteHour? =
    hours.firstOrNull{time.epochSecond-it.at.toEpochSecond() in 0..3599}

@Composable
internal fun RouteWeatherSheet(track:TrackGeometry,selected:Float,demo:Boolean,publicRoute:Boolean=false,
                               current:Boolean=false,trail:Trail?=null,park:CatalogRow.Trail?=null,close:()->Unit) {
    if(!weatherAvailable()){
        val ctx=LocalContext.current
        LaunchedEffect(Unit){close();ctx.hint(weatherMaintenance)}
        return
    }
    val initial=track.cursor(selected)?.forecastCell()?:return
    key(track,initial,publicRoute,current){
        var expanded by rememberSaveable{mutableStateOf(false)}
        val scope=rememberCoroutineScope()
        val dismiss by rememberUpdatedState(close)
        val motion=remember{WeatherMotion(scope,false){dismiss()}}
        fun leave(){if(expanded)expanded=false else motion.settle(true)}
        Dialog(onDismissRequest=::leave,properties=DialogProperties(
            usePlatformDefaultWidth=false,decorFitsSystemWindows=false,dismissOnClickOutside=false)){
            val window=(LocalView.current.parent as? DialogWindowProvider)?.window
            DisposableEffect(window){
                window?.setDimAmount(.14f)
                window?.setWindowAnimations(0)
                window?.let{
                    androidx.core.view.WindowCompat.getInsetsController(it,it.decorView).apply{
                        isAppearanceLightStatusBars=false
                        isAppearanceLightNavigationBars=false
                    }
                }
                onDispose{}
            }
            LaunchedEffect(motion){motion.settle(false)}
            val scroll=rememberScrollState()
            val lifecycle=LocalLifecycleOwner.current.lifecycle
            val resumed by lifecycle.currentStateFlow.collectAsState()
            val active=resumed==Lifecycle.State.RESUMED
            val allowMotion=motion.atRest && active && ValueAnimator.areAnimatorsEnabled() && !LocalNav.current.store.flag("contrast")
            val title=if(current)"当前位置天气" else if(demo)"示例轨迹天气" else "沿途天气"
            val position=rememberSaveable{mutableFloatStateOf(selected.coerceIn(0f,1f))}
            var fraction by position
            val cell=track.cursor(fraction)?.forecastCell()?:initial
            val sites=remember(track,publicRoute){if(publicRoute)weatherSites(track) else emptyList()}
            val observations=remember{mutableStateMapOf<ForecastCell,RouteForecast>()}
            var attempts by remember{mutableIntStateOf(if(publicRoute)1 else 0)}
            var authorizedRequest by remember{mutableIntStateOf(0)}
            var error by remember(cell){mutableStateOf<String?>(null)}
            var loading by remember(cell){mutableStateOf(false)}
            var mode by rememberSaveable{mutableStateOf(WeatherMode.Sky)}
            val selection=remember{mutableIntStateOf(0)}
            var playing by rememberSaveable{mutableStateOf(false)}
            val forecast=observations[cell]?.remaining(Instant.now())?:if(publicRoute)RouteWeatherApi.peek(cell) else null
            val hours=forecast?.hours.orEmpty()
            val index=selection.intValue.coerceIn(0,hours.lastIndex.coerceAtLeast(0))
            val h=hours.getOrNull(index)
            val profile by produceState<ElevationProfile?>(null,track){
                if(publicRoute)value=withContext(Dispatchers.Default){ElevationProfile.from(track)}
            }
            LaunchedEffect(cell,attempts,active){
                if(!active || attempts==0)return@LaunchedEffect
                loading=true;error=null
                if(publicRoute && cell!=initial)delay(360)
                while(isActive){
                    if(!publicRoute && authorizedRequest==attempts){
                        if(observations[cell]?.remaining(Instant.now())==null)error="重新查询此处天气"
                    }else try{
                        if(!publicRoute)authorizedRequest=attempts
                        val result=if(publicRoute)RouteWeatherApi.cached(cell) else RouteWeatherApi.query(cell)
                        observations[cell]=result.remaining(Instant.now())?:throw IllegalStateException()
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        error=when(e){
                            is ForecastPaused->weatherMaintenance
                            is TooManyForecasts->"查询较多，稍后再试"
                            else->"暂时无法更新天气"
                        }
                    }
                    loading=false
                    val loaded=observations[cell]?:break
                    // Refresh only a previously current public sample. A stale response
                    // from the provider must never trigger an immediate retry loop.
                    val refreshable=publicRoute && loaded.covers(Instant.now())
                    while(isActive){
                        val now=Instant.now()
                        val valid=loaded.remaining(now)
                        if(valid==null){observations.remove(cell);break}
                        val oldStart=observations[cell]?.hours?.firstOrNull()?.at
                        if(oldStart!=valid.hours.first().at){
                            selection.intValue=0
                            observations[cell]=valid
                        }
                        if(!loaded.covers(now)){
                            if(error==null && refreshable)break
                            if(error==null)error="可重新查询最新预报"
                        }
                        delay((valid.hours.first().at.plusHours(1).toEpochSecond()-now.epochSecond).coerceIn(1,25)*1000)
                    }
                    if(error!=null || !publicRoute){
                        if(observations[cell]==null)error="预报已过期"
                        break
                    }
                    delay(1500)
                }
            }
            // Bounded to the packaged GPX tracks. No prefetching on private files,
            // recorded rides or phone positions, even if a grid coincides.
            LaunchedEffect(active,publicRoute,forecast?.hours?.firstOrNull()?.at,attempts){
                if(!active || !publicRoute || forecast==null)return@LaunchedEffect
                delay(450)
                sites.mapNotNull{track.cursor(it)?.forecastCell()}.filterNot{it==cell}.forEach{grid->
                    launch{
                        try{observations[grid]=RouteWeatherApi.cached(grid)}
                        catch(e:CancellationException){throw e}
                        catch(_:Exception){ /* stay unlabelled if that grid is unavailable */ }
                    }
                    delay(180)
                }
            }
            LaunchedEffect(playing,active,hours){
                if(playing && active && hours.size>1)while(isActive){
                    delay(1480);selection.intValue=(selection.intValue+1)%hours.size
                }
            }
            CompositionLocalProvider(LocalWeatherMotion provides allowMotion,LocalRidgeColors provides DarkColors){
                Box(Modifier.fillMaxSize().graphicsLayer{translationY=(1f-motion.progress)*size.height}
                    .background(Ocean).verticalPull(enabled={!expanded && !scroll.canScrollBackward},
                        progress=motion::seek,finish=motion::settle)){
                    if(publicRoute && (trail!=null || park?.park!=null)){
                        TrailWeatherHome(trail?.name?:park!!.title,trail?.city?:park!!.city,trail,
                            track,profile,position,scroll,sites,observations,
                            forecast,selection,mode,{mode=it},playing,{playing=it},
                            error,loading,{attempts++},::leave)
                        return@Box
                    }
                    if(!expanded || h==null){
                    val sceneVisible by remember{derivedStateOf{scroll.value<1250}}
                    WeatherLandscape(h?.night==true,(h?.rain?:0.0)>0.0,false,h?.sky,
                        Modifier.fillMaxWidth().height(388.dp).graphicsLayer{
                            translationY=-min(scroll.value,400)*.2f
                        },allowMotion && sceneVisible && !expanded,showDisk=h?.night!=null && h.sky in listOf(Sky.Clear,Sky.Fair))
                    Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                        listOf(Ocean.copy(.2f),Ocean.copy(.06f),Ocean),endY=with(LocalDensity.current){414.dp.toPx()})))
                    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()){
                        Row(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=5.dp),verticalAlignment=V){
                            RoundIcon(Ic.Back,"返回路线",tint=Snow,bg=GlassInk.copy(.48f),size=42){leave()}
                            Label(title,17,Snow,true,Modifier.weight(1f),align=androidx.compose.ui.text.style.TextAlign.Center)
                            ForecastInfo()
                        }
                        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(scroll)
                            .padding(horizontal=14.dp).padding(bottom=26.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                            Row(Modifier.fillMaxWidth().padding(horizontal=5.dp),verticalAlignment=V){
                                Column(Modifier.weight(1f)){
                                    Label(trail?.name?:if(current)"附近" else "轨迹选点",23,Snow,true)
                                    val km=decimal(track.meters*fraction/1000,1)
                                    val location=when{
                                        !publicRoute->decimal(cell.latE2*.01,2)+"°, "+decimal(cell.lonE2*.01,2)+"°"
                                        fraction<=0f->"起点"
                                        fraction>=1f->"终点"
                                        else->"距起点 $km km"
                                    }
                                    val height=profile?.altitudeAt(track,fraction)?.roundToInt()
                                    Label(location+(height?.let{"  ·  海拔 $it m"}?:""),14,Snow,true)
                                }
                                Column(horizontalAlignment=Alignment.End){
                                    Num(h?.temperature?.let{"${it.roundToInt()}°"}?:"—",45,c=Snow)
                                    if(h!=null)Row(verticalAlignment=V){RouteHourIcon(h,19);Gap(4);Label(h.condition,13,Snow,true)}
                                }
                            }
                            profile?.let{
                                Column(Modifier.fillMaxWidth().padding(horizontal=6.dp)){
                                    TrackElevation(track,it,position,overview=true,weather=true){p->fraction=p}
                                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                                        repeat(5){j->Label(if(j==0)"起点" else decimal(track.meters*j/4000,1)+(if(j==4)" km" else ""),11,Ice)}
                                    }
                                }
                            }
                            if(attempts==0){
                                ForecastShell{Column(Modifier.padding(18.dp)){
                                    TextBlock("查询未来 24 小时的气温、降水和风。会发送上方取整的位置和应用渠道，不附带账号和轨迹。",Snow,14)
                                    Gap(16)
                                    Action("查询此处天气",Modifier.fillMaxWidth(),Ic.Pin){attempts++}
                                }}
                            }else if(h!=null && forecast!=null){
                                val haptic=LocalHapticFeedback.current
                                val select:(Int)->Unit={i->playing=false;selection.intValue=i}
                                val range=dayName(h.at.toLocalDateTime(),hours.first().at.toLocalDateTime())+" "+h.interval
                                Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=2.dp),verticalAlignment=V){
                                    WeatherStat("降水概率",h.chance?.let{"$it%"}?:"—")
                                    WeatherStat(h.direction+" · km/h",h.wind.reading())
                                    WeatherStat("阵风 · km/h",h.gust.reading())
                                }
                                ForecastShell{
                                    WeatherTabs(mode){mode=it}
                                    ThinRule()
                                    LocalHours(hours,index,mode){i->select(i);haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)}
                                    ThinRule()
                                    TimeStepper(range,index,hours.lastIndex,select)
                                }
                                val flowMode=if(mode==WeatherMode.Sky)WeatherMode.Wind else mode
                                ForecastShell{
                                    Row(Modifier.fillMaxWidth().padding(start=15.dp,end=6.dp),verticalAlignment=V){
                                        Label(if(flowMode==WeatherMode.Wind)"风向与风速" else "逐时降水",16,Snow,true,Modifier.weight(1f))
                                        Label(if(flowMode==WeatherMode.Wind)h.wind.reading(" km/h") else h.rain.reading(" mm"),14,ModeColor.getValue(flowMode),true)
                                        RoundIcon(Ic.Expand,"放大天气图",tint=Snow,iconSize=18){expanded=true}
                                    }
                                    ForecastFlow(track,fraction,h,flowMode,false,sites,observations){fraction=it}
                                    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=V){
                                        RoundIcon(if(playing)Ic.Pause else Ic.Play,if(playing)"暂停逐小时播放" else "按小时播放",tint=Snow,iconSize=16){playing=!playing}
                                        if(hours.size>1)Slider(index.toFloat(),{select(it.roundToInt())},Modifier.weight(1f).desc("选择预报时间"),
                                            valueRange=0f..hours.lastIndex.toFloat(),steps=hours.size-2,
                                            colors=weatherSliderColors())
                                        Label(h.label,13,Snow,true,Modifier.padding(horizontal=7.dp))
                                    }
                                }
                                ForecastShell{
                                    Gap(10)
                                    WeatherTimeline(remember(hours,mode){WeatherPlot(hours,mode)},selection){playing=false}
                                    Gap(10)
                                }
                                Row(Modifier.fillMaxWidth().padding(horizontal=4.dp),verticalAlignment=V){
                                    Label((if(error!=null)"上次预报" else "更新于")+" "+forecast.retrieved.format(updatedAt)+"  ·  当地时间",12,Ice,mod=Modifier.weight(1f))
                                    if(error!=null)Label("重试",14,Snow,true,Modifier.touch{attempts++}.padding(12.dp))
                                }
                            }else if(error!=null && !loading){
                                TextBlock(error.orEmpty(),Snow,15)
                                Action("重新查询",Modifier.fillMaxWidth()){attempts++}
                            }else{
                                Box(Modifier.fillMaxWidth().height(170.dp),contentAlignment=Alignment.Center){
                                    CircularProgressIndicator(Modifier.size(23.dp),color=Ice,strokeWidth=2.dp)
                                }
                            }
                        }
                    }
                    }
                    if(expanded && h!=null){
                        BackHandlerForMap { expanded=false }
                        val layer=if(mode==WeatherMode.Rain)mode else WeatherMode.Wind
                        Column(Modifier.fillMaxSize().background(Ocean).statusBarsPadding().navigationBarsPadding()
                            .verticalScroll(rememberScrollState()).padding(horizontal=14.dp)){
                            Row(verticalAlignment=V){
                                Label(trail?.name?:"选点天气",19,Snow,true,Modifier.weight(1f))
                                RoundIcon(Ic.Close,"关闭大图",tint=Snow){expanded=false}
                            }
                            WeatherTabs(layer){mode=it; if(it==WeatherMode.Sky)expanded=false}
                            ForecastFlow(track,fraction,h,layer,true,sites,observations){fraction=it}
                            TimeStepper(dayName(h.at.toLocalDateTime(),hours.first().at.toLocalDateTime())+" "+h.interval,index,hours.lastIndex){playing=false;selection.intValue=it}
                            Row(verticalAlignment=V){
                                RoundIcon(if(playing)Ic.Pause else Ic.Play,if(playing)"暂停逐小时播放" else "按小时播放",tint=Snow){playing=!playing}
                                if(hours.size>1)Slider(index.toFloat(),{playing=false;selection.intValue=it.roundToInt()},Modifier.weight(1f).desc("选择预报时间"),
                                    valueRange=0f..hours.lastIndex.toFloat(),steps=hours.size-2,
                                    colors=weatherSliderColors())
                            }
                            WeatherTimeline(remember(hours,layer){WeatherPlot(hours,layer)},selection){playing=false}
                        }
                    }
                }
            }
        }
    }
}
@Composable internal fun weatherSliderColors()=SliderDefaults.colors(
    thumbColor=Snow,activeTrackColor=Drip,inactiveTrackColor=Ice.copy(.17f),
    activeTickColor=Ocean.copy(.42f),inactiveTickColor=Ice.copy(.42f))
@Composable private fun BackHandlerForMap(back:()->Unit)=androidx.activity.compose.BackHandler(onBack=back)

@Composable
private fun RowScope.WeatherStat(title:String,value:String){
    Column(Modifier.weight(1f),horizontalAlignment=H){
        Label(title,12,Ice,true)
        Gap(3)
        Num(value,24,c=Snow)
    }
}
@Composable
private fun TimeStepper(range:String,i:Int,last:Int,set:(Int)->Unit){
    Row(Modifier.fillMaxWidth().padding(start=13.dp,end=4.dp),verticalAlignment=V){
        Label(range,13,Snow,true,Modifier.weight(1f))
        if(i>0)RoundIcon(Ic.Back,"上一小时",tint=Ice,iconSize=16){set(i-1)} else Gap(44)
        RoundIcon(Ic.Clock,"返回当前小时",tint=if(i==0)Ice else Drip,iconSize=16){set(0)}
        if(i<last)RoundIcon(Ic.Arrow,"下一小时",tint=Ice,iconSize=16){set(i+1)} else Gap(44)
    }
}

@Composable
private fun LocalHours(hours:List<RouteHour>,index:Int,mode:WeatherMode,select:(Int)->Unit){
    val state=rememberLazyListState()
    LaunchedEffect(index){
        if(state.layoutInfo.visibleItemsInfo.none{it.index==index})state.scrollToItem((index-2).coerceAtLeast(0))
    }
    val maxRain=remember(hours){hours.maxOf{it.rain?:0.0}.coerceAtLeast(.1)}
    LazyRow(Modifier.fillMaxWidth().padding(vertical=6.dp),state=state,
        contentPadding=PaddingValues(horizontal=8.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)){
        itemsIndexed(hours){i,v->
            val on=index==i
            val tint=ModeColor.getValue(mode)
            val fill by animateColorAsState(if(on)tint.copy(.15f) else Color.Transparent,tween(140),label="Hour")
            Column(Modifier.width(55.dp).panel(16,fill).semantics{selected=on}.touch{select(i)}.padding(vertical=7.dp),horizontalAlignment=H){
                Label(if(i==0)"现在" else if(v.at.hour==0)"明天" else "${v.at.hour}时",12,if(on)tint else Snow,true)
                Box(Modifier.height(37.dp),contentAlignment=Alignment.Center){
                    when(mode){
                        WeatherMode.Sky->RouteHourIcon(v,24)
                        WeatherMode.Rain->Box(Modifier.size(11.dp,28.dp).panel(6,Ice.copy(.15f)),contentAlignment=Alignment.BottomCenter){
                            v.rain?.takeIf{it>0}?.let{Box(Modifier.fillMaxWidth().fillMaxHeight((it/maxRain).toFloat().coerceAtLeast(.09f)).panel(6,Drip))}
                        }
                        WeatherMode.Wind->SmallWeatherIcon(mode,22,Breeze,v.downwindDegrees?.toFloat())
                    }
                }
                Label(when(mode){
                    WeatherMode.Sky->v.temperature?.let{"${it.roundToInt()}°"}?:"—"
                    WeatherMode.Rain->v.rain.reading()
                    WeatherMode.Wind->v.wind.reading()
                },15,Snow,true)
                Label(when(mode){
                    WeatherMode.Wind->v.direction
                    else->v.chance?.let{"$it%"}?:"—"
                },11,if(mode==WeatherMode.Wind)Breeze else Drip,true)
            }
        }
    }
}
