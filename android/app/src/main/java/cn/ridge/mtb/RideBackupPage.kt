package cn.ridge.mtb

import androidx.activity.compose.BackHandler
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val backupDate = DateTimeFormatter.ofPattern("yyyy.MM.dd  HH:mm").withZone(ZoneId.systemDefault())
private fun BackupEntry.date() = backupDate.format(Instant.ofEpochMilli(startMs))
private fun BackupEntry.summary() = decimal(distanceMm / 1_000_000.0, 2) + " km  ·  $samples 个轨迹点"

@Composable
internal fun RideBackupPage() {
    val canUpload = currentFeatures().cloudBackup
    val nav = LocalNav.current
    val ctx = LocalContext.current
    val api = remember { RideBackupApi(ctx.applicationContext) }
    val scope = rememberCoroutineScope()
    var account by remember { mutableStateOf<Account?>(null) }
    var rows by remember { mutableStateOf(emptyList<BackupEntry>()) }
    var saving by remember { mutableStateOf<Ride?>(null) }
    var removing by remember { mutableStateOf<BackupEntry?>(null) }
    var preview by remember { mutableStateOf<Pair<BackupEntry, List<Fix>>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loggedOut by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    fun begin(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = ""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                problem = when ((e as? BackupFailure)?.status) {
                    401 -> {
                        account = null
                        rows = emptyList()
                        preview = null
                        loggedOut = true
                        ""
                    }
                    503 -> if ((e as? BackupFailure)?.featurePaused == true) "暂时无法上传新轨迹，已有备份仍可查看。" else "暂时无法同步，请稍后再试。"
                    404 -> "没有找到这份备份，请刷新列表。"
                    409 -> "备份空间不足，请先删除不再需要的备份。"
                    413 -> "轨迹过大，请在骑行报告里直接导出 GPX。"
                    422 -> "本机记录已变更，请重新打开骑行历史。"
                    429 -> "操作频繁，请稍后重试。"
                    400, 502 -> "轨迹校验未通过，请重新核对记录。"
                    else -> if (e is IllegalArgumentException) "轨迹不完整，无法读取。"
                            else "暂时无法同步，请检查网络后刷新。"
                }
            } finally { busy = false }
        }
    }
    fun refresh() = begin {
        val (owner, items) = api.list()
        account = owner
        rows = items
        loggedOut = false
    }
    LaunchedEffect(Unit) { refresh() }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/gpx+xml")) { uri ->
        val track = preview
        val owner = account
        if (uri != null && track != null && owner != null) begin {
            api.checkAccount(owner.id)
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    requireNotNull(ctx.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use {
                        writeGpx(it, track.second)
                    }
                }.isSuccess
            }
            ctx.hint(if (ok) "已保存 GPX 轨迹" else "保存失败，请检查文件位置和剩余空间")
        } else if (uri != null) ctx.hint("请重新打开备份并选择保存位置")
    }
    val view = preview
    BackHandler(enabled = view != null) { preview = null }
    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        Bar(if (view == null) "轨迹备份" else "查看备份", { if (view == null) nav.back() else preview = null }) {
            if (view == null && !loggedOut && !busy)
                Label("刷新", 15, Accent, true, Modifier.touch { refresh() }.padding(12.dp))
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Accent)
        if (problem.isNotEmpty()) TextBlock(problem, Sunny, 14, Modifier.padding(18.dp, 10.dp))
        val owner = account
        if (loggedOut) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = H) {
                Glyph(Ic.Lock, 34, Accent)
                Gap(14)
                Label("换手机也能找回轨迹", 20, bold = true)
                Gap(12)
                TextBlock("登录同一账号即可查看备份、保存 GPX 或删除备份。只有选中一条骑行并确认后才会上传。")
                Gap(20)
                AccountEntry { loggedOut = false; refresh() }
            }
        } else if (view != null && owner != null) {
            LazyColumn(contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                item {
                    Label(view.first.date(), 22, bold = true)
                    Gap(5)
                    Label(view.first.summary(), 14, Body)
                }
                item { TracePlot(view.second, Modifier.fillMaxWidth().height(310.dp).panel(20), bright = Daylight) }
                item { TextBlock("GPX 包含精确位置、时间和可用的海拔数据。保存后，其他能访问该文件的应用也可以查看。", Muted, 14) }
                item {
                    Action("保存 GPX 文件", Modifier.fillMaxWidth(), Ic.Download, enabled = !busy) {
                        runCatching { export.launch("RIDGE-${view.first.startMs}.gpx") }
                            .onFailure { ctx.hint("无法打开文件选择器") }
                    }
                }
                item { RowItem(Ic.Trash, "删除这份备份", color = Alert) { if (!busy) removing = view.first } }
            }
        } else if (owner != null) {
            val available = nav.tracker.history.filter { it.canBackUp() }
            val used = rows.sumOf { backupSize(it.samples) }
            LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Column(Modifier.fillMaxWidth().panel(20, Moss).padding(16.dp)) {
                        Label("私密备份  ·  尾号 ${owner.lastFour}", 17, Accent, true)
                        Gap(7)
                        Label("${rows.size} / $BACKUP_TRACK_LIMIT 条    ${decimal(used / 1048576.0, 2)} / 16 MB", 14, Body)
                        Gap(8)
                        TextBlock("仅自己可见。点开备份可预览轨迹、保存 GPX 或删除。删除本机记录不会删除备份。", Body, 13)
                    }
                }
                if (!canUpload) item { TextBlock("暂时无法上传新轨迹，已有备份仍可查看、导出或删除。", Sunny, 14) }
                if (rows.isEmpty()) item { TextBlock(if (canUpload) "还没有备份。可以从下方选择一条已保存的骑行。" else "还没有备份。", Muted, 14) }
                items(rows, key = { it.id }) { entry ->
                    Box(Modifier.fillMaxWidth().panel(18)) {
                        RowItem(Ic.Trail, entry.date(), entry.summary()) {
                            if (!busy) begin { preview = entry to api.download(owner.id, entry) }
                        }
                    }
                }
                if (canUpload) item {
                    Gap(6)
                    Label("选择本机骑行", 19, bold = true)
                    Gap(6)
                    TextBlock("仅显示已保存且含 2 到 50,000 个定位点的 GPS 骑行。每次只备份一条，不会自动上传。", Muted, 13)
                }
                if (canUpload && available.isEmpty()) item { TextBlock("本机还没有可备份的轨迹。", Muted, 14) }
                if (canUpload) items(available, key = { it.id }) { ride ->
                    Box(Modifier.fillMaxWidth().panel(18)) {
                        RowItem(Ic.Save, ride.name() + "  ·  " + ride.kmText + " km", ride.fullDate()) {
                            if (!busy) saving = ride
                        }
                    }
                }
            }
        }
    }
    val owner = account
    if (owner != null) {
        LaunchedEffect(canUpload) { if (!canUpload) saving = null }
        if (canUpload) saving?.let { ride ->
            Confirm("备份这条轨迹？",
                "${ride.fullDate()}，${ride.kmText} km。精确位置、时间、海拔和里程将上传并存储在${serviceRegion}，仅尾号 ${owner.lastFour} 的账号可查看和删除。照片、车辆信息与分趟成绩不会上传。",
                "确认备份", { saving = null }) {
                saving = null
                begin {
                    val saved = api.uploadConfirmed(owner.id, nav.tracker.db, ride)
                    val exists = rows.any { it.id == saved.id }
                    rows = (listOf(saved) + rows).distinctBy { it.id }.sortedByDescending { it.startMs }
                    ctx.hint(if (exists) "这条轨迹已备份" else "已备份轨迹")
                }
            }
        }
        removing?.let { item ->
            Confirm("删除这份备份？", "${item.date()} 的备份将从账号中移除，其他设备将无法取回。本机骑行和已保存的 GPX 文件会保留。", "删除备份", { removing = null }) {
                removing = null
                begin {
                    api.deleteConfirmed(owner.id, item)
                    rows = rows.filterNot { it.id == item.id }
                    preview = null
                    ctx.hint("已删除备份")
                }
            }
        }
    }
}
