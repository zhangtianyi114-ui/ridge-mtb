package cn.ridge.mtb

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val checkedFormat=DateTimeFormatter.ofPattern("MM月dd日 HH:mm").withZone(ZoneId.of("Asia/Shanghai"))

@Composable
private fun ParkBadge(status:ParkCondition){
    val color=when(status){
        ParkCondition.OPEN->Accent
        ParkCondition.CLOSED->Alert
        ParkCondition.UNKNOWN->Body
    }
    Label(status.title,13,color,true,Modifier.panel(12,color.copy(.11f)).padding(10.dp,5.dp))
}

@Composable
internal fun ParkTrailSummary(row:CatalogRow.Trail,park:ParkTrail,now:Instant,connected:Boolean){
    val status=park.conditionAt(now,connected)
    Row(Modifier.fillMaxWidth(),verticalAlignment=V){
        Label(park.name+" · "+row.city,13,Body,true,Modifier.weight(1f),lines=2)
        Gap(8)
        ParkBadge(status)
    }
    Gap(7)
    Label(row.title,20,Paper,true,lines=3)
    Gap(6)
    Label("难度 ${row.difficulty}/5  ·  ${decimal(row.distance/1000.0,2)} km  ·  爬升 ${row.climb} m",14,Body,lines=2)
    val advisory=park.notice(now,connected)
    if(advisory.isNotEmpty()){
        Gap(9)
        Label(advisory,13,if(status==ParkCondition.CLOSED)Alert else Muted,lines=2)
    }
}

@Composable
internal fun ParkTrailPage(row:CatalogRow.Trail,park:ParkTrail,now:Instant,connected:Boolean,
                           loading:Boolean,online:Boolean,refresh:()->Unit){
    val track=park.track?:return
    val status=park.conditionAt(now,connected)
    val store=LocalNav.current.store
    val progress=rememberSaveable(row.id){mutableFloatStateOf(0f)}
    var expanded by rememberSaveable(row.id){mutableStateOf(false)}
    var layers by remember{mutableStateOf(false)}
    var offline by rememberSaveable{mutableStateOf(false)}
    var weather by remember{mutableStateOf(false)}
    val loc=rememberMapLocation(enabled=!weather)
    val shade=Night.copy(.89f)
    val scroll=rememberScrollState()
    BackHandler(enabled=expanded && !layers && !weather){expanded=false}
    Column(Modifier.fillMaxSize()){
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp).padding(bottom=10.dp),verticalAlignment=V){
            Label(row.title,20,Paper,true,Modifier.weight(1f),lines=2)
            Gap(10)
            ParkBadge(status)
        }
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().panel(22)){
            TrackSurface(track.path,!offline,Modifier.fillMaxSize(),follow=loc.following,request=loc.request,
                progress=progress,user=loc.fix,onBrowse={loc.pan()},onRestore={loc.recenter()},
                restoreDelay=recenterDelayMs(false,false))
            Row(Modifier.align(Alignment.TopEnd).padding(10.dp),horizontalArrangement=Arrangement.spacedBy(7.dp)){
                if(BuildConfig.MAPBOX_AVAILABLE)RoundIcon(Ic.Layers,"切换地图图层",bg=shade,tint=Snow){layers=true}
                RoundIcon(Ic.Expand,if(expanded)"收起地图" else "展开地图",bg=shade,tint=Snow){expanded=!expanded}
            }
            if(BuildConfig.MAPBOX_AVAILABLE && !store.mapAllowed() && maxHeight>=195.dp && maxWidth>=284.dp)
                OnlineMapButton(Modifier.align(Alignment.TopStart).padding(10.dp)){layers=true}
            if(maxHeight>=151.dp){
                Row(Modifier.align(Alignment.BottomEnd).padding(end=10.dp,bottom=40.dp),
                    horizontalArrangement=Arrangement.spacedBy(7.dp)){
                    if(loc.browsing)RecenterRoute(Modifier){loc.overview()}
                    else RoundIcon(Ic.Trail,"显示整条路线",bg=shade,tint=Snow){loc.overview()}
                    RoundIcon(Ic.Locate,"定位到我的位置",bg=shade,tint=if(loc.following)Lime else Snow){loc.locate()}
                }
            }
            if(maxHeight>=216.dp)MapLocationHint(loc,Modifier.align(Alignment.TopStart).padding(start=10.dp,top=62.dp,end=10.dp))
        }
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=V){
            Row(Modifier.weight(1f).heightIn(min=48.dp)
                .verticalPull(up=expanded,enabled={true},progress={},finish={if(it)expanded=!expanded})
                .touch(if(expanded)"展开路线详情" else "收起路线详情"){expanded=!expanded},verticalAlignment=V){
                Label(if(expanded)"路线详情" else park.name,15,Paper,true,Modifier.weight(1f,fill=false))
                Gap(6);Glyph(Ic.Down,14,Body)
            }
            if(BuildConfig.PREVIEW_WEATHER){
                Row(Modifier.heightIn(min=48.dp).touch("沿途天气",weatherAction{weather=true})
                    .padding(start=10.dp),verticalAlignment=V){
                    SmallWeatherIcon(WeatherMode.Sky,18,Accent);Gap(5);Label("沿途天气",14,Accent,true)
                }
            }
        }
        AnimatedVisibility(!expanded,enter=slideInVertically(tween(195)){it/3}+fadeIn(tween(150)),exit=fadeOut(tween(100))){
            Column(Modifier.fillMaxWidth().fillMaxHeight(.4f).verticalScroll(scroll)
                .padding(horizontal=16.dp).padding(bottom=18.dp)){
                val notice=if(loading && status!=ParkCondition.CLOSED)"正在确认车场路况…" else park.notice(now,connected)
                if(notice.isNotEmpty()){
                    TextBlock(notice,if(status==ParkCondition.CLOSED)Alert else Body,14)
                    Gap(8)
                }
                Label("${row.city}  ·  难度 ${row.difficulty}/5  ·  爬升 ${row.climb} m",14,Body,lines=2)
                Gap(10)
                fun seek(at:Float){
                    if(loc.following || loc.browsing)loc.overview()
                    progress.floatValue=at
                }
                track.elevation?.let{TrackElevation(track.path,it,progress,overview=true,seek=::seek)}
                Row(Modifier.fillMaxWidth(),verticalAlignment=V){
                    Slider(progress.floatValue,::seek,Modifier.weight(1f).desc("选择沿途位置"),
                        colors=SliderDefaults.colors(thumbColor=Accent,activeTrackColor=Accent,inactiveTrackColor=Rule))
                    Gap(10)
                    Label(decimal(track.path.meters*progress.floatValue/1000,2)+" / "+decimal(row.distance/1000.0,2)+" km",13,Paper,true)
                }
                RuleLine()
                Row(Modifier.fillMaxWidth().heightIn(min=46.dp),verticalAlignment=V){
                    Label("路况更新于 "+checkedFormat.format(park.checkedAt),13,Muted,mod=Modifier.weight(1f),lines=2)
                    when{
                        !online->Label("联网后更新",13,Muted)
                        loading->Label("更新中…",13,Muted)
                        else->Label(if(connected)"刷新路况" else "重试",14,Accent,true,
                            Modifier.touch("刷新路况",refresh).padding(6.dp,13.dp))
                    }
                }
                if(row.text.isNotBlank()){
                    Gap(4);TextBlock(row.text,Body,15)
                }
            }
        }
    }
    if(layers)MapLayers(!offline,{layers=false},{offline=true;loc.overview()}){offline=false}
    if(weather)RouteWeatherSheet(track.path,progress.floatValue,false,publicRoute=true,park=row){weather=false}
}
