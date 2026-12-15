package cn.ridge.mtb

import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

// A draft has its own local copy. Saving, publishing or removing a draft
// never deletes old posts, ride photos or route reports.
internal class ClubDraftBox(private val store:Store){
    private val prefs get()=store.ctx.getSharedPreferences("ridge-club-drafts",Context.MODE_PRIVATE)
    private fun decode(raw:String):ClubDraft = JSONObject(raw).run{
        val images=getJSONArray("media")
        ClubDraft(getString("id"),getString("client"),getString("text"),optString("topic"),
            optString("area"),List(images.length()){images.getString(it)},getLong("edited"),getBoolean("legacy"))
    }

    suspend fun list(legacy:List<Post>):List<ClubDraft> = withContext(Dispatchers.IO){
        val all=prefs.all
        val saved=all.mapNotNull{(key,value)->
            if(key.startsWith("draft/") && value is String)runCatching{decode(value)}.getOrNull() else null
        }
        val older=legacy.filter{it.mine && "closed/${it.id}" !in all && "draft/${it.id}" !in all}.map{it.asDraft()}
        (saved+older).sortedByDescending{it.edited}
    }
    suspend fun find(id:String,legacy:Post?):ClubDraft? = withContext(Dispatchers.IO){
        prefs.getString("draft/$id",null)?.let(::decode)?:legacy?.takeIf{it.mine}?.asDraft()
    }
    suspend fun save(row:ClubDraft)=withContext(Dispatchers.IO){
        val content=JSONObject().put("id",row.id).put("client",row.client).put("text",row.text)
            .put("area",row.area).put("topic",row.topic).put("edited",row.edited)
            .put("media",JSONArray(row.media)).put("legacy",row.legacy).toString()
        val old=prefs.getString("draft/${row.id}",null)?.let(::decode)
        check(prefs.edit().putString("draft/${row.id}",content).commit())
        store.deleteDraftPhotos(old?.media.orEmpty()-row.media.toSet())
    }
    suspend fun remove(row:ClubDraft)=withContext(Dispatchers.IO){
        val edit=prefs.edit().remove("draft/${row.id}")
        if(row.legacy)edit.putBoolean("closed/${row.id}",true)
        check(edit.commit())
        store.deleteDraftPhotos(row.media)
    }
}

@Composable
internal fun ClubDrafts(){
    val nav=LocalNav.current
    val box=remember{ClubDraftBox(nav.store)}
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var rows by remember{mutableStateOf<List<ClubDraft>?>(null)}
    var selected by remember{mutableStateOf<ClubDraft?>(null)}
    var failed by remember{mutableStateOf(false)}
    var retry by remember{mutableIntStateOf(0)}
    var archive by remember{mutableStateOf(false)}
    val originals=nav.store.posts().filter{it.mine}
    LaunchedEffect(retry,nav.top){
        if(nav.top!="drafts" && nav.top!="mine")return@LaunchedEffect
        failed=false
        try{rows=box.list(originals)}
        catch(c:CancellationException){throw c}
        catch(_:Exception){failed=true}
    }
    Column(Modifier.fillMaxSize().navigationBarsPadding()){
        Bar("草稿箱",nav::back){
            if(originals.isNotEmpty())Label("旧版原文",14,Body,true,Modifier.touch{archive=true}.padding(10.dp,12.dp))
            RoundIcon(Ic.Plus,"写动态",tint=Accent){nav.open("compose")}
        }
        LazyColumn(Modifier.fillMaxWidth().weight(1f),contentPadding=PaddingValues(16.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            item{TextBlock("草稿仅保存在这台手机上。切换账号后仍可查看，发布前请确认内容和账号。",Muted,13)}
            if(failed)item{Empty(Ic.Info,"暂时无法读取草稿","请稍后重试","重试"){retry++}}
            else if(rows==null)item{Label("正在读取…",14,Muted)}
            else if(rows?.isEmpty()==true)item{
                Empty(Ic.Edit,"没有草稿","沿途的照片、路况和想法，都可以留到骑完再发。","写动态"){nav.open("compose")}
            }
            items(rows.orEmpty(),key={it.id}){row->
                Column(Modifier.fillMaxWidth().panel(19).padding(14.dp)){
                    Row(Modifier.fillMaxWidth().touch("编辑草稿"){nav.open("compose/${row.id}")},verticalAlignment=V){
                        row.media.firstOrNull()?.let{
                            RideImage(0,"草稿照片",Modifier.size(72.dp).panel(13,Soft),file=it,maxEdge=260)
                            Gap(12)
                        }
                        Column(Modifier.weight(1f)){
                            Label(row.text.ifBlank{"未填写正文"},16,Paper,true,lines=3)
                            Gap(5)
                            Label(listOfNotNull(row.topic.takeIf{it!=""}?.let{"#$it"},
                                if(row.media.isEmpty())null else "${row.media.size} 张照片",
                                if(row.area=="")null else "含位置",
                                if(row.legacy)"旧版草稿" else ago(row.edited)).joinToString(" · "),12,Muted,lines=2)
                        }
                        Gap(8);Glyph(Ic.Arrow,16,Muted)
                    }
                    Gap(8);RuleLine()
                    Row(Modifier.fillMaxWidth(),verticalAlignment=V){
                        Label(if(row.legacy)"移出草稿箱" else "删除",13,Muted,mod=Modifier.touch{selected=row}.padding(vertical=13.dp))
                        Spacer(Modifier.weight(1f))
                        if(row.legacy)Label("查看原文",13,Body,mod=Modifier.touch{nav.post(row.id)}.padding(10.dp,13.dp))
                        Label("编辑发布",14,Accent,true,Modifier.touch{nav.open("compose/${row.id}")}.padding(6.dp,13.dp))
                    }
                }
            }
        }
    }
    if(archive)Sheet("旧版原文",{archive=false}){
        TextBlock("仅保存在这台手机上。移出草稿箱或发布后，原文仍可在这里查看。",Muted,13,Modifier.padding(18.dp,12.dp))
        originals.forEach{post->
            RowItem(Ic.Edit,post.title,"${post.visibility.title} · ${post.time}"){
                archive=false;nav.post(post.id)
            }
        }
    }
    selected?.let{draft->
        Confirm(if(draft.legacy)"移出草稿箱？" else "删除草稿？",
            if(draft.legacy)"编辑后的内容会删除。可在「旧版原文」查看原始内容。" else "草稿和附带的照片副本会删除，相册和骑行记录不受影响。",
            if(draft.legacy)"移出" else "删除",{selected=null}){
            selected=null
            scope.launch{
                try{box.remove(draft);rows=rows?.filterNot{it.id==draft.id}}
                catch(c:CancellationException){throw c}
                catch(_:Exception){ctx.hint("无法移除草稿，请重试")}
            }
        }
    }
}
