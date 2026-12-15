package cn.ridge.mtb

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.layout.*
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.*

// These are local reading examples. They have no server ID, timestamps, votes,
// personal profiles, locations or shared storage with real messages and drafts.
internal data class FeedExample(
    val topic:String, val author:String, val avatar:Int, val photo:Int,
    val text:String, val discussion:List<Pair<String,String>>
) {
    val route get()="example-$topic"
}

internal val feedExamples=listOf(
    FeedExample("约骑","小北和她的车",R.drawable.zhi,R.drawable.start_friends,
        "周六想找两三个骑友一起跑林道。十来公里，路口等人，回程去吃碗面。有人想来吗？",
        listOf("阿凯" to "算我一个！我想带个刚入坑的朋友，全程有长坡吗？",
            "小北和她的车" to "那就走短环线，爬完第一段就能歇脚。")),
    FeedExample("求助","阿凯",R.drawable.kai,R.drawable.bike,
        "借个思路，整车装袋出门，拆下来的前轮和脚踏你们都放哪儿？上回把车架蹭花了。",
        listOf("木木" to "前轮我单独套轮袋，脚踏和小零件一起装拉链包。","阿凯" to "好，周末先在家试装一次。")),
    FeedExample("路况","松针",R.drawable.start_coastal,R.drawable.forest,
        "雨停了，林子里还是湿的。刚刚跟队友走了一遍，弯里一层落叶，今天就不骑这段了。",
        listOf("木木" to "我们也改成绕湖了。等地干了再约。")),
    FeedExample("骑行","半圈就走",R.drawable.cliff,R.drawable.dust,
        "说好最后一趟，骑到山脚一看照片，还是忍不住又推上去了一次。谢谢在弯外蹲了一下午的摄影师！",
        listOf("松针" to "后轮扬起来那片土，刚好被阳光照到了。")),
    FeedExample("装备","木木",R.drawable.start_hardride,R.drawable.start_newtrail,
        "把相机包换成腰包，背上凉快了，结果每次拿水都去摸肩带。你们短途会带背包吗？",
        listOf("半圈就走" to "我把水壶留在车架上，腰包就装个手机和钥匙。")),
    FeedExample("技巧","林子",R.drawable.group,R.drawable.woods,
        "今天没刷圈，找教练拍了几次过弯。回放一看，眼睛一直盯着前轮，难怪总觉得弯来得太快。",
        listOf("阿凯" to "我也是看了视频才发现，自己想的动作和实际差挺远。")),
    FeedExample("赛事","小南",R.drawable.flow,R.drawable.start_downhill,
        "第一次当赛道志愿者。最后一位选手过来的时候，旁边几个小朋友把牛铃摇得比第一趟还响。",
        listOf("林子" to "最喜欢终点前那一段，老远就听见加油声。")),
    FeedExample("日常","骑到日落",R.drawable.forest,R.drawable.sun,
        "最近天黑得早，今天总算赶上太阳从树缝里照进来的时候。停车拍了一张。",
        listOf("小北和她的车" to "最喜欢这种暖乎乎的光了。"))
)

internal fun exampleThreads(topic:String)=feedExamples.filter{topic.isEmpty() || it.topic==topic}

@Composable
private fun topicColor(topic:String):Color=when(topic){
    "求助" -> if(Daylight)Color(0xffA44221) else Color(0xffffac86)
    "约骑" -> Blue
    "路况" -> Sunny
    "装备" -> if(Daylight)Color(0xff6849A2) else Color(0xffcfb4ff)
    "赛事" -> if(Daylight)Color(0xff9F3964) else Color(0xffffacca)
    "骑行" -> if(Daylight)Color(0xff146855) else Color(0xff77dec3)
    "技巧" -> if(Daylight)Color(0xff31509C) else Color(0xffa3bdff)
    else -> Body
}

@Composable
internal fun FeedTopic(topic:String,select:((String)->Unit)?=null){
    val ink=topicColor(topic)
    Box(Modifier.then(if(select==null)Modifier else Modifier.clip(CircleShape)
        .touch("查看同话题动态"){select(topic)}.heightIn(min=44.dp)),contentAlignment=Alignment.Center){
        Label("#$topic",13,ink,true,Modifier.panel(18,ink.copy(if(Daylight).095f else .13f))
            .padding(horizontal=10.dp,vertical=4.dp))
    }
}

@Composable
internal fun FeedTopics(topic:String,select:(String)->Unit,close:()->Unit){
    Sheet("选择话题",close){
        Column(Modifier.padding(horizontal=16.dp,vertical=8.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
            (listOf("")+clubTopics).chunked(3).forEach{row->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(9.dp)){
                    row.forEach{value->
                        val active=topic==value
                        val ink=topicColor(value)
                        Row(Modifier.weight(1f).heightIn(min=50.dp).panel(16,if(active)ink.copy(.14f) else Soft)
                            .semantics{selected=active}.touch{select(value);close()}.padding(horizontal=4.dp),
                            verticalAlignment=V,horizontalArrangement=Arrangement.Center){
                            if(active){Glyph(Ic.Check,16,ink);Gap(4)}
                            Label(value.ifEmpty{"全部"},15,ink,true)
                        }
                    }
                }
            }
        }
    }
}

internal fun LazyListScope.exampleCards(topic:String,select:(String)->Unit,login:(@Composable ()->Unit)?){
    val posts=exampleThreads(topic)
    posts.forEachIndexed{i,p->
        item(key=p.route,contentType="example"){
            ExampleCard(p,select)
        }
        if(i==0 && login!=null)item(key="guest"){
            Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=V){
                Label("登录后查看骑友动态，参与讨论",14,Muted,mod=Modifier.weight(1f),lines=2)
                Gap(10)
                login()
            }
        }
    }
}

@Composable
private fun ExampleCard(p:FeedExample,filter:((String)->Unit)?){
    val nav=LocalNav.current
    val detail=filter==null
    val open={nav.open("club/"+p.route)}
    var source by remember{mutableStateOf(Rect.Zero)}
    val viewing=detail && nav.viewer?.post?.id==p.route
    Column(Modifier.fillMaxWidth().panel(22)
        .then(if(detail)Modifier else Modifier.touch("打开示例动态",open)).padding(13.dp,9.dp,13.dp,0.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=V){
            Avatar(p.avatar,35)
            Gap(9)
            Row(Modifier.weight(1f),verticalAlignment=V){
                Label(p.author,15,Paper,true,Modifier.weight(1f,fill=false))
                Gap(7)
                Label("示例",12,Muted)
            }
            FeedTopic(p.topic,filter)
        }
        Gap(6)
        TextBlock(p.text,Paper,16,Modifier.padding(horizontal=2.dp))
        Gap(12)
        val picture=Modifier.fillMaxWidth().aspectRatio(if(detail)1.42f else 1.76f)
            .onGloballyPositioned{if(detail)source=Rect(it.positionInRoot(),it.size.toSize())}
            .sharedRidePhoto(p.route)
            .graphicsLayer{alpha=if(viewing)0f else 1f;clip=true;shape=RoundedCornerShape(if(detail)19.dp else 15.dp)}
        Thumb(p.photo,picture.then(if(!detail)Modifier else Modifier.touch("查看照片"){
            val photo=Post(p.route,p.author,p.avatar,"","示例",p.topic,"",null,listOf(p.photo),simulated=true)
            nav.viewer=PhotoViewerState(photo,0,source)
        }),p.topic+"配图")
        if(!detail)Row(Modifier.fillMaxWidth().heightIn(min=46.dp).padding(horizontal=2.dp),verticalAlignment=V){
            Glyph(Ic.Comment,17,Muted)
            Gap(7)
            val (name,words)=p.discussion.first()
            Label("$name  $words",13,Body,mod=Modifier.weight(1f))
            Gap(7)
            Label("${p.discussion.size} 条",12,Muted)
            Gap(3)
            Glyph(Ic.Arrow,13,Muted)
        }else Gap(14)
    }
}

@Composable
internal fun ExampleThread(p:FeedExample){
    val nav=LocalNav.current
    Column(Modifier.fillMaxSize().navigationBarsPadding()){
        Bar("示例动态",nav::back)
        LazyColumn(Modifier.fillMaxWidth().weight(1f),contentPadding=PaddingValues(16.dp,6.dp,16.dp,18.dp),
            verticalArrangement=Arrangement.spacedBy(15.dp)){
            item{ExampleCard(p,null)}
            item{
                Label("示例讨论",17,Paper,true)
                Gap(4)
                Label("人物与对话均为虚构。",13,Muted)
            }
            items(p.discussion){(name,words)->
                Row(Modifier.fillMaxWidth()){
                    Avatar(feedExamples.firstOrNull{it.author==name}?.avatar?:R.drawable.zhi,33)
                    Gap(11)
                    Column(Modifier.weight(1f)){
                        Label(name,14,Body,true)
                        Gap(4)
                        TextBlock(words,Paper,15)
                    }
                }
            }
        }
        Action("写一条「${p.topic}」动态",Modifier.fillMaxWidth().padding(16.dp,10.dp),Ic.Edit){
            nav.open("compose/topic-"+p.topic)
        }
    }
}
