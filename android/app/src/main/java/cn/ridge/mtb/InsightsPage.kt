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
import java.time.*
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.*
import kotlin.math.*

private val shortDay=DateTimeFormatter.ofPattern("M月d日")
private fun durationText(value:Long)=hms((value/1000).toInt())
private fun gain(ms:Long):String {
    val delta=abs(ms)
    val span=if(delta<60000)decimal(delta/1000.0)+" 秒" else "${delta/60000} 分 ${delta/1000%60} 秒"
    return when{delta<100->"持平";ms>0->"快 $span";else->"慢 $span"}
}

@Composable
private fun MetricLine(label:String,value:String,other:String=""){
    Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=V){
        Label(label,14,Body,mod=Modifier.weight(1f),lines=2)
        Label(value,15,Paper,true,Modifier.weight(1.1f),lines=2)
        if(other.isNotBlank())Label(other,14,if(other.startsWith("快"))Accent else Body,mod=Modifier.weight(1.08f),lines=2)
    }
}

@Composable
private fun ShareCard(card:InsightCard){
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    var busy by remember{mutableStateOf(false)}
    Action(if(busy)"生成中…" else "分享成绩卡片",Modifier.fillMaxWidth(),Ic.Share,enabled=!busy){
        busy=true
        scope.launch{
            try{ctx.shareInsight(card)}
            catch(e:CancellationException){throw e}
            catch(_:Exception){ctx.hint("未能生成或分享卡片，请检查存储空间和分享应用")}
            finally{busy=false}
        }
    }
    Gap(7)
    TextBlock("只分享成绩摘要，不含坐标、照片或账号。",Muted,13)
}

@Composable
private fun PeriodPanel(history:List<Ride>,monthly:Boolean,today:LocalDate,samples:Boolean){
    var offset by rememberSaveable(monthly){mutableIntStateOf(0)}
    val data=remember(history,today,monthly,offset){periodReport(history,today,monthly,offset)}
    val current=data.current
    val old=data.previous
    val unit=if(monthly)"月" else "周"
    val prevLabel=if(monthly)"上个月" else "上一周"
    val nextLabel=if(monthly)"下个月" else "下一周"
    val title=(if(samples)"模拟" else "")+if(monthly)"骑行月报" else "骑行周报"
    val range="${data.start.format(shortDay)} – ${data.end.format(shortDay)}"
    val previous="${data.previousStart.format(shortDay)} – ${data.previousEnd.format(shortDay)}"
    val longest=current.longest
    val climb=current.climb?.roundToInt()?.let{"$it m"}?:"—"
    Row(Modifier.fillMaxWidth(),verticalAlignment=V,horizontalArrangement=Arrangement.SpaceBetween){
        Label(prevLabel,14,Accent,true,Modifier.touch{offset++}.padding(vertical=13.dp))
        Label("${data.start.year} · $range",14,Paper,true)
        if(offset>0)Label(nextLabel,14,Accent,true,Modifier.touch{offset--}.padding(vertical=13.dp))
        else Label("本$unit",14,Muted,mod=Modifier.widthIn(min=42.dp))
    }
    Column(Modifier.fillMaxWidth().panel(22,Moss).padding(18.dp)){
        Label("累计骑行里程",14,Accent,true)
        Gap(5)
        Num(decimal(current.km,2),43,unit="km",unitSize=19)
        Gap(16)
        Row{
            DataPair("骑行次数",current.rides.toString(),21,"次",Modifier.weight(.9f))
            DataPair("骑行时间",durationText(current.duration),19,mod=Modifier.weight(1.3f))
            DataPair("累计爬升",climb,19,mod=Modifier.weight(1f))
        }
    }
    Gap(14)
    if(current.rides==0)TextBlock("这段时间没有实际骑行记录。骑完保存一次，或从我的路线导入带时间的文件。",Body,14)
    else{
        Column(Modifier.fillMaxWidth().panel(18).padding(15.dp)){
            Label("与${prevLabel}比较",17,bold=true)
            Gap(5)
            TextBlock("对照时间 $previous",Muted,13)
            Gap(6)
            MetricLine("指标",prevLabel,"本期变化")
            RuleLine()
            fun signed(n:Double,text:String)=if(abs(n)<.00001)"持平" else (if(n>0)"+" else "−")+text
            val km=current.km-old.km
            val time=current.duration-old.duration
            val count=current.rides-old.rides
            MetricLine("里程",decimal(old.km,2)+" km",signed(km,decimal(abs(km),2)+" km"))
            MetricLine("用时",durationText(old.duration),signed(time.toDouble(),durationText(abs(time))))
            MetricLine("骑行",old.rides.toString()+" 次",signed(count.toDouble(),abs(count).toString()+" 次"))
            val height=if(current.elevations==current.rides && old.elevations==old.rides && old.climb!=null && current.climb!=null)
                current.climb-old.climb else null
            MetricLine("爬升",old.climb?.let{"${it.roundToInt()} m"}?:"—",height?.let{signed(it,"${abs(it).roundToInt()} m")}?:"—")
            if(current.elevations!=current.rides || (old.elevations!=old.rides))
                TextBlock("仅累计有海拔数据的骑行。资料不完整时不比较爬升。",Muted,13)
        }
        Gap(14)
        Column(Modifier.fillMaxWidth().panel(18).padding(15.dp)){
            Label("本期最佳",17,bold=true)
            MetricLine("最远单次",longest?.let{it.kmText+" km"}?:"—")
            MetricLine("最高均速",current.fastest?.let{it.averageText+" km/h"}?:"—")
            MetricLine("最多爬升",current.highest?.let{it.upText+" m"}?:"—")
            TextBlock("均速纪录仅比较单次 1 公里以上的骑行。",Muted,13)
            if(data.records.isNotEmpty()){
                Gap(10)
                TextBlock("个人新纪录 · "+data.records.joinToString("，"),Accent,14)
            }
        }
        Gap(15)
        ShareCard(InsightCard(title+" · "+range,decimal(current.km,2)+" km",listOf(
            "骑行次数" to "${current.rides} 次","骑行用时" to durationText(current.duration),
            "累计爬升" to climb,"最远单次" to (longest?.let{it.kmText+" km"}?:"—")),
            data.records.firstOrNull()?.let{"个人新纪录 · $it"}?:"已完成 ${current.rides} 次骑行"))
    }
}

@Composable
private fun ComparisonPanel(history:List<Ride>,initial:Long?,samples:Boolean){
    val nav=LocalNav.current
    val rides=history.filter{it.fixes>=6 && it.distance>=300 && it.durationMs>0}
    var selected by rememberSaveable(initial){mutableStateOf(initial?:rides.firstOrNull()?.id)}
    var choosing by remember{mutableStateOf(false)}
    val ride=history.find{it.id==selected}?:rides.firstOrNull()
    if(choosing)Sheet("选择本次骑行",{choosing=false}){
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=420.dp)){
            items(rides,key={it.id}){r->RowItem(Ic.Trail,r.fullDate(),r.name()+" · "+r.kmText+" km"){selected=r.id;choosing=false}}
        }
    }
    Gap(10)
    if(ride!=null)RowItem(Ic.Trail,ride.fullDate(),ride.name()+" · "+ride.kmText+" km · 切换记录"){if(rides.isNotEmpty())choosing=true}
    if(ride==null || ride !in rides){
        TextBlock("选择一条至少有 6 个定位点、里程满 300 米的骑行，再与以前同方向的记录对比。",Body,15)
        return
    }
    var error by remember(ride){mutableStateOf(false)}
    val result by produceState<RouteHistory?>(null,ride,history){
        value=null
        try{
            value=withContext(Dispatchers.IO){routeHistory(ride,history){ensureActive();nav.tracker.db.points(it)}}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error=true}
    }
    val data=result
    if(error){TextBlock("暂时无法读取轨迹，请重新选择骑行。",Sunny,14);return}
    if(data==null){LinearProgressIndicator(Modifier.fillMaxWidth(),color=Accent);return}
    if(data.matches.isEmpty()){
        TextBlock("还没有找到更早的同路线骑行。下次按相同方向骑一遍，就能对比用时、速度和沿途各段表现。",Body,15)
        return
    }
    var index by rememberSaveable(ride.id){mutableIntStateOf(0)}
    val prior=data.matches.getOrElse(index){data.matches.first()}
    val other=prior.ride
    val delta=other.durationMs-ride.durationMs
    val best=data.matches.minOf{it.ride.durationMs}
    Column(Modifier.fillMaxWidth().panel(22,Moss).padding(17.dp)){
        Label("同路线 · 共 ${data.matches.size+1} 次",14,Accent,true)
        Gap(7)
        Label(gain(delta),29,bold=true,lines=2)
        Gap(5)
        Label("对比 ${other.fullDate()}",14,Body)
        Gap(13)
        Label(if(ride.durationMs<best)"本次刷新最快用时" else "历史最快 "+durationText(best),15,Accent,true)
    }
    Gap(14)
    if(data.matches.size>1){
        Label("选择对照记录",14,Body)
        LazyRow(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            itemsIndexed(data.matches){i,r->Chip(r.ride.fullDate(),prior==r){index=i}}
        }
    }
    Column(Modifier.fillMaxWidth().panel(18).padding(15.dp)){
        MetricLine("全程","本次","对照")
        RuleLine()
        MetricLine("用时",hms(ride.seconds),hms(other.seconds))
        MetricLine("均速 km/h",ride.averageText,other.averageText)
        MetricLine("爬升 m",ride.upText,other.upText)
        MetricLine("里程 km",ride.kmText,other.kmText)
    }
    Gap(14)
    val changes=List(4){k->
        val a=data.current.splits[k]
        val b=prior.splits[k]
        if(a==null || b==null)null else b-a
    }
    Column(Modifier.fillMaxWidth().panel(18).padding(15.dp)){
        Label("分段表现",17,bold=true)
        MetricLine("路程","本次用时","对照变化")
        RuleLine()
        for(k in 0..3){
            val range="${k*25}–${(k+1)*25}%"
            MetricLine(range,data.current.splits[k]?.let(::durationText)?:"—",changes[k]?.let(::gain)?:"—")
        }
        val valid=changes.withIndex().filter{it.value!=null}
        val fastest=valid.maxByOrNull{it.value!!}
        val slowest=valid.minByOrNull{it.value!!}
        val summary=buildList{
            if(fastest!=null && fastest.value!!>=100)add("第 ${fastest.index+1} 段进步最多")
            if(slowest!=null && slowest.value!!<=-100)add("第 ${slowest.index+1} 段用时增加最多")
        }
        if(summary.isNotEmpty())TextBlock(summary.joinToString("，")+"。",Accent,14)
        Gap(6)
        TextBlock("按轨迹距离四等分，按相邻采样点估算。跨越断点或缺少时间的路段不比较。",Muted,13)
    }
    Gap(14)
    ShareCard(InsightCard((if(samples)"模拟" else "")+"同路线对比 · ${data.matches.size+1} 次骑行",gain(delta),listOf(
        "里程" to ride.kmText+" km","本次用时" to hms(ride.seconds),"对照用时" to hms(other.seconds),
        "平均速度" to ride.averageText+" km/h"),if(ride.durationMs<best)"刷新同路线最快用时" else "同路线最快 · "+durationText(best)))
}

@Composable
internal fun InsightsPage(initial:Long?){
    val nav=LocalNav.current
    val links=if(BuildConfig.DEVICE_LAB)rememberRideLinks() else emptyMap()
    val available=nav.tracker.history.filter { !it.isDemo && (!BuildConfig.DEVICE_LAB || it.id in links) }
    val (samples,rides)=available.partition{links[it.id]?.source==LAB_RIDE}
    // A deep link from a lab report can still compare samples, separately from real rides.
    var selectedSamples by rememberSaveable(initial){mutableStateOf<Boolean?>(null)}
    val simulated=samples.isNotEmpty() && (selectedSamples ?: samples.any{it.id==initial})
    val history=if(simulated)samples else rides
    var section by rememberSaveable{mutableIntStateOf(if(initial==null)0 else 2)}
    val today=LocalDate.now()
    Column(Modifier.fillMaxSize().navigationBarsPadding()){
        Bar("骑行分析",nav::back){Tag("Pro · 免费内测")}
        Box(Modifier.fillMaxWidth().padding(horizontal=16.dp)){
            SegmentControl(listOf("周报","月报","同路线"),section){section=it}
        }
        if(samples.isNotEmpty()){
            Row(Modifier.fillMaxWidth().padding(horizontal=18.dp),verticalAlignment=V){
                Label(if(simulated)"内测模拟 · 不计入实骑" else "实骑与导入活动",13,Muted,mod=Modifier.weight(1f))
                Label(if(simulated)"查看实骑" else "查看模拟分析",14,Accent,true,
                    Modifier.touch{selectedSamples=!simulated}.padding(vertical=13.dp))
            }
        }
        key(section,simulated){
            Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(16.dp,6.dp)){
                if(section==2)ComparisonPanel(history,initial?.takeIf{id->history.any{it.id==id}},simulated)
                else PeriodPanel(history,section==1,today,simulated)
                Gap(12)
                TextBlock("仅在本机分析，不计模拟试骑。均速按骑行时间计算，路线匹配以轨迹和方向为准。",Muted,13)
                Gap(12)
                if(!simulated)TrialPanel(rides,today)
                Gap(20)
            }
        }
    }
}
