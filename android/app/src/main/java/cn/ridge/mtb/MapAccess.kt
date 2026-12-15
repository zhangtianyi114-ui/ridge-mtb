package cn.ridge.mtb

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.startup.AppInitializer
import com.mapbox.common.MapboxSDKCommonInitializer
import com.mapbox.maps.loader.MapboxMapsInitializer

// The old mapbox-live preference selects a layer, never SDK consent.
// Version this key if the purposes or categories of data change.
private const val MAP_CONSENT="online-map-consent-v1"
internal const val mapDetails="开启后，RIDGE 使用 Mapbox SDK 加载道路、地形和卫星图。Mapbox 会接收 IP 地址、设备和应用信息、地图浏览范围，可能在境外处理这些数据。允许定位后，SDK 默认还可能收集去标识化的位置和使用数据，用于改进地图。"
internal const val mapChoices="点在线地图上的信息按钮，可单独关闭 Mapbox 的数据收集。你也可以在「设置」中关闭在线地图，继续使用离线轨迹和骑行记录。"

internal fun useOnlineMap(supported:Boolean,consent:Boolean,selected:Boolean)=supported && consent && selected
internal fun Store.mapAllowed(selected:Boolean=true)=useOnlineMap(BuildConfig.MAPBOX_AVAILABLE,flag(MAP_CONSENT),selected)

// AndroidX caches successful initialization per process. Only call this on
// the main thread after an online map is requested, never on application start.
internal fun Store.startMapSdk(context:Context):Boolean {
    if(!mapAllowed())return false
    return try{
        val startup=AppInitializer.getInstance(context.applicationContext)
        startup.initializeComponent(MapboxSDKCommonInitializer::class.java)
        startup.initializeComponent(MapboxMapsInitializer::class.java)
        true
    }catch(_:Exception){false}
    catch(_:LinkageError){false}
}

@Composable
internal fun MapPrivacyLink(){
    val ctx=LocalContext.current
    Label("查看 Mapbox 隐私政策 ↗",14,Accent,true,
        Modifier.touch("查看 Mapbox 隐私政策"){
            runCatching{ctx.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse("https://www.mapbox.com/legal/privacy")))}
                .onFailure{ctx.hint("无法打开浏览器")}
        }.padding(vertical=14.dp))
}

@Composable
internal fun MapAccessSheet(close:()->Unit,connect:()->Unit={}){
    val db=LocalNav.current.store
    val enabled=db.mapAllowed()
    Sheet(if(enabled)"在线地图" else "开启在线地图？",close){
        Column(Modifier.padding(horizontal=20.dp)){
            TextBlock(mapDetails,Body,14)
            Gap(10)
            TextBlock(mapChoices,Body,14)
            MapPrivacyLink()
            if(enabled){
                TextBlock("关闭后，RIDGE 会切回离线轨迹图。完全退出并重新打开应用后，不再加载地图 SDK。",Muted,13)
                Gap(12)
                Action("关闭在线地图",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){
                    db.set(MAP_CONSENT,false)
                    close()
                }
            }else{
                Action("同意并开启",Modifier.fillMaxWidth()){
                    db.set(MAP_CONSENT,true)
                    connect()
                    close()
                }
                Gap(8)
                Action("继续使用离线轨迹图",Modifier.fillMaxWidth(),bg=Soft,tint=Paper,action=close)
            }
        }
    }
}

@Composable
internal fun OnlineMapButton(modifier:Modifier=Modifier,open:()->Unit){
    Row(modifier.panel(18,Night.copy(.9f)).touch("开启在线地图",open)
        .heightIn(min=44.dp).padding(horizontal=12.dp),verticalAlignment=V){
        Glyph(Ic.Map,16,Snow);Gap(6)
        Label("开启在线地图",13,Snow,true)
    }
}
