package cn.ridge.mtb

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val NOTICE_READ="release-read-v1"
private val ignoredKey="release-ignore-v1-"+BuildConfig.DISTRIBUTION
private val clock=DateTimeFormatter.ofPattern("M 月 d 日 HH:mm")
private val channelName get()=when(BuildConfig.DISTRIBUTION){
    "preview"->"预览版"
    "play"->"Google Play"
    "china"->"华为应用市场"
    else->"Android"
}
private val AppRelease.newer get()=available(BuildConfig.VERSION_CODE)
private val AppRelease.strong get()=recommended(BuildConfig.VERSION_CODE)
private fun AppRelease.summary()=if(strong)"建议更新到 $name" else "发现新版本 $name"

private fun Context.openRelease(release:AppRelease){
    val latest=ReleaseState.current?.config?.update
    if(release!=latest || !release.newer || !trustedRelease(BuildConfig.DISTRIBUTION,release.code,release.url)){
        hint("更新信息已过期，请重新检查")
        return
    }
    val intent=Intent(Intent.ACTION_VIEW,Uri.parse(release.url)).addCategory(Intent.CATEGORY_BROWSABLE)
    runCatching{startActivity(intent)}.onFailure{hint("未找到能打开此链接的应用")}
}

internal fun releaseDetail():String {
    val update=ReleaseState.current?.config?.update
    return if(update!=null && update.newer)update.summary() else "当前版本 "+BuildConfig.VERSION_NAME
}

// Inline and dismissible. No modal on startup, recording, private content or
// navigation. A dismissed notice stays available in the update center.
@Composable
internal fun AppNotice(){
    val nav=LocalNav.current
    val db=nav.store
    val config=ReleaseState.current?.config?:return
    if(!nav.atRoot || nav.tracker.current!=null)return
    val release=config.update
    val showUpdate=release.newer && db.str(ignoredKey)!=release.code.toString()
    val showNotice=config.notice.isNotBlank() && db.str(NOTICE_READ)!=config.notice
    if(!showUpdate && !showNotice)return
    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=5.dp).panel(16,Moss),verticalAlignment=V){
        Row(Modifier.weight(1f).touch("查看版本与公告"){nav.open("updates")}
            .padding(start=13.dp,top=11.dp,bottom=11.dp),verticalAlignment=V){
            Glyph(if(showUpdate)Ic.Download else Ic.Bell,19,Accent)
            Gap(10)
            Column(Modifier.weight(1f)){
                if(showUpdate)Label(release.summary(),14,Accent,true)
                if(showNotice)Label(config.notice,13,Paper,lines=2)
                else Label("查看更新内容",12,Body)
            }
            Gap(5)
            Glyph(Ic.Arrow,14,Accent)
        }
        RoundIcon(Ic.Close,"关闭提醒",iconSize=16,tint=Body){
            if(showUpdate)db.set(ignoredKey,release.code.toString())
            if(showNotice)db.set(NOTICE_READ,config.notice)
        }
    }
}

@Composable
private fun SharingOption(title:String,detail:String,enabled:Boolean,choose:(Boolean)->Unit){
    Row(Modifier.fillMaxWidth().toggleable(enabled,role=Role.Switch,onValueChange=choose)
        .padding(horizontal=16.dp,vertical=14.dp),verticalAlignment=V){
        Column(Modifier.weight(1f)){
            Label(title,15,Paper,true,lines=2)
            Gap(4)
            TextBlock(detail,Muted,13)
        }
        Gap(12)
        Switch(enabled,onCheckedChange=null,colors=SwitchDefaults.colors(
            checkedThumbColor=OnPrimaryFill,checkedTrackColor=PrimaryFill,
            uncheckedTrackColor=Soft,uncheckedThumbColor=Muted))
    }
}

@Composable
private fun ReleaseStatus(db:Store){
    val checked=ReleaseState.current
    val update=checked?.config?.update
    val check=ReleaseState.checking
    val failed=ReleaseState.failed
    val new=update?.newer==true
    val scope=rememberCoroutineScope()
    val context=LocalContext.current
    val status=when{
        check->"正在检查更新…"
        failed && checked!=null->"检查失败，以下为上次结果"
        failed->"暂时无法检查更新，请稍后再试"
        new->update.summary()
        checked!=null->"暂无可用更新"
        else->"当前版本 "+BuildConfig.VERSION_NAME
    }
    Column(Modifier.fillMaxWidth().panel(23).padding(18.dp)){
        Logo()
        Gap(7)
        Label("$channelName  ·  ${BuildConfig.VERSION_NAME}  (${BuildConfig.VERSION_CODE})",13,Muted,lines=2)
        Gap(18)
        Row(verticalAlignment=V){
            if(check){
                CircularProgressIndicator(Modifier.size(16.dp),color=Accent,strokeWidth=2.dp)
                Gap(8)
            }else if(checked!=null || failed){
                Glyph(if(failed)Ic.Info else if(new)Ic.Download else Ic.Check,19,if(failed)Sunny else Accent)
                Gap(8)
            }
            Label(status,16,Paper,true,Modifier.weight(1f),lines=3)
        }
        if(checked!=null){
            val local=Instant.ofEpochMilli(checked.checkedAt).atZone(ZoneId.systemDefault()).format(clock)
            Gap(5);Label("上次检查  $local",12,Muted)
        }
        if(update!=null && update.newer){
            if(update.notes.isNotBlank()){
                Gap(14);TextBlock(update.notes,Body,14)
            }
            val preview=BuildConfig.DISTRIBUTION=="preview"
            Gap(14)
            Action(if(preview)"在浏览器中下载" else "前往$channelName",Modifier.fillMaxWidth(),Ic.Download,
                enabled=!check,height=48,textSize=15){context.openRelease(update)}
            if(preview){
                Gap(7);Label("下载地址为 trails.maplezhang.top，安装由你确认。",12,Muted,lines=3)
            }
            Gap(6)
            val ignored=db.str(ignoredKey)==update.code.toString()
            Row(Modifier.fillMaxWidth().heightIn(min=46.dp).touch{
                db.set(ignoredKey,if(ignored)"" else update.code.toString())
            },verticalAlignment=V,horizontalArrangement=Arrangement.Center){
                Label(if(ignored)"恢复此版本提醒" else "忽略此版本",14,Body,true)
            }
        }else Gap(16)
        Action(if(failed)"重新检查" else "检查更新",Modifier.fillMaxWidth(),
            bg=if(new)Soft else PrimaryFill,tint=if(new)Paper else OnPrimaryFill,
            enabled=!check,height=48,textSize=16){scope.launch{ReleaseState.check(db)}}
    }
}

@Composable
internal fun ControlCenter(){
    val nav=LocalNav.current
    val db=nav.store
    val cfg=ReleaseState.current?.config
    val automatic=db.flag(CHECK_AUTOMATICALLY)
    val reporting=db.sharingUse()
    var confirm by remember{mutableStateOf(false)}
    Column(Modifier.fillMaxSize()){
        Bar("版本与更新",nav::back)
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())
            .navigationBarsPadding().padding(horizontal=17.dp).padding(top=8.dp,bottom=24.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)){
            ReleaseStatus(db)
            if(cfg!=null){
                val paused=buildList{
                    if(!cfg.features.publishing)add("发布动态")
                    if(!cfg.features.teamCreation)add("创建车队")
                    if(!cfg.features.cloudBackup)add("轨迹备份")
                    if(!cfg.features.weather)add("查询天气")
                }
                if(cfg.notice.isNotBlank() || paused.isNotEmpty()){
                    Column(Modifier.fillMaxWidth().panel(19).padding(16.dp)){
                        Row(verticalAlignment=V){
                            Glyph(Ic.Bell,18,Accent);Gap(9);Label("公告",15,Paper,true)
                        }
                        if(cfg.notice.isNotBlank()){
                            Gap(9);TextBlock(cfg.notice,Body,14)
                        }
                        if(paused.isNotEmpty()){
                            Gap(9);TextBlock(paused.joinToString("、")+"暂不可用。",Body,14)
                        }
                    }
                }
            }
            Column(Modifier.fillMaxWidth().panel(19)){
                SharingOption("自动检查更新","打开 RIDGE 时，联网查看当前渠道的版本和公告。不会自动安装。",automatic){
                    db.set(CHECK_AUTOMATICALLY,it)
                }
                RuleLine(Modifier.padding(horizontal=16.dp))
                SharingOption("安装使用统计","帮助我们了解各版本的使用情况。关闭后停止上报，清除本机统计标识。",reporting){
                    if(it)confirm=true else db.shareUse(false)
                }
            }
            TextBlock("检查更新只查询当前渠道的发布信息，不会开启使用统计。",Muted,13,Modifier.padding(horizontal=4.dp))
        }
    }
    if(confirm)Sheet("开启安装使用统计？",{confirm=false}){
        Column(Modifier.padding(horizontal=20.dp)){
            TextBlock(usageDetails)
            Gap(14)
            Action("同意并开启",Modifier.fillMaxWidth()){
                db.shareUse(true)
                confirm=false
            }
            Gap(8)
            Action("暂不开启",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){confirm=false}
        }
    }
}

internal val usageDetails="默认关闭。开启后，RIDGE 在你使用应用时将版本号、安装渠道和随机生成的安装标识发送到${serviceRegion}，用于统计活跃安装数。统计不关联账号，不含手机号、位置和骑行轨迹。用于去重的标识会经过加密散列处理，保留 35 天。你可以随时关闭，关闭后会清除本机标识。"
