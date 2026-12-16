package cn.ridge.mtb

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.*

@Composable
private fun RiderAvatar(image:Bitmap?,size:Int,mod:Modifier=Modifier){
    Box(mod.size(size.dp).clip(CircleShape).background(Moss),contentAlignment=Alignment.Center){
        if(image==null)Glyph(Ic.Me,size/2,Accent)
        else Image(image.asImageBitmap(),"头像",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
    }
}

// The feed already includes small previews. A second request per row would
// stall scrolling and consume the profile quota before a rider opened a page.
@Composable
internal fun RiderByline(id:Long,name:String,avatar:String,mine:Boolean,mod:Modifier=Modifier){
    val nav=LocalNav.current
    var image by remember(avatar){mutableStateOf<Bitmap?>(null)}
    LaunchedEffect(avatar){
        if(avatar.isNotEmpty())image=withContext(Dispatchers.Default){
            runCatching{riderImage(avatar,RiderImage.Thumb)}.getOrNull()
        }
    }
    Row(mod.heightIn(min=46.dp).touch("查看${name}的主页"){nav.open("profile/${if(mine)0L else id}")},
        verticalAlignment=V){
        RiderAvatar(image,36)
        Gap(9)
        Label(name,15,Paper,true,Modifier.weight(1f,fill=false))
        if(mine){Gap(6);Label("我",12,Accent,true)}
    }
}

@Composable
internal fun RiderIdentity(active:Boolean){
    val nav=LocalNav.current
    if (BuildConfig.DEVICE_LAB) {
        Row(Modifier.fillMaxWidth().padding(vertical=12.dp),verticalAlignment=V) {
            Box(Modifier.size(44.dp).panel(22,Moss),contentAlignment=Alignment.Center){
                Glyph(Ic.Peak,26,Accent,stroke=2.2f)
            }
            Gap(11)
            Column(Modifier.weight(1f)) {
                Label("联网内测",18,bold=true)
                Gap(2)
                Label("新加坡隔离环境 · 仅模拟数据",12,Muted,lines=2)
            }
            Gap(6)
            AccountEntry()
        }
        return
    }
    val api=remember{RiderProfileApi(nav.app)}
    var revision by remember{mutableIntStateOf(0)}
    var user by remember{mutableStateOf<RiderDetails?>(null)}
    var guest by remember{mutableStateOf(false)}
    var resumed by remember{mutableStateOf(false)}
    LifecycleResumeEffect(Unit){
        resumed=true
        onPauseOrDispose{resumed=false}
    }
    LaunchedEffect(active,resumed,revision){
        if(!active || !resumed){
            delay(330)
            user=null;guest=false
            return@LaunchedEffect
        }
        try{
            user=api.fetch("summary")
            guest=false
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            guest=(e as? RiderError)?.status==401
            user=null
        }
    }
    Row(Modifier.fillMaxWidth(),verticalAlignment=V){
        Row(Modifier.weight(1f).touch("打开个人主页"){nav.open("profile/0")}.padding(vertical=10.dp),verticalAlignment=V){
            RiderAvatar(user?.avatar,54)
            Gap(12)
            Column(Modifier.weight(1f)){
                Label(user?.name?:if(guest)"未登录" else "个人主页",19,bold=true)
                Gap(3)
                Label(user?.bio?.takeIf{it.isNotEmpty()}?:if(guest)"登录后设置个人资料" else "查看我的主页",13,Muted,lines=2)
            }
        }
        Gap(8)
        AccountEntry(onSignedOut={user=null;guest=true;revision++},onSignedIn={user=null;guest=false;revision++})
    }
}

@Composable
private fun RiderLoading(){
    Box(Modifier.fillMaxWidth().padding(36.dp),contentAlignment=Alignment.Center){
        CircularProgressIndicator(Modifier.size(24.dp),strokeWidth=2.dp,color=Accent)
    }
}

private fun profileFailure(status:Int)=when(status){
    400->"请检查昵称、签名和照片，再试一次。"
    401->"请重新登录后再试。"
    404->"这条动态或评论已不可见。"
    409->"另一台设备已更新资料。重新载入后可以继续编辑。"
    413->"照片太大，请换一张。"
    429->"操作过于频繁，请稍后再试。"
    else->"暂时无法同步，请检查网络后重试。"
}

@Composable
private fun RiderUnavailable(status:Int,edit:Boolean,retry:()->Unit){
    val nav=LocalNav.current
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp)){
        if(status==401){
            Column(Modifier.fillMaxWidth().panel(22),horizontalAlignment=H){
                Thumb(R.drawable.woods,Modifier.fillMaxWidth().height(154.dp))
                Gap(22)
                Label(if(edit)"登录后编辑个人资料" else "登录后查看骑友主页",19,bold=true)
                Gap(8)
                TextBlock(if(edit)"头像、封面和签名会显示在你的主页上。" else "在主页查看骑友的资料和已发布动态。",Muted,14,Modifier.padding(horizontal=20.dp))
                Gap(12)
                AccountEntry(retry)
                Gap(18)
            }
        }else if(status==404){
            Empty(Ic.Me,"无法打开主页",profileFailure(status),"返回",nav::back)
        }else{
            Empty(Ic.Me,"暂时无法加载资料",profileFailure(status),"重试",retry)
        }
    }
}

@Composable
private fun RiderCover(image:Bitmap?,mod:Modifier=Modifier){
    Box(mod.fillMaxWidth().aspectRatio(2f).panel(20,Soft)){
        Crossfade(image,animationSpec=tween(190),label="主页封面"){bitmap->
            if(bitmap==null)Thumb(R.drawable.woods,Modifier.fillMaxSize(),"默认封面")
            else Image(bitmap.asImageBitmap(),"主页封面",Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        }
    }
}

@Composable
internal fun RiderPage(message:Long){
    val nav=LocalNav.current
    val api=remember{RiderProfileApi(nav.app)}
    var user by remember(message){mutableStateOf<RiderDetails?>(null)}
    var posts by remember(message){mutableStateOf(emptyList<RiderPost>())}
    var next by remember(message){mutableLongStateOf(0)}
    var before by remember(message){mutableLongStateOf(0)}
    var revision by remember(message){mutableIntStateOf(0)}
    var failure by remember(message){mutableIntStateOf(0)}
    var loading by remember(message){mutableStateOf(true)}
    fun refresh(){before=0;revision++}
    LaunchedEffect(message,revision){
        loading=true;failure=0
        try{
            val result=api.fetch(message=message,before=before,viewer=user?.viewer)
            if(before==0L){
                user=result
                posts=result.posts
            }else{
                posts=(posts+result.posts).distinctBy{it.id}
            }
            next=result.before
        }catch(e:CancellationException){throw e}
        catch(e:Exception){
            failure=(e as? RiderError)?.status?:503
            if(failure==401 || failure==404){user=null;posts=emptyList();next=0}
        }finally{loading=false}
    }
    val data=user
    Column(Modifier.fillMaxSize().navigationBarsPadding()){
        Bar(if(message==0L || data?.mine==true)"我的主页" else "骑友主页",nav::back){
            if(data?.mine==true)RoundIcon(Ic.Edit,"编辑个人资料"){nav.open("editProfile")}
        }
        if(data==null){
            if(loading)RiderLoading() else RiderUnavailable(failure,false,::refresh)
        }else LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(start=16.dp,end=16.dp,bottom=20.dp)){
            item("cover"){
                Box(Modifier.fillMaxWidth()){
                    RiderCover(data.cover,Modifier.padding(bottom=38.dp))
                    RiderAvatar(data.avatar,83,Modifier.align(Alignment.BottomStart).padding(start=14.dp)
                        .background(Base,CircleShape).padding(4.dp))
                }
                Column(Modifier.padding(8.dp,12.dp)){
                    Label(data.name,24,Paper,true,lines=3)
                    if(data.bio.isNotEmpty()){
                        Gap(5);TextBlock(data.bio,Body,15)
                    }else if(data.mine){
                        Label("添加个性签名",14,Accent,true,Modifier.touch{nav.open("editProfile")}.padding(vertical=10.dp))
                    }
                }
                Row(Modifier.fillMaxWidth().padding(start=8.dp),verticalAlignment=V){
                    Label("已发布的动态",17,Paper,true,Modifier.weight(1f))
                    Label("刷新",14,Accent,true,Modifier.touch{if(!loading)refresh()}.padding(12.dp))
                }
            }
            items(posts,key={it.id}){post->
                Column(Modifier.fillMaxWidth().panel(17).touch("查看完整动态"){nav.open("club/${post.id}")}.padding(16.dp)){
                    Row(verticalAlignment=V){
                        Label(ago(post.at),13,Muted,mod=Modifier.weight(1f))
                        if(post.photo){Glyph(Ic.Camera,17,Muted);Gap(8)}
                        Glyph(Ic.Arrow,15,Muted)
                    }
                    Gap(7)
                    Label(post.text,15,Paper,lines=4)
                }
                Gap(10)
            }
            when {
                loading->item{RiderLoading()}
                failure!=0->item{
                    TextBlock(profileFailure(failure),Sunny)
                    Gap(10)
                    Action("重试",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){revision++}
                }
                posts.isEmpty()->item{
                    Empty(Ic.Comment,"还没有动态",if(data.mine)"发布后，登录骑友可以在这里看到你的动态。" else "这位骑友还没有发布动态。")
                }
                next>0L->item{
                    Action("加载更多",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){before=next;revision++}
                }
            }
        }
    }
}

@Composable
internal fun RiderEditor(){
    val nav=LocalNav.current
    val api=remember{RiderProfileApi(nav.app)}
    var user by remember{mutableStateOf<RiderDetails?>(null)}
    var revision by remember{mutableIntStateOf(0)}
    var failure by remember{mutableIntStateOf(0)}
    LaunchedEffect(revision){
        failure=0
        try{user=api.fetch("edit")}
        catch(e:CancellationException){throw e}
        catch(e:Exception){failure=(e as? RiderError)?.status?:503}
    }
    val data=user
    if(data==null){
        Column(Modifier.fillMaxSize().navigationBarsPadding()){
            Bar("编辑个人资料",nav::back)
            if(failure==0)RiderLoading() else RiderUnavailable(failure,true){revision++}
        }
    }else RiderEditorContent(data,api){user=null;revision++}
}

// Picker results and unpublished photos must survive rotation without being
// put into the activity state bundle, a file or a different account's editor.
internal class RiderEditState:ViewModel(){
    private var draft:RiderEditDraft?=null
    fun forProfile(data:RiderDetails):RiderEditDraft =
        draft?.takeIf{it.viewer==data.viewer && it.revision==data.revision}
            ?: RiderEditDraft(data).also{draft=it}
    fun clearDraft(){draft=null}
}

internal class RiderEditDraft(data:RiderDetails){
    val viewer=data.viewer
    val revision=data.revision
    val name=mutableStateOf(data.name)
    val bio=mutableStateOf(data.bio)
    val avatar=mutableStateOf<RiderUpload?>(null)
    val cover=mutableStateOf<RiderUpload?>(null)
    val clearAvatar=mutableStateOf(false)
    val clearCover=mutableStateOf(false)
}

@Composable
private fun RiderEditorContent(data:RiderDetails,api:RiderProfileApi,reload:()->Unit){
    val nav=LocalNav.current
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val holder=remember(ctx){
        (ctx as? ComponentActivity)?.let{ViewModelProvider(it)[RiderEditState::class.java]}?:RiderEditState()
    }
    val draft=remember(holder,data){holder.forProfile(data)}
    DisposableEffect(holder){
        onDispose{if(nav.top!="editProfile")holder.clearDraft()}
    }
    var name by draft.name
    var bio by draft.bio
    var avatar by draft.avatar
    var cover by draft.cover
    var clearAvatar by draft.clearAvatar
    var clearCover by draft.clearCover
    var saving by remember{mutableStateOf(false)}
    var preparing by remember{mutableStateOf(false)}
    var status by remember{mutableIntStateOf(0)}
    var discard by remember{mutableStateOf(false)}
    var replace by remember{mutableStateOf(false)}
    val avatarImage=if(clearAvatar)null else avatar?.bitmap?:data.avatar
    val coverImage=if(clearCover)null else cover?.bitmap?:data.cover
    val changed=name.trim()!=data.name || bio.trim()!=data.bio || avatar!=null || cover!=null || clearAvatar || clearCover
    val busy=saving || preparing
    fun leave(){
        if(!busy){
            if(changed)discard=true else nav.back()
        }
    }
    BackHandler(enabled=changed || busy){leave()}
    fun choose(uri:android.net.Uri?,kind:RiderImage){
        if(uri==null || busy)return
        preparing=true
        scope.launch{
            try{
                val image=prepareRiderPhoto(ctx,uri,kind)
                if(kind==RiderImage.Avatar){avatar=image;clearAvatar=false}
                else {cover=image;clearCover=false}
                status=0
            }catch(e:CancellationException){throw e}
            catch(_:Exception){ctx.hint("无法添加这张照片，请换一张")}
            finally{preparing=false}
        }
    }
    val pickAvatar=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){choose(it,RiderImage.Avatar)}
    val pickCover=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){choose(it,RiderImage.Cover)}
    fun pick(isAvatar:Boolean){
        if(!busy)runCatching{(if(isAvatar)pickAvatar else pickCover).launch("image/*")}.onFailure{ctx.hint("无法打开相册")}
    }
    fun save(){
        if(!changed || busy)return
        saving=true;status=0
        scope.launch{
            try{
                api.save(data,name,bio,avatar,cover,clearAvatar,clearCover)
                ctx.hint("个人资料已保存")
                holder.clearDraft()
                if(nav.top=="editProfile")nav.back()
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                status=(e as? RiderError)?.status?:503
                ctx.hint(profileFailure(status))
            }finally{saving=false}
        }
    }
    Column(Modifier.fillMaxSize().navigationBarsPadding()){
        Bar("编辑个人资料",::leave)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal=17.dp)){
            Box(Modifier.fillMaxWidth()){
                RiderCover(coverImage,Modifier.padding(bottom=40.dp).touch("更换主页封面"){pick(false)})
                Row(Modifier.align(Alignment.TopEnd).padding(12.dp).heightIn(min=44.dp)
                    .panel(22,Night.copy(.65f)).touch{pick(false)}.padding(horizontal=14.dp),verticalAlignment=V){
                    Glyph(Ic.Camera,18,Snow);Gap(6);Label("更换封面",13,Snow,true)
                }
                Row(Modifier.align(Alignment.BottomStart).padding(start=12.dp),verticalAlignment=Alignment.Bottom){
                    RiderAvatar(avatarImage,86,Modifier.background(Base,CircleShape).padding(4.dp).touch("更换头像"){pick(true)})
                    Label("更换头像",14,Accent,true,Modifier.touch{pick(true)}.padding(12.dp))
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                if(avatarImage!=null)Label("移除头像",13,Muted,true,Modifier.touch{
                    if(!busy){avatar=null;clearAvatar=data.avatar!=null}
                }.padding(10.dp,14.dp))
                if(coverImage!=null)Label("恢复默认封面",13,Muted,true,Modifier.touch{
                    if(!busy){cover=null;clearCover=data.cover!=null}
                }.padding(10.dp,14.dp))
            }
            Gap(14)
            EntryLabel("昵称",name,RIDER_NAME_LENGTH)
            Field(name,"请输入昵称"){if(!busy && validRiderText(it,RIDER_NAME_LENGTH))name=it}
            Gap(18)
            EntryLabel("个性签名",bio,RIDER_BIO_LENGTH)
            Field(bio,"写一句自我介绍",multi=true){
                val single=it.replace('\n',' ')
                if(!busy && validRiderText(single,RIDER_BIO_LENGTH))bio=single
            }
            Gap(14)
            TextBlock("保存后，登录骑友可查看以上资料。照片会移除拍摄信息，请留意画面中的隐私。资料保存在${serviceRegion}。",Muted,13)
            if(status!=0){
                Gap(12);TextBlock(profileFailure(status),Sunny,14)
                if(status==401 || status==409){
                    Label("重新载入",14,Accent,true,Modifier.touch{if(!busy)replace=true}.padding(vertical=12.dp))
                }
            }
            Gap(16)
        }
        Action(when{saving->"正在保存…";preparing->"正在处理照片…";else->"保存资料"},
            Modifier.fillMaxWidth().padding(17.dp,10.dp),enabled=changed && !busy && validRiderName(name),
            action=::save)
    }
    if(discard)Confirm("放弃修改？","未保存的昵称、签名和照片会丢失。","放弃",{discard=false}){discard=false;holder.clearDraft();nav.back()}
    if(replace)Confirm("重新载入资料？","当前修改会被账号里的最新资料替换。","重新载入",{replace=false}){
        replace=false;holder.clearDraft();reload()
    }
}

@Composable
private fun EntryLabel(title:String,text:String,limit:Int){
    Row(Modifier.fillMaxWidth().padding(horizontal=3.dp,vertical=7.dp),verticalAlignment=V){
        Label(title,15,Paper,true,Modifier.weight(1f))
        Label("${text.riderLength()} / $limit",12,Muted)
    }
}
