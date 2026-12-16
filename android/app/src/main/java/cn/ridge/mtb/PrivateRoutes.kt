package cn.ridge.mtb

import android.database.sqlite.SQLiteDatabase
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import java.time.LocalDate

internal fun createRoutes(db:SQLiteDatabase){
    db.execSQL("""CREATE TABLE private_routes(id INTEGER PRIMARY KEY AUTOINCREMENT,
        name TEXT NOT NULL, meters REAL NOT NULL, favorite INTEGER NOT NULL DEFAULT 0,
        fingerprint TEXT UNIQUE NOT NULL, points BLOB NOT NULL)""")
}

internal data class LocalRoute(val id:Long,val name:String,val meters:Double,val favorite:Boolean)
internal fun Journal.routes()=readableDatabase.rawQuery(
    "SELECT id,name,meters,favorite FROM private_routes ORDER BY favorite DESC,id DESC",null
).use{c->buildList{while(c.moveToNext())add(LocalRoute(c.getLong(0),c.getString(1),c.getDouble(2),c.getInt(3)!=0))}}
internal fun Journal.route(id:Long):List<Fix>?=readableDatabase.rawQuery(
    "SELECT points FROM private_routes WHERE id=?",arrayOf(id.toString())
).use{if(it.moveToFirst())routePoints(it.getBlob(0)) else null}
internal fun Journal.storeRoute(name:String,points:List<Fix>):Long{
    val bytes=routeBytes(points)
    val meters=TrackGeometry(points).meters
    require(meters>0 && name.isNotBlank())
    val key=backupSHA256(bytes)
    writableDatabase.execSQL("INSERT OR IGNORE INTO private_routes(name,meters,fingerprint,points) VALUES(?,?,?,?)",
        arrayOf(name.trim().take(60),meters,key,bytes))
    return readableDatabase.rawQuery("SELECT id FROM private_routes WHERE fingerprint=?",arrayOf(key)).use{
        check(it.moveToFirst());it.getLong(0)
    }
}

@Composable
internal fun PrivateRoutes(){
    val nav=LocalNav.current
    val ctx=LocalContext.current
    val scope=rememberCoroutineScope()
    val db=nav.tracker.db
    val routes by produceState<List<LocalRoute>>(emptyList(),nav.top){value=withContext(Dispatchers.IO){db.routes()}}
    var pending by remember{mutableStateOf<ImportedTrack?>(null)}
    var busy by remember{mutableStateOf(false)}
    var name by remember{mutableStateOf("")}
    var issue by remember{mutableStateOf("")}
    LaunchedEffect(nav.top){
        if(nav.top=="library")nav.importPreview?.let{file->
            nav.importPreview=null
            name="${file.format.uppercase()} 路线 · ${LocalDate.now()}"
            pending=file
        }
    }
    fun work(task:suspend ()->Unit){
        if(busy)return
        busy=true;issue=""
        scope.launch {
            try { task() }
            catch(e:CancellationException){throw e}
            catch(_:Exception){issue="未导入。请检查文件格式、定位点、时间或是否有开始时间相同的记录。原数据未覆盖。"}
            finally{busy=false}
        }
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)work{
            val result=withContext(Dispatchers.IO){requireNotNull(ctx.contentResolver.openInputStream(uri)).use{parseFile(it)}}
            name="${result.format.uppercase()} 路线 · ${LocalDate.now()}"
            pending=result
        }
    }
    Column(Modifier.fillMaxSize().navigationBarsPadding()){
        Bar("我的路线",nav::back)
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth(),color=Accent)
        LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item {
                Action(if(busy)"正在处理…" else "导入 GPX / FIT",Modifier.fillMaxWidth(),Ic.File,enabled=!busy){
                    runCatching{pick.launch(arrayOf("*/*"))}.onFailure{issue="无法打开文件选择器"}
                }
                Gap(10)
                TextBlock("仅保存在本机。带时间的轨迹可存入骑行历史，路线可收藏并跟骑。文件上限 8 MB、5 万个定位点。",Muted,14)
                if(issue.isNotEmpty())TextBlock(issue,Sunny,14)
            }
            item{RowItem(Ic.Share,"我的投稿","管理公开副本、查看审核结果"){nav.open("submit")}}
            if(routes.isEmpty())item {TextBlock("还没有私人路线。也可以在骑行报告里将一次骑行存为路线。",Body,15)}
            items(routes,key={it.id}){row->
                Box(Modifier.fillMaxWidth().panel(18)){
                    RowItem(if(row.favorite)Ic.Star else Ic.Trail,row.name,decimal(row.meters/1000,2)+" km · 仅本机"){nav.open("private/${row.id}")}
                }
            }
        }
    }
    pending?.let{track->
        Sheet("导入预览",{pending=null}){
            Column(Modifier.padding(horizontal=18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
                TracePlot(track.points,Modifier.fillMaxWidth().height(194.dp).panel(18),bright=Daylight)
                Label("${decimal(track.meters/1000,2)} km   ·   ${track.points.size} 个定位点",16,bold=true)
                val ride=track.ride
                if(ride!=null){
                    TextBlock(ride.fullDate()+"   ·   "+hms(ride.seconds)+"\n按坐标与时间计算，可能与原设备统计略有差异。",Body,14)
                    Action("存入骑行历史",Modifier.fillMaxWidth(),Ic.Save,enabled=!busy){
                        pending=null
                        work{
                            val added=withContext(Dispatchers.IO){db.saveExternal(ride.copy(setup=nav.store.rideSetup().copy(auto=false)),track.points,track.format)}
                            nav.tracker.reloadHistory()
                            ctx.hint(if(added)"已导入骑行" else "这次骑行已存在")
                            nav.report(ride.id)
                        }
                    }
                }else TextBlock("文件缺少完整的骑行时间，或属于路书、其他运动。只保存为路线。",Sunny,14)
                Field(name,"路线名称"){name=it.take(60)}
                Action("保存为私人路线",Modifier.fillMaxWidth(),Ic.Trail,Soft,Paper,enabled=name.isNotBlank() && !busy){
                    pending=null
                    work{
                        val id=withContext(Dispatchers.IO){db.storeRoute(name,track.points)}
                        nav.open("private/$id")
                    }
                }
            }
        }
    }
}

@Composable
internal fun PrivateRoutePage(id:Long){
    val nav=LocalNav.current
    val db=nav.tracker.db
    val scope=rememberCoroutineScope()
    val start=rememberGpsStart("private/$id",privateId=id)
    var refresh by remember{mutableIntStateOf(0)}
    var removing by remember{mutableStateOf(false)}
    val route by produceState<LocalRoute?>(null,id,refresh){value=withContext(Dispatchers.IO){db.routes().find{it.id==id}}}
    val points by produceState<List<Fix>?>(null,id){value=withContext(Dispatchers.IO){db.route(id)}}
    Column(Modifier.fillMaxSize().navigationBarsPadding()){
        Bar("私人路线",nav::back)
        val path=points
        val row=route
        if(path!=null && row!=null) LazyColumn(contentPadding=PaddingValues(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            item {
                Label(row.name,21,bold=true,lines=2)
                Label(decimal(row.meters/1000,2)+" km · 仅本机",14,Body)
                Gap(12)
                TracePlot(path,Modifier.fillMaxWidth().height(286.dp).panel(20),bright=Daylight)
                Gap(12)
                TextBlock("跟骑会显示路线和偏航提醒。请确认道路允许通行，留意实际路况。",Muted,14)
            }
            item { Action(if(nav.tracker.current==null)"沿路线骑行" else "请先结束当前骑行",Modifier.fillMaxWidth(),Ic.Nav,
                enabled=nav.tracker.ready && nav.tracker.current==null,action=start) }
            item { RowItem(Ic.Star,if(row.favorite)"取消收藏" else "收藏并置顶"){
                scope.launch{withContext(Dispatchers.IO){db.writableDatabase.execSQL("UPDATE private_routes SET favorite=1-favorite WHERE id=?",arrayOf(id))};refresh++}
            } }
            item{RowItem(Ic.Share,"投稿到公开路线","先裁剪预览，再单独确认"){nav.open("submit/$id")}}
            if(nav.tracker.current?.setup?.privateId!=id)item{RowItem(Ic.Trash,"删除本机路线",color=Alert){removing=true}}
        }
    }
    if(removing) Confirm("删除私人路线？","原始骑行和已投稿的副本将保留。","删除",{removing=false}){
        scope.launch{withContext(Dispatchers.IO){db.writableDatabase.delete("private_routes","id=?",arrayOf(id.toString()))};nav.back()}
    }
}
