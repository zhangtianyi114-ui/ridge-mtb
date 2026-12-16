package cn.ridge.mtb

import android.content.Context
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException
import java.net.URL
import java.time.Instant
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

internal data class ClubItem(val id:Long,val name:String,val text:String,val at:Long,
                             val mine:Boolean,val liked:Boolean,val likes:Int,val replies:Int,val photo:Boolean=false,val avatar:String="",
                             val topic:String="",val area:String="",val photos:Int=if(photo)1 else 0)
internal data class ClubPageData(val items:List<ClubItem>,val before:Long,val parent:ClubItem?)
internal data class BlockedRider(val id:Long,val name:String)
internal class ClubError(val status:Int,val featurePaused:Boolean=false):IOException()
internal fun validClubText(text:String):Boolean=validClubText(text,600)
internal fun validClubText(text:String,limit:Int):Boolean {
    val value=text.trim()
    return value.isNotEmpty() && value.codePointCount(0,value.length)<=limit &&
        value.none{(it.isISOControl() && it!='\n') || it in '\u202a'..'\u202e' || it=='\ufffd'}
}

// Only confirmed composer contents cross the network. No GPS track or EXIF.
internal class ClubApi(ctx:Context){
    private val vault=SessionVault(ctx.applicationContext)
    suspend fun signedInAccount()=withContext(Dispatchers.IO){
        accountLock.withLock{vault.read()}?.takeIf{!it.pendingLogout && it.account.expiresAt>Instant.now()}?.account
    }
    private suspend fun <T> request(path:String,data:JSONObject,owner:UUID?=null,progress:((Int)->Unit)?=null,decode:(HttpsURLConnection)->T):T =
        withContext(Dispatchers.IO){
            val session=accountLock.withLock{vault.read()}?.takeIf{
                !it.pendingLogout && it.account.expiresAt>Instant.now() && (owner==null || owner==it.account.id)
            }?:throw ClubError(401)
            val conn=URL("$serviceOrigin/v1/community/"+path).openConnection() as HttpsURLConnection
            try{
                conn.requestMethod="POST"
                conn.useCaches=false
                conn.doOutput=true
                conn.instanceFollowRedirects=false
                conn.connectTimeout=5000
                conn.readTimeout=13000
                conn.setRequestProperty("Authorization","Bearer "+session.token)
                conn.setRequestProperty("X-Ridge-Channel",BuildConfig.DISTRIBUTION)
                conn.setRequestProperty("Content-Type","application/json")
                val bytes=data.toString().toByteArray()
                require(bytes.size<=when(path){"photo"->2*1024*1024;"route-submissions"->256*1024;else->16384})
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use{out->
                    var sent=0
                    while(sent<bytes.size){
                        ensureActive()
                        val size=minOf(65536,bytes.size-sent)
                        out.write(bytes,sent,size)
                        sent+=size
                        if(progress!=null)withContext(Dispatchers.Main){progress(sent*100/bytes.size)}
                    }
                }
                val status=conn.responseCode
                if(status!=200){
                    val paused=status==503 && runCatching{
                        conn.errorStream?.let{json(it,1024).optString("error")=="feature_paused"}==true
                    }.getOrDefault(false)
                    throw ClubError(status,paused)
                }
                decode(conn)
            }finally{conn.disconnect()}
        }

    private fun json(stream:java.io.InputStream,limit:Int):JSONObject {
        val raw=StringBuilder()
        stream.bufferedReader().use{reader->
            val buf=CharArray(4096)
            while(true){
                val n=reader.read(buf)
                if(n<0)break
                require(raw.length+n<=limit)
                raw.append(buf,0,n)
            }
        }
        return JSONObject(raw.toString())
    }

    suspend fun routes(owner:UUID,data:JSONObject)=request("route-submissions",data,owner){
        json(it.inputStream,128*1024)
    }
    private suspend fun blocks(data:JSONObject,owner:UUID)=request("blocks",data,owner){
        json(it.inputStream,16384)
    }
    suspend fun block(owner:UUID,message:Long){
        require(message>0)
        check(blocks(JSONObject().put("action","block").put("message",message),owner).getBoolean("ok"))
    }
    suspend fun unblock(owner:UUID,id:Long){
        require(id>0)
        check(blocks(JSONObject().put("action","unblock").put("id",id),owner).getBoolean("ok"))
    }
    suspend fun blocked(owner:UUID,before:Long):Pair<List<BlockedRider>,Long>{
        require(before>=0)
        val response=blocks(JSONObject().put("action","list").put("before",before),owner)
        val items=response.getJSONArray("items")
        require(items.length()<=30)
        val list=List(items.length()){i->
            val item=items.getJSONObject(i)
            val id=item.getLong("id")
            require(id>0 && (before==0L || id<before))
            BlockedRider(id,item.getString("name"))
        }
        val next=response.getLong("before")
        require(next==0L || next==list.lastOrNull()?.id)
        return list to next
    }
    suspend fun image(id:Long,thumb:Boolean,position:Int=0):ByteArray =
        request("photo",JSONObject().put("action","get").put("id",id).put("thumb",thumb).put("position",position)){conn->
            require(conn.contentType?.substringBefore(';')=="image/jpeg")
            conn.inputStream.use{readClubJpeg(it,if(thumb)256*1024 else clubPhotoLimit)}
        }

    suspend fun send(action:String,id:Long=0,before:Long=0,body:String="",clientId:String="",
                     pictures:List<ByteArray> = emptyList(),topic:String="",area:String="",owner:UUID?=null,progress:((Int)->Unit)?=null):JSONObject =
        withContext(Dispatchers.IO){
            val data=JSONObject().put("action",action).put("id",id)
            if(action=="publish"){
                require(validClubText(body,if(id==0L)clubBodyLimit else 600))
                data.put("text",body.trim()).put("clientId",clientId)
            }
            if(topic.isNotEmpty()){
                require(id==0L && topic in clubTopics && (action=="publish" || action=="list"))
                data.put("topic",topic)
            }
            if(area.isNotEmpty()){
                require(action=="publish" && id==0L && validClubArea(area))
                data.put("area",area)
            }
            if(pictures.isNotEmpty()){
                require(action=="publish" && id==0L && pictures.size<=MAX_PHOTOS &&
                    pictures.all{it.size in 1..clubPhotoLimit})
                fun b64(bytes:ByteArray)=android.util.Base64.encodeToString(bytes,android.util.Base64.NO_WRAP)
                data.put("confirmed",true).put("jpeg",b64(pictures.first()))
                if(pictures.size>1)data.put("extra",JSONArray(pictures.drop(1).map(::b64)))
            }else data.put("before",before)
            request(if(pictures.isEmpty())"club" else "photo",data,owner,progress){conn->
                json(conn.inputStream,327680)
            }
        }
    private fun JSONObject.item()=ClubItem(getLong("id"),getString("name"),getString("text"),
        Instant.parse(getString("at")).toEpochMilli(),getBoolean("mine"),
        getBoolean("liked"),getInt("likes"),getInt("replies"),optBoolean("photo"),optString("avatar"),
        optString("topic").takeIf{it in clubTopics}.orEmpty(),optString("area").takeIf(::validClubArea).orEmpty(),
        optInt("photos",if(optBoolean("photo"))1 else 0).coerceIn(0,MAX_PHOTOS))

    suspend fun fetch(parent:Long,before:Long,topic:String="",owner:UUID?=null):ClubPageData{
        val response=send("list",parent,before,topic=topic,owner=owner)
        val rows=response.getJSONArray("items")
        val root=response.optJSONObject("parent")?.item()
        if(parent!=0L && root?.id!=parent)throw ClubError(404)
        require(rows.length()<=15)
        return ClubPageData(List(rows.length()){i->rows.getJSONObject(i).item()},response.getLong("before"),root)
    }

    suspend fun inbox(before:Long):Pair<List<ClubNotice>,Long>{
        val response=send("inbox",before=before)
        val rows=response.getJSONArray("items")
        require(rows.length()<=15)
        val notices=List(rows.length()){i->
            val row=rows.getJSONObject(i)
            val latest=row.optJSONObject("latest")
            ClubNotice(row.getLong("id"),row.getLong("thread"),row.getString("text"),
                row.getInt("likes"),row.getInt("replies"),latest?.getString("name"),
                latest?.getString("text"),latest?.let{Instant.parse(it.getString("at")).toEpochMilli()})
        }
        return notices to response.getLong("before")
    }
}

@Composable
private fun ClubSignIn(inbox:Boolean=false,onLogin:()->Unit){
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp,12.dp)
        .padding(bottom=12.dp)){
        Column(Modifier.fillMaxWidth().panel(22)){
            Box(Modifier.fillMaxWidth().height(166.dp)){
                Thumb(R.drawable.flow,Modifier.matchParentSize())
                Box(Modifier.matchParentSize().background(Brush.verticalGradient(listOf(Color.Transparent,Night.copy(.78f)))))
                Label(if(inbox)"评论与点赞" else "和骑友聊聊路况",22,Snow,true,
                    Modifier.align(Alignment.BottomStart).padding(18.dp))
            }
            Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=V){
                TextBlock(if(inbox)"登录后查看收到的评论和点赞。"
                    else "登录后查看骑友动态、分享路况和参与讨论。",Body,14,Modifier.weight(1f))
                Gap(12);AccountEntry(onLogin)
            }
        }

    }
}

@Composable
internal fun ClubPage(embedded:Boolean=false,topic:String="",chooseTopic:(String)->Unit={}){
    val nav=LocalNav.current
    // Capture only the destination, never the post or any credentials. The
    // navigator may already point at another page during a back animation.
    val route=rememberSaveable{if(embedded)"" else nav.top.substringAfter('/',"")}
    if(route=="new"){ClubCompose(null);return}
    if(route.startsWith("example-")){
        val post=feedExamples.firstOrNull{it.route==route}
        if(post!=null)ExampleThread(post) else Bar("示例动态",nav::back)
        return
    }
    val parentId=route.toLongOrNull()?.takeIf{it>0}?:0L
    val isThread=parentId>0
    val active=!embedded || (nav.tab==Tab.Feed && nav.atRoot)
    val context=LocalContext.current
    val api=remember{ClubApi(context)}
    var parent by remember{mutableStateOf<ClubItem?>(null)}
    var loggedOut by remember{mutableStateOf(false)}
    var revision by remember{mutableIntStateOf(0)}
    var rows by remember{mutableStateOf(emptyList<ClubItem>())}
    var before by remember{mutableLongStateOf(0)}
    var next by remember{mutableLongStateOf(0)}
    var working by remember{mutableStateOf(false)}
    var loading by remember{mutableStateOf(true)}
    var failure by remember{mutableStateOf("")}
    var pending by remember{mutableStateOf<ClubItem?>(null)}
    var choice by remember(pending){mutableStateOf("")}
    var viewer by remember{mutableStateOf<UUID?>(null)}
    val publishing=currentFeatures().publishing
    var writing by remember{mutableStateOf(false)}
    var body by remember{mutableStateOf("")}
    var key by remember{mutableStateOf(UUID.randomUUID().toString())}
    fun write(){
        if(!isThread)nav.open("compose"+if(topic.isBlank())"" else "/topic-$topic")
        else if(publishing)writing=true
        else context.hint("评论暂时关闭，请稍后再试")
    }
    val scope=rememberCoroutineScope()
    val scroll=rememberLazyListState()
    // Account lookup briefly mounts a one-row loading list on return. Keep it
    // from clamping the reader's position in the local example list.
    val guestScroll=rememberLazyListState()
    fun refresh(){before=0;revision++}
    fun explain(e:Exception){
        val status=(e as? ClubError)?.status
        if(status==401){
            loggedOut=true;rows=emptyList();writing=false;parent=null;body="";pending=null;viewer=null
            failure="";next=0
            return
        }
        if(status==404 && isThread){
            parent=null;rows=emptyList();next=0;writing=false
        }
        failure=when(status){
            503->if((e as? ClubError)?.featurePaused==true)"评论暂时关闭，请稍后再试" else "暂时无法同步，请稍后再试"
            400->"请检查文字内容后重试"
            409->"照片存储空间已满，暂时无法发布图片"
            413->"照片过大，请换一张"
            404->"这条内容已移除，请刷新"
            429->"操作过于频繁，请稍后再试"
            else->"暂时无法同步，请检查网络后重试"
        }
        if(writing)context.hint(failure)
    }
    fun submit(action:String,id:Long){
        if(working || loading || loggedOut || !active)return
        val owner=viewer?:return
        if(action=="publish" && !publishing)return
        working=true;failure=""
        val text=body
        val client=key
        scope.launch {
            try{
                if(action=="block"){
                    api.block(owner,id)
                    rows=emptyList();next=0;parent=null;before=0
                    context.hint("已屏蔽这位骑友")
                    if(isThread && id==parentId)nav.back() else refresh()
                    return@launch
                }
                api.send(action,id,body=text,clientId=client,owner=owner)
                if(action=="publish"){
                    writing=false;body="";key=UUID.randomUUID().toString()
                    context.hint("评论已发送")
                }
                if(action=="report")context.hint("已举报并隐藏")
                if(action=="like" || action=="unlike"){
                    val liked=action=="like"
                    fun update(item:ClubItem)=if(item.id!=id || item.liked==liked)item else item.copy(
                        liked=liked,likes=(item.likes+if(liked)1 else -1).coerceAtLeast(0))
                    rows=rows.map{update(it)}
                    parent=parent?.let{update(it)}
                }else if(isThread && id==parentId && (action=="remove" || action=="report")){
                    nav.back()
                }else{
                    if(action=="remove" || action=="report")rows=rows.filterNot{it.id==id}
                    refresh()
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){explain(e)}
            finally{working=false}
        }
    }
    var resumed by remember{mutableStateOf(false)}
    LifecycleResumeEffect(Unit){
        resumed=true;before=0
        onPauseOrDispose{resumed=false}
    }
    // Retain cards for the outgoing animation only. A hidden tab neither
    // requests fresh data nor keeps a previous user's feed mounted.
    LaunchedEffect(active){
        if(!active){
            delay(300)
            rows=emptyList();parent=null;loggedOut=false;loading=true;failure=""
            before=0;next=0;pending=null;writing=false;body=""
        }else{
            loggedOut=false
            before=0
        }
    }
    var listedTopic by rememberSaveable{mutableStateOf(topic)}
    LaunchedEffect(topic){
        if(topic!=listedTopic){
            listedTopic=topic
            before=0;next=0;rows=emptyList()
            scroll.requestScrollToItem(0)
            guestScroll.requestScrollToItem(0)
        }
    }
    LaunchedEffect(active,resumed,revision,loggedOut,topic){
        if(!active || !resumed || loggedOut || (embedded && BuildConfig.DEVICE_LAB))return@LaunchedEffect
        loading=true;failure=""
        try{
            val account=api.signedInAccount()?.id?:throw ClubError(401)
            if(viewer!=account){
                rows=emptyList();parent=null;pending=null;writing=false;body=""
                before=0;next=0;viewer=account
            }
            val page=api.fetch(parentId,before,topic,account)
            parent=page.parent
            rows=if(before==0L)page.items else (rows+page.items).distinctBy{it.id}
            next=page.before
            if(before==0L && revision>0)scroll.scrollToItem(0)
        }catch(e:CancellationException){throw e}
        catch(e:Exception){explain(e)}
        finally{loading=false}
    }
    androidx.activity.compose.BackHandler(enabled=active && working){}
    val bottom=if(embedded)LocalDockSpace.current else 16.dp
    Column(Modifier.fillMaxSize().then(if(embedded)Modifier else Modifier.navigationBarsPadding())){
        if(!embedded)Bar(if(isThread)"评论" else "骑友圈",{if(!working)nav.back()}){
            if(!loggedOut){
                Label("刷新",14,Body,true,Modifier.touch{if(!working && !loading)refresh()}.padding(12.dp))
                if(!isThread || parent!=null)RoundIcon(Ic.Edit,if(isThread)"写评论" else "发布图文动态",tint=Accent){
                    if(!working && !loading)write()
                }
            }
        }
        if(loggedOut && !embedded)ClubSignIn{loggedOut=false;refresh()}
        else LazyColumn(Modifier.fillMaxSize(),state=if(loggedOut)guestScroll else scroll,
            contentPadding=PaddingValues(start=16.dp,end=16.dp,top=8.dp,bottom=bottom),
            verticalArrangement=Arrangement.spacedBy(13.dp)){
            if(embedded && BuildConfig.DEVICE_LAB){
                // The invite server doesn't expose the social API, even after login.
                exampleCards(topic,chooseTopic,null)
                return@LazyColumn
            }
            if(embedded && loggedOut){
                exampleCards(topic,chooseTopic){AccountEntry{loggedOut=false;refresh()}}
                return@LazyColumn
            }
            if(!embedded && !isThread)item{Label("最新动态",14,Body,true)}
            if(!isThread && !loading && failure.isEmpty() && embedded)item{
                Row(Modifier.fillMaxWidth(),verticalAlignment=V){
                    Label(if(rows.isEmpty())"还没有骑友发布，以下为示例" else "最新发布",13,Muted,mod=Modifier.weight(1f),lines=2)
                    Label("刷新",14,Body,true,Modifier.touch{if(!working)refresh()}.padding(10.dp,9.dp))
                }
            }
            if(failure.isNotEmpty())item{
                TextBlock(failure,Sunny,14)
                Gap(8);Action("重新加载",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){refresh()}
            }
            parent?.let{root->item(key="parent"){
                ClubCard(root,api,root=true,like={submit(if(root.liked)"unlike" else "like",root.id)},
                    open={if(!working && !loading)write()},more={if(!working && !loading)pending=root})
            }}
            if(embedded && rows.isEmpty() && !loading && failure.isEmpty()){
                exampleCards(topic,chooseTopic,null)
            }else if(rows.isEmpty() && !loading && failure.isEmpty())item{
                Empty(Ic.Comment,if(isThread)"还没有评论" else "还没有动态",
                    if(isThread)"写下你的看法。" else "分享今天的路况，或约一次周末骑行。",
                    if(isThread)"写评论" else "写动态"){write()}
            }
            items(rows,key={it.id}){item->
                ClubCard(item,api,reply=isThread,filter=if(embedded)chooseTopic else null,like={submit(if(item.liked)"unlike" else "like",item.id)},
                    open={if(!working)nav.open("club/"+item.id)},more={if(!working && !loading)pending=item})
            }
            if(loading)item{ClubLoading()}
            else if(next!=0L && failure.isEmpty())item{Action("加载更多",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){
                if(!working){before=next;revision++}
            }}
        }
    }
    pending?.let{item->
        when{
            item.mine->Confirm("删除这条内容？","删除后所有设备都将移除这条内容和相关评论。","删除",{pending=null}){
                pending=null;submit("remove",item.id)
            }
            choice=="report"->Confirm("举报并隐藏？","这条内容将从你的列表隐藏，举报会提交给管理员。","举报",{pending=null}){
                pending=null;submit("report",item.id)
            }
            choice=="block"->Confirm("屏蔽这位骑友？",
                "你和「"+item.name+"」将无法在骑友圈看到彼此的动态、评论和主页。可在「账号与隐私」解除屏蔽。",
                "屏蔽",{pending=null}){
                pending=null;submit("block",item.id)
            }
            else->Sheet("更多操作",{pending=null}){
                Column(Modifier.fillMaxWidth().padding(horizontal=18.dp)){
                    Action("举报并隐藏",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){choice="report"}
                    Gap(8)
                    Action("屏蔽这位骑友",Modifier.fillMaxWidth(),bg=Soft,tint=Alert){choice="block"}
                }
            }
        }
    }
    if(writing && isThread)Sheet("写评论",{if(!working)writing=false}){
        Column(Modifier.fillMaxWidth().padding(18.dp,8.dp)){
            Field(body,"写下你的评论",multi=true){
                if(!working && it.codePointCount(0,it.length)<=600){
                    body=it;key=UUID.randomUUID().toString()
                }
            }
            Gap(10)
            TextBlock("所有登录骑友可见。请勿透露手机号或住址。",Muted,13)
            Gap(14)
            Action(if(working)"正在发送…" else if(!publishing)"评论暂时关闭" else "发送评论",Modifier.fillMaxWidth(),
                enabled=publishing && !working && !loading && validClubText(body)){submit("publish",parentId)}
        }
    }
}

@Composable
private fun ClubLoading(){
    Box(Modifier.fillMaxWidth().padding(18.dp),contentAlignment=Alignment.Center){
        CircularProgressIndicator(Modifier.size(24.dp),color=Accent,strokeWidth=2.dp)
    }
}

@Composable
private fun ClubCard(item:ClubItem,api:ClubApi,root:Boolean=false,reply:Boolean=false,filter:((String)->Unit)?=null,like:()->Unit,open:()->Unit,more:()->Unit){
    Column(Modifier.fillMaxWidth().panel(20,if(root)Moss else Near)
        .padding(start=16.dp,end=16.dp,top=14.dp,bottom=4.dp)){
        Row(verticalAlignment=V){
            RiderByline(item.id,item.name,item.avatar,item.mine,Modifier.weight(1f))
            Label(ago(item.at),12,Muted)
        }
        val content=Modifier.fillMaxWidth().then(if(reply || root)Modifier else
            Modifier.touch("打开动态",action=open)).padding(vertical=11.dp)
        if(root || reply)TextBlock(item.text,Paper,16,content)
        else Label(item.text,16,Paper,mod=content,lines=6)
        if(item.photos>0 && !reply)ClubPostPhoto(item.id,root,api,open,item.photos)
        if(!reply && (item.area.isNotBlank() || item.topic.isNotBlank())){
            Row(verticalAlignment=V,modifier=Modifier.padding(bottom=10.dp)){
                if(item.topic.isNotBlank()){
                    FeedTopic(item.topic,filter)
                    Gap(10)
                }
                if(item.area.isNotBlank()){
                    Glyph(Ic.Pin,15,Muted);Gap(4)
                    Label(clubAreaLabel(item.area),12,Muted,mod=Modifier.weight(1f),lines=2)
                }
            }
        }
        RuleLine()
        Row(Modifier.fillMaxWidth(),verticalAlignment=V){
            Row(Modifier.heightIn(min=46.dp).touch(if(item.liked)"取消点赞" else "点赞",action=like)
                .padding(end=20.dp),verticalAlignment=V){
                Glyph(Ic.Heart,20,if(item.liked)Alert else Body,item.liked,mod=Modifier.reactionPulse(item.liked))
                Gap(5);Label(item.likes.toString(),13,Body)
            }
            if(!reply)Row(Modifier.heightIn(min=46.dp).touch(if(root)"写评论" else "查看评论",action=open),verticalAlignment=V){
                Glyph(Ic.Comment,19,Body);Gap(5);Label(if(root)"写评论" else item.replies.toString(),13,Body)
            }
            Spacer(Modifier.weight(1f))
            Label(if(item.mine)"删除" else "更多",13,Muted,mod=Modifier.touch(action=more).padding(10.dp,13.dp))
        }
    }
}

@Composable
internal fun ClubInbox(){
    val nav=LocalNav.current
    val context=LocalContext.current
    val api=remember{ClubApi(context)}
    var rows by remember{mutableStateOf(emptyList<ClubNotice>())}
    var before by remember{mutableLongStateOf(0)}
    var next by remember{mutableLongStateOf(0)}
    var revision by remember{mutableIntStateOf(0)}
    var loading by remember{mutableStateOf(true)}
    var loggedOut by remember{mutableStateOf(false)}
    var failure by remember{mutableStateOf("")}
    val scroll=rememberLazyListState()
    fun refresh(){before=0;revision++}
    var resumed by remember{mutableStateOf(false)}
    LifecycleResumeEffect(Unit){
        resumed=true;before=0
        onPauseOrDispose{resumed=false}
    }
    LaunchedEffect(resumed,revision){
        if(!resumed)return@LaunchedEffect
        loading=true;failure=""
        try{
            val page=api.inbox(before)
            loggedOut=false
            rows=mergeClubInbox(rows,page.first,before)
            next=page.second
            if(before==0L && revision>0)scroll.scrollToItem(0)
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            if((e as? ClubError)?.status==401){
                loggedOut=true;rows=emptyList();next=0
            }else failure=if((e as? ClubError)?.status==429)"操作过于频繁，请稍后再试" else "暂时无法加载消息，请检查网络"
        }finally{loading=false}
    }
    Column(Modifier.fillMaxSize().navigationBarsPadding()){
        Bar("消息",nav::back){
            if(!loggedOut)Label("刷新",14,Accent,true,Modifier.touch{if(!loading)refresh()}.padding(12.dp))
        }
        if(loggedOut)ClubSignIn(inbox=true){loggedOut=false;refresh()}
        else LazyColumn(Modifier.fillMaxSize(),state=scroll,contentPadding=PaddingValues(16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            if(rows.isEmpty() && !loading && failure.isEmpty())item{
                Empty(Ic.Bell,"还没有互动","收到的评论和点赞会显示在这里。","去骑友圈"){
                    nav.browse.selectFeed(1);nav.root(Tab.Feed)
                }
            }
            items(rows,key={it.id}){notice->
                Column(Modifier.fillMaxWidth().panel(19).touch("查看原动态"){nav.open("club/"+notice.thread)}.padding(16.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=V){
                        Glyph(if(notice.replies>0)Ic.Comment else Ic.Heart,18,Accent)
                        Gap(8);Label(notice.summary,14,Accent,true,Modifier.weight(1f))
                        Glyph(Ic.Arrow,16,Muted)
                    }
                    if(notice.latestAt!=null){
                        Gap(12)
                        Row(verticalAlignment=V){
                            Label(notice.latestName.orEmpty(),14,Paper,true,Modifier.weight(1f))
                            Label(ago(notice.latestAt),12,Muted)
                        }
                        Gap(4);Label(notice.latestText.orEmpty(),15,Body,lines=3)
                    }
                    Gap(12)
                    Label((if(notice.thread==notice.id)"我的动态  " else "我的评论  ")+notice.text,
                        13,Muted,mod=Modifier.fillMaxWidth().panel(11,Soft).padding(11.dp),lines=2)
                }
            }
            if(failure.isNotEmpty())item{
                TextBlock(failure,Sunny,14)
                Gap(8);Action("重试",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){revision++}
            }
            if(loading)item{ClubLoading()} else if(next!=0L && failure.isEmpty())item{
                Action("加载更多",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){before=next;revision++}
            }
        }
    }
}
