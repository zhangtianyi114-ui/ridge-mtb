package cn.ridge.mtb

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

private data class StartOption(val title:String,val image:Int,val icon:Ic,
                               val tab:Tab?=null,val mode:RideMode?=null)
internal val cityBikes = listOf("公路车","砾石车","城市通勤车","折叠车","电助力自行车")
private val welcomeSteps=listOf(
    listOf(StartOption("找一条路线",R.drawable.start_coastal,Ic.Map,Tab.Routes),
        StartOption("记录骑行",R.drawable.flow,Ic.Rec,Tab.Start),
        StartOption("逛逛社区",R.drawable.group,Ic.Team,Tab.Feed)),
    RideMode.entries.map { StartOption(it.title,it.cover,it.symbol,mode=it) },
    cityBikes.map { StartOption(it,R.drawable.start_road,Ic.Nav) } + listOf(StartOption("硬尾山地车",R.drawable.start_hard,Ic.Trail),
        StartOption("全避震山地车",R.drawable.start_full,Ic.Trail),
        StartOption("电助力山地车",R.drawable.start_emtb,Ic.Trail),
        StartOption("其他车型",R.drawable.start_road,Ic.Trail),
        StartOption("还不确定",R.drawable.start_coastal,Ic.Info))
)

@Composable
internal fun FirstRide(){
    val nav=LocalNav.current
    val store=nav.store
    val setup=remember{store.rideSetup()}
    val reviewing=nav.tab==Tab.Me
    var step by rememberSaveable{mutableIntStateOf(if(reviewing)1 else 0)}
    var goal by rememberSaveable{mutableIntStateOf(1)}
    var style by rememberSaveable{mutableIntStateOf(welcomeSteps[1].indexOfFirst{it.mode==setup.mode}.coerceAtLeast(0))}
    var bike by rememberSaveable{mutableIntStateOf(welcomeSteps[2].indexOfFirst{it.title==setup.bike}.let{if(it<0)welcomeSteps[2].lastIndex else it})}
    val first=if(reviewing)1 else 0
    fun previous(){
        if(nav.top!="welcome")return
        if(step>first)step-- else{
            store.set("intro-done",true)
            nav.back()
        }
    }
    BackHandler(enabled=nav.top=="welcome",onBack=::previous)
    val picked=listOf(goal,style,bike)
    val image=welcomeSteps[step][picked[step]].image
    val options=welcomeSteps[step]
    var moved by remember{mutableFloatStateOf(0f)}
    fun select(i:Int){when(step){0->goal=i;1->style=i;else->bike=i}}
    BoxWithConstraints(Modifier.fillMaxSize().background(Base)){
        val bottom=WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val reserved=158.dp+56.dp*options.size+bottom
        val target=(maxHeight*(if(step==0).52f else .42f)).coerceAtMost(maxHeight-reserved)
        val cover by animateDpAsState(target.coerceIn(104.dp,440.dp).coerceAtMost(maxHeight*.53f),tween(280),label="Cover height")
        Box(Modifier.fillMaxWidth().height(cover+26.dp).draggable(
            rememberDraggableState{moved+=it},Orientation.Horizontal,onDragStarted={moved=0f},onDragStopped={
                if(kotlin.math.abs(moved)>constraints.maxWidth*.12f || kotlin.math.abs(it)>750f)
                    select((picked[step]+if(moved<0f)1 else -1).mod(options.size))
            })){
            PreferenceCover(image,Modifier.fillMaxSize())
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Night.copy(.72f),Color.Transparent,Night.copy(.12f)))))
            Row(Modifier.fillMaxWidth().statusBarsPadding().padding(16.dp,8.dp),verticalAlignment=V){
                if(step>first || reviewing)RoundIcon(Ic.Back,"上一步",tint=Snow,bg=Night.copy(.42f),action=::previous)
                else Label("RIDGE",31,Snow,true,family=Wordmark)
                Spacer(Modifier.weight(1f))
                if(!reviewing)Label("直接去骑行",15,Snow,true,Modifier.panel(24,Night.copy(.54f)).touch{
                    if(nav.top=="welcome"){store.set("intro-done",true);nav.root(Tab.Start)}
                }.padding(17.dp,12.dp))
            }
        }
        Column(Modifier.padding(top=cover).fillMaxSize().clip(RoundedCornerShape(topStart=29.dp,topEnd=29.dp))
            .background(Base).navigationBarsPadding().padding(horizontal=21.dp)){
            Gap(17)
            Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                for(i in first..2)Box(Modifier.width(if(i==step)29.dp else 12.dp).height(4.dp).panel(4,if(i<=step)Accent else Rule))
            }
            AnimatedContent(step,Modifier.weight(1f),transitionSpec={
                val sign=if(targetState>initialState)1 else -1
                (slideInHorizontally(tween(260)){sign*it/5}+fadeIn(tween(190))) togetherWith
                    (slideOutHorizontally(tween(195)){-sign*it/6}+fadeOut(tween(140)))
            },label="Riding preferences"){page->
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).selectableGroup()){
                    Gap(14)
                    Label(listOf("你想先做什么？","平时喜欢怎么骑？","你常骑哪种车？")[page],25,bold=true,lines=2)
                    Gap(12)
                    welcomeSteps[page].forEachIndexed{i,opt->
                        val active=picked[page]==i
                        val fill by animateColorAsState(if(active)Moss else Near,tween(180),label="Option")
                        Row(Modifier.fillMaxWidth().heightIn(min=50.dp).panel(16,fill)
                            .selectable(active,role=Role.RadioButton){if(page==step)select(i)}
                            .padding(horizontal=15.dp,vertical=10.dp),verticalAlignment=V){
                            Glyph(opt.icon,20,if(active)Accent else Muted)
                            Gap(13)
                            Label(if(page==2 && i==welcomeSteps[2].lastIndex && setup.bike!="自行车")"保留当前车型" else opt.title,16,
                                if(active)Accent else Paper,active,Modifier.weight(1f))
                            if(opt.mode!=null && !opt.title.startsWith(opt.mode.label))
                                Label(opt.mode.label,13,Muted,mod=Modifier.padding(end=12.dp))
                            Box(Modifier.size(21.dp).clip(CircleShape).border(1.5.dp,if(active)Accent else Rule,CircleShape)
                                .background(if(active)PrimaryFill else Color.Transparent),contentAlignment=Alignment.Center){
                                if(active)Glyph(Ic.Check,15,OnPrimaryFill)
                            }
                        }
                        Gap(6)
                    }
                }
            }
            Gap(8)
            Action(if(step<2)"下一步" else if(reviewing)"保存偏好" else "完成",Modifier.fillMaxWidth()){
                if(nav.top!="welcome")return@Action
                if(step<2)step++ else{
                    store.set("ride-mode",welcomeSteps[1][style].mode!!.name)
                    if(bike!=welcomeSteps[2].lastIndex)store.set("ride-bike",welcomeSteps[2][bike].title)
                    store.set("intro-done",true)
                    if(reviewing)nav.back() else nav.root(welcomeSteps[0][goal].tab!!)
                }
            }
            Gap(14)
        }
    }
}
