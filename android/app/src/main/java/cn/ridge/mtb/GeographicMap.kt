package cn.ridge.mtb

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.util.concurrent.ConcurrentHashMap
import java.time.Instant
import kotlin.math.roundToInt

// Public, packaged routes only. User GPX files and ride records stay out of this cache.
private val routeCache=ConcurrentHashMap<Int,TrackGeometry>()
internal fun android.content.Context.bundledRoute(id:Int):TrackGeometry =
    routeCache.computeIfAbsent(id){
        assets.open("route-$it.gpx").use{source->TrackGeometry(readGpx(source))}
    }
@Composable
internal fun mappedGeometry(id:Int?):TrackGeometry? {
    val app=LocalContext.current.applicationContext
    if(id==null)return null
    return key(id){
        val data by produceState(routeCache[id]){
            if(value==null)value=withContext(Dispatchers.IO){app.bundledRoute(id)}
        }
        data
    }
}

@Composable
internal fun HereMap(){
    val nav=LocalNav.current
    val location=rememberMapLocation(autoCenter=true)
    val empty=remember{TrackGeometry(emptyList())}
    var weather by remember{mutableStateOf<Fix?>(null)}
    var menu by remember{mutableStateOf(false)}
    Box(Modifier.fillMaxSize().navigationBarsPadding()){
        TrackSurface(empty,true,Modifier.fillMaxSize(),follow=location.following,request=location.request,
            user=location.fix,immersive=true,onBrowse={location.pan()},
            restoreDelay=if(location.fix!=null)recenterDelayMs(false,false) else 0L,
            onRestore={if(location.fix!=null)location.recenter()})
        val shade=Night.copy(.87f)
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(14.dp,9.dp),verticalAlignment=V){
            RoundIcon(Ic.Back,"返回",tint=Snow,bg=shade){nav.back()}
            Gap(8)
            Label("当前位置",14,Snow,true,Modifier.panel(20,shade).padding(14.dp,10.dp))
            Spacer(Modifier.weight(1f))
            if(BuildConfig.PREVIEW_WEATHER && location.fix!=null){
                Row(Modifier.panel(20,shade).touch("查看当前位置天气",weatherAction{weather=location.fix}).padding(12.dp),verticalAlignment=V){
                    SmallWeatherIcon(WeatherMode.Sky,18,Lime);Gap(6);Label("天气",14,Snow,true)
                }
            }
        }
        Column(Modifier.align(Alignment.BottomEnd).padding(14.dp,43.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
            if(BuildConfig.MAPBOX_AVAILABLE)RoundIcon(Ic.Layers,"切换地图图层",bg=shade,tint=Snow){menu=true}
            RoundIcon(Ic.Locate,"重新定位",bg=shade,tint=if(location.following)Lime else Snow){location.locate()}
        }
        if(BuildConfig.MAPBOX_AVAILABLE && !nav.store.mapAllowed()){
            OnlineMapButton(Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start=14.dp,top=70.dp)){menu=true}
        }
        Label(location.message.ifEmpty{if(location.fix!=null)"点定位按钮回到当前位置" else "点定位按钮查找当前位置"},
            13,Snow,true,Modifier.align(Alignment.BottomStart).padding(start=14.dp,end=68.dp,bottom=47.dp)
                .panel(17,shade).padding(13.dp,9.dp),lines=2)
    }
    if(menu)MapLayers(true,{menu=false})
    weather?.let{fix->
        val point=remember(fix){TrackGeometry(listOf(fix))}
        RouteWeatherSheet(point,0f,false,current=true){weather=null}
    }
}

@Composable
internal fun GeographicMap(t:Trail,mod:Modifier,full:Boolean=false,selected:Float?=null,surfaceHeight:Int=0){
    val n=LocalNav.current
    val context=LocalContext.current
    val db=n.store
    val data=mappedGeometry(t.id)
    val layer=db.baseMap==BaseMap.DARK
    val save=db.flag("trail-"+t.id)
    val location=rememberMapLocation()
    val shade=Night.copy(.89f)
    val fraction=rememberUpdatedState(selected?:1f)
    var offline by rememberSaveable{mutableStateOf(false)}
    var menu by remember{mutableStateOf(false)}
    var showWeather by remember{mutableStateOf(false)}
    val bottom=if(full)LocalDockSpace.current else 28.dp
    LaunchedEffect(selected){if(selected!=null && location.following)location.overview()}
    BoxWithConstraints(mod.background(Base)){
        if(data!=null){
            TrackSurface(data,!offline,Modifier.fillMaxSize().padding(bottom=if(full)bottom else 0.dp),
                follow=location.following,request=location.request,user=location.fix,progress=fraction,
                bright=!layer,immersive=true,surfaceHeight=surfaceHeight,onBrowse={location.pan()},
                restoreDelay=recenterDelayMs(false,false),onRestore={location.recenter()})
        }else CircularProgressIndicator(Modifier.align(Alignment.Center),color=Accent)
        Box(Modifier.fillMaxWidth().height(102.dp).background(Brush.verticalGradient(listOf(Night.copy(.56f),Color.Transparent))))
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(14.dp,7.dp),verticalAlignment=V){
            RoundIcon(Ic.Back,"返回",tint=Snow,bg=shade){n.back()}
            Gap(8)
            Box(Modifier.weight(1f).padding(end=6.dp)){
                Label(if(full)t.name else t.city+" · "+t.kind,12,Snow,true,Modifier.panel(16,shade).padding(10.dp,6.dp))
            }
            if(BuildConfig.PREVIEW_WEATHER && data!=null){
                Box(Modifier.size(44.dp).panel(22,shade).desc("打开沿线天气").touch("打开沿线天气",weatherAction{showWeather=true}),
                    contentAlignment=Alignment.Center){SmallWeatherIcon(WeatherMode.Sky,22,Snow)}
                Gap(8)
            }
            RoundIcon(Ic.Save,if(save)"取消收藏路线" else "收藏路线",tint=if(save)Lime else Snow,bg=shade,filled=save){
                val added=db.toggle("trail-"+t.id)
                context.hint(if(added)"已收藏路线" else "已取消收藏")
            }
            Gap(8)
            RoundIcon(Ic.Share,"分享路线",tint=Snow,bg=shade){
                context.sharePlain("RIDGE · "+t.name+"\n"+t.city+" · "+t.distance+" km · 预计爬升 "+t.up+" m\n路线未经实地核验，出发前请确认通行规定。")
            }
        }
        val statusTop=WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val toolbar=mapToolCount((maxHeight-bottom-statusTop).value)
        if(toolbar>0){
            Column(Modifier.align(Alignment.BottomEnd).padding(end=12.dp,bottom=bottom+32.dp),verticalArrangement=Arrangement.spacedBy(7.dp)){
                if(toolbar>=3 && BuildConfig.MAPBOX_AVAILABLE)RoundIcon(Ic.Layers,"切换地图图层",tint=Snow,bg=shade){menu=true}
                if(toolbar>=2 || location.browsing)RoundIcon(Ic.Trail,"显示整条路线",tint=if(location.browsing)Lime else Snow,bg=shade){location.overview()}
                if(toolbar>=2 || !location.browsing)RoundIcon(Ic.Locate,"定位到我的位置",tint=if(location.following)Lime else Snow,bg=shade){
                    location.locate()
                }
            }
            val hint=Modifier.align(Alignment.TopStart).statusBarsPadding().padding(start=14.dp,top=62.dp,end=72.dp)
            if(location.browsing)RecenterRoute(hint){location.overview()}
            else MapLocationHint(location,hint)
        }
        if(toolbar>0 && maxHeight-bottom-statusTop>196.dp)Row(Modifier.align(Alignment.BottomStart)
            .padding(start=14.dp,end=68.dp,bottom=bottom+37.dp),verticalAlignment=V){
            Row(Modifier.panel(16,shade).touch{if(full)n.back() else n.open("map/"+t.id)}
                .heightIn(min=44.dp).padding(horizontal=13.dp),verticalAlignment=V){
                Glyph(if(full)Ic.Back else Ic.Expand,15,Snow);Gap(5)
                Label(if(full)"返回详情" else "全屏",12,Snow,true)
            }
            if(BuildConfig.MAPBOX_AVAILABLE && !db.mapAllowed() && this@BoxWithConstraints.maxWidth>=316.dp){
                Gap(7)
                OnlineMapButton{menu=true}
            }
        }
    }
    if(menu)MapLayers(!offline,{menu=false},{offline=true;location.overview()}){offline=false}
    if(showWeather && data!=null)RouteWeatherSheet(data,selected?:0f,false,publicRoute=true,trail=t){showWeather=false}
}

@Composable
internal fun RecenterRoute(modifier:Modifier,center:()->Unit){
    Row(modifier.panel(22,Night.copy(.9f)).touch("路线居中",center)
        .heightIn(min=44.dp).padding(horizontal=14.dp),verticalAlignment=V){
        Glyph(Ic.Trail,17,Lime);Gap(7)
        Label("路线居中",13,Snow,true)
    }
}

@Composable
internal fun MappedTrailPage(t:Trail){
    val n=LocalNav.current
    val db=n.store
    val path=mappedGeometry(t.id)
    val bottom=LocalDockSpace.current
    val saved=db.flag("offline-"+t.id)
    val start=rememberGpsStart("trail/${t.id}",routeId=t.id)
    var selected by rememberSaveable(t.id){mutableStateOf<Float?>(null)}
    var weather by remember{mutableStateOf(false)}
    var editing by rememberSaveable{mutableStateOf(false)}
    var offline by remember{mutableStateOf(false)}
    val scroll=rememberScrollState()
    Box(Modifier.fillMaxSize()){
        TrailSheet(t,selected,scroll,header={
            Row(verticalAlignment=V){
                Label(t.name,23,Paper,true,Modifier.weight(1f))
                Grade(t)
            }
            Gap(5)
            Label(t.city+"  ·  "+t.kind+"  ·  "+t.direction,13,Muted)
            Gap(11);RuleLine();Gap(12)
            TrailStats(t,29)
        }){
            Gap(13)
            if(path!=null && BuildConfig.PREVIEW_WEATHER)RouteForecastCard(path,selected?:0f){weather=true}
            Gap(14)
            if(path!=null)RouteElevation(path,selected){selected=it}
            Gap(14)
            val reports=db.reports(t.id)
            Row(Modifier.fillMaxWidth(),verticalAlignment=V){
                Label("路况记录",18,Paper,true,Modifier.weight(1f))
                Row(Modifier.heightIn(min=44.dp).touch("记录这里的路况"){editing=true},verticalAlignment=V){
                    Glyph(Ic.Plus,17,Accent);Gap(5);Label("记路况",14,Accent,true)
                }
            }
            if(reports.isEmpty())TextBlock("可在沿途标记碎石、积水和封路位置。标记保存在本机。",Muted,13)
            var showAll by rememberSaveable(t.id){mutableStateOf(false)}
            reports.take(if(showAll)reports.size else 3).forEach{report->
                RowItem(Ic.Pin,report.heading,stamp(report.observedAt)+(report.marker?.let{
                    "  ·  距起点 ${decimal(it*t.km,2)} km"
                }?:"")){n.open("condition/${t.id}/${report.whenMs}")}
            }
            if(reports.size>3)Label(if(showAll)"收起" else "查看全部 ${reports.size} 条",14,Accent,true,
                Modifier.touch{showAll=!showAll}.padding(vertical=12.dp))
            Gap(20)
            Label("路线介绍",18,bold=true)
            Gap(8);TextBlock(t.guide)
            Gap(10)
            TextBlock("根据公开路网整理，尚未实地核验。难度、时间和爬升为估算值。出发前请确认是否允许骑行。",Muted,13)
            Gap(12)
            TextBlock("路线 © OpenStreetMap contributors · ODbL\n高程参考 Mapzen Terrain Tiles",Muted,12)
            Spacer(Modifier.height(115.dp+bottom))
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Base).navigationBarsPadding()
            .padding(18.dp,12.dp),verticalAlignment=V){
            Column(Modifier.size(61.dp,58.dp).panel(17,Soft).touch{offline=true},horizontalAlignment=H,verticalArrangement=Arrangement.Center){
                Glyph(if(saved)Ic.Check else Ic.Download,21,if(saved)Accent else Paper)
                Gap(2);Label(if(saved)"已离线" else "离线",12,if(saved)Accent else Body)
            }
            Gap(12)
            Action(if(n.tracker.current!=null)"返回骑行" else "开始骑行",Modifier.weight(1f),Ic.Nav,height=58,textSize=18,enabled=n.tracker.ready){
                if(n.tracker.current!=null)n.ride() else start()
            }
        }
    }
    if(editing)ReportEditor(t,selected?:0f,true){editing=false}
    if(weather && path!=null)RouteWeatherSheet(path,selected?:0f,false,publicRoute=true,trail=t){weather=false}
    if(offline)Sheet("离线路线",{offline=false}){
        Column(Modifier.padding(20.dp,12.dp)){
            TextBlock("已内置路线轨迹和海拔曲线。道路底图和天气需要网络。加入列表后，可从「我的」快速找到这条路线。")
            Gap(16)
            Action(if(saved)"从离线列表移除" else "加入离线列表",Modifier.fillMaxWidth(),Ic.Download){
                db.toggle("offline-"+t.id);offline=false
            }
        }
    }
}

@Composable
private fun RouteForecastCard(data:TrackGeometry,fraction:Float,open:()->Unit){
    if(!weatherAvailable()){
        Row(Modifier.fillMaxWidth().panel(18,Soft).padding(14.dp,13.dp),verticalAlignment=V){
            SmallWeatherIcon(WeatherMode.Sky,24,Muted);Gap(10)
            Label(weatherMaintenance,14,Body,lines=2)
        }
        return
    }
    val cell=data.cursor(fraction)?.forecastCell()?:return
    var reading by remember(cell){mutableStateOf(RouteWeatherApi.peek(cell)?.takeIf{it.covers(Instant.now())}?.hours?.firstOrNull())}
    var failed by remember(cell){mutableStateOf(false)}
    LaunchedEffect(cell){
        delay(450)
        while(isActive){
            try{
                val first=RouteWeatherApi.cached(cell).hours.first()
                reading=first;failed=false
                val left=first.at.plusHours(1).toEpochSecond()-Instant.now().epochSecond
                delay(left.coerceIn(1,900)*1000L)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){failed=true;reading=null;delay(120000)}
        }
    }
    val h=reading
    Row(Modifier.fillMaxWidth().panel(18,Ocean).background(Brush.linearGradient(
        listOf(Color(0xff35688a),Color(0xff172e47)))).touch("查看路线天气",action=open)
        .padding(14.dp,13.dp),verticalAlignment=V){
        if(h==null)SmallWeatherIcon(WeatherMode.Sky,28,Snow) else RouteHourIcon(h,30)
        Gap(10)
        Column(Modifier.weight(1f)){
            Label(if(fraction==0f)"起点天气" else decimal(data.meters*fraction/1000,1)+" km 处天气",15,Snow,true)
            Gap(4)
            Label(when{
                failed->"暂时无法更新，点此重试"
                h==null->"逐小时预报 · 降水 · 风"
                else->"降水 "+(h.chance?.let{"$it%"}?:"—")+" · "+h.direction+" "+(h.wind?.let{decimal(it)+" km/h"}?:"—")
            },12,Ice,lines=2)
        }
        h?.temperature?.let{Label(it.roundToInt().toString()+"°",27,Snow,true)}
        Gap(5);Glyph(Ic.Arrow,16,Snow)
    }
}

@Composable
private fun RouteElevation(path:TrackGeometry,selected:Float?,select:(Float?)->Unit){
    val profile=remember(path){ElevationProfile.from(path)}?:return
    val progress=rememberUpdatedState(selected?:0f)
    TrackElevation(path,profile,progress,overview=true){select(it)}
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
        repeat(5){i->Label(if(i==0)"0 km" else decimal(path.meters*i/4000.0,1)+(if(i==4)" km" else ""),11,Muted)}
    }
    if(selected!=null){
        Row(Modifier.fillMaxWidth().touch("返回路线起点"){select(null)}.heightIn(min=44.dp),verticalAlignment=V){
            Label("距起点 ${decimal(path.meters*selected/1000,2)} km",14,Accent,true,Modifier.weight(1f))
            Label("回到起点",13,Accent,true)
        }
    }
}
