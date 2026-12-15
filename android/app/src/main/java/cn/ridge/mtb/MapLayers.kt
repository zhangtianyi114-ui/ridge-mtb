package cn.ridge.mtb

import androidx.compose.runtime.Composable

// Online map style is shared. Offline track-only mode stays local to its screen.
internal enum class BaseMap(val title:String,val detail:String) {
    TERRAIN("户外地形","道路、山地和等高线"),
    SATELLITE("卫星地图","卫星影像叠加道路和地名"),
    DARK("深色地图","适合夜间查看")
}
internal val Store.baseMap:BaseMap get()=BaseMap.entries.find{it.name==str("base-map")}
    ?:if(flag("terrainNight"))BaseMap.DARK else BaseMap.TERRAIN

@Composable
internal fun MapLayers(online:Boolean,close:()->Unit,offline:(()->Unit)?=null,connect:()->Unit={}){
    val store=LocalNav.current.store
    if(BuildConfig.MAPBOX_AVAILABLE && !store.mapAllowed()){
        MapAccessSheet(close,connect)
        return
    }
    Sheet("地图图层",close){
        if(BuildConfig.MAPBOX_AVAILABLE)BaseMap.entries.forEach { layer->
            RowItem(if(online && store.baseMap==layer)Ic.Check else Ic.Map,layer.title,layer.detail){
                store.set("base-map",layer.name)
                connect()
                close()
            }
        }
        if(offline!=null)RowItem(if(!online)Ic.Check else Ic.Trail,"离线轨迹图","只显示轨迹和位置"){
            offline()
            close()
        }
    }
}
