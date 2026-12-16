package cn.ridge.mtb

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.*
import androidx.compose.ui.platform.LocalContext

private val publishedFormat=DateTimeFormatter.ofPattern("yyyy.MM.dd HH:mm")

@Composable
internal fun CatalogButton(){
    val nav=LocalNav.current
    Row(Modifier.heightIn(min=44.dp).touch("查看公开内容"){
        nav.open("online/"+if(nav.tab==Tab.Routes)"TRAILS" else "POSTS")
    }.padding(horizontal=10.dp),verticalAlignment=V){
        Label("公开内容",14,Accent,true);Gap(3);Glyph(Ic.Arrow,14,Accent)
    }
}

@Composable
internal fun PublicPages(key:String){
    val nav=LocalNav.current
    if(key=="PARKS"){
        Column(Modifier.fillMaxSize().navigationBarsPadding()){
            Bar("车场路线",nav::back)
            PublicList(CatalogKind.TRAILS,parksOnly=true)
        }
        return
    }
    val kind=CatalogKind.valueOf(key.substringBefore('/'))
    val id=key.substringAfter('/',"").toLongOrNull()
    var selection by rememberSaveable{mutableStateOf(kind)}
    Column(Modifier.fillMaxSize().navigationBarsPadding()){
        Bar(if(id==null)"公开内容" else kind.label+"详情",nav::back)
        if(id==null){
            Row(Modifier.padding(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                CatalogKind.entries.forEach{k->Chip(k.label,selection==k){selection=k}}
            }
            FilterPages(selection.ordinal){page->PublicList(CatalogKind.entries[page])}
        }else PublicDetail(kind,id)
    }
}

@Composable
private fun catalogTime(rows:List<CatalogRow>):Instant {
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val state by lifecycle.currentStateFlow.collectAsState()
    var now by remember(rows,state){mutableStateOf(Instant.now())}
    // Re-evaluate on foreground return and at each authorization / condition
    // boundary, even if the user leaves a map or its weather dialog open.
    LaunchedEffect(rows,state){
        if(state!=Lifecycle.State.RESUMED)return@LaunchedEffect
        while(true){
            val next=rows.asSequence().mapNotNull{it.parkInfo}
                .flatMap{sequenceOf(it.validUntil,it.recheckAt)}.filter{it>now}.minOrNull()?:break
            delay((next.toEpochMilli()-now.toEpochMilli()).coerceIn(1L,60_000L))
            now=Instant.now()
        }
    }
    return now
}

@Composable
private fun PublicList(kind:CatalogKind,parksOnly:Boolean=false){
    val nav=LocalNav.current
    var rows by remember(kind){mutableStateOf(emptyList<CatalogRow>())}
    var cursor by remember(kind){mutableStateOf<Long?>(null)}
    var more by remember(kind){mutableStateOf<Long?>(null)}
    var refresh by remember{mutableIntStateOf(0)}
    var loading by remember{mutableStateOf(true)}
    var failed by remember{mutableStateOf(false)}
    val online=rememberInternetAvailable()
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val active=kind!=CatalogKind.TRAILS || state==Lifecycle.State.RESUMED
    val now=catalogTime(rows)
    val visible=rows.filter{it.visibleInCatalog(now,parksOnly)}
    LaunchedEffect(kind,cursor,refresh,online,parksOnly,active){
        if(!active){
            cursor=null
            loading=true
            return@LaunchedEffect
        }
        if(!online){
            cursor=null
            loading=false
            failed=true
            return@LaunchedEffect
        }
        loading=true
        failed=false
        try {
            val page=PublicCatalog.page(kind,cursor,parksOnly)
            val before=cursor
            rows=if(before==null)page.rows else rows.takeWhile{it.id>=before}+page.rows
            more=page.next
        }catch(e:CancellationException){throw e}
        catch(_:CatalogUnavailable){rows=emptyList();more=null;failed=true}
        catch(_:Exception){failed=true}
        finally{loading=false}
    }
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
        items(visible,key={it.id}){r->
            Column(Modifier.fillMaxWidth().panel(20).touch{nav.open("online/${kind.name}/${r.id}")}.padding(16.dp)){
                val park=r.parkInfo
                if(r is CatalogRow.Trail && park!=null)ParkTrailSummary(r,park,now,active && online && !failed && !loading)
                else PublicRow(r,false)
            }
        }
        item{
            when {
                !online->Empty(Ic.Info,"网络暂不可用","联网后可继续查看公开内容。")
                loading->CatalogSpinner()
                failed->Empty(Ic.Info,"暂时无法加载"+kind.label,"请检查网络后重试。","重试"){refresh++}
                more!=null->Action("加载更多",Modifier.fillMaxWidth(),bg=Moss,tint=Accent){cursor=more}
                visible.isEmpty() && parksOnly->Empty(Ic.Trail,"暂无车场路线","车场发布路线后，可在这里查看地图和开放情况。","刷新"){cursor=null;refresh++}
                visible.isEmpty()->Empty(if(kind==CatalogKind.TRAILS)Ic.Map else Ic.Comment,
                    "暂无公开"+kind.label,"稍后再来看看。","刷新"){cursor=null;refresh++}
                else->Action("刷新",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){cursor=null;refresh++}
            }
        }
    }
}

@Composable
private fun PublicDetail(kind:CatalogKind,id:Long){
    var detail by remember(kind,id){mutableStateOf(CatalogDetail(null))}
    var refresh by remember{mutableIntStateOf(0)}
    val state by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val active=kind!=CatalogKind.TRAILS || state==Lifecycle.State.RESUMED
    val online=rememberInternetAvailable()
    var loading by remember(kind,id,refresh,online,active){mutableStateOf(online && active)}
    LaunchedEffect(kind,id,refresh,online,active){
        if(!online || !active)return@LaunchedEffect
        detail=refreshCatalogDetail(detail.row){PublicCatalog.detail(kind,id)}
        loading=false
    }
    val row=detail.row
    val error=when{
        !online->"网络暂不可用"
        loading->""
        else->detail.error
    }
    val now=catalogTime(listOfNotNull(row))
    val park=row?.parkInfo
    if(row is CatalogRow.Trail && park!=null && park.visible(now)){
        ParkTrailPage(row,park,now,online && active && !loading && error.isEmpty(),loading,online){refresh++}
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)){
        when{
            park!=null->Empty(Ic.Trail,"这条路线已下架","返回列表查看其他车场路线。","刷新"){refresh++}
            row!=null->PublicRow(row,true)
            error.isNotEmpty()->Empty(Ic.Info,error,if(!online)"联网后重试，或返回列表。" else "请稍后重试，或返回列表。","重试"){refresh++}
            else->CatalogSpinner()
        }
    }
}

@Composable
private fun CatalogSpinner(){
    Box(Modifier.fillMaxWidth().padding(32.dp),contentAlignment=Alignment.Center){
        CircularProgressIndicator(Modifier.size(25.dp),color=Accent,strokeWidth=2.dp)
    }
}

@Composable
private fun PublicRow(r:CatalogRow,detail:Boolean){
    val nav=LocalNav.current
    val date=publishedFormat.format(r.date.atZone(ZoneId.systemDefault()))
    val meta=when(r){
        is CatalogRow.Post->r.author
        is CatalogRow.Trail->(routeTypes[r.category]?.let{"骑友投稿 · $it · "}?:"")+r.city+" · 难度 ${r.difficulty}/5"
    }
    Label(meta,14,Accent,true,lines=2)
    Gap(8)
    Label(r.title,if(detail)24 else 19,Paper,true,lines=if(detail)Int.MAX_VALUE else 3)
    Gap(6)
    Label(date,12,Muted)
    if(r is CatalogRow.Trail){
        Gap(14)
        Row{
            DataPair("总距离",decimal(r.distance/1000.0,2),24,"km",Modifier.weight(1f))
            if(r.category==null)DataPair("累计爬升",r.climb.toString(),24,"m",Modifier.weight(1f))
        }
    }
    if(detail && r is CatalogRow.Trail && r.sharedPath.isNotEmpty()){
        val scope=rememberCoroutineScope()
        val ctx=LocalContext.current
        Gap(16)
        TracePlot(r.sharedPath,Modifier.fillMaxWidth().height(260.dp).panel(16),bright=Daylight)
        Gap(12)
        TextBlock("仅含投稿人确认公开的路段，起终点可能已裁剪。出发前请核实通行条件。",Body,14)
        Gap(12)
        Action("保存到我的路线",Modifier.fillMaxWidth(),Ic.Save){
            scope.launch{
                try{
                    val key=withContext(Dispatchers.IO){nav.tracker.db.storeRoute(r.title,r.sharedPath)}
                    nav.open("private/$key")
                }catch(e:CancellationException){throw e}
                catch(_:Exception){ctx.hint("无法保存，请检查手机空间")}
            }
        }
    }
    if(r.text.isNotBlank()){
        Gap(13)
        if(detail)TextBlock(r.text,Body,16) else Label(r.text,14,Body,lines=3)
    }
    if(detail && r is CatalogRow.Post && r.trailId!=null){
        Gap(20)
        Action("查看关联路线",Modifier.fillMaxWidth(),Ic.Trail,Moss,Accent){nav.open("online/TRAILS/${r.trailId}")}
    }
}
