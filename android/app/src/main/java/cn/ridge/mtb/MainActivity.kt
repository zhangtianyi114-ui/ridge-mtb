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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.animation.core.*
import androidx.compose.animation.*

class MainActivity : ComponentActivity() {
    private var showRecorder by mutableStateOf(false)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT))
        if(android.os.Build.VERSION.SDK_INT>=29) window.isNavigationBarContrastEnforced=false
        showRecorder=intent.action=="record" && savedInstanceState==null
        setContent {
            RidgeTheme((application as RidgeApp).store) {
                RidgeHome(application as RidgeApp,showRecorder){showRecorder=false}
            }
        }
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if(intent.action=="record")showRecorder=true
    }
    override fun onStop(){
        (application as RidgeApp).tracker.checkpoint()
        super.onStop()
    }
}

enum class Tab(val label:String,val icon:Ic) {
    Feed("社区",Ic.Comment), Routes("路线",Ic.Map), Start("记录",Ic.Rec),
    Teams("车队",Ic.Team), Me("我的",Ic.Me)
}

@Stable
class Navigator internal constructor(val app:RidgeApp,private val stack:MutableState<List<String>>,
                private val states:SaveableStateHolder, internal val browse:BrowseState) {
    internal var importPreview:ImportedTrack?=null
    internal var viewer by mutableStateOf<PhotoViewerState?>(null)
    internal var savedRide:Long?=null
    internal var saveOrigin:Offset?=null
    internal val stage:Stage get()=(if(atRoot)"root" else top) to depth
    internal val previousStage:Stage? get()=when(depth){
        1->null
        2->"root" to 1
        else->stack.value[depth-2] to depth-1
    }
    val tracker get()=app.tracker
    val store get()=app.store
    val top get()=stack.value.last()
    val depth get()=stack.value.size
    val atRoot get()=depth==1
    val tab get()=Tab.valueOf(stack.value.first())
    fun open(key:String) {
        if(top==key)return
        viewer=null
        val path=stack.value
        if(key in path){
            val cut=path.indexOf(key)+1
            path.drop(cut).forEach{states.removeState(it)}
            stack.value=ArrayList(path.take(cut))
        }else stack.value=ArrayList(path+key)
    }
    fun trail(t:Int)=open("trail/$t")
    fun post(id:String,page:Int=0)=open("post/$id/$page")
    fun report(id:Long)=open("ride/$id")
    fun back() {
        if(!atRoot) {
            states.removeState(top)
            stack.value=ArrayList(stack.value.dropLast(1))
        } else root(Tab.Feed)
    }
    fun root(t:Tab,reset:Boolean=false) {
        stack.value.drop(1).forEach{states.removeState(it)}
        if(reset) {
            states.removeState(t.name)
            if(t==Tab.Feed)browse.selectFeed(1,reset=true)
        }
        stack.value=arrayListOf(t.name)
    }
    fun ride(){ if(tracker.current!=null)open("live") }
}
val LocalNav=staticCompositionLocalOf<Navigator>{error("No navigator")}

@Composable
private fun RidgeBackHandler(nav:Navigator){
    BackHandler(enabled=!nav.atRoot || nav.tab!=Tab.Feed){nav.back()}
}

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun RidgeHome(app:RidgeApp,showRecorder:Boolean,consumed:()->Unit) {
    val states=rememberSaveableStateHolder()
    val stack=rememberSaveable{mutableStateOf<List<String>>(arrayListOf(Tab.Feed.name))}
    val browse=rememberSaveable(saver=BrowseState.Saver){BrowseState()}
    val nav=remember{Navigator(app,stack,states,browse)}
    val tracker=nav.tracker
    var checked by rememberSaveable{mutableStateOf(false)}
    val recording by remember(tracker){derivedStateOf{tracker.current!=null}}
    val stage by remember(nav){derivedStateOf{nav.stage}}
    LaunchedEffect(tracker.ready,showRecorder,recording,stage){
        if(tracker.ready){
            if(!recording && nav.top=="live")nav.back()
            else if(recording && (!checked || showRecorder))nav.ride()
            else if(!checked && !showRecorder && !recording && nav.atRoot &&
                !nav.store.flag("intro-done") && tracker.history.isEmpty()){
                val pkg=app.packageManager.getPackageInfo(app.packageName,0)
                if(pkg.firstInstallTime==pkg.lastUpdateTime)nav.open("welcome")
            }
            checked=true
            if(showRecorder) consumed()
        }
    }
    RidgeBackHandler(nav)
    val showMini by remember(nav) { derivedStateOf { tracker.current!=null && nav.tab!=Tab.Start } }
    val scope=rememberCoroutineScope()
    val scrub=remember(nav){PageScrubber(SeekableTransitionState(stage),nav,scope)}
    val scene=rememberTransition(scrub.state,label="Navigation")
    val activity=LocalContext.current as? ComponentActivity
    val window=activity?.window
    val view=androidx.compose.ui.platform.LocalView.current
    val lightBars=Daylight && stage.first.substringBefore('/') !in setOf("trail","map","here","welcome") && nav.viewer==null
    val lightBottom=Daylight && !stage.first.startsWith("map/") && nav.viewer==null
    DisposableEffect(window,view,lightBars,lightBottom){
        if(window!=null)androidx.core.view.WindowCompat.getInsetsController(window,view).apply {
            isAppearanceLightStatusBars=lightBars
            isAppearanceLightNavigationBars=lightBottom
        }
        onDispose {}
    }
    val initialDepth=remember{stage.second}
    // The content transition can be interrupted while opening a detail page.
    // Keep the dock independent so a fast back always retargets it to visible.
    val preview=scrub.dockPreview
    val dockProgress=animateFloatAsState(preview?:dockVisibility(stage.second),
        animationSpec=if(preview!=null)tween(48,easing=LinearEasing)
            else tween(if(stage.second==1)220 else 155,easing=PageEase),
        label="Dock visibility")
    val dockInMotion by remember { derivedStateOf { dockProgress.value>0f } }
    LaunchedEffect(stage){ scrub.show(stage) }
    RidgeBackPreview(nav,stage,scrub)
    CompositionLocalProvider(LocalNav provides nav,LocalScrub provides scrub) {
        AppControlHost()
        Box(Modifier.fillMaxSize().background(Base).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .imePadding(),contentAlignment=Alignment.TopCenter) {
            val bottom=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            val dock=DockLayout(nav.store.dockStyle,bottom,with(LocalDensity.current){17.sp.toDp()})
            val layer=rememberGraphicsLayer()
            val withDock=stage.second==1 || dockInMotion || (preview?:0f)>0f
            val glass=withDock && !dock.solid && !nav.store.flag("contrast") && android.os.Build.VERSION.SDK_INT>=31
            Box(Modifier.widthIn(max=680.dp).fillMaxSize()){
                val viewer=nav.viewer
                val masked=if(viewer!=null)Modifier.clearAndSetSemantics{} else Modifier
                Box(Modifier.fillMaxSize().then(masked).then(if(glass)Modifier.drawWithContent {
                    layer.record { this@drawWithContent.drawContent() }
                    drawLayer(layer)
                } else Modifier)){
                    SharedTransitionLayout(Modifier.fillMaxSize()){
                        val photoMotion=this
                        scene.AnimatedContent(modifier=Modifier.fillMaxSize(),
                            transitionSpec={ pageMotion(initialDepth) },contentKey={it.first}
                        ){ (screen,depth)->
                            val overlap=screen.substringBefore('/') in setOf("trail","live","map","here","welcome")
                            Box(Modifier.fillMaxSize().background(Base).then(if(overlap)Modifier else Modifier.statusBarsPadding())){
                                CompositionLocalProvider(LocalPhotoMotion provides photoMotion,
                                    LocalPageMotion provides this@AnimatedContent,
                                    LocalDockSpace provides bottom) {
                                    if(depth==1) {
                                        RootPages(nav,states,dock,recording)
                                        if(showMini)Box(Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                                            .padding(start=17.dp,end=17.dp,bottom=dock.miniBottom)){MiniRecorder()}
                                    }
                                    else states.SaveableStateProvider(screen){Page(screen)}
                                }
                            }
                        }
                    }
                }
                if(withDock) {
                    val position=Modifier.align(Alignment.BottomCenter)
                        .graphicsLayer {
                            val amount=dockProgress.value.coerceIn(0f,1f)
                            alpha=amount
                            translationY=(1f-amount)*size.height
                        }.then(if(stage.second==1)Modifier else Modifier.clearAndSetSemantics{})
                    if(dock.solid)SolidDock(dock.height,position)
                    else GlassDock(layer,glass,position.navigationBarsPadding())
                }
                if(viewer!=null)key(viewer){PhotoViewer(viewer){nav.viewer=null}}
            }
        }
    }
}

@Composable
internal fun Page(key:String){
    val id=key.substringAfter('/')
    when(key.substringBefore('/')) {
        "Feed" -> Community()
        "Routes" -> TrailList()
        "Start" -> RecordStart()
        "Teams" -> Teams()
        "Me" -> Profile()
        "welcome" -> FirstRide()
        "gear" -> Equipment()
        "club" -> ClubPage()
        "search" -> SearchPage()
        "online" -> PublicPages(id)
        "inbox" -> Inbox()
        "post" -> PostDetail(id.substringBefore('/'), id.substringAfter('/',"0").toIntOrNull()?:0)
        "write" -> WritePost(id.toLongOrNull())
        "condition" -> ConditionPage(id.substringBefore('/').toInt(),id.substringAfter('/').toLong())
        "trail" -> TrailPage(trailFor(id.toInt()))
        "map" -> FullMap(trailFor(id.toInt()))
        "live" -> LiveRide()
        "history" -> History()
        "insights" -> InsightsPage(id.toLongOrNull())
        "library" -> PrivateRoutes()
        "submit" -> RouteSubmissions(id.toLongOrNull())
        "private" -> PrivateRoutePage(id.toLong())
        "backup" -> RideBackupPage()
        "here" -> HereMap()
        "tracks" -> TrackExplorer(id.toLongOrNull())
        "ride" -> RideReport(id.toLong())
        "drafts", "mine" -> ClubDrafts()
        "compose" -> ClubCompose(key.substringAfter('/',""))
        "settings" -> RiderSettings()
        "updates" -> ControlCenter()
        "profile" -> RiderPage(id.toLongOrNull() ?: 0L)
        "editProfile" -> RiderEditor()
        "saved", "following" -> MyCollection(key)
        "about" -> About()
    }
}

@Composable
private fun MiniRecorder(){
    val n=LocalNav.current
    val t=n.tracker
    val ride=t.current?:return
    Row(Modifier.fillMaxWidth().pagePull(up=true){n.atRoot && t.current!=null}.ridePanel()
        .clip(RoundedCornerShape(22.dp)).background(Moss).touch("展开记录，可向上拖动"){n.ride()}
        .padding(horizontal=18.dp,vertical=11.dp),verticalAlignment=V){
        Box(Modifier.ridgeElement("ride-dot",order=3f)){Dot(if(t.paused)Sunny else Accent)}
        Gap(9)
        Label((if(ride.isDemo)"模拟" else "GPS ")+(if(t.paused)"已暂停" else "记录中"),14,Accent,true)
        Gap(12)
        Num(hms(ride.seconds),18,Modifier.ridgeElement("ride-clock",order=3f))
        Spacer(Modifier.weight(1f))
        Label("返回记录",13,Accent,true)
        Glyph(Ic.Arrow,17,Accent)
    }
}
