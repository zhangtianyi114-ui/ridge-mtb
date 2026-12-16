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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*

import androidx.compose.foundation.gestures.*
import androidx.compose.animation.core.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import kotlin.math.roundToInt

@Composable
fun TrailList(){
    val n=LocalNav.current
    val db=n.store
    var grade by n.browse.grade
    var place by n.browse.place
    var filter by rememberSaveable{mutableStateOf(false)}
    var order by n.browse.order
    var onlySaved by n.browse.onlySaved
    val modes=listOf("推荐优先","里程从短到长","爬升从低到高","预计用时从短到长")
    val filtered=(if(onlySaved)allTrails else mappedTrails).filter{(place=="全部城市"||place==it.city) && (grade==-1 || grade==it.level) &&
            (!onlySaved || db.flag("trail-${it.id}"))}
    val rows=when(order){1->filtered.sortedBy{it.km};2->filtered.sortedBy{it.up};3->filtered.sortedBy{it.minutes};else->filtered}
    Column {
        Bar("探索路线"){
            Box(Modifier.heightIn(min=44.dp).touch("路线地图与 GPX / FIT 预览"){n.open("tracks")},contentAlignment=Alignment.Center){
                Row(Modifier.panel(16,Soft).padding(11.dp,6.dp),verticalAlignment=V){
                    Glyph(Ic.Map,16,Body);Gap(5);Label("地图",13,Body,true)
                }
            }
            RoundIcon(Ic.Locate,"查看当前位置"){n.open("here")}
            RoundIcon(Ic.Search,"搜索路线"){n.open("search")}
            RoundIcon(Ic.Save,"只看收藏",tint=if(onlySaved)Accent else Paper,filled=onlySaved){onlySaved=!onlySaved}
        }
        GradePicker(grade){ grade=it }
        Row(Modifier.fillMaxWidth().padding(horizontal=18.dp).heightIn(min=45.dp),verticalAlignment=V){
            Row(Modifier.heightIn(min=44.dp).touch("筛选城市"){filter=true},verticalAlignment=V){
                Glyph(Ic.Pin,16,Body);Gap(4);Label(place,13,Body,true);Gap(4);Glyph(Ic.Down,13,Body)
            }
            Gap(12)
            Box(Modifier.size(1.dp,14.dp).background(Rule))
            Gap(12)
            Label("${rows.size} 条${if(onlySaved)"收藏" else ""}路线",13,Muted,mod=Modifier.weight(1f))
            Row(Modifier.touch{filter=true}.padding(vertical=12.dp),verticalAlignment=V){
                Label(modes[order],13,Body);Gap(6);Glyph(Ic.Down,14,Body)
            }
        }
        key(place,order,onlySaved) {
            LazyColumn(Modifier.fillMaxSize().clip(RoundedCornerShape(topStart=22.dp,topEnd=22.dp)),state=n.browse.routeScroll(),contentPadding=PaddingValues(start=16.dp,end=16.dp,bottom=LocalDockSpace.current+8.dp),
                verticalArrangement=Arrangement.spacedBy(16.dp)) {
                item(key="library"){Box(Modifier.fillMaxWidth().panel(20,Moss)){
                    RowItem(Ic.File,"私人路线与文件导入","GPX / FIT · 收藏、跟骑和偏航提醒"){n.open("library")}
                }}
                if(!onlySaved)item(key="online-routes"){RowItem(Ic.Map,"公开路线","查看已审核的骑友路线"){n.open("online/TRAILS")}}
                if(!onlySaved)item(key="park-routes"){
                    Row(Modifier.fillMaxWidth().panel(20).touch("查看车场路线与开放情况"){
                        n.open("online/PARKS")
                    }.padding(horizontal=15.dp,vertical=13.dp),verticalAlignment=V){
                        Glyph(Ic.Trail,20,Accent);Gap(10)
                        Label("车场路线",16,Paper,true,Modifier.weight(1f))
                        Label("查看开放情况",13,Body);Gap(5);Glyph(Ic.Arrow,15,Body)
                    }
                }
                item {Label("内置示例 · 未实地核验",15,Muted,true)}
                items(rows,key={it.id}){t->
                    Box(Modifier.animateItem(fadeInSpec=null,placementSpec=spring(.86f,535f),fadeOutSpec=tween(110))){
                        TrailCard(t)
                    }
                }
                if(rows.isEmpty())item{
                    Empty(Ic.Map,"没有符合条件的路线","调整地区、难度或收藏筛选，试试其他路线。","重置筛选"){
                        grade=-1;place="全部城市";onlySaved=false
                    }
                }else item{
                    TextBlock("路线根据公开路网整理，尚未实地核验。骑行前请确认通行规定。",Muted,13)
                }
            }
        }
    }
    if(filter) Sheet("筛选与排序",{filter=false}){
        Column(Modifier.padding(horizontal=18.dp)){
            Gap(8)
            Label("城市",14,Muted,true)
            Gap(10)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                (listOf("全部城市")+mappedTrails.map{it.city}.distinct()).forEach{v->Chip(v,v==place){place=v}}
            }
            Gap(18)
            Label("排序方式",14,Muted,true);Gap(4)
            modes.forEachIndexed{i,s->
                Row(Modifier.fillMaxWidth().touch{order=i}.padding(vertical=14.dp),verticalAlignment=V){
                    Label(s,16,if(order==i)Accent else Paper,order==i,Modifier.weight(1f))
                    if(order==i)Glyph(Ic.Check,21,Accent)
                }
            }
            Gap(12)
            Action("查看 ${rows.size} 条路线",Modifier.fillMaxWidth()){filter=false}
        }
    }
}

@Composable
fun TrailCard(t:Trail) {
    val n=LocalNav.current
    val db=n.store
    val saved=db.flag("trail-${t.id}")
    val condition=db.reports(t.id).firstOrNull()?.title?:t.surface
    Column(Modifier.fillMaxWidth().panel(21).touch{n.trail(t.id)}) {
        Box(Modifier.fillMaxWidth().aspectRatio(2.05f).clip(RoundedCornerShape(21.dp))) {
            Thumb(t.photo,Modifier.fillMaxSize(),t.name)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Night.copy(.20f),Color.Transparent,Night.copy(.91f)))))
            Row(Modifier.align(Alignment.TopStart).padding(12.dp).panel(14,Night.copy(.8f)).padding(9.dp,5.dp),verticalAlignment=V){
                Glyph(Ic.Pin,14,Snow);Gap(4);Label(t.city,12,DarkColors.title,true)
            }
            RoundIcon(Ic.Save,if(saved)"取消收藏" else "收藏路线",Modifier.align(Alignment.TopEnd).padding(10.dp),
                tint=if(saved)Lime else DarkColors.title,bg=Night.copy(.8f),filled=saved,size=41){db.toggle("trail-${t.id}")}
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(16.dp,12.dp),verticalAlignment=V){
                Column(Modifier.weight(1f)){
                    Label(t.name,23,DarkColors.title,true)
                    Gap(3)
                    Row(verticalAlignment=V){
                        if(t.mapped)Glyph(Ic.Trail,16,Lime) else { Glyph(Ic.Star,15,DarkColors.amber,true);Gap(5);Label("${t.rating}",14,DarkColors.title,true) }
                        Gap(9);Label("${t.kind} · ${t.direction}",13,DarkColors.body)
                    }
                }
                RouteContour(t,Modifier.size(80.dp,59.dp),detail=false)
            }
        }
        Column(Modifier.padding(16.dp,14.dp)){
            TrailStats(t,25)
            Gap(14);RuleLine();Gap(12)
            Row(verticalAlignment=V){
                Grade(t);Gap(12);if(!t.mapped){Dot(conditionColor(condition),7);Gap(6)};Label(if(t.mapped)"待实地核验" else condition,13,Body,true,Modifier.weight(1f))
                Label("查看路线",13,Body,true);Gap(3);Glyph(Ic.Arrow,15,Body)
            }
        }
    }
}

@Composable
fun ShortTrail(t:Trail){
    val n=LocalNav.current
    Row(Modifier.fillMaxWidth().touch{n.trail(t.id)}.padding(horizontal=18.dp,vertical=10.dp),verticalAlignment=V){
        Thumb(t.photo,Modifier.size(76.dp,63.dp).panel(13))
        Gap(13)
        Column(Modifier.weight(1f)){
            Label(t.name,16,Paper,true);Gap(4)
            Label("${t.city}  ·  ${t.grade}  ·  ${t.distance} km  ·  ↑ ${t.up} m",13,Muted)
        }
        Glyph(Ic.Arrow,18,Muted)
    }
}

@Composable
fun TrailStats(t:Trail,sz:Int=30){
    BoxWithConstraints(Modifier.fillMaxWidth()){
        val size=if(maxWidth<304.dp)minOf(23,sz) else sz
        Row {
            DataPair("总距离",t.distance,size,"km",Modifier.weight(1f))
            DataPair(if(t.mapped)"预计爬升" else "累计爬升",t.up.toString(),size,"m",Modifier.weight(1f))
            Column(Modifier.weight(1.04f)){
                Label("预计用时",12,Muted)
                Gap(2)
                Row(verticalAlignment=Alignment.Bottom){
                    if(t.minutes>=60){
                        Num("${t.minutes/60}",size,unit="h",unitSize=14)
                        Gap(5)
                    }
                    if(t.minutes%60>0)Num("${t.minutes%60}",size,unit="min",unitSize=14)
                }
            }
        }
    }
}

@Composable fun conditionColor(title:String)=when(title){
    "路面干爽","通行顺畅"->Accent
    "道路封闭","无法通行"->Alert
    else->Sunny
}

@Composable
fun TrailPage(t:Trail) {
    if(t.mapped){MappedTrailPage(t);return}
    val nav=LocalNav.current
    val db=nav.store
    val tracker=nav.tracker
    var conditions by rememberSaveable{mutableStateOf(false)}
    var reporting by rememberSaveable{mutableStateOf(false)}
    var offline by rememberSaveable{mutableStateOf(false)}
    var start by rememberSaveable{mutableStateOf(false)}
    var reviews by rememberSaveable{mutableStateOf(false)}
    var selected by rememberSaveable{mutableStateOf<Float?>(null)}
    val recent=db.reports(t.id).firstOrNull()
    val inPack=db.flag("offline-${t.id}")
    val scroll=rememberScrollState()
    var weatherOpen by rememberSaveable(t.id){mutableStateOf(false)}
    val sample=remember(t.id){SampleWeather.create(t,weatherClock())}
    BoxWithConstraints(Modifier.fillMaxSize().then(if(weatherOpen)Modifier.clearAndSetSemantics{} else Modifier)) {
        TrailSheet(t,selected,scroll,header={
                    Row(verticalAlignment=V){
                        Label(t.name,if(this@BoxWithConstraints.maxWidth<355.dp)22 else 26,Paper,true)
                        Gap(11);Grade(t)
                        Spacer(Modifier.weight(1f))
                        Row(Modifier.touch{reviews=true}.padding(vertical=5.dp),verticalAlignment=V){
                            Glyph(Ic.Star,18,Sunny,true);Gap(5);Num(t.rating.toString(),22)
                        }
                    }
                    Gap(3)
                    Row(verticalAlignment=V){
                        Label("${t.city}  ·  ${t.kind}  ·  ${t.direction}",13,Muted,mod=Modifier.weight(1f))
                        Label("${t.votes} 条评价",13,Muted,mod=Modifier.touch{reviews=true}.padding(vertical=3.dp))
                    }
                    Gap(11);RuleLine();Gap(12)
                    TrailStats(t,31)
        }){
                    Gap(16)
                    ElevationChart(t,selected){selected=it}
                    Gap(10)
                    RuleLine()
                    Gap(12)
                    TrailForecastCard(sample){weatherOpen=true}
                    Row(Modifier.fillMaxWidth().touch{conditions=true}.padding(vertical=14.dp),verticalAlignment=V){
                        Column(Modifier.weight(1f)){
                            val title=recent?.title?:t.surface
                            Row(verticalAlignment=V){
                                Box(Modifier.size(16.dp).panel(12,conditionColor(title).copy(.15f)),contentAlignment=Alignment.Center){Dot(conditionColor(title),8)}
                                Gap(7)
                                Label(title,15,Paper,true)
                                Gap(12)
                                Label(if(recent==null)"${samples[t.id].author}  ·  示例路况" else "${recent.by}  ·  ${ago(recent.observedAt)}",12,Muted)
                            }
                            Gap(5)
                            Label(recent?.copy?:t.note,13,Body,lines=2)
                        }
                        Gap(10);Glyph(Ic.Arrow,17,Muted)
                    }
                    RuleLine()
                    Gap(17)
                    Label("路线介绍",18,bold=true);Gap(8)
                    TextBlock(t.guide)
                    Gap(14)
                    TextBlock("示例路线与路况仅供预览，请勿用于导航。",Sunny,13)
                    Gap(18)
                    Label("沿途地点",18,bold=true)
                    Gap(8)
                    t.hints.forEachIndexed{i,v->
                        Row(Modifier.heightIn(min=38.dp),verticalAlignment=V){
                            Num("0${i+1}",17,c=Accent);Gap(15);Label(v,15,Body)
                        }
                    }
                    Gap(12)
                    Action("查看相关动态",Modifier.fillMaxWidth(),Ic.Comment,Soft,Paper){nav.post(samples[t.id].id)}
                    Spacer(Modifier.height(110.dp+LocalDockSpace.current))
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Base).navigationBarsPadding().padding(start=18.dp,end=18.dp,top=10.dp,bottom=14.dp),
            verticalAlignment=V){
            Column(Modifier.size(61.dp,58.dp).panel(17,Soft).touch{offline=true},horizontalAlignment=H,verticalArrangement=Arrangement.Center){
                Glyph(if(inPack)Ic.Check else Ic.Download,21,if(inPack)Accent else Paper)
                Gap(2);Label(if(inPack)"已离线" else "离线",12,if(inPack)Accent else Body)
            }
            Gap(12)
            Action(if(tracker.current==null)"开始骑行" else "返回骑行",Modifier.weight(1f),Ic.Nav,height=58,textSize=18,enabled=tracker.ready){
                if(tracker.current!=null)nav.ride() else start=true
            }
        }
    }
    WeatherOverlay(sample,weatherOpen){weatherOpen=false}
    if(start) StartOptions(t){start=false}
    if(conditions) Conditions(t,{conditions=false}){conditions=false;reporting=true}
    if(reporting) ReportEditor(t){reporting=false}
    if(offline)Sheet("离线路线",{offline=false}){
        Column(Modifier.padding(20.dp,12.dp)){
            TextBlock("${t.name}、等高线图和海拔剖面已内置，无网络也能查看。加入后可在「我的 → 离线路线」快速找到。")
            Gap(16)
            Action(if(inPack)"从离线列表移除" else "加入离线列表",Modifier.fillMaxWidth(),Ic.Download){
                db.toggle("offline-${t.id}");offline=false
            }
        }
    }
    if(reviews) Sheet("${t.rating} 分 · ${t.votes} 条示例评价",{reviews=false}) {
        CommentRow(samples[t.id].avatar,samples[t.id].author,"5.0",t.note)
        CommentRow(R.drawable.bike,"林间漫游","4.5","${t.hints[1]}那一段风景很好，建议在安全区域停车休息。")
        TextBlock("仅展示部分示例评价。",Muted,13,Modifier.padding(20.dp,10.dp))
    }
}


internal fun heightAt(samples:List<Int>,distance:Float):Float {
    val p=distance.coerceIn(0f,1f)*samples.lastIndex
    val i=p.toInt()
    return samples[i]+(samples[(i+1).coerceAtMost(samples.lastIndex)]-samples[i])*(p-i)
}

@Composable
fun ElevationChart(t:Trail,selected:Float?,select:(Float?)->Unit) {
    val palette=LocalRidgeColors.current
    val data=t.profile
    val index=data.indexOf(data.max())
    val k=selected?.coerceIn(0f,1f)?: (index.toFloat()/data.lastIndex)
    val profile=heightAt(data,k)
    val height=t.low+((t.high-t.low)*profile/100f).roundToInt()
    Column {
        Row(Modifier.fillMaxWidth().height(83.dp)){
            Column(Modifier.width(44.dp).fillMaxHeight(),verticalArrangement=Arrangement.SpaceBetween){
                Label("${t.high} m",11,Muted)
                Label("${t.low} m",11,Muted)
            }
            Canvas(Modifier.weight(1f).fillMaxHeight().systemGestureExclusion().desc("海拔 ${t.low} 到 ${t.high} 米，点选查看沿途高度")
                .pointerInput(t.id,selected!=null){
                    detectTapGestures(onTap={v->select((v.x/size.width).coerceIn(0f,1f))},onDoubleTap={select(null)})
                }.pointerInput(t.id){
                    detectHorizontalDragGestures{ch,_->ch.consume();select((ch.position.x/size.width).coerceIn(0f,1f))}
                }.padding(vertical=8.dp,horizontal=3.dp)){
                val w=size.width;val h=size.height
                val line=Path()
                data.forEachIndexed{i,v->
                    val y=h*(1-v/100f)
                    if(i==0)line.moveTo(0f,y) else line.lineTo(i*w/data.lastIndex,y)
                }
                val area=Path().apply{addPath(line);lineTo(w,h);lineTo(0f,h);close()}
                drawPath(area,Brush.verticalGradient(listOf(palette.accent.copy(.38f),palette.accent.copy(.015f))))
                for(row in listOf(0f,h/2,h))drawLine(palette.muted.copy(.48f),Offset(0f,row),Offset(w,row),.7.dp.toPx(),
                    pathEffect=PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(),3.dp.toPx())))
                drawPath(line,palette.accent,style=Stroke(2.dp.toPx(),cap=StrokeCap.Round,join=StrokeJoin.Round))
                val peak=Offset(w*k,h*(1-profile/100f))
                if(selected!=null){
                    drawLine(palette.amber,Offset(peak.x,0f),Offset(peak.x,h),1.dp.toPx())
                    val bubble=Size(minOf(118.dp.toPx(),w),23.dp.toPx())
                    val x=(peak.x-bubble.width/2).coerceIn(0f,w-bubble.width)
                    val y=if(peak.y>h*.49f)0f else h-bubble.height
                    drawRoundRect(palette.title,Offset(x,y),bubble,CornerRadius(11.dp.toPx()))
                    drawContext.canvas.nativeCanvas.mapText("${decimal(t.km*k,1)} km · $height m",
                        x+bubble.width/2,y+15.5.dp.toPx(),11.5.dp.toPx(),palette.base,palette.title)
                }
                drawCircle(if(selected!=null)palette.amber else palette.accent,4.dp.toPx(),peak)
                drawCircle(palette.tile,2.35.dp.toPx(),peak)
            }
        }
        Row(Modifier.fillMaxWidth().padding(start=44.dp),horizontalArrangement=Arrangement.SpaceBetween){
            Label("0 km",11,Muted)
            repeat(3){i->Label(if(t.id==0)"${5*(i+1)}" else decimal(t.km*(i+1)/4),11,Muted)}
            Label("${t.distance} km",11,Muted)
        }
        if(selected!=null)Row(Modifier.fillMaxWidth().touch{select(null)}.padding(top=7.dp),verticalAlignment=V){
            Label("${decimal(t.km*k,2)} km  ·  海拔 $height m",13,Sunny,true,Modifier.weight(1f))
            Glyph(Ic.Close,16,Muted)
        }
    }
}

@Composable
fun Conditions(t:Trail,close:()->Unit,edit:()->Unit){
    val db=LocalNav.current.store
    Sheet("${t.name} · 路况",close){
        Column(Modifier.padding(18.dp,10.dp)){
            val items=db.reports(t.id)+Report(t.surface,t.note,samples[t.id].author,0L)
            items.forEach{r->
                if(r.marker!=null)Label("距起点 ${decimal(t.km*r.marker,2)} km",12,Sunny)
                if(r.heading!=r.title)Label(r.heading,15,Body,true,lines=2)
                Row(verticalAlignment=V){
                    Dot(conditionColor(r.title));Gap(9);Label(r.title,16,Paper,true)
                    Gap(12);Label(r.by+" · "+if(r.whenMs==0L)"示例" else ago(r.observedAt),13,Muted)
                }
                Gap(8);TextBlock(r.copy)
                if(r.whenMs>0L)ConditionLink(t,r,close)
                Gap(14);RuleLine();Gap(14)
            }
            Action("添加本机路况",Modifier.fillMaxWidth(),Ic.Plus,action=edit)
        }
    }
}

@Composable
fun ReportEditor(t:Trail,initialPosition:Float=.5f,fromForecast:Boolean=false,close:()->Unit){
    val n=LocalNav.current
    var choice by rememberSaveable{mutableStateOf("路面干爽")}
    var position by rememberSaveable{mutableFloatStateOf(initialPosition)}
    var age by rememberSaveable{mutableIntStateOf(0)}
    var text by rememberSaveable{mutableStateOf("")}
    Sheet("记录路况",close){
        Column(Modifier.fillMaxWidth().padding(18.dp,12.dp)){
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                surfaces.forEach{v->Chip(v,choice==v){choice=v}}
            }
            Gap(14)
            ConditionMarker(t,position){position=it}
            if(fromForecast) {
                Label("经过时间",14,Paper,true)
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    listOf(0 to "刚刚",30 to "30 分钟前",120 to "2 小时前").forEach{(value,label)->
                        Chip(label,value==age){age=value}
                    }
                }
                Gap(8)
            }
            Field(text,if(fromForecast)"补充说明（可选）" else "说明路段和注意事项",multi=true){text=it.take(300)}
            Gap(12)
            Label("仅保存在本机，不会发送给其他骑友。",13,Muted)
            Gap(18)
            Action("保存路况",Modifier.fillMaxWidth(),enabled=fromForecast || text.isNotBlank()){
                n.store.report(t.id,choice,text.trim(),position,age);close()
            }
        }
    }
}

