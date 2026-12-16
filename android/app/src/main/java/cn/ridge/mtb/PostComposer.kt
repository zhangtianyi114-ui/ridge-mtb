package cn.ridge.mtb

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable
private fun MediaGrid(media:List<String>,busy:Boolean,select:(Int)->Unit,remove:(Int)->Unit,add:()->Unit) {
    @Composable fun photo(i:Int,modifier:Modifier) {
        val image=media[i]
        Box(modifier.panel(15).then(if(i>0 && !busy)Modifier.touch("将第 ${i+1} 张设为封面"){select(i)} else Modifier)){
            RideImage(sampleMedia[image]?:0,"第 ${i+1} 张照片",Modifier.fillMaxSize(),file=image.localImage(),maxEdge=if(i==0)768 else 384)
            if(i==0)Label("封面",12,DarkColors.title,true,Modifier.align(Alignment.BottomStart).padding(9.dp)
                .panel(12,Night.copy(.72f)).padding(11.dp,5.dp))
            if(!busy)RoundIcon(Ic.Close,"移除第 ${i+1} 张照片",Modifier.align(Alignment.TopEnd).padding(4.dp),
                bg=Night.copy(.76f),tint=Snow,iconSize=16,size=34){remove(i)}
        }
    }
    Column {
        if(media.isNotEmpty()){
            Row(Modifier.fillMaxWidth().height(203.dp),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                photo(0,Modifier.weight(1.85f).fillMaxHeight())
                if(media.size>1)Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(7.dp)){
                    for(i in 1..minOf(2,media.lastIndex))photo(i,Modifier.fillMaxWidth().weight(1f))
                }
            }
            if(media.size>3){
                Gap(7)
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                    for(i in 3..media.lastIndex)photo(i,Modifier.size(105.dp,89.dp))
                }
            }
            Gap(8)
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=V){
            Action(if(busy)"正在添加…" else "选择照片  ${media.size}/$MAX_PHOTOS",icon=Ic.Camera,bg=Soft,tint=Paper,
                height=46,textSize=14,enabled=!busy && media.size<MAX_PHOTOS,action=add)
            Gap(11)
            if(media.size>1)Label("轻点照片更换封面",12,Muted)
        }
    }
}

@Composable
fun WritePost(rideId:Long?)=ClubCompose(null,rideId)

@Composable
internal fun ClubCompose(arg:String?,rideId:Long?=null){
    val nav=LocalNav.current
    val box=remember{ClubDraftBox(nav.store)}
    val id=arg?.takeUnless{it.isBlank() || it=="compose" || it.startsWith("topic-")}
    val ride=if(rideId==EXAMPLE_ID)exampleRide else nav.tracker.history.firstOrNull{it.id==rideId}
    var initial by remember{mutableStateOf<ClubDraft?>(null)}
    var failed by remember{mutableStateOf(false)}
    LaunchedEffect(id,nav.tracker.ready){
        if(initial!=null || (rideId!=null && !nav.tracker.ready))return@LaunchedEffect
        try{
            initial=when{
                id!=null->box.find(id,nav.store.posts().firstOrNull{it.id==id && it.mine})
                rideId!=null->ride?.asDraft()
                else->ClubDraft(topic=arg?.removePrefix("topic-")?.takeIf{it in clubTopics}.orEmpty())
            }
            failed=initial==null
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true}
    }
    val value=initial
    if(value==null){
        Column{
            Bar("写动态",nav::back)
            if(failed)Empty(Ic.Info,"内容暂时无法读取","返回查看原记录或草稿。","返回"){nav.back()}
        }
    }else ClubEditor(value,box,id!=null,ride)
}

@Composable
private fun ClubEditor(initial:ClubDraft,box:ClubDraftBox,existing:Boolean,ride:Ride?){
    val nav=LocalNav.current
    val ctx=LocalContext.current
    val db=nav.store
    val scope=rememberCoroutineScope()
    val api=remember{ClubApi(ctx)}
    val focus=LocalFocusManager.current
    val id by rememberSaveable{mutableStateOf(initial.id)}
    var key by rememberSaveable{mutableStateOf(initial.client)}
    var text by rememberSaveable{mutableStateOf(initial.text)}
    var area by rememberSaveable{mutableStateOf(initial.area)}
    var topic by rememberSaveable{mutableStateOf(initial.topic)}
    var media by rememberSaveable{mutableStateOf<List<String>>(ArrayList(initial.media))}
    var savedFiles by rememberSaveable{mutableStateOf<List<String>>(ArrayList(initial.media))}
    var edited by rememberSaveable{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var locating by remember{mutableStateOf(false)}
    var working by remember{mutableStateOf(false)}
    var uploaded by remember{mutableIntStateOf(-1)}
    var dialog by remember{mutableStateOf("")}
    var error by remember{mutableStateOf("")}
    var account by remember{mutableStateOf<Account?>(null)}
    var checkAccount by remember{mutableIntStateOf(0)}
    var checking by remember{mutableStateOf(true)}
    var draftSaved by rememberSaveable{mutableStateOf(existing)}
    val draft=ClubDraft(id,key,text,topic,area,media,legacy=initial.legacy)
    val canPublish=!BuildConfig.DEVICE_LAB && currentFeatures().publishing
    val locked=busy || working || locating
    LaunchedEffect(checkAccount){
        checking=true
        account=try{api.signedInAccount()}catch(e:CancellationException){throw e}catch(_:Exception){null}
        checking=false
    }
    fun change(body:String=text,tag:String=topic,location:String=area,files:List<String> = media){
        val next=ClubDraft(id,key,text,topic,area,media,legacy=initial.legacy).editedCopy(body,tag,location,files)
        if(key==next.client)return
        key=next.client
        text=next.text;topic=next.topic;area=next.area;media=ArrayList(next.media)
        edited=true;error=""
    }
    fun leave(){
        if(busy || working)return
        locating=false
        if(edited || (!draftSaved && draft.hasContent))dialog="leave" else nav.back()
    }
    fun addLine(value:String,label:String){
        val newText=listOf(text,value).filter{it.isNotBlank()}.joinToString("\n")
        if(newText.codePointCount(0,newText.length)>clubBodyLimit)ctx.hint("正文较长，请删减后再试")
        else {change(body=newText,tag=topic.ifBlank{label});dialog=""}
    }
    val active=nav.top.substringBefore('/') in setOf("compose","write") || nav.top=="club/new"
    BackHandler(enabled=active){leave()}
    fun storeOrSend(send:Boolean){
        if(!active || locked || !draft.hasContent)return
        val owner=account?.id
        if(send && (!canPublish || owner==null || !draft.ready))return
        working=true;dialog="";error="";uploaded=-1
        focus.clearFocus()
        scope.launch{
            var stored=false
            try{
                box.save(draft)
                stored=true;edited=false;draftSaved=true;savedFiles=ArrayList(draft.media)
                if(!send){
                    ctx.hint("已存入草稿箱")
                    nav.back()
                    return@launch
                }
                val photos=db.clubPictures(draft.media)
                val result=api.send("publish",body=draft.text,clientId=draft.client,pictures=photos,
                    topic=draft.topic,area=draft.area,owner=owner,progress={uploaded=it})
                check(result.getLong("id")>0)
                val removed=try{box.remove(draft);true}catch(c:CancellationException){throw c}catch(_:Exception){false}
                ctx.hint(if(removed)"已发布到骑友圈" else "发布成功，草稿未能移除")
                nav.root(Tab.Feed,reset=true)
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                val status=(e as? ClubError)?.status
                if(status==401)account=null
                error=if(!stored)"未能保存草稿，请检查手机存储空间。" else when(status){
                    503->if((e as? ClubError)?.featurePaused==true)"暂时无法发布动态，草稿已保留。" else "暂时无法发布，请稍后重试。草稿已保留。"
                    401->"请重新登录，草稿已保留。"
                    409->"照片数量已达上限，可减少照片后再发。草稿已保留。"
                    413->"照片过大，请减少照片后重试。草稿已保留。"
                    404->"请核对之前是否已发布，草稿已保留。"
                    400->"请检查文字和照片后重试。草稿已保留。"
                    429->"操作频繁，请稍后重试。草稿已保留。"
                    else->if(e is IllegalArgumentException || e is IllegalStateException)
                        "照片或内容无法读取，请重新选择。草稿已保留。"
                        else "发布结果未确认。草稿已保留，稍后可以重试。"
                }
                ctx.hint(error)
            }finally{working=false}
        }
    }
    val choose=rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()){uris->
        if(uris.isNotEmpty() && !locked)scope.launch{
            busy=true
            val selected=uris.distinct().take(MAX_PHOTOS-media.size)
            var failures=0
            try{
                for(uri in selected){
                    try{change(files=media+db.importDraftImage(uri))}
                    catch(e:CancellationException){throw e}
                    catch(_:Exception){failures++}
                }
                if(failures>0)ctx.hint("$failures 张照片无法读取")
                else if(uris.size>selected.size)ctx.hint("每条动态最多 $MAX_PHOTOS 张照片")
            }finally{busy=false}
        }
    }
    // No location provider is touched before the rider chooses this action.
    // Request coarse permission only. Discard the raw fix at the first grid conversion.
    val permission=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        if(ok)locating=true else ctx.hint("未取得定位权限，可不带位置发布")
    }
    if(locating && active){
        val location=rememberMapLocation()
        LaunchedEffect(location){
            val start=android.os.SystemClock.elapsedRealtime()
            while(locating){
                val now=android.os.SystemClock.elapsedRealtime()
                val region=postAreaFromFix(location.fix,now,now-start)
                if(region!=null){
                    change(location=region)
                    locating=false
                    break
                }
                if(now-start>=15000L){
                    locating=false
                    ctx.hint("暂时找不到当前位置，请检查手机定位后重试")
                    break
                }
                delay(150L)
            }
        }
    }
    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()){
        Bar("写动态",::leave){
            Label("存草稿",14,if(locked || !draft.hasContent)Muted else Body,true,
                Modifier.touch{storeOrSend(false)}.padding(10.dp,14.dp))
            if(!BuildConfig.DEVICE_LAB){
                if(checking)Label("…",14,Muted,mod=Modifier.padding(15.dp))
                else if(account==null)AccountEntry{checkAccount++}
                else Action(when{working && uploaded in 0..99->"$uploaded%";working->"处理中";error.isNotEmpty()->"重试";else->"发布"},Modifier.widthIn(min=75.dp),
                    height=42,textSize=15,enabled=canPublish && !locked && draft.ready){focus.clearFocus();dialog="send"}
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(17.dp,8.dp)){
            if(working && uploaded>=0){
                androidx.compose.material3.LinearProgressIndicator(progress={uploaded/100f},modifier=Modifier.fillMaxWidth(),color=Accent)
                Gap(8)
                TextBlock(if(uploaded==100)"已上传，正在等待发布确认" else "已上传 $uploaded% · 草稿已保存",Body,14)
                Gap(10)
            }
            if(!canPublish){
                TextBlock(if(BuildConfig.DEVICE_LAB)"联网内测仅支持保存在本机草稿箱。" else "暂时无法发布动态，你可以继续编辑并存入草稿箱。",Muted,14)
                Gap(10)
            }
            if(error.isNotEmpty()){TextBlock(error,Alert,14);Gap(10)}
            if(initial.legacy){
                TextBlock("这是旧版草稿。请确认照片与正文，原有评论、示例图片和轨迹不会发布。",Muted,13)
                Gap(12)
            }
            Field(text,"分享骑行见闻，或向附近的骑友求助",multi=true){
                if(!busy && !working && it.codePointCount(0,it.length)<=clubBodyLimit)change(body=it)
            }
            Row(Modifier.fillMaxWidth().padding(vertical=9.dp),verticalAlignment=V){
                Label("话题",14,Paper,true,Modifier.weight(1f))
                Label("${text.codePointCount(0,text.length)} / $clubBodyLimit",12,Muted)
            }
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                clubTopics.forEach{value->Chip("#$value",topic==value){
                    if(!locked)change(tag=if(topic==value)"" else value)
                }}
            }
            if(topic=="求助"){
                Gap(6)
                TextBlock("求助动态没有实时响应保证。遇到紧急情况，请先联系当地救援。",Muted,13)
            }
            Gap(13)
            MediaGrid(media,busy || working || locating,select={i->change(files=media.coverFirst(i))},
                remove={i->
                    val file=media.getOrNull(i)
                    if(file!=null){
                        change(files=media.filterIndexed{index,_->index!=i})
                        if(file !in savedFiles && file !in media)scope.launch(Dispatchers.IO){db.deleteDraftPhotos(listOf(file))}
                    }
                },add={runCatching{choose.launch("image/*")}.onFailure{ctx.hint("无法打开相册")}})
            if(ride!=null && validClubFilename(ride.photo) && ride.photo !in media){
                Label("加入这次骑行的照片",14,Accent,true,Modifier.touch{
                    if(!locked && media.size<MAX_PHOTOS)change(files=media+ride.photo)
                }.padding(vertical=14.dp))
            }
            Gap(14);RuleLine()
            Row(Modifier.fillMaxWidth().heightIn(min=55.dp),verticalAlignment=V){
                Glyph(Ic.Pin,20,if(area.isEmpty())Body else Accent);Gap(10)
                Column(Modifier.weight(1f).touch{
                    if(!locked)permission.launch(android.Manifest.permission.ACCESS_COARSE_LOCATION)
                }.padding(vertical=12.dp)){
                    Label(when{locating->"正在定位…";area!=""->clubAreaLabel(area);else->"添加当前位置"},15,Paper,true,lines=2)
                    Gap(3)
                    Label(if(area=="")"只附上大致区域，发布前可移除" else "已取整至 0.1°，轻点更新",12,Muted,lines=2)
                }
                if(locating || area!="")RoundIcon(Ic.Close,if(locating)"取消定位" else "移除位置",tint=Muted){
                    if(locating)locating=false else if(!working && !busy)change(location="")
                }
            }
            RuleLine()
            Row(Modifier.fillMaxWidth().heightIn(min=48.dp),verticalAlignment=V){
                Label("添加路线名",14,Body,true,Modifier.touch{if(!locked)dialog="route"}.padding(vertical=13.dp))
                Gap(25)
                Label("添加骑行摘要",14,Body,true,Modifier.touch{if(!locked)dialog="ride"}.padding(vertical=13.dp))
            }
            RuleLine();Gap(15)
            TextBlock(if(!canPublish)"草稿保存在这台手机上。" else if(!checking && account==null)"登录后才能发布。现在可以先存草稿。"
                else "动态对登录骑友可见。照片会移除拍摄信息，请留意画面和文字中的隐私。",Muted,13)
            if(text.isBlank() && media.isNotEmpty()){Gap(6);Label("写点文字再发布",13,Muted)}
            Gap(24)
        }
    }
    if(dialog=="route")Sheet("添加路线名",{dialog=""}){
        mappedTrails.forEach{route->
            RowItem(Ic.Trail,route.name,"${route.city} · ${route.distance} km"){
                addLine("${route.city} · ${route.name}","路况")
            }
        }
    }
    if(dialog=="ride")Sheet("添加骑行摘要",{dialog=""}){
        val rides=nav.tracker.history
        TextBlock(if(rides.isEmpty())"还没有已保存的骑行。" else "只添加可编辑的骑行数据，不附带轨迹和照片。",Muted,13,Modifier.padding(18.dp,10.dp))
        rides.forEach{record->
            RowItem(Ic.Trail,record.name()+if(record.isDemo)" · 模拟" else "","${record.fullDate()} · ${record.kmText} km"){
                addLine(record.asDraft().text,"骑行")
            }
        }
    }
    LaunchedEffect(canPublish){if(!canPublish && dialog=="send")dialog=""}
    if(canPublish && dialog=="send")Sheet("发布到骑友圈？",{dialog=""}){
        Column(Modifier.fillMaxWidth().padding(18.dp,9.dp)){
            Label("账号尾号 ${account?.lastFour.orEmpty()} · 所有登录骑友可见",14,Body,true)
            Gap(10);TextBlock(draft.text.trim(),Paper,15)
            if(draft.topic!=""){Gap(8);Tag("#${draft.topic}")}
            if(draft.media.isNotEmpty()){
                Gap(10)
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    draft.media.forEachIndexed{i,file->RideImage(0,"照片 ${i+1}",Modifier.size(82.dp).panel(12,Soft),file=file,maxEdge=260)}
                }
            }
            Gap(12);Label(if(area.isEmpty())"不附带位置" else "大致位置  ${clubAreaLabel(area)}",14,Body,true,lines=2)
            Gap(8)
            TextBlock("以上内容将存储在${serviceRegion}。不会上传骑行轨迹或照片的拍摄信息。",Muted,13)
            Gap(14)
            Action("确认发布",Modifier.fillMaxWidth()){storeOrSend(true)}
        }
    }
    if(dialog=="leave")Sheet("保留这次编辑？",{dialog=""}){
        if(draft.hasContent)RowItem(Ic.Save,"存草稿","下次可在草稿箱继续编辑"){storeOrSend(false)}
        RowItem(Ic.Trash,"放弃本次修改","保留原有草稿和骑行记录",Alert){
            val files=media-savedFiles.toSet()
            dialog="";working=true
            scope.launch{
                withContext(Dispatchers.IO){db.deleteDraftPhotos(files)}
                nav.back()
            }
        }
        RowItem(Ic.Edit,"继续编辑"){dialog=""}
    }
}
