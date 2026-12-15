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

@Composable
fun SearchPage() {
    val n=LocalNav.current
    var term by rememberSaveable{mutableStateOf("")}
    val q=term.trim()
    val routes=allTrails.filter{("${it.name}${it.city}${it.grade}${it.kind}${it.direction}"+it.hints.joinToString()).contains(q,true)}
    val posts=localCommunityPosts(n.store.posts()).filter{
        (it.title+it.body+it.author+it.kind+it.details.joinToString()+it.condition).contains(q,true) ||
            it.trail?.let{t->trailFor(t) in routes}==true}
    Column{
        Bar("搜索",n::back){CatalogButton()}
        Field(term,"搜路线、城市或旧版草稿",Modifier.padding(horizontal=18.dp),search=true){term=it.take(64)}
        Gap(6)
        LazyColumn(Modifier.fillMaxWidth(),contentPadding=PaddingValues(bottom=LocalDockSpace.current)){
            if(q=="")item{
                Row(Modifier.padding(start=18.dp,top=6.dp).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    listOf("林道","杭州","速降","周末","初级").forEach{Chip(it,false){term=it}}
                }
            }
            if(routes.any{it.mapped})item{SectionHead("路线")}
            items(routes.filter{it.mapped}){t->ShortTrail(t)}
            if(routes.any{!it.mapped})item{SectionHead("模拟试骑")}
            items(routes.filter{!it.mapped}){t->ShortTrail(t)}
            if(posts.isNotEmpty())item{SectionHead("旧版草稿  ${posts.size}")}
            items(posts){p->
                Row(Modifier.fillMaxWidth().touch{n.post(p.id)}.padding(19.dp,12.dp),verticalAlignment=V) {
                    Avatar(p.avatar,42)
                    Gap(12)
                    Column(Modifier.weight(1f)){Label(p.title,16,bold=true);Gap(4);Label("${p.author} · ${p.kind}",13,Muted)}
                    Glyph(Ic.Arrow,17,Muted)
                }
            }
            if(routes.isEmpty() && posts.isEmpty()) item{
                Empty(Ic.Search,"没有找到结果","换个关键词，试试路线名、城市或旧版草稿标题。","清空搜索"){term=""}
            }
            item{Gap(18)}
        }
    }
}

@Composable
fun SectionHead(title:String,action:String="",run:()->Unit={}) {
    Row(Modifier.fillMaxWidth().padding(start=19.dp,end=12.dp,top=8.dp).heightIn(min=45.dp),verticalAlignment=V) {
        Label(title,18,Paper,true,Modifier.weight(1f))
        if(action.isNotEmpty())Row(Modifier.touch(action=run).padding(7.dp,12.dp),verticalAlignment=V){
            Label(action,13,Accent,true);Gap(4);Glyph(Ic.Arrow,14,Accent)
        }
    }
}

@Composable
fun Inbox() = ClubInbox()
