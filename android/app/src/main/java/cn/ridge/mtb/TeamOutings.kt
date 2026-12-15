package cn.ridge.mtb

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val teamDate = DateTimeFormatter.ofPattern("yyyy年M月d日 E", Locale.CHINA)
private val teamTime = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)
private val teamStart = DateTimeFormatter.ofPattern("M月d日 E HH:mm", Locale.CHINA)

@Composable
internal fun TeamOutingSheet(
    api: TeamApi, teamId: Long, close: () -> Unit, signOut: () -> Unit, lostMembership: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val zone = ZoneId.systemDefault()
    var page by remember { mutableStateOf(TeamOutings(emptyList(), 0)) }
    var cursor by remember { mutableLongStateOf(0) }
    var revision by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var working by remember { mutableStateOf(false) }
    var planning by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var cancel by remember { mutableStateOf<TeamOuting?>(null) }
    var now by remember { mutableLongStateOf(Instant.now().epochSecond) }
    fun refresh() { cursor = 0; revision++ }
    fun failure(e: Exception) {
        val issue = e as? TeamError
        when {
            issue?.status == 401 -> signOut()
            issue?.reason == "membership_required" -> {
                lostMembership()
                context.hint("你已不在这支车队中")
            }
            issue?.reason == "retry_conflict" -> error = "请刷新约骑列表，确认活动状态"
            else -> error = teamMessage(e)
        }
    }
    fun submit(message: String, request: suspend () -> Unit) {
        if (working) return
        working = true
        error = ""
        scope.launch {
            try {
                request()
                planning = false
                context.hint(message)
                refresh()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failure(e)
            } finally {
                working = false
            }
        }
    }
    fun respond(item: TeamOuting) {
        val message = when {
            item.organizing -> "约骑已取消"
            item.attending -> "已取消报名"
            else -> "报名成功"
        }
        submit(message) { api.respond(teamId, item) }
    }
    LifecycleResumeEffect(Unit) {
        if (!planning && !working) refresh()
        onPauseOrDispose { }
    }
    LaunchedEffect(Unit) {
        while (true) {
            now = Instant.now().epochSecond
            delay(15000)
        }
    }
    LaunchedEffect(revision, cursor) {
        error = ""
        loading = true
        try {
            val result = api.outings(teamId, cursor)
            page = if (cursor == 0L) result
                else result.copy(items = (page.items + result.items).distinctBy { it.event })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(e)
        } finally {
            loading = false
        }
    }
    if (planning) {
        TeamOutingForm(zone, working, error, now, { if (!working) { planning = false; error = "" } }) { draft, key ->
            submit("已发布约骑") { api.plan(teamId, draft, key) }
        }
        return
    }

    Sheet("队内约骑", { if (!working) close() }) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Row(verticalAlignment = V) {
                Label("即将出发 · ${zone.getDisplayName(TextStyle.FULL, Locale.CHINA)}", 13, Muted, mod = Modifier.weight(1f), lines = 2)
                Label("刷新", 14, Accent, true, Modifier.touch { if (!working && !loading) refresh() }.padding(12.dp))
            }
            Action("发起约骑", Modifier.fillMaxWidth(), Ic.Plus, enabled = !working && !loading && error.isEmpty()) {
                planning = true
            }
            if (working || loading) {
                Gap(12)
                CircularProgressIndicator(Modifier.size(24.dp), color = Accent, strokeWidth = 2.dp)
            }
            if (error.isNotEmpty()) {
                Gap(12)
                TextBlock(error, Sunny)
                Gap(8)
                Action("重新加载", Modifier.fillMaxWidth(), bg = Soft, tint = Paper) { refresh() }
            }
            val upcoming = page.items.filter { it.start > now }
            if (upcoming.isEmpty() && !loading && error.isEmpty()) {
                Gap(20)
                TextBlock("还没有约骑。选好时间和集合地点，约队友一起出发。", Muted, 14)
            }
            for (item in upcoming) {
                Gap(16)
                RuleLine()
                Gap(16)
                Row(verticalAlignment = V) {
                    Label(item.title, 18, if (item.canceled) Muted else Paper, true, Modifier.weight(1f), lines = 3)
                    Gap(8)
                    when {
                        item.canceled -> Tag("已取消", Muted, Soft)
                        item.organizing -> Tag("我发起的")
                        item.attending -> Tag("已报名")
                    }
                }
                Gap(8)
                TextBlock(teamStart.format(Instant.ofEpochSecond(item.start).atZone(zone)), if (item.canceled) Muted else Accent, 15)
                if (!item.canceled) {
                    Gap(6)
                    TextBlock("集合地点  " + item.meeting, Paper, 15)
                    if (item.notes.isNotEmpty()) { Gap(6); TextBlock(item.notes) }
                    Gap(8)
                    TextBlock("${item.host} 发起  ·  ${item.count} 人参加", Muted, 13)
                    Gap(12)
                    val action = when {
                        item.organizing -> "取消约骑"
                        item.attending -> "取消报名"
                        else -> "报名参加"
                    }
                    Action(action, Modifier.fillMaxWidth(), bg = if (item.attending) Soft else Moss,
                        tint = if (item.organizing) Alert else Accent, height = 46, textSize = 14,
                        enabled = !working && !loading && error.isEmpty()) {
                        if (item.organizing) cancel = item else respond(item)
                    }
                }
            }
            if (page.cursor > 0 && !loading && !working && error.isEmpty()) {
                Gap(18)
                Action("更多约骑", Modifier.fillMaxWidth(), bg = Soft, tint = Paper) { cursor = page.cursor }
            }
            Gap(12)
        }
    }
    cancel?.let { item ->
        Confirm("取消这次约骑？", "取消后，队友会在约骑列表看到「已取消」。请另行通知已报名的队友。", "取消约骑",
            { cancel = null }) { cancel = null; respond(item) }
    }
}

@Composable
private fun TeamOutingForm(
    zone: ZoneId, working: Boolean, error: String, now: Long, close: () -> Unit,
    publish: (TeamOutingDraft, String) -> Unit
) {
    val context = LocalContext.current
    var date by remember { mutableStateOf(LocalDate.now(zone).plusDays(1)) }
    var time by remember { mutableStateOf(LocalTime.of(8, 0)) }
    var title by remember { mutableStateOf("") }
    var meeting by remember { mutableStateOf("") }
    var notes by remember { mutableStateOf("") }
    var calendar by remember { mutableStateOf(false) }
    var clock by remember { mutableStateOf(false) }
    val start = date.atTime(time).atZone(zone)
    val draft = TeamOutingDraft(start.toEpochSecond(), title, meeting, notes)
    val requestId = remember(draft) { UUID.randomUUID().toString() }
    Sheet("发起约骑", close) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
            Gap(6)
            Field(title, "活动名称，2 至 40 个字") {
                if (!working && it.codePointCount(0, it.length) <= 40) title = it
            }
            Gap(12)
            TextBlock("出发时间  ·  ${zone.getDisplayName(TextStyle.FULL, Locale.CHINA)}", Muted, 13)
            Gap(6)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action(teamDate.format(date), Modifier.weight(2.2f), bg = Soft, tint = Paper, enabled = !working,
                    height = 48, textSize = 14) { calendar = true }
                Action(teamTime.format(time), Modifier.weight(1f), bg = Soft, tint = Paper, enabled = !working,
                    height = 48, textSize = 14) { clock = true }
            }
            val validStart = draft.start > now && start.toLocalDateTime() == date.atTime(time)
            if (!validStart) { Gap(8); TextBlock("请选择有效的未来时间", Sunny, 13) }
            Gap(12)
            Field(meeting, "集合地点，最多 100 个字") {
                if (!working && it.codePointCount(0, it.length) <= 100) meeting = it
            }
            Gap(12)
            Field(notes, "路线、难度及注意事项（选填，最多 300 个字）", multi = true) {
                if (!working && it.codePointCount(0, it.length) <= 300) notes = it
            }
            Gap(12)
            TextBlock("队员可查看活动。发布后你将自动报名。建议选择公共地点集合。", Muted, 13)
            if (error.isNotEmpty()) { Gap(10); TextBlock(error, Sunny) }
            Gap(16)
            Action(if (working) "正在发布" else "发布约骑", Modifier.fillMaxWidth(), enabled = !working && validStart && draft.valid()) {
                publish(draft, requestId)
            }
        }
    }
    if (calendar) DisposableEffect(context) {
        val dialog = DatePickerDialog(context, { _, year, month, day ->
            date = LocalDate.of(year, month + 1, day)
        }, date.year, date.monthValue - 1, date.dayOfMonth)
        dialog.datePicker.minDate = LocalDate.now(zone).atStartOfDay(zone).toInstant().toEpochMilli()
        dialog.setOnDismissListener { calendar = false }
        dialog.show()
        onDispose { dialog.dismiss() }
    }
    if (clock) DisposableEffect(context) {
        val dialog = TimePickerDialog(context, { _, h, m -> time = LocalTime.of(h, m) }, time.hour, time.minute, true)
        dialog.setOnDismissListener { clock = false }
        dialog.show()
        onDispose { dialog.dismiss() }
    }
}
