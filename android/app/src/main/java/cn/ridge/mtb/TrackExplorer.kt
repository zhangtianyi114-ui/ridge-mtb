package cn.ridge.mtb

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.*
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

private sealed interface PreviewState {
    data object Loading:PreviewState
    data class Ready(val path:TrackGeometry,val profile:ElevationProfile?=ElevationProfile.from(path),val file:ImportedTrack?=null):PreviewState
    data object Invalid:PreviewState
}

@Composable
internal fun TrackExplorer(rideId:Long?){
    val context=LocalContext.current
    val nav=LocalNav.current
    var doc by rememberSaveable {mutableStateOf<String?>(null)}
    var onlineSelected by rememberSaveable{mutableStateOf(BuildConfig.MAPBOX_AVAILABLE)}
    val online=nav.store.mapAllowed(onlineSelected)
    var layers by remember{mutableStateOf(false)}
    var large by rememberSaveable{mutableStateOf(rideId==null)}
    androidx.activity.compose.BackHandler(enabled=large && rideId!=null){large=false}
    val location=rememberMapLocation()
    if(layers)MapLayers(online,{layers=false},{onlineSelected=false;location.overview()}){onlineSelected=true}
    var selectedId by rememberSaveable{mutableIntStateOf(mappedTrails.first().id)}
    var choosing by remember{mutableStateOf(false)}
    val selectedRoute=mappedTrails.firstOrNull{it.id==selectedId}?:mappedTrails.first()
    val publicRoute=rideId==null && doc==null
    if(choosing)Sheet("切换路线",{choosing=false}){
        mappedTrails.forEach{route->
            RowItem(if(selectedRoute==route)Ic.Check else Ic.Trail,route.name,
                "${route.city}  ·  ${route.distance} km  ·  预计爬升 ${route.up} m"){
                selectedId=route.id
                location.overview()
                choosing=false
            }
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){
            onlineSelected=BuildConfig.MAPBOX_AVAILABLE
            location.overview()
            doc=uri.toString()
        }
    }
    val currentDoc=doc
    // Discard all preview and query state when switching between a personal
    // file and the catalog. Never treat a previous private GPX as public.
    key(rideId,currentDoc,selectedRoute.id){
        val state by produceState<PreviewState>(PreviewState.Loading){
            value=PreviewState.Loading
            value=withContext(Dispatchers.IO){
                try{
                    if(publicRoute) return@withContext PreviewState.Ready(context.bundledRoute(selectedRoute.id))
                    val points=when{
                        rideId!=null->nav.tracker.db.points(rideId)
                        currentDoc!=null->{
                            val file=requireNotNull(context.contentResolver.openInputStream(Uri.parse(currentDoc))).use{parseFile(it)}
                            return@withContext PreviewState.Ready(TrackGeometry(file.points),file=file)
                        }
                        else->error("Missing track")
                    }
                    require(points.isNotEmpty())
                    PreviewState.Ready(TrackGeometry(points))
                }catch(c:CancellationException){throw c}
                catch(_:Exception){PreviewState.Invalid}
            }
        }
        val ready=state as? PreviewState.Ready
        var selectedWeather by remember(ready){mutableStateOf<Float?>(null)}
        var playing by remember(ready){mutableStateOf(false)}
        val progress=rememberSaveable(rideId,currentDoc){mutableFloatStateOf(1f)}
        var fraction by progress
        val life=LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(playing,life){
            if(playing)life.repeatOnLifecycle(Lifecycle.State.RESUMED){
                if(fraction>=1f)fraction=0f
                val from=fraction
                val begin=withFrameNanos{it}
                while(fraction<1f){
                    val elapsed=withFrameNanos{it}-begin
                    fraction=(from+elapsed/11_000_000_000f).coerceAtMost(1f)
                    // Hold an approximately 30 Hz cadence for GeoJSON point updates.
                    delay(18)
                }
                playing=false
            }
        }
        val forecastAt=selectedWeather
        if(ready!=null && forecastAt!=null)RouteWeatherSheet(ready.path,forecastAt,false,publicRoute=publicRoute,trail=selectedRoute.takeIf{publicRoute}){selectedWeather=null}
        Column(Modifier.fillMaxSize().navigationBarsPadding()){
            Bar(if(rideId!=null)"骑行轨迹" else "路线地图",{if(large && rideId!=null)large=false else nav.back()}){
                if(ready!=null && BuildConfig.PREVIEW_WEATHER){
                    Row(Modifier.heightIn(min=44.dp).touch("查询轨迹选点天气",weatherAction{
                        playing=false;selectedWeather=fraction
                    }).padding(horizontal=9.dp),verticalAlignment=V){
                        SmallWeatherIcon(WeatherMode.Sky,18,Accent);Gap(5);Label("天气",14,Accent,true)
                    }
                }
                if(rideId==null){
                    Row(Modifier.heightIn(min=44.dp).touch("选择 GPX 或 FIT 文件"){
                        runCatching{picker.launch(arrayOf("*/*"))}.onFailure{context.hint("无法打开文件选择器")}
                    }.padding(horizontal=12.dp),verticalAlignment=V){
                        Glyph(Ic.File,17,Accent);Gap(6);Label("GPX / FIT",14,Accent,true)
                    }
                }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().panel(if(large)21 else 23)){
                when{
                    ready!=null->{
                        TrackSurface(ready.path,online,Modifier.fillMaxSize(),request=location.request,progress=progress,follow=location.following,
                            user=location.fix,onBrowse={playing=false;location.pan()},
                            restoreDelay=recenterDelayMs(false,false),onRestore={location.recenter()})
                        // Short and landscape displays cannot fit a four-button rail.
                        val short=maxHeight<304.dp
                        val shade=Night.copy(.89f)
                        Row(Modifier.align(Alignment.TopEnd)
                            .padding(end=12.dp,top=9.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            if(!short || this@BoxWithConstraints.maxWidth>=330.dp)RoundIcon(Ic.Expand,if(large)"退出全屏" else "全屏地图",
                                bg=shade,tint=Snow){large=!large}
                            if(BuildConfig.MAPBOX_AVAILABLE)RoundIcon(Ic.Layers,"切换地图图层",bg=shade,tint=Snow){layers=true}
                        }
                        Row(Modifier.align(Alignment.BottomEnd).padding(end=12.dp,bottom=40.dp),
                            horizontalArrangement=Arrangement.spacedBy(8.dp)){
                            if(location.browsing)RecenterRoute(Modifier){location.overview()}
                            else RoundIcon(Ic.Trail,"显示整条轨迹",bg=Night.copy(.88f),tint=Snow){location.overview()}
                            RoundIcon(Ic.Locate,"定位到我的位置",bg=Night.copy(.88f),tint=if(location.following)Lime else Snow){
                                playing=false;location.locate()
                            }
                        }
                        if(BuildConfig.MAPBOX_AVAILABLE && !nav.store.mapAllowed() && maxHeight>=200.dp && maxWidth>=300.dp){
                            OnlineMapButton(Modifier.align(Alignment.TopStart).padding(start=12.dp,top=9.dp)){layers=true}
                        }
                        if(maxHeight>=182.dp)MapLocationHint(location,Modifier.align(Alignment.TopStart)
                            .padding(start=12.dp,top=60.dp,end=18.dp))
                    }
                    state is PreviewState.Invalid->Box(Modifier.align(Alignment.Center).padding(20.dp)){
                        if(rideId==null)Empty(Ic.File,"无法预览此路线","请选择含连续轨迹点的 GPX 或 FIT 文件，大小不超过 8 MB，最多 5 万个点。","返回路线地图"){
                            doc=null;onlineSelected=BuildConfig.MAPBOX_AVAILABLE
                        } else Empty(Ic.Trail,"暂无轨迹点","骑行统计仍可在报告中查看。")
                    }
                    else->CircularProgressIndicator(Modifier.align(Alignment.Center),color=Accent)
                }
            }
            if(ready!=null)Row(Modifier.fillMaxWidth().heightIn(min=if(large)48.dp else 32.dp)
                .verticalPull(up=large,enabled={true},progress={},finish={if(it)large=!large})
                .desc(if(large)"展开轨迹数据" else "收起轨迹数据").touch{large=!large}
                .padding(horizontal=18.dp),verticalAlignment=V,horizontalArrangement=Arrangement.Center){
                if(large){
                    Row(Modifier.weight(1f).heightIn(min=48.dp)
                        .then(if(publicRoute)Modifier.touch("切换路线"){playing=false;choosing=true} else Modifier),verticalAlignment=V){
                        Label(if(publicRoute)selectedRoute.name else if(doc!=null)"${ready.file?.format?.uppercase()} 路线" else "骑行轨迹",
                            15,Paper,true,Modifier.weight(1f,fill=false))
                        if(publicRoute){Gap(6);Glyph(Ic.Down,16,Accent)}
                    }
                    Label(decimal(ready.path.meters/1000,2)+" km",14,Body,true)
                    Gap(12);Label("展开数据",14,Accent,true)
                }else Box(Modifier.size(42.dp,4.dp).panel(4,Muted.copy(.60f)))
            }
            AnimatedVisibility(!large,enter=slideInVertically(tween(195)){it/3}+fadeIn(tween(150)),exit=fadeOut(tween(100))){
            Column(Modifier.fillMaxWidth().heightIn(max=214.dp).verticalScroll(rememberScrollState())
                .padding(horizontal=18.dp).padding(bottom=10.dp)){
                Row(verticalAlignment=V){
                    Column(Modifier.weight(1f)) {
                        if(publicRoute)Row(Modifier.touch("切换路线"){playing=false;choosing=true}
                            .heightIn(min=36.dp),verticalAlignment=V){
                            Label(selectedRoute.name,18,Paper,true,Modifier.weight(1f,fill=false))
                            Gap(6);Glyph(Ic.Down,16,Accent)
                        }else Label(if(rideId==null)"文件预览" else
                            nav.tracker.history.firstOrNull{it.id==rideId}?.name()?:"骑行轨迹",19,Paper,true)
                        if(ready!=null){
                            val g=ready.path
                            Label("${decimal(g.meters/1000,2)} km   ·   ${g.rawCount} 个点   ·   ${g.lines.size} 段",13,Muted)
                        }
                    }
                    if(BuildConfig.MAPBOX_AVAILABLE){
                        Row(Modifier.heightIn(min=46.dp).touch("切换地图底图"){layers=true},verticalAlignment=V){
                            Row(Modifier.panel(16,if(online)Moss else Soft).padding(12.dp,8.dp),verticalAlignment=V){
                                Glyph(Ic.Layers,16,if(online)Accent else Paper);Gap(6)
                                Label(if(online)nav.store.baseMap.title else "离线轨迹图",13,if(online)Accent else Paper,true)
                            }
                        }
                    }
                }
                if(ready!=null && ready.path.meters>0){
                    if(ready.profile!=null){
                        Gap(9)
                        TrackElevation(ready.path,ready.profile,progress){playing=false;if(location.following)location.overview();fraction=it}
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=V){
                        RoundIcon(if(playing)Ic.Pause else Ic.Play,if(playing)"暂停回放" else "回放轨迹",
                            tint=Accent,filled=true,size=43){location.overview();playing=!playing}
                        PlaybackSlider(progress,ready.path.meters){playing=false;if(location.following)location.overview();fraction=it}
                    }
                }
                TextBlock(when{
                    publicRoute->"路线待实地核验  ·  © OpenStreetMap contributors"
                    doc!=null->"预览不会自动保存。带时间的骑行可导入历史。"
                    online->"拖动进度条，查看沿途位置。"
                    BuildConfig.MAPBOX_AVAILABLE->"点「离线轨迹图」可切换到在线地图。"
                    else->"离线时只显示轨迹。"
                },Muted,12)
                ready?.file?.let{file->
                    Action("导入到历史或私人路线",Modifier.fillMaxWidth(),Ic.File,height=45,textSize=14){
                        nav.importPreview=file;playing=false;nav.open("library")
                    }
                }
                if(doc!=null)Label("返回路线地图",14,Accent,true,Modifier.touch{
                    location.overview();doc=null;onlineSelected=BuildConfig.MAPBOX_AVAILABLE
                }.padding(vertical=10.dp))
            }
            }
        }
    }
}

@Composable
private fun RowScope.PlaybackSlider(progress:State<Float>,meters:Double,seek:(Float)->Unit){
    val fraction=progress.value
    Slider(fraction,seek,Modifier.weight(1f).desc("轨迹回放进度"),
        colors=SliderDefaults.colors(thumbColor=Accent,activeTrackColor=Accent,inactiveTrackColor=Rule))
    Gap(10)
    Label("${decimal(meters*fraction/1000,2)} km",13,Paper,true)
}
