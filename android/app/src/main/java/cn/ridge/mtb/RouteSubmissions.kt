package cn.ridge.mtb

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import kotlin.math.*

internal val routeTypes=mapOf("road" to "公路","greenway" to "绿道","mountain" to "山地","tour" to "长途")
private val stages=mapOf("pending" to "审核中","published" to "已发布","returned" to "已退回","withdrawn" to "已撤回")

// Only one continuous public section. Never join two edges across a pause or a privacy circle.
internal fun croppedRoute(raw:List<Fix>,radius:Int):List<Fix>{
    if(raw.size<2 || radius<200)return emptyList()
    val ends=listOf(raw.first(),raw.last())
    fun visible(a:Fix,b:Fix):Boolean {
        val d=geoDistance(a,b)
        if(d>1000)return false
        return ends.all{center->
            val x=geoDistance(a,center)
            val y=geoDistance(b,center)
            if(min(x,y)<radius+1)false
            else if(d<1 || abs(x*x-y*y)>=d*d)true
            else x*x-((x*x+d*d-y*y)/(2*d)).pow(2)>=(radius+1.0).pow(2)
        }
    }
    var best:List<Fix> = emptyList()
    var longest=0.0
    var start=0
    var length=0.0
    for(i in 1..raw.lastIndex){
        val p=raw[i]
        if(p.startSegment || !visible(raw[i-1],p)){start=i;length=0.0;continue}
        length+=geoDistance(raw[i-1],p)
        if(length>longest){best=raw.subList(start,i+1);longest=length}
    }
    if(longest !in 11.0..300000.0)return emptyList()
    val count=min(5000,best.size)
    val result=List(count){i->
        val p=best[i*best.lastIndex/(count-1)]
        Fix((p.lat*1e6).roundToInt()/1e6,(p.lon*1e6).roundToInt()/1e6,null,0f,0,0,startSegment=i==0)
    }
    return result.takeIf{it.zipWithNext().all{(a,b)->visible(a,b)}}?:emptyList()
}

private data class Review(val id:String,val name:String,val stage:String,val reason:String)

@Composable
internal fun RouteSubmissions(localId:Long?){
    val nav=LocalNav.current
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val api=remember{ClubApi(ctx)}
    var owner by remember{mutableStateOf<UUID?>(null)}
    var revision by remember{mutableIntStateOf(0)}
    var loading by remember{mutableStateOf(true)}
    var sending by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var rows by remember{mutableStateOf(emptyList<Review>())}
    var more by remember{mutableStateOf(false)}
    var before by remember{mutableLongStateOf(0)}
    var radius by rememberSaveable{mutableIntStateOf(300)}
    var name by rememberSaveable{mutableStateOf("")}
    var city by rememberSaveable{mutableStateOf("")}
    var category by rememberSaveable{mutableStateOf("road")}
    var level by rememberSaveable{mutableIntStateOf(2)}
    var confirming by remember{mutableStateOf(false)}
    var cancel by remember{mutableStateOf<Review?>(null)}
    val enabled=currentFeatures().publishing
    val client=rememberSaveable(owner,localId,radius,name,city,category,level){UUID.randomUUID().toString()}
    val path by produceState<List<Fix>?>(null,localId,radius){
        value=null
        if(localId!=null)value=withContext(Dispatchers.IO){croppedRoute(nav.tracker.db.route(localId).orEmpty(),radius)}
    }
    LaunchedEffect(revision,before){
        loading=true;error=""
        try{
            val user=api.signedInAccount()?.id
            if(owner!=user){rows=emptyList();more=false;owner=user;before=0}
            if(localId==null && user!=null){
                val data=api.routes(user,JSONObject().put("action","list").put("before",before)).getJSONArray("items")
                val page=List(data.length()){i->data.getJSONObject(i).let{
                    Review(it.getString("id"),it.getString("name"),it.getString("stage"),it.getString("reason"))
                }}
                rows=if(before==0L)page else rows+page
                more=page.size==50
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error="无法读取投稿。请检查网络与登录状态后刷新。"}
        finally{loading=false}
    }
    fun send(remove:Review?){
        val user=owner?:return
        if(sending)return
        val copy=path.orEmpty()
        val body=JSONObject().put("confirmed",true)
        if(remove!=null)body.put("action","withdraw").put("id",remove.id)
        else body.put("action","submit").put("name",name.trim()).put("city",city.trim()).put("clientId",client)
            .put("category",category).put("difficulty",level)
        sending=true;error=""
        scope.launch{
            try{
                if(remove==null)body.put("points",withContext(Dispatchers.Default){
                    JSONArray(copy.map{listOf((it.lat*1e6).roundToInt(),(it.lon*1e6).roundToInt())})
                })
                check(api.routes(user,body).getLong("id")>0)
                if(remove!=null){ctx.hint("已撤回");before=0;revision++}
                else{ctx.hint("已提交审核");nav.back();nav.open("submit")}
            }catch(e:CancellationException){throw e}
            catch(e:Exception){
                error=when((e as? ClubError)?.status){
                    401->"请重新登录后重试。"
                    422->"请核对公开范围、路线长度和名称。"
                    429->"待审核的路线已达上限，请稍后再试。"
                    else->"结果未确认，请在我的投稿中核对后重试。"
                }
            }finally{sending=false}
        }
    }
    Column(Modifier.fillMaxSize().navigationBarsPadding().imePadding()){
        Bar(if(localId==null)"我的投稿" else "公开路线投稿",nav::back){
            if(localId==null && !loading && !sending)Label("刷新",15,Accent,true,Modifier.touch{before=0;revision++}.padding(12.dp))
        }
        if(loading || sending)LinearProgressIndicator(Modifier.fillMaxWidth(),color=Accent)
        if(error.isNotEmpty())TextBlock(error,Sunny,14,Modifier.padding(16.dp))
        LazyColumn(contentPadding=PaddingValues(18.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
            if(localId!=null){
                item{
                    Label("公开范围预览",19,bold=true)
                    Gap(8)
                    TextBlock("隐藏原起终点周围的轨迹，只保留最长的连续路段。请检查折返位置和文字，仍可能被认出常去地点。",Body,14)
                    Gap(10)
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        for(m in listOf(300,500,1000))Chip("$m m",radius==m){if(!sending)radius=m}
                    }
                }
                val preview=path
                if(preview==null)item{TextBlock("正在裁剪…",Muted,14)}
                else if(preview.isEmpty())item{TextBlock("裁剪后没有适合公开的连续路段，请换一条路线。原路线仍只在本机。",Sunny,14)}
                else item{
                    TracePlot(preview,Modifier.fillMaxWidth().height(218.dp).panel(18),bright=Daylight)
                    Gap(8)
                    Label("公开 "+decimal(TrackGeometry(preview).meters/1000,2)+" km · 不含时间、设备和海拔",14,Body,lines=2)
                    Gap(16)
                    Field(name,"公开路线名"){if(!sending)name=it.take(60)}
                    Gap(10)
                    Field(city,"城市"){if(!sending)city=it.take(60)}
                    Gap(14)
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        routeTypes.forEach{(key,label)->Chip(label,category==key){if(!sending)category=key}}
                    }
                    Gap(12)
                    Label("难度 · 1 简单至 5 困难",14,Body)
                    Gap(6)
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        for(n in 1..5)Chip("$n",level==n){if(!sending)level=n}
                    }
                    Gap(15)
                    if(owner!=null)Action(if(enabled)"确认公开范围" else "暂时无法投稿",Modifier.fillMaxWidth(),Ic.Share,
                        enabled=enabled && !sending && !loading && name.isNotBlank() && city.isNotBlank()){confirming=true}
                }
            }else{
                item{TextBlock("从私人路线详情选择公开投稿。只有经过审核的副本才会出现在公开目录。",Body,14)}
                items(rows,key={it.id}){row->
                    Column(Modifier.fillMaxWidth().panel(18).padding(15.dp)){
                        Label(row.name,17,bold=true,lines=2)
                        TextBlock(listOfNotNull(stages[row.stage],row.reason.takeIf{it.isNotBlank()}).joinToString(" · "),Body,14)
                        if(row.stage in listOf("published","pending"))
                            RowItem(Ic.Trash,"撤回投稿",color=Alert){if(!sending)cancel=row}
                    }
                }
                if(more)item{Action("更早的投稿",enabled=!loading && !sending){before=rows.last().id.toLong()}}
            }
            if(!loading && owner==null)item{AccountEntry{revision++}}
        }
    }
    if(confirming)Confirm("同意公开这段路线？","我有权分享此路线。预览中的坐标、名称、城市、类型和难度将发往$serviceRegion，审核通过后任何人都可查看和保存。可在我的投稿撤回，已保存的副本无法收回。","同意并投稿",{confirming=false}){
        confirming=false;send(null)
    }
    cancel?.let{row->Confirm("撤回这次投稿？","将删除投稿轨迹并从公开目录移除，私人路线不变。","确认撤回",{cancel=null}){
        cancel=null;send(row)
    }}
}
