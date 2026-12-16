package cn.ridge.mtb

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import java.time.ZoneId

private val options=listOf("9.9 元/月","68 元/年","暂不购买")

@Composable
internal fun TrialPanel(history:List<Ride>,today:LocalDate){
    val store=LocalNav.current.store
    val ctx=LocalContext.current
    var clear by remember{mutableStateOf(false)}
    val start=store.str("pro.start").toLongOrNull()
    val day=today.toEpochDay()
    Column(Modifier.fillMaxWidth().panel(18).padding(16.dp)){
        Label("RIDGE Pro · 三周体验",17,bold=true)
        Gap(8)
        if(start==null){
            TextBlock("所有分析免费开放。自愿参与后，仅在本机记录 21 天内查看分析的天数、骑行周数和价格意向。你可以随时清除，不会自动提交反馈或扣款。",Body,14)
            Gap(12)
            Action("参加体验记录",Modifier.fillMaxWidth(),bg=Soft,tint=Paper,height=46){store.set("pro.start",day.toString())}
        }else {
            val views=store.str("pro.days").split(',').mapNotNull{it.toLongOrNull()}.toSet()
            val index=day-start
            LaunchedEffect(start,day){
                if(index in 0L..20L && index !in views)store.set("pro.days",(views+index).joinToString(","))
            }
            val weeks=history.map{it.localDay(ZoneId.systemDefault()).toEpochDay()-start}
                .filter{it in 0L..20L && it<=index}.map{it/7}.distinct().size
            val intent=store.str("pro.interest")
            val progress=if(index>20)"已满 21 天" else "第 ${(index+1).coerceAtLeast(1)} 天"
            val summary="$progress · 骑行 $weeks 周 · 查看分析 ${views.size} 天"
            TextBlock(summary,Accent,14)
            Gap(10)
            TextBlock("如果正式推出，你会选择哪种方案？仅记录意向，不会下单或扣款。",Body,14)
            Gap(8)
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                for(item in options)Chip(item,intent==item){store.set("pro.interest",if(intent==item)"" else item)}
            }
            Gap(6)
            TextBlock("反馈只包含上方汇总与意向。通过系统分享时，由你选择接收人。",Muted,13)
            RowItem(Ic.Share,"分享体验反馈"){ctx.sharePlain("RIDGE Pro 三周体验\n$summary\n价格意向 · "+intent.ifBlank{"未选择"})}
            RowItem(Ic.Trash,"结束并清除体验记录",color=Alert){clear=true}
        }
    }
    if(clear)Confirm("清除体验记录？","查看天数和价格意向会被清除。骑行历史和免费分析不受影响。","清除",{clear=false}){
        clear=false
        for(key in listOf("pro.start","pro.days","pro.interest"))store.set(key,"")
    }
}
