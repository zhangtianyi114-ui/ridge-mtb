package cn.ridge.mtb

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.UUID

@Composable
internal fun TeamDirectory() {
    val nav = LocalNav.current
    val visible = nav.atRoot && nav.tab == Tab.Teams
    // Warm-up of a hidden dock tab must never start account reads or searches.
    // Keep the outgoing page only through the dock's short slide animation.
    var mounted by remember { mutableStateOf(visible) }
    LaunchedEffect(visible) {
        if (!visible) delay(320)
        mounted = visible
    }
    if (visible || mounted) {
        if (BuildConfig.DEVICE_LAB) LabTeams() else TeamScreen(visible)
    }
}

@Composable
private fun LabTeams(){
    val nav=LocalNav.current
    Column{
        Bar("车队")
        LazyColumn(contentPadding=PaddingValues(start=16.dp,end=16.dp,bottom=LocalDockSpace.current)){
            item{
                Column(Modifier.fillMaxWidth().panel(22)){
                    Thumb(R.drawable.start_friends,Modifier.fillMaxWidth().aspectRatio(1.85f))
                    Column(Modifier.padding(18.dp)){
                        Label("车队功能暂未开放",20,bold=true)
                        Gap(8)
                        TextBlock("本轮联网内测只开放模拟骑行备份与恢复。你可以先浏览示例路线，或体验模拟试骑。",Muted)
                        Gap(16)
                        Action("浏览路线",Modifier.fillMaxWidth(),Ic.Map){nav.root(Tab.Routes)}
                    }
                }
            }
        }
    }
}

@Composable
private fun TeamScreen(visible: Boolean) {
    val context = LocalContext.current
    val api = remember { TeamApi(context) }
    val canCreate = currentFeatures().teamCreation
    val focus = LocalFocusManager.current
    var signedOut by remember { mutableStateOf(false) }
    var authorized by remember { mutableStateOf(false) }
    var mine by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var creating by remember { mutableStateOf(false) }
    var selected by remember { mutableLongStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var cursor by remember(query, mine) { mutableLongStateOf(0) }
    var page by remember(query, mine) { mutableStateOf(TeamList(emptyList(), 0)) }
    var loading by remember(query, mine) { mutableStateOf(true) }
    var error by remember(query, mine) { mutableStateOf("") }
    val scroll = rememberLazyListState()
    fun refresh() { cursor = 0; revision++ }
    fun signOut() {
        signedOut = true
        authorized = false
        selected = 0
        creating = false
        mine = false
        query = ""
        page = TeamList(emptyList(), 0)
    }
    fun openForm() {
        if (!canCreate) return
        focus.clearFocus()
        creating = true
    }
    LifecycleResumeEffect(Unit) {
        refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(visible, signedOut, query, mine, cursor, revision) {
        if (!visible || signedOut) return@LaunchedEffect
        loading = true
        error = ""
        try {
            if (cursor == 0L) {
                scroll.scrollToItem(0)
                if (query.isNotBlank()) delay(420)
            }
            val result = api.list(query, mine, cursor)
            authorized = true
            page = if (cursor == 0L) result
                else TeamList((page.items + result.items).distinctBy { it.id }, result.cursor)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if ((e as? TeamError)?.status == 401) signOut() else error = teamMessage(e)
        } finally {
            loading = false
        }
    }

    Column(Modifier.fillMaxSize()) {
        Bar("车队") {
            if (authorized) {
                Label("刷新", 14, Body, true, Modifier.touch { if (!loading) refresh() }.padding(12.dp))
                if (canCreate) Action("创建车队", Modifier.padding(end = 6.dp), Ic.Plus, height = 44, textSize = 14, action = ::openForm)
            }
        }
        if (!canCreate) TextBlock("暂时无法创建车队，仍可搜索和加入已有车队。", Muted, 14, Modifier.padding(16.dp, 8.dp))
        if (signedOut) {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(
                start = 18.dp, end = 18.dp, top = 14.dp, bottom = LocalDockSpace.current
            )) {
                item {
                    Column(Modifier.fillMaxWidth().panel(22)) {
                        Thumb(R.drawable.start_friends, Modifier.fillMaxWidth().aspectRatio(1.95f))
                        Column(Modifier.padding(20.dp)) {
                            Label("和队友一起骑", 21, bold = true, lines = 2)
                            Gap(10)
                            TextBlock(if (canCreate) "登录后，按城市或队名查找车队。也可以创建车队，约好时间和集合地点。" else "登录后，按城市或队名查找车队。")
                            Gap(16)
                            AccountEntry { signedOut = false; refresh() }
                        }
                    }
                    Gap(16)
                    TextBlock("队员名单和约骑详情仅队友可见。加入车队不会共享你的位置或轨迹。", Muted, 13)
                }
            }
        } else {
            if (authorized) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    Field(query, "搜车队名或城市", search = true) {
                        if (validTeamText(it, 0, 48) && it.length <= 96) query = it
                    }
                    Gap(10)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Chip("全部车队", !mine) { mine = false; focus.clearFocus() }
                        Chip("已加入", mine) { mine = true; focus.clearFocus() }
                    }
                }
            }
            LazyColumn(
                Modifier.fillMaxSize(), state = scroll,
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = LocalDockSpace.current),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (error.isNotEmpty()) item {
                    TextBlock(error, Sunny)
                    Gap(10)
                    Action("重新加载", Modifier.fillMaxWidth(), bg = Soft, tint = Paper) { revision++ }
                }
                if (!loading && page.items.isEmpty() && error.isEmpty()) item {
                    when {
                        query.isNotBlank() -> Empty(Ic.Search, "没找到匹配的车队", "换个队名或城市试试。", "清空搜索") { query = "" }
                        mine -> Empty(Ic.Team, "还没加入车队", "先看看有哪些车队。", "查看全部车队") { mine = false }
                        !canCreate -> TextBlock("还没有车队。", Muted, 14)
                        else -> Empty(Ic.Team, "还没有车队", "建一支车队，邀请骑友搜索队名加入。", "创建车队", ::openForm)
                    }
                }
                items(page.items, key = { it.id }) { team ->
                    Column(Modifier.fillMaxWidth().panel(20).touch("查看${team.name}") {
                        focus.clearFocus()
                        selected = team.id
                    }.padding(16.dp)) {
                        Row(verticalAlignment = V) {
                            Box(Modifier.size(44.dp).panel(15, Moss), contentAlignment = androidx.compose.ui.Alignment.Center) {
                                Glyph(Ic.Team, 23, Accent)
                            }
                            Gap(12)
                            Column(Modifier.weight(1f)) {
                                Label(team.name, 17, bold = true, lines = 2)
                                Gap(3)
                                Label("${team.city}  ·  ${team.count} 位骑友", 13, Muted, lines = 2)
                            }
                            if (team.joined) {
                                Tag(if (team.captain) "队长" else "已加入")
                                Gap(6)
                            }
                            Glyph(Ic.Arrow, 16, Muted)
                        }
                        if (team.intro.isNotEmpty()) {
                            Gap(12)
                            Label(team.intro, 14, Body, lines = 3)
                        }
                    }
                }
                if (loading) item { TeamLoading() }
                else if (page.cursor > 0 && error.isEmpty()) item {
                    Action("更多车队", Modifier.fillMaxWidth(), bg = Soft, tint = Paper) { cursor = page.cursor }
                }
            }
        }
    }
    if (visible && creating) CreateTeamSheet(api, { creating = false }, ::signOut) { id ->
        creating = false
        query = ""
        mine = true
        refresh()
        selected = id
        context.hint("车队已创建")
    }
    if (visible && selected > 0) TeamDetailSheet(api, selected, { selected = 0 }, ::signOut, ::refresh)
}

@Composable
private fun TeamLoading() {
    Box(Modifier.fillMaxWidth().padding(18.dp), contentAlignment = androidx.compose.ui.Alignment.Center) {
        CircularProgressIndicator(Modifier.size(24.dp), color = Accent, strokeWidth = 2.dp)
    }
}

@Composable
private fun CreateTeamSheet(api: TeamApi, close: () -> Unit, signOut: () -> Unit, created: (Long) -> Unit) {
    val canCreate = currentFeatures().teamCreation
    var draft by remember { mutableStateOf(TeamDraft()) }
    var submitting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val key = remember(draft) { UUID.randomUUID().toString() }
    fun edit(next: TeamDraft) {
        if (!submitting) {
            draft = next
            error = ""
        }
    }
    Sheet("创建车队", { if (!submitting) close() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Gap(8)
            Field(draft.name, "车队名，2 至 30 个字") { if (it.codePointCount(0, it.length) <= 30) edit(draft.copy(name = it)) }
            Gap(10)
            Field(draft.city, "常骑城市或地区，最多 24 个字") { if (it.codePointCount(0, it.length) <= 24) edit(draft.copy(city = it)) }
            Gap(10)
            Field(draft.intro, "介绍常骑路线、节奏或骑行偏好（选填）", multi = true) {
                if (it.codePointCount(0, it.length) <= 180) edit(draft.copy(intro = it))
            }
            Gap(6)
            Label("${draft.intro.codePointCount(0, draft.intro.length)} / 180", 12, Muted)
            Gap(10)
            TextBlock("登录的骑友都能看到这些信息并直接加入。请勿填写手机号或家庭住址。", Muted, 13)
            if (error.isNotEmpty()) { Gap(12); TextBlock(error, Sunny) }
            Gap(18)
            if (!canCreate) TextBlock("暂时无法创建车队，请稍后再试。", Sunny, 14)
            Action(if (submitting) "正在创建" else "创建车队", Modifier.fillMaxWidth(), enabled = canCreate && !submitting && draft.valid()) {
                if (!submitting) {
                    submitting = true
                    error = ""
                    scope.launch {
                        try {
                            created(api.create(draft, key))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if ((e as? TeamError)?.status == 401) signOut() else error = teamMessage(e)
                        } finally {
                            submitting = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TeamDetailSheet(
    api: TeamApi, id: Long, close: () -> Unit, signOut: () -> Unit, refreshList: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember(id) { mutableStateOf<TeamDetail?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var cursor by remember { mutableLongStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }
    var confirming by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    fun refresh() { cursor = 0; revision++ }
    fun failure(e: Exception) {
        val issue = e as? TeamError
        when {
            issue?.status == 401 -> signOut()
            issue?.reason == "team_missing" -> {
                close()
                refreshList()
                context.hint(teamMessage(e))
            }
            else -> error = teamMessage(e)
        }
    }
    LaunchedEffect(id, cursor, revision) {
        error = ""
        loading = true
        try {
            val result = api.detail(id, cursor)
            val previous = page
            if (cursor > 0 && previous != null && result.team.joined) {
                if (previous.team != result.team) refresh()
                else page = result.copy(members = (previous.members + result.members).distinctBy { it.name })
            } else page = result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(e)
        } finally {
            loading = false
        }
    }
    fun change(team: TeamInfo) {
        if (working || loading) return
        working = true
        error = ""
        scope.launch {
            try {
                api.membership(team)
                refreshList()
                if (team.joined) {
                    close()
                    context.hint(if (team.count == 1) "车队已解散" else "已退出车队")
                } else {
                    context.hint("已加入车队")
                    page = null
                    refresh()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(e)
            } finally {
                working = false
            }
        }
    }
    var showOutings by remember(id) { mutableStateOf(false) }
    if (showOutings && page?.team?.joined == true) {
        TeamOutingSheet(api, id, { showOutings = false }, signOut) {
            showOutings = false
            page = null
            refresh()
            refreshList()
        }
        return
    }
    Sheet("车队详情", { if (!working) close() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            val result = page
            if (result != null) {
                val team = result.team
                Label(team.name, 22, bold = true, lines = 3)
                Gap(6)
                TextBlock("${team.city}  ·  ${team.count} 位骑友", Muted)
                if (team.intro.isNotEmpty()) { Gap(12); TextBlock(team.intro) }
                Gap(18)
                if (team.joined) {
                    Action("队内约骑", Modifier.fillMaxWidth(), Ic.Clock, enabled = !working && !loading) {
                        showOutings = true
                    }
                    Gap(12)
                    Row(verticalAlignment = V) {
                        Label("队员", 16, bold = true, mod = Modifier.weight(1f))
                        Label("刷新", 14, Accent, true, Modifier.touch { if (!working && !loading) refresh() }.padding(12.dp))
                    }
                    result.members.forEach { member ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 45.dp), verticalAlignment = V) {
                            Glyph(Ic.Me, 18, Muted)
                            Gap(9)
                            Label(member.name, 14, Paper, member.mine, Modifier.weight(1f))
                            if (member.mine) { Tag("我"); Gap(6) }
                            if (member.captain) Tag("队长")
                        }
                    }
                    if (result.cursor > 0 && !loading && error.isEmpty()) {
                        Action("更多队员", Modifier.fillMaxWidth(), bg = Soft, tint = Paper) { cursor = result.cursor }
                    }
                    Gap(12)
                    TextBlock("只向队友显示队内编号。邀请骑友时，告诉对方搜索车队名即可。", Muted, 13)
                    Gap(14)
                    Action(if (team.count == 1) "解散车队" else "退出车队", Modifier.fillMaxWidth(), bg = Soft,
                        tint = Alert, enabled = !working && !loading && error.isEmpty()) { confirming = true }
                    if (confirming) {
                        val last = team.count == 1
                        Confirm(if (last) "解散车队？" else "退出车队？", when {
                            last -> "你是最后一位队员。解散后，这支车队将无法恢复。"
                            team.captain -> "退出后，最早加入的队员会成为队长。"
                            else -> "退出后将无法查看队员列表，之后可以重新加入。"
                        } + " 未出发的约骑中，你的报名和你发起的活动都会取消。", if (last) "解散" else "退出", { confirming = false }) {
                            confirming = false
                            change(team)
                        }
                    }
                } else {
                    TextBlock("加入后可查看队员列表，队友也能看到你的队内编号。不会分享位置、轨迹或手机号。", Muted, 13)
                    Gap(14)
                    Action(if (working) "正在加入" else "加入车队", Modifier.fillMaxWidth(), Ic.Plus,
                        enabled = !working && !loading && error.isEmpty()) { change(team) }
                }
            }
            if (loading || working) TeamLoading()
            if (error.isNotEmpty()) {
                Gap(14)
                TextBlock(error, Sunny)
                Gap(10)
                Action("刷新车队", Modifier.fillMaxWidth(), bg = Soft, tint = Paper) { refresh(); refreshList() }
            }
        }
    }
}
