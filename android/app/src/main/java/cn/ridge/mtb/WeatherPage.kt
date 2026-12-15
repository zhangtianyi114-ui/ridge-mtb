@file:OptIn(androidx.compose.animation.ExperimentalSharedTransitionApi::class)
package cn.ridge.mtb

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.*
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*
import kotlin.math.*


@Composable
internal fun WeatherPage(initial:Forecast,active:Boolean,motion:WeatherMotion){
    val t=initial.trail
    val nav=LocalNav.current
    val date=initial.start
    var site by rememberSaveable{mutableIntStateOf(0)}
    var hour by rememberSaveable{mutableIntStateOf(0)}
    var mode by rememberSaveable{mutableStateOf(WeatherMode.Sky)}
    var selectedDay by rememberSaveable{mutableIntStateOf(-1)}
    var locationSheet by rememberSaveable{mutableStateOf(false)}
    var along by rememberSaveable{mutableStateOf(false)}
    var departure by rememberSaveable{mutableIntStateOf(0)}
    var distance by rememberSaveable(t.id){mutableDoubleStateOf(routePassages(t)[2].km)}
    var layer by rememberSaveable{mutableStateOf(WeatherMode.Wind)}
    var fullMap by rememberSaveable{mutableStateOf(false)}
    val f=remember(initial,site){if(site==0)initial else SampleWeather.create(t,date,site)}
    val h=f.next[hour]
    val location=SampleWeather.locations(t)[site]
    val day=f.days.first{it.date.toLocalDate()==h.at.toLocalDate()}
    val scroll=rememberLazyListState()
    val density=LocalDensity.current
    val collapse by remember(scroll,density){
        derivedStateOf {
            if(scroll.firstVisibleItemIndex>0)1f else
                (scroll.firstVisibleItemScrollOffset/with(density){164.dp.toPx()}).coerceIn(0f,1f)
        }
    }
    // Header content changes only at the two visual thresholds. Pixel motion
    // is read inside draw/graphicsLayer, outside the list composition.
    val compactTitle by remember(scroll,density){derivedStateOf{collapse>.80f}}
    val showSummary by remember(scroll,density){derivedStateOf{collapse>.65f}}
    val skyVisible by remember(scroll,density){derivedStateOf{collapse<.99f}}
    val high=nav.store.flag("contrast")
    val listState=rememberLazyListState()
    // Both map sizes share these exact selections and the same route geometry.
    LaunchedEffect(hour){
        if(listState.layoutInfo.visibleItemsInfo.none{it.index==hour} ||
            (hour==0 && listState.firstVisibleItemScrollOffset!=0)){
            listState.scrollToItem(maxOf(hour-2,0))
        }
    }
    WeatherBack(active && !along && !fullMap && !locationSheet && selectedDay<0,motion)
    val still=motion.atRest
    CompositionLocalProvider(LocalWeatherMotion provides (active && still && !fullMap && !along)){
    Box(Modifier.fillMaxSize().background(Ocean).verticalPull(
        enabled={active && !fullMap && !scroll.canScrollBackward},
        progress=motion::seek,finish=motion::settle
    )) {
        WeatherSky(h,Modifier.fillMaxWidth().height(395.dp).graphicsLayer{
            alpha=1f-.69f*collapse
            translationY=-collapse*52.dp.toPx()
        },animated=active && still && !along && !fullMap && !high && skyVisible)
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent,Ocean.copy(.65f),Ocean),endY=with(density){840.dp.toPx()})))
        LazyColumn(Modifier.fillMaxSize().statusBarsPadding(),state=scroll,contentPadding=PaddingValues(start=14.dp,end=14.dp,top=60.dp,bottom=32.dp+LocalDockSpace.current),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            item("sky") {
                Column(Modifier.fillMaxWidth().graphicsLayer{alpha=1f-collapse},horizontalAlignment=H){
                    Label("${t.city} · $location  ${f.elevation} m",14,Snow,true)
                    Box(contentAlignment=Alignment.Center){
                        Text("${h.temp}°",fontSize=73.sp,lineHeight=84.sp,color=Snow,fontFamily=InterfaceFont,
                            fontWeight=FontWeight.Normal,letterSpacing=0.sp,modifier=Modifier.padding(start=17.dp),
                            style=TextStyle(shadow=Shadow(Color.Black.copy(.16f),Offset(0f,4f),12f)))
                    }
                    Row(verticalAlignment=V) {
                        WeatherGlyph(h.state,h.night,27);Gap(6);Label(h.condition,19,Snow,true)
                    }
                    Gap(3)
                    Label("最高 ${day.high}°   最低 ${day.low}°   ·   体感 ${h.apparent}°",15,Snow,true)
                    Gap(12)
                }
            }
            item("hours"){
                ForecastShell{
                    WeatherTabs(mode){mode=it}
                    ThinRule()
                    HourStrip(f.next,mode,hour,listState){hour=it}
                    ThinRule()
                    Row(Modifier.fillMaxWidth().padding(start=14.dp,end=13.dp).heightIn(min=44.dp),verticalAlignment=V){
                        Label(if(hour==0)"现在" else dayName(h.at,date)+" "+h.hourText,12,Ice,true)
                        Gap(9)
                        Label(when(mode){
                            WeatherMode.Sky -> "${h.condition}  ·  降水 ${h.probability}%  ·  ${h.direction} ${h.speed} km/h"
                            WeatherMode.Rain -> "${rainText(h.mm)} 毫米  ·  降水概率 ${h.probability}%"
                            WeatherMode.Wind -> "${h.direction} ${h.speed} km/h  ·  阵风 ${h.gust} km/h"
                        },13,Snow,true,Modifier.weight(1f),lines=2)
                        if(hour!=0)RoundIcon(Ic.Clock,"返回当前小时",size=37,iconSize=17,tint=Drip){hour=0}
                    }
                }
            }
            item("map"){
                WeatherMapPanel(f,mode,hour,false,{hour=it},{fullMap=true},along={along=true})
            }
            item("summary"){
                ForecastShell {
                    Row(Modifier.fillMaxWidth().padding(horizontal=15.dp,vertical=13.dp),verticalAlignment=V){
                        SmallWeatherIcon(mode,21,ModeColor.getValue(mode));Gap(11)
                        TextBlock(when(mode){
                            WeatherMode.Sky->when(f.nextRain){
                                -1->"未来 24 小时暂无降水，最大阵风 ${f.peakHour.gust} km/h。"
                                0->"当前${f.now.condition}，未来 24 小时降水约 ${rainText(f.nextAmount)} 毫米。"
                                else->"预计 ${f.nextRain} 小时后开始降水，未来 24 小时约 ${rainText(f.nextAmount)} 毫米。"
                            }
                            WeatherMode.Rain->"过去 24 小时降水 ${rainText(f.recentRain)} 毫米。未来 24 小时降水概率最高 ${f.next.maxOf{it.probability}}%。"
                            WeatherMode.Wind->"${dayName(f.peakHour.at,date)} ${f.peakHour.hourText} 阵风最强，约 ${f.peakHour.gust} km/h。"
                        },Snow,14,Modifier.weight(1f))
                    }
                }
            }
            item("days"){
                DailyPanel(f,mode){selectedDay=it}
            }
            item("wind"){
                WindPanel(h)
            }
            item("facts"){
                OtherReadings(f,h)
            }
            item("demo"){
                TextBlock("${t.name} · 北京时间 · 示例预报\n天气、风和降水均为模拟数据，请勿据此安排骑行。",Ice,12,Modifier.padding(horizontal=7.dp,vertical=8.dp))
            }
        }
        Row(Modifier.fillMaxWidth().drawBehind{drawRect(Ocean.copy(alpha=.92f*collapse))}.statusBarsPadding()
            .padding(horizontal=12.dp).heightIn(min=58.dp),verticalAlignment=V){
            RoundIcon(Ic.Back,"返回路线",tint=Snow,bg=GlassInk.copy(.47f),size=41){motion.settle(true)}
            Column(Modifier.weight(1f).touch("切换沿途地点"){locationSheet=true},horizontalAlignment=H){
                Row(verticalAlignment=V){
                    Label(t.name,if(compactTitle)18 else 20,Snow,true)
                    Gap(5);Glyph(Ic.Down,15,Snow)
                }
                if(showSummary)Label("$location  ·  ${h.hourText}  ·  ${h.temp}° ${h.condition}",12,Ice,true)
            }
            Box(Modifier.width(49.dp),contentAlignment=Alignment.Center){
                Label("示例",12,Snow,true,Modifier.panel(15,GlassInk.copy(.55f)).padding(9.dp,5.dp))
            }
        }
    }
    }
    AnimatedVisibility(visible=active && fullMap,
        enter=fadeIn(tween(165))+scaleIn(tween(248,easing=RidgeEase),.87f,TransformOrigin(.5f,.75f)),
        exit=fadeOut(tween(180))+scaleOut(tween(195,easing=RidgeEase),.9f,TransformOrigin(.5f,.75f))){
        Box(Modifier.fillMaxSize().pointerInput(Unit){awaitPointerEventScope{while(true)awaitPointerEvent()}}){
            FullWeatherMap(f,mode,hour,{hour=it},{mode=it}){fullMap=false}
        }
    }
    if(active && along)AlongWeatherSheet(initial,layer,{layer=it},departure,{departure=it},distance,{distance=it}){along=false}
    if(active && selectedDay>=0) DayDetails(f.days[selectedDay],mode,date){selectedDay=-1}
    if(active && locationSheet)Sheet("沿途天气 · 示例",{locationSheet=false}){
        SampleWeather.locations(t).forEachIndexed{i,name->
            val reading=remember(initial,i){if(i==0)initial else SampleWeather.create(t,date,i)}.next[hour]
            RowItem(if(i==site)Ic.Check else Ic.Pin,"$name · ${SampleWeather.elevations(t)[i]} m",
                "${reading.hourText}  ${reading.condition} ${reading.temp}°  ·  ${reading.direction} ${reading.speed} km/h",
                if(i==site)Accent else Paper){site=i;locationSheet=false}
        }
    }
}

@Composable
internal fun ThinRule()=HorizontalDivider(Modifier.padding(horizontal=15.dp),.7.dp,Snow.copy(.12f))

@Composable
internal fun WeatherTabs(mode:WeatherMode,select:(WeatherMode)->Unit) {
    val active by animateFloatAsState(mode.ordinal.toFloat(),spring(.84f,755f),label="Weather mode")
    val haptic=LocalHapticFeedback.current
    Row(Modifier.fillMaxWidth().padding(7.dp).clip(CircleShape).background(Ocean.copy(.42f)).padding(3.dp)
        .drawBehind{
            val third=size.width/3f
            drawRoundRect(Snow.copy(.20f),Offset(active*third,0f),Size(third,size.height),CornerRadius(size.height/2))
        }) {
        WeatherMode.entries.forEach{tab->
            val on=mode==tab
            Row(Modifier.weight(1f).heightIn(min=39.dp).clip(CircleShape).semantics{selected=on}
                .touch{
                    if(!on){
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                        select(tab)
                    }
                },verticalAlignment=V,horizontalArrangement=Arrangement.Center){
                SmallWeatherIcon(tab,18,if(on)ModeColor.getValue(tab) else Ice)
                Gap(6)
                Label(tab.title,15,if(on)Snow else Ice,true)
            }
        }
    }
}

@Composable
internal fun WeatherSwitch(mode:WeatherMode,select:(WeatherMode)->Unit){
    Row(Modifier.fillMaxWidth().padding(start=15.dp,end=10.dp,top=11.dp,bottom=11.dp),verticalAlignment=V){
        Column(Modifier.weight(1f)){
            Label(if(mode==WeatherMode.Sky)"天气状况" else mode.title,17,Snow,true)
            Label(mode.detail,12,Ice,lines=2)
        }
        Gap(5)
        val slot by animateFloatAsState(mode.ordinal.toFloat(),spring(.81f,720f),label="Forecast selection")
        Row(Modifier.panel(25,Ocean.copy(.48f)).padding(3.dp).drawBehind{
            val third=size.width/3f
            drawRoundRect(Snow.copy(.185f),Offset(slot*third,0f),Size(third,size.height),CornerRadius(size.height/2))
        }){
            WeatherMode.entries.forEach{tab->
                val on=mode==tab
                Box(Modifier.size(43.dp,38.dp).clip(CircleShape).semantics{selected=on;contentDescription=tab.title}
                    .touch{select(tab)},contentAlignment=Alignment.Center){
                    SmallWeatherIcon(tab,21,if(on)ModeColor.getValue(tab) else Ice.copy(.82f))
                }
            }
        }
    }
}

@Composable
internal fun HourStrip(hours:List<HourlyWeather>,mode:WeatherMode,selected:Int,
                        list:LazyListState,now:Boolean=true,choose:(Int)->Unit){
    val haptic=LocalHapticFeedback.current
    val color=ModeColor.getValue(mode)
    val barTop=hours.maxOf{it.mm}.toFloat().coerceAtLeast(2f)
    val windTop=hours.maxOf{it.gust}.toFloat().coerceAtLeast(15f)
    LazyRow(Modifier.fillMaxWidth().padding(vertical=10.dp),state=list,
        contentPadding=PaddingValues(horizontal=9.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)){
        itemsIndexed(hours,key={i,_->i}){i,h->
            val on=selected==i
            val alpha by animateFloatAsState(if(on)1f else 0f,tween(114),label="Selected time")
            Column(Modifier.width(55.dp).panel(16,color.copy(.12f*alpha)).semantics{this.selected=on}
                .touch{
                    if(!on)haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                    choose(i)
                }.padding(vertical=9.dp),horizontalAlignment=H) {
                Label(if(now && i==0)"现在" else if(h.hour==0 && now)"明天" else "${h.hour}时",13,if(on)color else Snow,true)
                Gap(6)
                Crossfade(mode,animationSpec=tween(220),label="Hourly mode"){tab->
                    Column(Modifier.width(55.dp).heightIn(min=70.dp),horizontalAlignment=H,verticalArrangement=Arrangement.SpaceBetween) {
                        when(tab){
                            WeatherMode.Sky->{
                                WeatherGlyph(h.state,h.night,26)
                                Label(if(h.probability>=20)"${h.probability}%" else "",11,Drip,true)
                                Label("${h.temp}°",17,Snow,true)
                            }
                            WeatherMode.Rain->{
                                Label("${rainText(h.mm)}",12,Snow,true)
                                Box(Modifier.width(20.dp).height(28.dp).panel(5,Snow.copy(.09f)),contentAlignment=Alignment.BottomCenter){
                                    Box(Modifier.fillMaxWidth().fillMaxHeight((h.mm.toFloat()/barTop).coerceAtLeast(.04f)).panel(4,Drip))
                                }
                                Label("${h.probability}%",12,Drip,true)
                            }
                            WeatherMode.Wind->{
                                SmallWeatherIcon(WeatherMode.Wind,19,Breeze,h.from+180f)
                                Label("${h.speed}",16,Snow,true)
                                Canvas(Modifier.width(32.dp).height(20.dp)){
                                    val k=size.width/2
                                    drawLine(Breeze.copy(.35f),Offset(k,size.height),Offset(k,size.height*(1-h.gust/windTop)),14.dp.toPx(),StrokeCap.Round)
                                    drawLine(Breeze,Offset(k,size.height),Offset(k,size.height*(1-h.speed/windTop)),7.dp.toPx(),StrokeCap.Round)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
