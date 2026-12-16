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

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.pager.PagerState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.clipToBounds

@Composable
fun Community() {
    val nav=LocalNav.current
    var topic by rememberSaveable{mutableStateOf("")}
    Column {
        Row(Modifier.fillMaxWidth().padding(start=19.dp,end=12.dp).heightIn(min=55.dp),verticalAlignment=V) {
            Logo()
            Spacer(Modifier.weight(1f))
            RoundIcon(Ic.Search,"搜索路线和旧版草稿"){nav.open("search")}
            if(!BuildConfig.DEVICE_LAB)RoundIcon(Ic.Bell,"消息"){nav.open("inbox")}
            Box(Modifier.size(44.dp).desc("写动态").touch{nav.open(if(topic.isEmpty())"compose" else "compose/topic-$topic")},contentAlignment=Alignment.Center) {
                Box(Modifier.size(30.dp).panel(11,PrimaryFill),contentAlignment=Alignment.Center){Glyph(Ic.Plus,19,OnPrimaryFill,stroke=2.8f)}
            }
        }
        AppNotice()
        var choosing by remember{mutableStateOf(false)}
        Row(Modifier.padding(start=16.dp,end=12.dp).fillMaxWidth(),verticalAlignment=V){
            Row(Modifier.heightIn(min=44.dp).clip(CircleShape).touch("筛选话题"){choosing=true}
                .padding(horizontal=5.dp),verticalAlignment=V){
                Crossfade(topic,animationSpec=tween(160),label="当前话题"){key->
                    Label(key.ifEmpty{if(BuildConfig.DEVICE_LAB)"示例动态" else "全部动态"},17,Paper,true)
                }
                Gap(5);Glyph(Ic.Down,15,Body)
            }
            if(topic.isNotEmpty())RoundIcon(Ic.Close,"清除话题",tint=Muted,iconSize=16){topic=""}
            Spacer(Modifier.weight(1f))
            Row(Modifier.heightIn(min=44.dp).touch{nav.open("drafts")}.padding(horizontal=8.dp),verticalAlignment=V){
                Glyph(Ic.File,17,Body)
                Gap(5)
                Label("草稿箱",14,Body,true)
            }
        }
        if(choosing)FeedTopics(topic,{topic=it},{choosing=false})
        ClubPage(embedded=true,topic=topic,chooseTopic={topic=it})
    }
}

@Composable
fun CityPicker(close:()->Unit){
    val db=LocalNav.current.store
    Sheet("选择城市",close){
        Label("选择路线所在的城市，无需开启定位。",13,Muted,mod=Modifier.padding(20.dp,10.dp),lines=2)
        mappedTrails.map{it.city}.distinct().forEach{city->
            RowItem(if(city==db.city)Ic.Check else Ic.Pin,city,"${mappedTrails.count{it.city==city}} 条路线",if(city==db.city)Accent else Paper){
                db.set("city",city);close()
            }
        }
    }
}

@Composable
fun LocalPhoto(file:String,modifier:Modifier,scale:ContentScale=ContentScale.Crop) {
    RideImage(0,"骑行照片",modifier,scale,file)
}

@Composable
private fun PostPicture(p:Post, index:Int, fit:Boolean=false) {
    val scale=if(fit)ContentScale.Fit else ContentScale.Crop
    val local=p.fileAt(index)
    if(local!=null)LocalPhoto(local,Modifier.fillMaxSize(),scale)
    else RideImage(p.photos[index],"${p.title} · 第${index+1}张",Modifier.fillMaxSize(),scale)
}

@Composable
private fun Photos(post:Post,detail:Boolean,startPage:Int,pageChanged:(Int)->Unit) {
    val pager=remember(post.id, post.photos.size) {
        PagerState(currentPage=startPage.coerceIn(post.photos.indices),pageCount={post.photos.size})
    }
    val onPage by rememberUpdatedState(pageChanged)
    LaunchedEffect(pager){snapshotFlow {pager.settledPage}.collect{ onPage(it) }}
    val nav=LocalNav.current
    var source by remember{mutableStateOf(Rect.Zero)}
    val viewer=if(detail)nav.viewer?.takeIf{it.post.id==post.id} else null
    LaunchedEffect(viewer?.index){
        if(viewer!=null && viewer.index!=pager.currentPage)pager.scrollToPage(viewer.index)
    }
    val interaction=remember { MutableInteractionSource() }
    var pressed by remember{mutableStateOf(false)}
    val held by animateFloatAsState(if(pressed || pager.isScrollInProgress)1f else 0f,
        spring(.86f,850f),label="Photo corners")
    val transition=LocalPageMotion.current?.transition
    val entering=transition?.animateFloat(transitionSpec={tween(275,easing=RidgeEase)},
        label="Photo shape") { state->
        if((state==EnterExitState.Visible)==detail)1f else 0f
    }
    Box(Modifier.fillMaxWidth().padding(horizontal=if(detail)13.dp else 10.dp).aspectRatio(1.37f)
        .onGloballyPositioned{layout->
            if(detail)source=Rect(layout.positionInRoot(),layout.size.toSize())
        }
        .sharedRidePhoto(post.id)
        .pointerInput(post.id){
            // Observe immediately, before scrollable ancestors delay clickable's press indication.
            awaitEachGesture {
                val down=awaitFirstDown(false,PointerEventPass.Initial)
                pressed=true
                try {
                    do {
                        val pointer=awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull{it.id==down.id}
                        if(pointer==null || !pointer.pressed)break
                        val delta=pointer.position-down.position
                        if(kotlin.math.abs(delta.y)>maxOf(viewConfiguration.touchSlop,kotlin.math.abs(delta.x)))break
                    }while(true)
                } finally { pressed=false }
            }
        }.graphicsLayer{
            val touch=held.coerceIn(0f,1f)
            val reveal=entering?.value?:if(detail)1f else 0f
            val radius=if(detail)reveal else reveal+(1f-reveal)*touch
            shape=RoundedCornerShape((15f+9f*radius).dp)
            clip=true
            alpha=if(viewer!=null)0f else 1f
            scaleX=1f-.011f*touch*(1f-reveal)
            scaleY=scaleX
        }) {
        HorizontalPager(pager,modifier=Modifier.fillMaxSize()){i->
            Box(Modifier.fillMaxSize().graphicsLayer {
                val offset=kotlin.math.abs(pager.getOffsetDistanceInPages(i)).coerceIn(0f,1f)
                val radius=offset*22f
                clip=offset>0f
                shape=RoundedCornerShape(radius.dp)
                scaleX=1f-.065f*offset
                scaleY=scaleX
            }.clickable(interactionSource=interaction,indication=null,role=Role.Button,
                onClickLabel=if(detail)"查看大图" else "查看动态"){
                onPage(i)
                if(detail)nav.viewer=PhotoViewerState(post,i,source) else nav.post(post.id,i)
            }){PostPicture(post,i)}
        }
        if(post.photos.size>1) {
            Label("${pager.currentPage+1} / ${post.photos.size}",13,DarkColors.title,true,Modifier.align(Alignment.TopEnd).padding(15.dp)
                .panel(18,Night.copy(.70f)).padding(horizontal=10.dp,vertical=4.dp))
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(72.dp).background(
                Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(.65f)))))
            Row(Modifier.align(Alignment.BottomCenter).padding(bottom=10.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                post.photos.indices.forEach {Dot(if(it==pager.currentPage)DarkColors.title else DarkColors.title.copy(.45f),5)}
            }
        }
        post.trail?.let{i->
            Row(Modifier.align(Alignment.BottomStart).padding(start=11.dp,bottom=12.dp)
                .panel(24,Night.copy(.89f)).border(.8.dp,DarkColors.title.copy(.2f),RoundedCornerShape(24.dp))
                .touch{nav.trail(i)}.padding(horizontal=12.dp,vertical=8.dp),verticalAlignment=V){
                Glyph(Ic.Trail,17,Lime);Gap(7);Label(trailFor(i).name,14,DarkColors.title,true);Gap(6);Glyph(Ic.Arrow,14,Snow)
            }
        }
    }
}

@Composable
fun PostView(p:Post,detail:Boolean=false,initialPage:Int=0,onComment:()->Unit={}) {
    val n=LocalNav.current
    var page by remember(p.id){mutableIntStateOf(n.browse.photos.page(p.id,p.photos.size,initialPage))}
    val ctx=LocalContext.current
    val db=n.store
    val follow=db.follows(p)
    val like=db.flag("like-${p.id}")
    val save=db.flag("save-${p.id}")
    val count=db.replies(p.id).size
    val trail=p.trail?.let{trailFor(it)}
    var menu by remember{mutableStateOf(false)}
    var remove by remember{mutableStateOf(false)}
    val share={
        ctx.sharePlain(buildString{
            append("${p.author} · ${p.title}\n${p.body}")
            if(trail!=null)append("\n${trail.name}"+if(trail.mapped)"" else "（示例路线）")
            if(p.distance!=null){
                append("\n骑行 ${decimal(p.distance,2)} km")
                if(p.downhill)p.descent?.let{append(" · 下降 $it m")} else p.climb?.let{append(" · 爬升 $it m")}
                append(" · 用时 ${hms(p.duration)}")
            }
            if(p.simulated)append("\n模拟试骑")
            append("\n来自 RIDGE" + if(p.mine)"" else " · 示例动态")
        })
    }
    Column {
        Row(Modifier.padding(start=15.dp,end=7.dp,top=9.dp,bottom=9.dp).fillMaxWidth(),verticalAlignment=V){
            Avatar(p.avatar,41)
            Gap(10)
            Column(Modifier.weight(1f).then(if(detail)Modifier else Modifier.touch{n.post(p.id,page)})){
                Label(p.author,16,Paper,true)
                Gap(2)
                val source=when{
                    !p.mine->"旧版示例"
                    p.simulated && p.visibility==Visibility.TEAM->"模拟试骑 · 车队"
                    p.simulated->"模拟试骑"
                    p.visibility==Visibility.PUBLIC->"旧版草稿"
                    else->p.visibility.title
                }
                Label(if(p.mine)"$source · ${p.time}" else source,12,Muted)
            }
            if(!p.mine) Box(Modifier.height(44.dp).touch{db.follow(p)},contentAlignment=Alignment.Center){
                Row(Modifier.panel(22,if(follow)Soft else Moss).padding(horizontal=12.dp,vertical=6.dp),verticalAlignment=V){
                    if(!follow)Glyph(Ic.Plus,15,Accent)
                    Label(if(follow)"已关注" else "关注",13,if(follow)Muted else Accent,true)
                }
            }
            RoundIcon(Ic.More,"更多操作",tint=Muted,iconSize=21){menu=true}
        }
        if(!p.mine || p.media.isNotEmpty())Photos(p,detail,page){
            page=it
            n.browse.photos.update(p.id,it,p.photos.size)
        }
        Column(Modifier.fillMaxWidth().then(if(detail) Modifier else Modifier.touch("打开动态"){n.post(p.id,page)})
            .padding(horizontal=if(detail)20.dp else 16.dp,vertical=12.dp)) {
            Label(p.title,19,Paper,true,lines=if(detail) Int.MAX_VALUE else 2)
            if(p.body.isNotBlank()) {
                Gap(5)
                Text(p.body,color=Body,fontSize=14.sp,lineHeight=22.sp,maxLines=if(detail)Int.MAX_VALUE else 3,overflow=TextOverflow.Ellipsis)
            }
            PostInfo(p)
            if(p.distance!=null || (!p.mine && trail!=null)){
                Gap(11)
                BoxWithConstraints(Modifier.fillMaxWidth()){
                    val small=maxWidth<302.dp
                    val sz=if(small)21 else 24
                    Row(verticalAlignment=V){
                        DataPair("距离",if(p.distance!=null)decimal(p.distance,2) else trail!!.distance,sz,"km",Modifier.weight(1.12f))
                        DataPair(if(p.downhill)"下降" else "爬升",(if(p.downhill)p.descent else p.climb)?.toString() ?: (if(p.mine)null else trail?.up?.toString()) ?: "—",sz,"m",Modifier.weight(.96f))
                        DataPair("骑行时间",hms(p.duration),sz,"",Modifier.weight(1.36f))
                        if(trail!=null && !small && (!p.mine || p.simulated && p.trackId!=null))TinyRoute(trail,Modifier.weight(.91f).height(56.dp))
                    }
                }
            }
        }
        RuleLine(Modifier.padding(horizontal=16.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal=7.dp).height(51.dp),verticalAlignment=V) {
            Reaction(Ic.Heart,if(like)"取消点赞" else "点赞",p.likes+if(like)1 else 0,like,Modifier.weight(1.1f)){
                db.toggle("like-${p.id}")
            }
            Reaction(Ic.Comment,"评论",p.replies+count,false,Modifier.weight(1f)){
                if(detail)onComment() else n.post(p.id,page)
            }
            if(p.visibility==Visibility.PUBLIC)Reaction(Ic.Plane,"分享文字",p.shares,false,Modifier.weight(1f),share)
            else Box(Modifier.weight(1f),contentAlignment=Alignment.Center){Glyph(Ic.Lock,18,Muted)}
            Spacer(Modifier.weight(.55f))
            RoundIcon(Ic.Save,if(save)"取消收藏动态" else "收藏动态",tint=if(save)Accent else Body,filled=save,iconSize=21){
                val added=db.toggle("save-${p.id}")
                ctx.hint(if(added)"已收藏" else "已取消收藏")
            }
        }
    }
    if(menu) Sheet("动态操作",{menu=false}){
        if(!detail)RowItem(Ic.Comment,"查看评论"){menu=false;n.post(p.id,page)}
        if(p.visibility==Visibility.PUBLIC)RowItem(Ic.Plane,"分享文字"){menu=false;share()}
        RowItem(Ic.Save,if(save)"取消收藏" else "收藏动态"){db.toggle("save-${p.id}");menu=false}
        if(p.mine)RowItem(Ic.Trash,"删除动态",color=Alert){menu=false;remove=true}
        else RowItem(Ic.Me,if(follow)"取消关注" else "关注 ${p.author}"){db.follow(p);menu=false}
    }
    if(remove) Confirm("删除这条动态？","评论也会删除，原骑行记录会保留。","删除",{remove=false}){
        db.deletePost(p.id);remove=false
        if(detail)n.back()
    }
}

@Composable
fun Reaction(ic:Ic,name:String,num:Int,on:Boolean,mod:Modifier,run:()->Unit){
    val haptic=LocalHapticFeedback.current
    Row(mod.height(46.dp).desc(name).touch{
        run()
        if(ic==Ic.Heart)haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
    }.padding(horizontal=10.dp),verticalAlignment=V){
        Glyph(ic,22,if(on)Alert else Body,on,mod=Modifier.reactionPulse(on))
        if(num>0){
            Gap(7)
            if(ic==Ic.Heart)AnimatedContent(num,transitionSpec={
                val up=targetState>initialState
                ((slideInVertically(tween(155)){ if(up)it/2 else -it/2 }+fadeIn(tween(115))) togetherWith
                    (slideOutVertically(tween(110)){ if(up)-it/2 else it/2 }+fadeOut(tween(85)))).using(null)
            },label="Like count"){Label("$it",14,Paper)}
            else Label("$num",14,Paper)
        }
    }
}

@Composable
fun DataPair(title:String,value:String,size:Int,unit:String="",mod:Modifier=Modifier) {
    Column(mod) {Label(title,12,Muted);Gap(2);Num(value,size,unit=unit,unitSize=if(size<27)13 else 15)}
}

@Composable
fun PostDetail(id:String,initialPage:Int=0) {
    val n=LocalNav.current
    val db=n.store
    val post=db.posts().firstOrNull{it.id==id}?:samples.firstOrNull{it.id==id}?.archivedSample()
    val focus=LocalFocusManager.current
    val request=remember{androidx.compose.ui.focus.FocusRequester()}
    val state=rememberLazyListState()
    val scope=rememberCoroutineScope()
    var body by rememberSaveable{mutableStateOf("")}
    Column {
        Bar(if(post?.mine==false)"旧版示例" else "旧版草稿",n::back){
            if(post?.mine==true)Label("编辑发布",14,Accent,true,Modifier.touch{n.open("compose/$id")}.padding(12.dp))
        }
        if(post==null){Empty(Ic.Comment,"动态已删除","返回社区查看其他动态。");return@Column}
        val comments=db.replies(id)
        LazyColumn(Modifier.weight(1f),state) {
            item{PostView(post,true,initialPage){request.requestFocus()}}
            item{
                RuleLine()
                Label("评论  ${comments.size+post.replies}",17,Paper,true,Modifier.padding(20.dp,14.dp))
            }
            items(comments){reply->CommentRow(R.drawable.bike,reply.name,ago(reply.whenMs),reply.copy)}
            if(comments.isEmpty())item{Label("还没有评论",14,Muted,mod=Modifier.padding(20.dp,14.dp))}
        }
        Row(Modifier.background(Near).navigationBarsPadding().padding(12.dp),verticalAlignment=V){
            Field(body,"写评论，仅此设备可见",Modifier.weight(1f).focusRequester(request)){body=it.take(240)}
            Gap(9)
            Action("添加",enabled=body.isNotBlank(),textSize=14){
                db.reply(id,body.trim());body="";focus.clearFocus()
                scope.launch{state.animateScrollToItem(1)}
            }
        }
    }
}
@Composable
fun CommentRow(photo:Int,person:String,time:String,copy:String) {
    Row(Modifier.fillMaxWidth().padding(19.dp,11.dp)){
        Avatar(photo,35);Gap(12)
        Column {Label("$person  ·  $time",13,Muted,true);Gap(4);TextBlock(copy,Paper,15)}
    }
}

