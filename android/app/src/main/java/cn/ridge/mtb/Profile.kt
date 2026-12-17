package cn.ridge.mtb

import androidx.compose.foundation.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.*
import kotlinx.coroutines.*


@Composable
fun Teams() = TeamDirectory()

@Composable
fun Profile(){
    val n=LocalNav.current
    val db=n.store
    val prepareGear=n.atRoot && n.tab==Tab.Me && n.tracker.current==null
    LaunchedEffect(prepareGear){
        if(prepareGear){
            delay(520)
            prepareGearEngine(n.app)
        }
    }
    val links=if(BuildConfig.DEVICE_LAB && n.tracker.history.isNotEmpty())rememberRideLinks() else emptyMap()
    val list=n.tracker.history.filter{(!BuildConfig.DEVICE_LAB || it.id in links) && !it.simulated(links[it.id]?.source)}
    var offline by rememberSaveable{mutableStateOf(false)}
    val off=allTrails.filter{db.flag("offline-${it.id}")}
    val following=samples.distinctBy{it.author}.count{db.follows(it)}
    val posts=db.posts()
    val saves=posts.count{db.flag("save-${it.id}")}+allTrails.count{db.flag("trail-${it.id}")}
    var appearance by rememberSaveable{ mutableStateOf(false) }
    if(appearance)AppearancePicker(db){appearance=false}
    Column {
        Bar("我的"){
            ToolbarButton(Ic.Appearance,"外观"){appearance=true}
            ToolbarButton(Ic.Settings,"设置"){n.open("settings")}
        }
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal=16.dp)){
            Column(Modifier.fillMaxWidth().panel(20)){
                Box(Modifier.padding(horizontal=15.dp)){RiderIdentity(n.atRoot && n.tab==Tab.Me)}
                if(BuildConfig.DEVICE_LAB){
                    GroupDivider()
                    GroupRow(Ic.Cloud,"测试上传与恢复"){n.open("backup")}
                }
            }
            AppNotice()
            Gap(14)
            RideSummary(list){n.open("insights")}
            Gap(16)
            Column(Modifier.fillMaxWidth().panel(19)){
                val demos=n.tracker.history.size-list.size
                GroupRow(Ic.Clock,"骑行历史",if(demos>0)"${list.size} 次 · 模拟 $demos 次" else "${list.size} 次"){n.open("history")}
                GroupDivider()
                GroupRow(Ic.Chart,"骑行分析 · Pro","免费内测"){n.open("insights")}
                GroupDivider()
                GroupRow(Ic.Bike,"骑行偏好",db.rideSetup().let{"${it.mode.label} · ${it.bike}"}){n.open("welcome")}
                GroupDivider()
                GroupRow(Ic.File,"装备手册","选配与车库"){n.open("gear")}
            }
            Gap(16)
            Column(Modifier.fillMaxWidth().panel(19)){
                GroupRow(Ic.Save,"我的收藏",saves.toString()){n.open("saved")}
                GroupDivider()
                GroupRow(Ic.Download,"离线路线","${off.size} 条"){offline=true}
                GroupDivider()
                GroupRow(Ic.Edit,"草稿箱"){n.open("drafts")}
                if(following>0){
                    GroupDivider()
                    GroupRow(Ic.Team,"关注的骑友",following.toString()){n.open("following")}
                }
            }
            if(!BuildConfig.DEVICE_LAB) Column(Modifier.fillMaxWidth().padding(top=16.dp).panel(19)){
                RowItem(Ic.Me,"个人主页","查看资料和已发布的动态"){n.open("profile/0")}
                RuleLine(Modifier.padding(horizontal=17.dp))
                RowItem(Ic.Edit,"编辑个人资料","修改头像、封面、昵称和签名"){n.open("editProfile")}
            }
            Spacer(Modifier.height(LocalDockSpace.current+12.dp))
        }
    }
    if(offline)Sheet("离线路线",{offline=false}){
        if(off.isEmpty())Empty(Ic.Download,"还没有离线路线","在路线详情中点「离线」，就能把路线加入这里。","浏览路线"){offline=false;n.root(Tab.Routes)}
        off.forEach{t->ShortTrail(t)}
    }
}

@Composable
internal fun RiderSettings(){
    val n=LocalNav.current
    val db=n.store
    var city by rememberSaveable{mutableStateOf(false)}
    var mapAccess by remember{mutableStateOf(false)}
    var revokeGps by remember{mutableStateOf(false)}
    if(revokeGps)Confirm("撤回精确轨迹记录授权？","将暂停正在进行的 GPS 骑行。再次开始需重新同意。已保存的骑行不会删除，自动备份可在轨迹备份中单独关闭。","撤回",{revokeGps=false}){
        if(n.tracker.current?.isDemo==false)n.tracker.pause()
        db.set("gps-consent-v1",false)
        revokeGps=false
    }
    var appearance by rememberSaveable{mutableStateOf(false)}
    val contrast=db.flag("contrast")
    val style=db.dockStyle
    var pickingDock by rememberSaveable{mutableStateOf(false)}
    if(pickingDock)Sheet("导航栏样式",{pickingDock=false}){
        Column(Modifier.selectableGroup()){
            DockStyle.entries.forEach { option ->
                val day=Daylight
                val surface=remember(day,contrast,option){NavigationGlass(day,contrast,option==DockStyle.SILVER)}
                Row(Modifier.fillMaxWidth().selectable(option==style,role=Role.RadioButton){
                    db.dockStyle=option
                    pickingDock=false
                }.padding(horizontal=18.dp,vertical=10.dp),verticalAlignment=V){
                    if(option==DockStyle.SOLID){
                        Row(Modifier.size(98.dp,44.dp).panel(10,LocalRidgeColors.current.dockBackground())){
                            Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.Center){
                                Box(Modifier.align(Alignment.TopCenter).size(22.dp,3.dp).panel(2,Accent))
                                Glyph(Ic.Comment,20,Accent)
                            }
                            Box(Modifier.weight(1f).fillMaxHeight(),contentAlignment=Alignment.Center){
                                Glyph(Ic.Map,19,Muted)
                            }
                        }
                    }else Row(Modifier.panel(28,surface.plain).background(surface.track).padding(4.dp),verticalAlignment=V){
                        Box(Modifier.size(49.dp,36.dp).panel(20,surface.plain).background(surface.lens),contentAlignment=Alignment.Center){
                            Glyph(Ic.Comment,20,surface.active,true)
                        }
                        Gap(9);Glyph(Ic.Map,19,surface.normal);Gap(13)
                    }
                    Gap(14)
                    Column(Modifier.weight(1f)){
                        Label(option.title,16,Paper,true)
                        Label(if(option==DockStyle.SOLID)"固定在内容下方" else "悬浮玻璃底栏",13,Muted,lines=2)
                    }
                    if(option==style)Glyph(Ic.Check,20,Accent)
                }
            }
        }
        TextBlock("路线难度筛选会随导航栏一起切换。",Muted,13,Modifier.padding(horizontal=19.dp,vertical=10.dp))
    }
    Column(Modifier.fillMaxSize()){
        Bar("设置",n::back)
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal=17.dp)){
            Gap(6)
            Column(Modifier.fillMaxWidth().panel(19)){
                Box(Modifier.padding(horizontal=16.dp,vertical=9.dp)){RiderIdentity(n.top=="settings")}
                if(!BuildConfig.DEVICE_LAB) {
                    RuleLine(Modifier.padding(horizontal=17.dp))
                    RowItem(Ic.Edit,"编辑个人资料","更换头像、主页封面、昵称和签名"){n.open("editProfile")}
                    RuleLine(Modifier.padding(horizontal=17.dp))
                    RowItem(Ic.Me,"查看我的主页"){n.open("profile/0")}
                    RuleLine(Modifier.padding(horizontal=17.dp))
                    SafetySettingsRow()
                }
            }
            Gap(16)
            Column(Modifier.fillMaxWidth().panel(19)){
                GroupRow(Ic.Appearance,"外观",Appearance.read(db).title){appearance=true}
                GroupDivider()
                GroupRow(Ic.Layers,"导航栏样式",style.title){pickingDock=true}
                GroupDivider()
                Row(Modifier.fillMaxWidth().toggleable(contrast,role=androidx.compose.ui.semantics.Role.Switch){
                    db.set("contrast",it)
                }.padding(14.dp,10.dp),verticalAlignment=V){
                    GroupSymbol(Ic.Badge)
                    Gap(13)
                    Column(Modifier.weight(1f)){
                        Label("户外高对比",16)
                        Gap(2)
                        Label(if(style==DockStyle.SOLID)"增强文字与图标对比度" else "增强对比度并关闭底栏透明效果",13,Muted,lines=2)
                    }
                    Gap(7)
                    Switch(checked=contrast,onCheckedChange=null,colors=SwitchDefaults.colors(
                        checkedThumbColor=Color.White,checkedTrackColor=Color(0xff28b65c),
                        uncheckedTrackColor=Soft,uncheckedThumbColor=Color.White,uncheckedBorderColor=Color.Transparent))
                }
            }
            Gap(16)
            Column(Modifier.fillMaxWidth().panel(19)){
                GroupRow(Ic.Bike,"骑行偏好",db.rideSetup().let{"${it.mode.label} · ${it.bike}"}){n.open("welcome")}
                GroupDivider()
                GroupRow(Ic.Pin,"路线城市",db.city){city=true}
                GroupDivider()
                if(BuildConfig.MAPBOX_AVAILABLE){
                    GroupRow(Ic.Map,"在线地图",note=if(db.mapAllowed())"已开启 · Mapbox" else "已关闭 · 仅显示轨迹和位置"){mapAccess=true}
                    GroupDivider()
                }
                val granted=db.flag("gps-consent-v1")
                GroupRow(Ic.Lock,"精确轨迹记录",note=if(granted)"已同意 · 点此撤回" else "未授权 · 下次记录前单独确认"){
                    if(granted)revokeGps=true else n.root(Tab.Start)
                }
                GroupDivider()
                GroupRow(Ic.Cloud,"轨迹备份",note="自动同步、恢复报告和导出 GPX"){n.open("backup")}
            }
            Gap(16)
            Column(Modifier.fillMaxWidth().panel(19)){
                GroupRow(Ic.Download,"版本与更新",note=releaseDetail()){n.open("updates")}
                GroupDivider()
                GroupRow(Ic.Info,"关于与隐私"){n.open("about")}
            }
            Gap(24)
        }
    }
    if(mapAccess)MapAccessSheet({mapAccess=false})
    if(appearance)AppearancePicker(db){appearance=false}
    if(city)CityPicker{city=false}
}

@Composable
fun MyCollection(kind:String) {
    val n=LocalNav.current
    val db=n.store
    val rows=db.posts().filter{p->when(kind){
        "following"->db.follows(p)
        else->db.flag("save-${p.id}")
    }}
    val routes=if(kind=="saved")allTrails.filter{db.flag("trail-${it.id}")}else emptyList()
    val title=if(kind=="following")"关注的骑友" else "我的收藏"
    Column{
        Bar(title,n::back)
        LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(bottom=LocalDockSpace.current)){
            if(routes.isNotEmpty())item{SectionHead("路线")}
            items(routes){ShortTrail(it)}
            if(kind=="saved" && rows.isNotEmpty())item{SectionHead("动态")}
            items(rows,key={it.id}){p->
                if(kind=="following"){
                    Row(Modifier.fillMaxWidth().touch{n.post(p.id)}.padding(19.dp,13.dp),verticalAlignment=V){
                        Avatar(p.avatar);Gap(13)
                        Column(Modifier.weight(1f)){
                            Label(p.author,16,Paper,true);Gap(3);Label(p.title,13,Muted)
                        }
                        Chip("已关注",false){db.follow(p,false)}
                    }
                }else{PostView(p);RuleLine()}
            }
            if(rows.isEmpty() && routes.isEmpty())item{
                Empty(when(kind){"saved"->Ic.Save;"following"->Ic.Team;else->Ic.Comment},
                    if(kind=="following")"还没有关注骑友" else "还没有收藏",
                    if(kind=="following")"已关注的骑友会出现在这里。" else "在路线详情中点「收藏」，就能在这里找到它。",
                    if(kind=="following")"浏览社区" else "浏览路线"){n.root(if(kind=="following")Tab.Feed else Tab.Routes)}
            }
        }
    }
}

@Composable
fun About(){
    val n=LocalNav.current
    val ctx=LocalContext.current
    var show by rememberSaveable{mutableStateOf(false)}
    var privacy by remember { mutableStateOf(false) }
    Column{
        Bar("关于与隐私",n::back)
        Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(19.dp)) {
            Logo();Gap(6)
            Label("版本 ${BuildConfig.VERSION_NAME}",14,Muted)
            Gap(16)
            RowItem(Ic.Download,"版本与更新",releaseDetail()){n.open("updates")}
            RuleLine()
            RowItem(Ic.Badge,"登录与隐私","查看手机号的用途和处理方式"){privacy=true}
            RuleLine()
            val weather=if(BuildConfig.PREVIEW_WEATHER)
                "内置路线会自动查询选点天气。当前位置、导入的路线和个人轨迹需点「查询此处天气」后才会查询。查询会向${serviceRegion}发送保留两位小数的经纬度和应用渠道，不附带账号或整条轨迹。山间天气请以当地预警和现场情况为准。"
                else "出发前请查看当地天气预报。"
            if(BuildConfig.MAPBOX_AVAILABLE){
                Gap(20);Label("在线地图",17,Paper,true);Gap(7)
                TextBlock(mapDetails+mapChoices,Body,14)
                MapPrivacyLink()
            }
            val info=listOf(
                "版本与更新" to "检查更新会按安装渠道获取版本、公告和功能开放状态。默认不自动检查。你可以在设置中开启或关闭。",
                "安装使用统计" to usageDetails,
                "账号活跃统计" to "成功使用需要登录的在线服务后，RIDGE 按账号和日期统计活跃人数，每个账号每天只计一次。记录保存在${serviceRegion}，保留 35 天。注销账号后会删除相应记录。此项与可选的安装使用统计分开计算。",
                "个人主页" to "保存后，昵称、头像、主页封面和签名会保存在${serviceRegion}。登录骑友可从动态或评论查看你的主页和已发布动态。手机号、私人骑行记录和草稿不会显示在主页上。",
                "本机记录和草稿" to "骑行记录、照片和草稿保存在这台手机上。退出或更换账号后，仍能在这台手机上看到。草稿只有在你点「发布」后才会上传。",
                "路线投稿" to "先在本机裁剪并预览。单独确认后才将公开的坐标、名称、城市、难度和类型提交审核。通过后任何人可以保存，撤回后目录将移除，已保存的副本无法召回。",
                "骑行分析" to "同路线比对与周期报告只在本机计算。参与三周内测需主动选择，可在分析页面清除本机体验记录。分享卡片不包含坐标。",
                "轨迹备份" to "手动或经单独同意自动备份，包含轨迹、车型和分趟成绩，保存在${serviceRegion}。只有登录同一账号才能查看、取回或删除备份。删除手机上的记录不会删除备份。",
                "骑友圈" to "你在骑友圈发布的图文和评论对登录用户可见。发布时点「添加当前位置」才会定位，位置按经纬度 0.1° 网格显示。照片会移除拍摄信息，画面仍可能透露位置。发布前请检查画面、文字和位置。",
                "车队" to "创建的车队和加入状态随账号同步。队名、地区和简介对登录用户可见。队员名单和约骑详情仅队友可见。队内使用骑友编号。",
                "定位与记录" to "无需登录。开始骑行前请允许使用精确位置。锁屏或切换应用后仍会记录。暂停或结束时停止记录轨迹，打开地图仍可查看自己的位置。请在安全地点停稳后再操作手机。",
                "记录精度" to "距离、爬升和速度根据手机定位估算。树木遮挡、山谷地形和省电设置都可能影响结果。长时间失去信号后，轨迹会分段显示。应用意外关闭后，未完成的骑行会以暂停状态恢复。",
                "地图和路线" to "离线时可查看计划路线和已骑轨迹，道路底图需要联网。导入 GPX 或 FIT 后，可选择保存成私人路线或将有时间的记录存入历史。内置路线未经实地核验，出发前请确认通行规定。",
                "天气预报" to weather+"标有「示例」的天气为模拟数据，请勿据此安排骑行。",
                "照片与分享" to "RIDGE 保存的照片副本会移除拍摄地点等原始信息。分享骑行摘要时只发送文字。导出的 GPX 包含精确位置和时间，请谨慎分享。",
                "删除数据" to "你可以在骑行报告或动态菜单中删除相应内容。卸载 RIDGE 会清除应用内的记录、照片副本和草稿，已发布的动态和资料会保留。已导出的 GPX 请到保存位置单独删除。"
            )
            info.forEach{(title,copy)->Gap(20);Label(title,17,Paper,true);Gap(7);TextBlock(copy,Body,14)}
            Gap(18)
            RowItem(Ic.File,"素材与开源许可"){show=true}
            Gap(14)
        }
    }
    if(privacy)LoginPrivacySheet { privacy=false }
    if(show)Sheet("素材与开源许可",{show=false}){
        val licenses=remember{listOf("credits.txt","Apache-2.0.txt","Inter-OFL.txt","Barlow-OFL.txt","BarlowSC-OFL.txt").joinToString("\n\n"){path->
            runCatching{ctx.assets.open(path).bufferedReader().use{it.readText()}}.getOrDefault("")
        }}
        TextBlock(licenses,Body,13,Modifier.padding(18.dp))
    }
}

