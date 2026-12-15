package cn.ridge.mtb

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.runtime.*
import androidx.compose.ui.*
import android.graphics.PathMeasure
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.min
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

internal fun sampleCondition(trail:Trail)=if(trail.id==0)
    Report("碎石较多","三号弯外侧有松动的石子，今天从北坡绕行。","阿凯 Kai",0L,
        marker=.16f,media=listOf("@woods","@forest"),heading="西坡联络道有碎石")
    else Report(trail.surface,trail.note,samples[trail.id].author,0L,marker=.48f,heading=trail.section+" · "+trail.surface)

@Composable
internal fun ConditionBanner(city:String?) {
    val nav=LocalNav.current
    val list=mappedTrails.filter{city==null || it.city==city}
    val recent=list.mapNotNull{t->nav.store.reports(t.id).firstOrNull()?.let{t to it}}.maxByOrNull{it.second.whenMs}
    val (trail,r)=recent?:return
    val tint=conditionColor(r.title)
    Row(Modifier.fillMaxWidth().panel(17,tint.copy(.105f)).touch("查看林道路况"){
        nav.open("condition/${trail.id}/${r.whenMs}")
    }.padding(start=12.dp,end=11.dp,top=10.dp,bottom=10.dp),verticalAlignment=V){
        Box(Modifier.size(35.dp).panel(17,tint.copy(.12f)),contentAlignment=Alignment.Center){Glyph(Ic.Info,19,tint)}
        Gap(10)
        Column(Modifier.weight(1f)){
            Label(r.heading,14,tint,true)
            Label(trail.name+"  ·  "+r.title,12,Body)
        }
        Gap(5);Label(if(r.whenMs==0L)"示例" else ago(r.observedAt),12,tint)
        Gap(3);Glyph(Ic.Arrow,15,tint)
    }
}

@Composable
internal fun ConditionLink(t:Trail,r:Report,close:()->Unit) {
    val nav=LocalNav.current
    Row(Modifier.fillMaxWidth().heightIn(min=42.dp).touch{
        close()
        nav.open("condition/${t.id}/${r.whenMs}")
    },verticalAlignment=V){
        Glyph(Ic.Map,17,Accent);Gap(7)
        Label(if(r.marker==null)"查看路况" else "查看标记位置",14,Accent,true)
        Gap(5);Glyph(Ic.Arrow,14,Accent)
    }
}

// Keep embedded report maps independent from the full screen map controls.
// The marker is an along-route fraction. Both editing and viewing use the
// same sampled shape and an identical screen-space transform.
@Composable
internal fun ConditionMap(t:Trail,position:Float?,mod:Modifier,change:((Float)->Unit)?=null) {
    if(t.mapped){
        val geometry=mappedGeometry(t.id)
        val fraction=rememberUpdatedState(position?:0f)
        Box(mod.desc(t.name+"的路况位置")){
            if(geometry!=null)TrackSurface(geometry,true,Modifier.fillMaxSize(),progress=fraction)
        }
        return
    }
    val nodes=remember(t.id){
        val measure=PathMeasure(path(t.path),false)
        List(401){measure.position(it/400f)}
    }
    val left=remember(nodes){nodes.minOf{it.x}}
    val top=remember(nodes){nodes.minOf{it.y}}
    val width=remember(nodes){nodes.maxOf{it.x}-left}
    val height=remember(nodes){nodes.maxOf{it.y}-top}
    val update by rememberUpdatedState(change)
    fun screen(pt:Offset,w:Float,h:Float):Offset {
        val scale=min(w*.84f/width.coerceAtLeast(1f),h*.76f/height.coerceAtLeast(1f))
        return Offset(w/2,h*.49f)+(pt-Offset(left+width/2,top+height/2))*scale
    }
    val gestures=if(change==null)Modifier else Modifier.pointerInput(nodes){
        detectTapGestures{at->
            val i=nodes.indices.minBy{
                (screen(nodes[it],size.width.toFloat(),size.height.toFloat())-at).getDistanceSquared()
            }
            update?.invoke(i.toFloat()/nodes.lastIndex)
        }
    }
    Box(mod.then(gestures).desc(t.name+"的路况示意图")) {
        Thumb(R.drawable.night,Modifier.matchParentSize())
        Canvas(Modifier.matchParentSize()) {
            fun point(i:Int)=screen(nodes[i],size.width,size.height)
            val line=Path().apply{
                nodes.indices.forEach{i->
                    val p=point(i)
                    if(i==0)moveTo(p.x,p.y) else lineTo(p.x,p.y)
                }
            }
            drawPath(line,Night,style=Stroke(7.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
            drawPath(line,Lime,style=Stroke(3.8.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
            drawCircle(Night,7.dp.toPx(),point(0))
            drawCircle(Lime,4.dp.toPx(),point(0))
            position?.let {
                val p=point((it.coerceIn(0f,1f)*nodes.lastIndex+.5f).toInt())
                drawCircle(DarkColors.amber.copy(.32f),19.dp.toPx(),p)
                drawCircle(Ink,10.dp.toPx(),p)
                drawCircle(DarkColors.title,8.dp.toPx(),p)
                drawCircle(DarkColors.amber,6.dp.toPx(),p)
            }
        }
        Label("示例路线",11,DarkColors.body,true,Modifier.align(Alignment.BottomStart).padding(8.dp)
            .panel(12,Night.copy(.8f)).padding(9.dp,4.dp))
    }
}

@Composable
internal fun ConditionMarker(t:Trail,position:Float,update:(Float)->Unit){
    Column(Modifier.fillMaxWidth()) {
        ConditionMap(t,position,Modifier.fillMaxWidth().height(174.dp).panel(17),update)
        Gap(9)
        Label((if(t.mapped)"拖动滑块" else "点击路线或拖动滑块")+"  ·  距起点 ${decimal(position*t.km,2)} km",13,Sunny,true)
        Slider(position,update,Modifier.fillMaxWidth().desc("路况在路线上的位置"))
    }
}

@Composable
internal fun ConditionPage(trailId:Int,time:Long) {
    val nav=LocalNav.current
    val db=nav.store
    val t=trailFor(trailId)
    val example=time==0L && !t.mapped
    val report=if(example)sampleCondition(t) else db.reports(trailId).firstOrNull{it.whenMs==time}
    val key=report?.postId?:"$trailId-$time"
    val confirmed=db.flag("confirmed-$key")
    Column{
        Bar("林道路况",nav::back){
            RoundIcon(Ic.Trail,"查看关联路线"){nav.trail(trailId)}
        }
        if(report==null){Empty(Ic.Info,"路况已移除","请选择其他路况。");return@Column}
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal=16.dp)) {
            ConditionMap(t,report.marker,Modifier.fillMaxWidth().height(248.dp).panel(22))
            Gap(11)
            Column(Modifier.fillMaxWidth().panel(21).padding(15.dp)){
                val color=conditionColor(report.title)
                Row(verticalAlignment=V) {
                    if(report.heading!=report.title){Tag(report.title,color,color.copy(.13f));Gap(9)}
                    Label(if(example)"示例路况" else stamp(report.observedAt)+" · 本机",12,Muted)
                }
                Gap(10)
                Label(report.heading,20,Paper,true,lines=2)
                Gap(6)
                Label(t.name+(report.marker?.let{"  ·  距起点 ${decimal(it*t.km,2)} km"}?:"  ·  未标位置"),13,Body)
                Gap(12)
                Row(verticalAlignment=V) {
                    Avatar(if(example)samples[trailId].avatar else R.drawable.bike,30)
                    Gap(8);Label(report.by,14,Body,true)
                }
                if(report.copy.isNotBlank()){Gap(11);TextBlock(report.copy,Body,14)}
                if(report.media.isNotEmpty()){
                    Gap(12)
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                        report.media.forEachIndexed{i,image->
                            val target=report.postId
                            RideImage(sampleMedia[image]?:0,"路况照片 ${i+1}",
                                Modifier.size(158.dp,106.dp).panel(14).then(if(target!=null)Modifier.touch{nav.post(target,i)} else Modifier),
                                file=image.localImage(),maxEdge=512)
                        }
                    }
                }
                if(example){
                    Gap(13);RuleLine();Gap(6)
                    Row(Modifier.fillMaxWidth(),verticalAlignment=V) {
                        Label("${12+if(confirmed)1 else 0} 人确认 · 示例",12,Muted,mod=Modifier.weight(1f))
                        Chip(if(confirmed)"已确认路况" else "我也看到了",confirmed){db.toggle("confirmed-$key")}
                    }
                }
            }
            Gap(10)
            TextBlock(if(t.mapped)"这是你在这台手机上保存的路况。出发前请再次确认能否通行。" else "示例路况仅供预览。",Muted,12)
            Gap(13)
            if(report.postId!=null) {
                Action("查看路况动态",Modifier.fillMaxWidth(),Ic.Comment,Soft,Paper){nav.post(report.postId)}
                Gap(9)
            }
            if(t.mapped){
                Action("查看路线",Modifier.fillMaxWidth(),Ic.Trail){nav.trail(t.id)}
                if(report.postId==null){
                    Gap(10)
                    var deleting by remember{mutableStateOf(false)}
                    Action("删除这条路况",Modifier.fillMaxWidth(),bg=Soft,tint=Alert){deleting=true}
                    if(deleting)Confirm("删除路况？","删除后无法恢复。","删除",{deleting=false}){
                        deleting=false
                        db.removeLocalReport(trailId,time)
                        nav.back()
                    }
                }
            }else Action("选择骑行模式",Modifier.fillMaxWidth(),Ic.Rec){
                db.set("simulation-trail",t.id.toString())
                nav.root(Tab.Start)
            }
            Gap(20)
        }
    }
}

@Composable
internal fun PostInfo(post:Post) {
    val n=LocalNav.current
    if(!post.mine)return
    if(post.media.isEmpty() && post.trail!=null){
        Gap(8)
        Row(Modifier.heightIn(min=38.dp).touch("查看关联路线"){n.trail(post.trail)},verticalAlignment=V){
            Glyph(Ic.Trail,17,Accent);Gap(7)
            val route=trailFor(post.trail)
            Label(route.name+if(route.mapped)" · 关联路线" else " · 示例路线",13,Accent,true)
            Gap(5);Glyph(Ic.Arrow,14,Accent)
        }
    }
    if(post.details.isNotEmpty()){
        Gap(10)
        Column(Modifier.fillMaxWidth().panel(14,Soft).padding(12.dp)){
            post.details.forEach {Label(it,13,Body,lines=2);Gap(2)}
        }
    }
    if(post.category==Category.CONDITION && post.trail!=null && trailById(post.trail)!=null){
        Gap(9)
        val route=trailFor(post.trail)
        Row(Modifier.fillMaxWidth().panel(13,Sunny.copy(.08f)).then(
            if(post.visibility==Visibility.PUBLIC)Modifier.touch("查看路况位置"){
                n.open("condition/${post.trail}/${post.created}")
            } else Modifier).padding(10.dp),verticalAlignment=V){
            Glyph(Ic.Pin,16,Sunny);Gap(8)
            Label(post.condition+(post.marker?.let{"  ·  距起点 ${decimal(it*route.km,2)} km"}?:""),13,Sunny,true,Modifier.weight(1f))
            if(post.visibility==Visibility.PUBLIC)Glyph(Ic.Arrow,14,Sunny)
        }
    }
    if(post.distance!=null) {
        Gap(9)
        Row(Modifier.fillMaxWidth(),verticalAlignment=V) {
            if(post.runs>0)Label("${post.runs} 趟",13,Accent,true)
            post.bestMs?.let{Gap(8);Glyph(Ic.Badge,16,Accent);Gap(5);Label("个人最佳 ${lapTime(it)}",13,Accent,true)}
            Spacer(Modifier.weight(1f))
            if(post.trackId==null){
                Glyph(Ic.Lock,13,Muted);Gap(4);Label("轨迹已隐藏",12,Muted)
            }
        }
        post.trackId?.let{id->
            val linked=if(id==EXAMPLE_ID)exampleRide else n.tracker.history.firstOrNull{it.id==id}
            if(linked!=null){
                Gap(5)
                InlineTrack(linked)
            }else if(n.tracker.ready)Label("原记录已移除，仅保留摘要",12,Muted)
        }
    }
}

@Composable
internal fun InlineTrack(ride:Ride){
    val n=LocalNav.current
    if(ride.isDemo) {
        Box(Modifier.fillMaxWidth().height(120.dp).panel(15,Night),contentAlignment=Alignment.Center) {
            Thumb(R.drawable.night,Modifier.matchParentSize())
            TinyRoute(trails[ride.trail],Modifier.size(139.dp,100.dp))
            Label("示例路线",11,Body,true,Modifier.align(Alignment.BottomStart).padding(10.dp))
        }
    }else{
        val fixes by produceState<List<Fix>?>(null,ride.id){
            value=withContext(Dispatchers.IO){runCatching{n.tracker.db.points(ride.id)}.getOrDefault(emptyList())}
        }
        val points=fixes
        if(points!=null && points.size>=2)TracePlot(points,Modifier.fillMaxWidth().height(165.dp).panel(15))
        else if(points!=null)Label("没有可显示的轨迹",12,Muted)
    }
}
