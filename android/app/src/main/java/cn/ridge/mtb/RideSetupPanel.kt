package cn.ridge.mtb

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect


@Composable
private fun RideModePicker(mode:RideMode,choose:(RideMode)->Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().panel(20).padding(6.dp)) {
        // Keep comfortable tap targets and the full Enduro label on narrow phones or large type.
        val columns=if(maxWidth>=maxOf(295.dp,292.dp*LocalDensity.current.fontScale))5 else 3
        Column(Modifier.fillMaxWidth().selectableGroup(),verticalArrangement=Arrangement.spacedBy(2.dp)) {
            RideMode.entries.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(2.dp)) {
                    group.forEach { m ->
                        val active=m==mode
                        val bg by animateColorAsState(if(active)Moss else Color.Transparent,tween(180),label="Ride mode")
                        val tint by animateColorAsState(if(active)Accent else Paper,tween(165),label="Ride mode tint")
                        Column(Modifier.weight(if(columns==5 && m==RideMode.ENDURO)1.25f else 1f)
                            .panel(13,bg).selectable(active,interactionSource=null,indication=PressMotion,role=Role.RadioButton){if(!active)choose(m)}
                            .padding(vertical=8.dp),horizontalAlignment=H){
                            Glyph(m.symbol,22,tint,stroke=if(active)2.25f else 1.7f)
                            Gap(3)
                            Label(m.label,13,if(active)Accent else Body,active)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun RideSetupPanel(choice:Int,choose:()->Unit,begin:()->Unit) {
    val n=LocalNav.current
    val ctx=LocalContext.current
    val db=n.store
    val setup=db.rideSetup()
    val mode=setup.mode
    val trail=trails[choice]
    val haptic=LocalHapticFeedback.current
    var menu by rememberSaveable{ mutableStateOf("") }
    var bike by rememberSaveable{ mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    val active=n.top==Tab.Start.name
    LifecycleResumeEffect(active) {
        if(active){
            status=when {
                !ctx.gpsEnabled()->"手机定位已关闭"
                !ctx.precise()->"记录轨迹需要精确位置"
                else->""
            }
        }
        onPauseOrDispose {}
    }
    val compact=LocalConfiguration.current.screenHeightDp < 835
    Column(Modifier.padding(horizontal=16.dp)) {
        Box(Modifier.fillMaxWidth().height(if(compact)148.dp else 162.dp).panel(23)) {
            PreferenceCover(mode.cover,Modifier.fillMaxSize())
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent,Night.copy(.04f),Night.copy(.79f)))))
            Row(Modifier.align(Alignment.TopEnd).padding(10.dp).panel(24,Night.copy(.62f))
                .touch("打开位置地图"){n.open("here")}.heightIn(min=44.dp).padding(horizontal=13.dp),verticalAlignment=V){
                Glyph(Ic.Nav,15,Snow,true)
                Gap(5)
                Label("我的位置",13,Snow,true)
            }
            Crossfade(mode.title,Modifier.align(Alignment.BottomStart).padding(horizontal=16.dp,vertical=12.dp),
                animationSpec=tween(155),label="Ride mode title"){
                Label(it,28,Snow,true)
            }
        }
        Gap(12)
        RideModePicker(mode){picked->
            db.set("ride-mode",picked.name)
            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        }
        Box(Modifier.fillMaxWidth().animateContentSize(tween(170,easing=RidgeEase))){
            TextBlock(mode.detail,Muted,13,Modifier.padding(horizontal=5.dp,vertical=11.dp))
        }
        Action("开始记录",Modifier.fillMaxWidth(),Ic.Play,
            enabled=n.tracker.ready && !n.tracker.busy,height=56,textSize=17,action=begin)
        Row(Modifier.fillMaxWidth().heightIn(min=48.dp).padding(horizontal=4.dp),verticalAlignment=V){
            Label(status.ifEmpty{"锁屏后继续记录"},12,if(status.isEmpty())Muted else Body,mod=Modifier.weight(1f),lines=2)
            Gap(6)
            Row(Modifier.touch("试用码表与分趟"){menu="demo"}.heightIn(min=44.dp),verticalAlignment=V) {
                Glyph(Ic.Play,15,Accent);Gap(5);Label("模拟试骑",13,Accent,true)
            }
        }
        Column(Modifier.panel(19)){
            GroupRow(Ic.Bike,"车辆",setup.bike){bike=setup.bike;menu="bike"}
            GroupDivider()
            GroupRow(Ic.Flag,"分趟",if(setup.auto)"自动识别下坡" else "手动分趟"){menu="auto"}
            if(BuildConfig.MAPBOX_AVAILABLE){
                GroupDivider()
                GroupRow(Ic.Map,"记录底图",if(db.mapAllowed(db.flag("mapbox-live",true)))db.baseMap.title else "离线轨迹图"){menu="layer"}
            }
        }
    }
    if(menu=="layer")MapLayers(db.flag("mapbox-live",true),{menu=""},{
        db.set("mapbox-live",false)
    }){db.set("mapbox-live",true)}
    if(menu=="demo")Sheet("模拟试骑",{menu=""}){
        Column(Modifier.padding(horizontal=18.dp)){
            TextBlock("使用示例路线熟悉码表和分趟。无需 GPS，不计入骑行里程。",Muted,14)
            Gap(12)
            SetupRow(Ic.Trail,"模拟路线",trail.name){menu="";choose()}
            Gap(12)
            Action("开始模拟试骑",Modifier.fillMaxWidth(),Ic.Play,enabled=n.tracker.ready){
                menu=""
                n.tracker.begin(choice)
                if(n.tracker.current!=null)n.ride()
            }
            Gap(8)
            Action("查看示例报告",Modifier.fillMaxWidth(),Ic.List,Soft,Paper){
                menu=""
                n.report(EXAMPLE_ID)
            }
        }
    }
    if(menu=="bike")Sheet("选择车辆",{menu=""}){
        (cityBikes+listOf("山地车","XC 硬尾","XC 全避震","Trail 29″","Enduro 29″","DH 速降车","FR 自由骑车")+setup.bike).distinct().forEach {
            RowItem(if(it==setup.bike)Ic.Check else Ic.Badge,it,color=if(it==setup.bike)Accent else Paper){
                db.set("ride-bike",it);menu=""
            }
        }
        Column(Modifier.padding(horizontal=18.dp)) {
            Field(bike,"填写自己的车型"){bike=it.take(24)}
            Gap(10)
            Action("使用这个名称",Modifier.fillMaxWidth(),enabled=bike.isNotBlank()){
                db.set("ride-bike",bike.trim());menu=""
            }
        }
    }
    if(menu=="auto")Sheet("分趟方式",{menu=""}){
        RowItem(if(setup.auto)Ic.Check else Ic.Flag,"自动识别下坡",
            "下坡至少 80 米、净下降 10 米且满 8 秒才计趟。反爬、长平路或暂停时结算，转场不算入成绩。"){
            db.set("auto-${mode.name}",true);menu=""
        }
        RowItem(if(!setup.auto)Ic.Check else Ic.Flag,"手动分趟",
            "出发即开始首趟。按「分趟」结束当前趟并开启下一趟，保存时结算最后一趟。"){
            db.set("auto-${mode.name}",false);menu=""
        }
        TextBlock("自动识别依赖手机提供的有效海拔，林下定位不稳时建议手动分趟。",Muted,13,Modifier.padding(18.dp,8.dp))
    }
}

@Composable
internal fun SetupRow(icon:Ic,title:String,value:String,action:()->Unit) {
    Row(Modifier.fillMaxWidth().touch(action=action).heightIn(min=49.dp).padding(horizontal=14.dp,vertical=9.dp),verticalAlignment=V){
        Glyph(icon,20,Accent);Gap(11);Label(title,14,Paper,true);Gap(9)
        Label(value,13,Body,mod=Modifier.weight(1f),align=androidx.compose.ui.text.style.TextAlign.End)
        Gap(5);Glyph(Ic.Arrow,15,Muted)
    }
}
