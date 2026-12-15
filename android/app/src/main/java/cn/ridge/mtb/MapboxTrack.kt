package cn.ridge.mtb

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import android.widget.FrameLayout
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import com.mapbox.maps.plugin.DistanceUnits
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.logo.logo
import com.mapbox.maps.plugin.attribution.attribution
import com.mapbox.maps.plugin.scalebar.scalebar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mapbox.common.Cancelable
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.MultiLineString
import com.mapbox.geojson.Point
import com.mapbox.geojson.Polygon
import com.mapbox.maps.plugin.animation.easeTo
import com.mapbox.maps.plugin.animation.MapAnimationOptions
import com.mapbox.maps.extension.style.layers.generated.FillLayer
import com.mapbox.maps.*
import com.mapbox.maps.extension.localization.localizeLabels
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.generated.CircleLayer
import com.mapbox.maps.extension.style.layers.generated.LineLayer
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import kotlinx.coroutines.*

private fun Fix.geo()=Point.fromLngLat(lon,lat)

private enum class MapStatus { Loading, Visible, Failed }

// Longitude first. A single fix still gets a marker, never an invalid one-point line.
internal class MapPath(val track:TrackGeometry){
    val points=track.fixes.map{it.geo()}
    val frame=frameIndices(track.fixes).map{points[it]}
    val line=if(track.lines.isEmpty())null else MultiLineString.fromLngLats(
        track.lines.map{points.subList(it.first,it.last+1)})
}

private const val ROUTE="ridge-path"
private const val GUIDE="ridge-guide"
private const val FIRST="ridge-first"
private const val TIP="ridge-cursor"
private const val RIDER="ridge-rider"
private const val ACCURACY="ridge-accuracy"
private val emptyFeatures by lazy {FeatureCollection.fromFeatures(emptyList())}

// MapView's lifecycle plugin handles Activity start/stop. Release the actual
// texture and event subscriptions as soon as Compose removes this view.
private class TrackMapHost(context:Context,lifecycle:Lifecycle,private var theme:BaseMap,private val immersive:Boolean,private var surfaceHeight:Int,private val onBrowse:()->Unit,private val restore:()->Unit,private val emit:(MapStatus)->Unit) : FrameLayout(context){
    private val lifetime=MapViewLifetime(lifecycle)
    private var view:MapView?=null
    private val events=mutableListOf<Cancelable>()
    private var path:MapPath?=null
    private var position:Point?=null
    private var line:GeoJsonSource?=null
    private var guide:MapPath?=null
    private var guideSource:GeoJsonSource?=null
    private var head:GeoJsonSource?=null
    private var cursor:GeoJsonSource?=null
    private var rider:GeoJsonSource?=null
    private var fix:Fix?=null
    private var recording=false
    private var accuracy:GeoJsonSource?=null
    private var cameraAnimation:Cancelable?=null
    private var centerOnEnd=false
    private var lastRequest:Int?=null
    private var cameraFix:Fix?=null
    private var released=false
    private var layerReady=false
    private val density=resources.displayMetrics.density
    private var shown=false
    private var loaded=false
    private var styleRevision=0
    private var firstFrame:Cancelable?=null
    private var cameraRevision=0
    private val fitAfterResize=Runnable{if(!released)runCatching{frameTrack()}.onFailure{fail()}}
    private val cameraMode=TrackCamera()
    private val slop=ViewConfiguration.get(context).scaledTouchSlop
    private var touching=false
    private var browsingGesture=false
    private var recenterDelay=0L
    private var redrawAfterPan=false
    private var pathAfterPan=false
    private val restoreFrame=Runnable {
        if(!released && !touching && cameraMode.manual && recenterDelay>0L)restore()
    }
    private val flushPan=Runnable{
        if(!released && !touching && layerReady && redrawAfterPan){
            redrawAfterPan=false
            if(pathAfterPan)renderPath()
            pathAfterPan=false
            renderPosition()
        }
    }
    private var originX=0f
    private var originY=0f

    // Let the map finish the gesture that started in its viewport. The lower
    // ride metrics and tab controls remain available to switch to the cockpit.
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        val down=event.actionMasked==MotionEvent.ACTION_DOWN
        if(down){
            touching=true
            browsingGesture=false
            removeCallbacks(restoreFrame)
            removeCallbacks(flushPan)
            originX=event.x
            originY=event.y
            parent?.requestDisallowInterceptTouchEvent(true)
        }
        if(!browsingGesture && (event.actionMasked==MotionEvent.ACTION_POINTER_DOWN ||
            event.actionMasked==MotionEvent.ACTION_MOVE &&
                kotlin.math.hypot(event.x-originX,event.y-originY)>slop)){
            browsingGesture=true
            if(cameraMode.browse()){
                cameraRevision++
                cameraAnimation?.cancel()
            }
            // A new pan also cancels a locate request made during an earlier pan.
            onBrowse()
        }
        val handled=super.dispatchTouchEvent(event)
        if((down && !handled) || event.actionMasked==MotionEvent.ACTION_UP ||
            event.actionMasked==MotionEvent.ACTION_CANCEL){
            touching=false
            browsingGesture=false
            parent?.requestDisallowInterceptTouchEvent(false)
            if(redrawAfterPan)postOnAnimation(flushPan)
            if(cameraMode.manual && recenterDelay>0L)postDelayed(restoreFrame,recenterDelay)
        }
        return handled
    }

    private fun fail(){
        val revision=styleRevision
        if(!released && !shown)post{if(!released && !shown && revision==styleRevision)emit(MapStatus.Failed)}
    }

    private fun show(){
        if(!released && !shown && loaded && layerReady){
            shown=true
            firstFrame?.cancel()
            firstFrame=null
            val revision=styleRevision
            post{if(!released && revision==styleRevision)emit(MapStatus.Visible)}
        }
    }

    @OptIn(MapboxExperimental::class)
    private fun start(first:Point) {
        val initial=CameraOptions.Builder().center(first).zoom(when{
            centerOnEnd && fix!=null->mapZoom(fix!!.accuracy)
            path?.points.isNullOrEmpty() && guide==null && fix==null->3.0
            else->13.0
        }).build()
        val themed=ContextThemeWrapper(context,R.style.RidgeMapTheme)
        val v=MapView(themed,MapInitOptions(themed,textureView=true,styleUri=null,cameraOptions=initial))
        v.setViewTreeLifecycleOwner(lifetime)
        view=v
        // Keep the GPU render target at the largest sheet stop. The parent
        // clips from the top, so the SDK logo and attribution stay in view.
        addView(v,LayoutParams(LayoutParams.MATCH_PARENT,
            if(surfaceHeight>0)surfaceHeight else LayoutParams.MATCH_PARENT,android.view.Gravity.BOTTOM))
        // Let the native renderer advance inertia without main-thread frame callbacks.
        v.gestures.updateSettings { useNativeFlingDeceleration=true }
        // Leave the map behind the rounded corners while keeping the wordmark,
        // attribution button and their hit targets clear of the sheet.
        if(surfaceHeight>0 && immersive && !recording){
            v.logo.updateSettings{marginBottom=35f*density}
            v.attribution.updateSettings{marginBottom=35f*density}
        }
        v.scalebar.updateSettings {
            enabled=!immersive
            distanceUnits=DistanceUnits.METRIC
            marginLeft=12f*density
            marginTop=11f*density
            ratio=.34f
        }
        val map=v.mapboxMap
        events+=map.subscribeMapLoadingError { error->
            // An individual glyph or tile can be retried by the SDK. A style
            // failure cannot produce a usable map. Do not log URLs/tokens.
            if(error.type==MapLoadingErrorType.STYLE)fail()
        }
        loadLayer()
    }

    // MapView owns the user's camera and gesture state. Swap only its style.
    private fun loadLayer(){
        val map=view?.mapboxMap?:return
        val revision=++styleRevision
        layerReady=false
        loaded=false
        shown=false
        firstFrame?.cancel()
        firstFrame=map.subscribeRenderFrameFinished {
            if(layerReady && revision==styleRevision && !shown){loaded=true;show()}
        }
        map.loadStyle(when(theme){
            BaseMap.TERRAIN->Style.OUTDOORS
            BaseMap.DARK->Style.DARK
            BaseMap.SATELLITE->Style.SATELLITE_STREETS
        }){style->
            if(!released && styleRevision==revision)runCatching{
                runCatching{style.localizeLabels(java.util.Locale.SIMPLIFIED_CHINESE)}
                line=GeoJsonSource.Builder(ROUTE).tolerance(.18)
                    .featureCollection(FeatureCollection.fromFeatures(emptyList())).build().also{style.addSource(it)}
                val p=path?.points?.firstOrNull()?:position?:map.cameraState.center
                head=GeoJsonSource.Builder(FIRST).geometry(p).build().also{style.addSource(it)}
                cursor=GeoJsonSource.Builder(TIP).geometry(position?:p).build().also{style.addSource(it)}
                guideSource=GeoJsonSource.Builder(GUIDE).featureCollection(emptyFeatures).build().also{style.addSource(it)}
                rider=GeoJsonSource.Builder(RIDER).featureCollection(emptyFeatures).build().also{style.addSource(it)}
                accuracy=GeoJsonSource.Builder(ACCURACY).tolerance(.1)
                    .featureCollection(emptyFeatures).build().also{style.addSource(it)}
                style.addLayer(FillLayer("ridge-precision",ACCURACY)
                    .fillColor(0xff2984e6.toInt()).fillOpacity(.18).fillOutlineColor(0xff1859b5.toInt()))
                fun stroke(id:String,width:Double,color:Int){
                    style.addLayer(LineLayer(id,ROUTE).lineCap(LineCap.ROUND).lineJoin(LineJoin.ROUND)
                        .lineWidth(width).lineColor(color))
                }
                style.addLayer(LineLayer("ridge-planned",GUIDE).lineWidth(5.0)
                    .lineJoin(LineJoin.ROUND).lineCap(LineCap.ROUND).lineColor(0xff794bcf.toInt()).lineDasharray(listOf(2.0,1.3)))
                stroke("ridge-casing",8.0,Ink.toArgb())
                stroke("ridge-lime",4.5,Lime.toArgb())
                fun marker(id:String,source:String,radius:Double,color:Int,border:Int){
                    style.addLayer(CircleLayer(id,source).circleRadius(radius).circleColor(color)
                        .circleStrokeColor(border).circleStrokeWidth(2.5))
                }
                marker("ridge-origin",FIRST,6.4,Ink.toArgb(),DarkColors.title.toArgb())
                marker("ridge-current-outline",TIP,9.0,DarkColors.title.toArgb(),Ink.toArgb())
                marker("ridge-current",TIP,6.2,Lime.toArgb(),DarkColors.title.toArgb())
                marker("ridge-blue-dot",RIDER,7.0,0xff1478ee.toInt(),0xffffffff.toInt())
                guide?.line?.let{guideSource?.geometry(it)}
                renderPath()
                renderPosition()
                frameTrack()
                layerReady=true
                show()
            }.onFailure{fail()}
        }
    }
    private fun renderPath(){
        val p=path?:return
        val geometry=p.line
        if(geometry!=null)line?.geometry(geometry)
        else line?.featureCollection(FeatureCollection.fromFeatures(emptyList()))
        if(p.points.isEmpty())head?.featureCollection(emptyFeatures) else head?.geometry(p.points.first())
    }
    private fun renderPosition(){
        if(recording || path?.points.isNullOrEmpty())cursor?.featureCollection(emptyFeatures)
        else position?.let{cursor?.geometry(it)}
        val current=fix
        if(current==null)rider?.featureCollection(emptyFeatures) else rider?.geometry(current.geo())
        val ring=current?.accuracyRing()
        if(ring.isNullOrEmpty())accuracy?.featureCollection(emptyFeatures)
        else accuracy?.geometry(Polygon.fromLngLats(listOf(ring.map{Point.fromLngLat(it.lon,it.lat)})))
    }
    private fun frameTrack(smooth:Boolean=false){
        val points=path?.frame?.let{
            if(guide!=null && (!centerOnEnd || it.isEmpty()))guide!!.frame + it else it
        }?:return
        val map=view?.mapboxMap?:return
        if(released || width<2 || height<2)return
        val inset=EdgeInsets((surfaceHeight-height).coerceAtLeast(0).toDouble(),0.0,0.0,0.0)
        if(cameraMode.manual || points.isEmpty() && fix==null){
            if(surfaceHeight>0)map.setCamera(CameraOptions.Builder().padding(inset).build())
            return
        }
        val padY=minOf(51.0*density,height*.24)
        val top=if(immersive)minOf(height*.39,121.0*density) else padY
        // The live layer and the explorer both reserve room for map controls.
        // Do not shrink the horizontal inset merely because the view is short.
        val padX=minOf(66.0*density,width*.23)
        val revision=++cameraRevision
        fun applyCamera(camera:CameraOptions){
            if(released || revision!=cameraRevision || cameraMode.manual)return
            cameraAnimation?.cancel()
            if(smooth && shown)cameraAnimation=map.easeTo(camera,MapAnimationOptions.Builder()
                .duration(if(centerOnEnd)380L else 290L).build())
            else map.setCamera(camera)
        }
        if(centerOnEnd && fix!=null || points.size<=1){
            val target=if(centerOnEnd || points.isEmpty())fix else null
            val focus=target?.geo()?:points.lastOrNull()?:return
            cameraFix=target
            applyCamera(CameraOptions.Builder().padding(inset).center(focus).zoom(target?.let{mapZoom(it.accuracy)}?:16.8).bearing(0.0).pitch(0.0).build())
        } else {
            // The renderer may not yet have a viewport when a style arrives.
            // Ignore camera work completed after a resize or a newer GPS fix.
            map.cameraForCoordinates(points,CameraOptions.Builder().padding(inset).bearing(0.0).pitch(0.0).build(),
                EdgeInsets(top,padX,padY,padX),17.0,null){camera->
                applyCamera(camera.toBuilder().padding(inset).build())
            }
        }
    }

    override fun onSizeChanged(w:Int,h:Int,oldw:Int,oldh:Int){
        super.onSizeChanged(w,h,oldw,oldh)
        cameraRevision++
        removeCallbacks(fitAfterResize)
        postDelayed(fitAfterResize,if(shown)55L else 0L)
    }

    fun update(data:MapPath,tip:Point,follow:Boolean,request:Int,live:Boolean,current:Fix?,planned:MapPath?,layer:BaseMap,
               newSurfaceHeight:Int,restoreDelay:Long){
        if(released)return
        if(newSurfaceHeight!=surfaceHeight){
            surfaceHeight=newSurfaceHeight
            view?.let{it.layoutParams=it.layoutParams.apply{height=if(surfaceHeight>0)surfaceHeight else LayoutParams.MATCH_PARENT}}
            removeCallbacks(fitAfterResize)
            postDelayed(fitAfterResize,55L)
        }
        if(recenterDelay!=restoreDelay){
            recenterDelay=restoreDelay
            removeCallbacks(restoreFrame)
            if(cameraMode.manual && !touching && restoreDelay>0L)postDelayed(restoreFrame,restoreDelay)
        }
        val guideChanged=guide!==planned
        if(guideChanged){
            guide=planned
            if(layerReady)planned?.line?.let{guideSource?.geometry(it)}?:guideSource?.featureCollection(emptyFeatures)
        }
        val changed=data!==path
        val moved=position!=tip
        val relocated=fix?.lat!=current?.lat || fix?.lon!=current?.lon || fix?.accuracy!=current?.accuracy
        val centerRequested=request!=lastRequest || follow!=centerOnEnd
        lastRequest=request
        val center=cameraMode.reframe(if(follow)relocated && current!=null else changed,request,follow)
        val cameraChanged=center || (guide!=null && (guideChanged || changed) && data.points.isEmpty() && current==null)
        if(!cameraMode.manual)removeCallbacks(restoreFrame)
        val moveCamera=cameraChanged && follow && shouldFollowFix(cameraFix,current)
        val continuous=cameraChanged && follow && fix!=null && current!=null && current.monoMs-fix!!.monoMs in 0..LIVE_FIX_AGE_MS &&
            geoDistance(fix!!,current)<80.0
        fix=current
        recording=live
        path=data
        position=tip
        centerOnEnd=follow
        runCatching{
            if(view==null)start(if(follow)current?.geo()?:tip else data.points.firstOrNull()?:tip)
            if(layer!=theme){
                theme=layer
                emit(MapStatus.Loading)
                loadLayer()
            }
            if(layerReady) {
                // During a manual pan keep only the latest pending source state.
                // The journal and location service continue at their usual cadence.
                if(browsingGesture && cameraMode.manual){
                    if(changed)pathAfterPan=true
                    if(changed || relocated || moved)redrawAfterPan=true
                }else{
                    if(changed)renderPath()
                    if(relocated || changed && !recording)renderPosition()
                    else if(moved && !recording && data.points.isNotEmpty())cursor?.geometry(tip)
                    if(cameraChanged && (!follow || moveCamera || centerRequested))frameTrack(!follow || continuous || centerRequested)
                }
            }
        }.onFailure {fail()}
    }

    fun release(){
        if(released)return
        released=true
        removeCallbacks(restoreFrame)
        removeCallbacks(flushPan)
        removeCallbacks(fitAfterResize)
        cameraRevision++
        cameraAnimation?.cancel()
        firstFrame?.cancel()
        firstFrame=null
        events.forEach{it.cancel()}
        events.clear()
        lifetime.release()
        removeAllViews()
        line=null
        guide=null
        guideSource=null
        rider=null
        accuracy=null
        cursor=null
        head=null
        path=null
        view=null
    }
}

@Composable
internal fun TrackSurface(data:TrackGeometry,online:Boolean,mod:Modifier=Modifier,
                          follow:Boolean=false,request:Int=0,progress:State<Float>?=null,
                          recording:Boolean=false,position:Fix?=null,bright:Boolean=false,
                          user:Fix?=null,guide:TrackGeometry?=null,immersive:Boolean=false,surfaceHeight:Int=0,
                          restoreDelay:Long=0L,onRestore:()->Unit={},onBrowse:()->Unit={}) {
    val store=LocalNav.current.store
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val theme=store.baseMap
    val activeLayer by rememberUpdatedState(theme)
    val browse by rememberUpdatedState(onBrowse)
    val restore by rememberUpdatedState(onRestore)
    val points=data.fixes
    var retry by remember{mutableIntStateOf(0)}
    val current=if(recording)position else user
    val requested=store.mapAllowed(online)
    val available=requested && rememberInternetAvailable()
    var failure by remember(available,retry){mutableStateOf<BaseMap?>(null)}
    var progressState by remember(available,retry){mutableStateOf(MapStatus.Loading)}
    val status=if(failure==theme)MapStatus.Failed else progressState
    val opacity=remember(available,retry){Animatable(0f)}
    val underlay by remember(opacity){derivedStateOf{opacity.value<1f}}
    LaunchedEffect(status,opacity){
        if(status==MapStatus.Visible)opacity.animateTo(1f,tween(185,easing=PageEase))
    }
    val routeToolbar=immersive && !recording
    val overlap=if(routeToolbar && surfaceHeight>0)28.dp else 0.dp
    Box(mod.background(Base)){
        if(underlay || status==MapStatus.Failed) {
            TracePlot(if(follow)data.following else points,Modifier.fillMaxSize(),follow,bright,playback=progress,
                position=position,recording=recording,user=user,guide=guide,live=recording,
                routeToolbar=routeToolbar,sheetOverlap=overlap)
        }
        if(available && status!=MapStatus.Failed)key(retry,lifecycle){
            var initialized by remember{mutableStateOf(false)}
            LaunchedEffect(store,theme){
                if(!initialized){
                    initialized=store.startMapSdk(store.ctx)
                    if(!initialized)failure=theme
                }
            }
            if(initialized){
                val planned by produceState<MapPath?>(null,guide){
                    value=withContext(Dispatchers.Default){guide?.let{MapPath(it)}}
                }
                val prepared by produceState<MapPath?>(null,data){
                    value=withContext(Dispatchers.Default){MapPath(data)}
                }
                val mapPath=prepared
                if(mapPath!=null){
                    LaunchedEffect(status,theme){
                        if(status==MapStatus.Loading){
                            delay(15000)
                            if(status==MapStatus.Loading)failure=theme
                        }
                    }
                    AndroidView(
                        modifier=Modifier.fillMaxSize().graphicsLayer{alpha=opacity.value},
                        factory={context->TrackMapHost(context,lifecycle,theme,immersive,surfaceHeight,{browse()},{restore()}){
                            if(it==MapStatus.Failed)failure=activeLayer
                            else {failure=null;progressState=it}
                        }},
                        onRelease={it.release()},
                        update={host->
                            val p=progress?.value?:1f
                            val tip=when {
                                // Time-based replay can have two points at the same distance.
                                mapPath.points.isEmpty()->current?.geo()?:planned?.points?.firstOrNull()?:Point.fromLngLat(104.0,35.0)
                                position!=null->position.geo()
                                follow && recording->mapPath.track.latest?.geo()?:mapPath.points.last()
                                p>=1f->mapPath.points.last()
                                else->mapPath.track.cursor(p)?.geo()?:mapPath.points.last()
                            }
                            host.update(mapPath,tip,follow,request,recording,current,planned,theme,surfaceHeight,restoreDelay)
                        }
                    )
                }
            }
        }
        if(requested && status!=MapStatus.Visible) {
            val failed=status==MapStatus.Failed
            Row(Modifier.align(Alignment.BottomEnd).padding(end=10.dp,bottom=overlap+4.dp)
                .widthIn(max=169.dp).panel(18,Night.copy(.88f))
                .then(if(failed) Modifier.touch("重新加载地图"){retry++} else Modifier)
                .padding(11.dp,if(routeToolbar)5.dp else 8.dp),verticalAlignment=V){
                Dot(if(!available || failed)DarkColors.amber else Lime,7);Gap(7)
                Label(when {
                    !available->if(points.isEmpty() && guide==null)"网络不可用" else "离线轨迹图"
                    failed->"底图加载失败，点此重试"
                    else->"正在加载地图…"
                },12,DarkColors.title,true)
            }
        }
    }
}
