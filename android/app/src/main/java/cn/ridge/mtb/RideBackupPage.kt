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
import kotlinx.coroutines.sync.withLock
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
    var removeSample by remember { mutableStateOf<Ride?>(null) }
    var removing by remember { mutableStateOf<BackupEntry?>(null) }
    var preview by remember { mutableStateOf<Pair<BackupEntry, List<Fix>>?>(null) }
    var busy by remember { mutableStateOf(false) }
    var loggedOut by remember { mutableStateOf(false) }
    var enable by remember { mutableStateOf(false) }
    var recover by remember { mutableStateOf<List<BackupEntry>?>(null) }
    var restoring by remember { mutableStateOf("") }
    var automatic by remember { mutableStateOf(false) }
    var fetched by remember { mutableStateOf(false) }
    val revision by syncRevision.collectAsState()
    val links by produceState<Map<Long,RideLink>>(emptyMap(),revision,nav.tracker.history.size) {
        value=withContext(Dispatchers.IO){nav.tracker.db.links()}
    }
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
                    403 -> "这条记录属于其他账号，请切换回原账号。"
                    404 -> "没有找到这份备份，请刷新列表。"
                    409 -> "空间不足或同一记录的内容冲突。请刷新后核对备份，原记录仍保留。"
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
        val local=ClubApi(ctx).signedInAccount() ?: throw BackupFailure(401)
        if(account?.id!=local.id){rows=emptyList();fetched=false}
        account=local
        automatic=RideSync.generation(ctx,local.id.toString())!=null
        val (owner, items) = api.list()
        fetched=true
        withContext(Dispatchers.IO){nav.tracker.db.reconcile(owner.id,items)}
        automatic=RideSync.generation(ctx,owner.id.toString())!=null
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
        if(restoring.isNotEmpty())Label(restoring,14,Accent,mod=Modifier.padding(16.dp,8.dp))
        if (problem.isNotEmpty()) TextBlock(problem, Sunny, 14, Modifier.padding(18.dp, 10.dp))
        val owner = account
        if (loggedOut) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = H) {
                Glyph(Ic.Lock, 34, Accent)
                Gap(14)
                Label("换手机也能找回轨迹", 20, bold = true)
                Gap(12)
                TextBlock("登录同一账号即可查看备份、保存 GPX 或删除备份。自动备份默认关闭，可在登录后单独开启。")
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
                if(view.first.reportHash!=null)item {
                    Action("恢复到骑行历史",Modifier.fillMaxWidth(),Ic.Save,enabled=!busy){recover=listOf(view.first)}
                } else item {TextBlock("旧版仅保存了轨迹，可导出 GPX。原始分趟和用时不可恢复。",Muted,14)}
                item { RowItem(Ic.Trash, "删除这份备份", color = Alert) { if (!busy) removing = view.first } }
            }
        } else if (owner != null) {
            val available = nav.tracker.history.filter { r ->
                val link=links[r.id]
                r.canBackUp() && link!=null && (!BuildConfig.DEVICE_LAB || link.source==LAB_RIDE) && (link.owner==null || link.owner==owner.id.toString())
            }
            val uploadedSample=if(BuildConfig.DEVICE_LAB) available.firstOrNull { ride ->
                val link=links[ride.id]
                link?.state==SyncState.SYNCED && ride.photo.isEmpty() && rows.any {
                    it.id==link.remote && it.sha256==link.hash && it.reportHash!=null && it.startMs==ride.id
                }
            } else null
            val used = rows.sumOf { backupSize(it.samples)+it.reportBytes }
            LazyColumn(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Column(Modifier.fillMaxWidth().panel(20, Moss).padding(16.dp)) {
                        Label((if(BuildConfig.DEVICE_LAB)"隔离内测  ·  账号 " else "私密备份  ·  尾号 ") + owner.lastFour, 17, Accent, true)
                        Gap(7)
                        if(fetched)Label("${rows.size} / $BACKUP_TRACK_LIMIT 条    ${decimal(used / 1048576.0, 2)} / 16 MB", 14, Body)
                        Gap(8)
                        TextBlock(if(BuildConfig.DEVICE_LAB)"这里仅上传内测生成的模拟骑行。真实 GPS、导入文件和照片留在本机。" else "仅自己可见。点开备份可预览轨迹、保存 GPX 或删除。删除本机记录不会删除备份。", Body, 13)
                    }
                }
                if(BuildConfig.DEVICE_LAB && canUpload) item {
                    Action("生成模拟骑行",Modifier.fillMaxWidth(),Ic.Trail,enabled=!busy) {
                        begin {
                            val sample=saveLabRide(ctx,nav.tracker.db,owner.id)
                            nav.tracker.reloadHistory()
                            if(!automatic)saving=sample
                            else ctx.hint("已保存模拟骑行，联网后自动同步。可点刷新查看云端记录。")
                        }
                    }
                    Gap(8)
                    TextBlock("模拟公路骑行 10 分钟，含两段成绩。备份后可移除本机样本，再从云端恢复。",Muted,13)
                    if(uploadedSample!=null) {
                        Gap(8)
                        Action("移除本机模拟记录",Modifier.fillMaxWidth(),bg=Soft,tint=Paper,enabled=!busy) {
                            removeSample=uploadedSample
                        }
                    }
                }
                item {
                    RowItem(Ic.Save,if(automatic)"关闭自动备份" else "开启自动备份",
                        if(BuildConfig.DEVICE_LAB)"仅同步之后生成的模拟骑行，真实 GPS 不上传。" else if(automatic)"仅同步此账号新记录的骑行。关闭后取消等待中的任务。" else "默认关闭 · 游客、导入和旧记录需手动选择"){
                        if(!busy) {
                            if(automatic)begin{
                                withContext(Dispatchers.IO){accountLock.withLock { RideSync.stop(ctx) }}
                                automatic=false
                            } else if(canUpload) enable=true
                        }
                    }
                    val reports=rows.filter{it.reportHash!=null}
                    if(reports.isNotEmpty())Action("恢复全部报告（${reports.size}）",Modifier.fillMaxWidth(),Ic.Download,
                        enabled=!busy){recover=reports}
                }
                if (!canUpload) item { TextBlock("暂时无法上传新轨迹，已有备份仍可查看、导出或删除。", Sunny, 14) }
                if (fetched && rows.isEmpty()) item { TextBlock(if (canUpload) "还没有备份。可以从下方选择一条已保存的骑行。" else "还没有备份。", Muted, 14) }
                items(rows, key = { it.id }) { entry ->
                    Box(Modifier.fillMaxWidth().panel(18)) {
                        RowItem(Ic.Trail, entry.date(), entry.summary()+if(entry.reportHash==null)" · 旧版轨迹" else " · 完整报告") {
                            if (!busy) begin { preview = entry to api.download(owner.id, entry) }
                        }
                    }
                }
                if (canUpload) item {
                    Gap(6)
                    Label("选择本机骑行", 19, bold = true)
                    Gap(6)
                    TextBlock(if(BuildConfig.DEVICE_LAB)"点选模拟骑行可手动上传，重复上传会自动去重。" else "仅显示已保存且含 2 到 50,000 个定位点的 GPS 骑行。可手动备份或重试失败的记录。", Muted, 13)
                }
                if (canUpload && available.isEmpty()) item { TextBlock("本机还没有可备份的轨迹。", Muted, 14) }
                if (canUpload) items(available, key = { it.id }) { ride ->
                    Box(Modifier.fillMaxWidth().panel(18)) {
                        RowItem(Ic.Save, ride.name() + "  ·  " + ride.kmText + " km", ride.fullDate()+" · "+(links[ride.id]?.state?.label?:"仅本机")) {
                            if (!busy) saving = ride
                        }
                    }
                }
            }
        }
    }
    val owner = account
    if (owner != null) {
        removeSample?.let { sample ->
            Confirm("仅移除本机的模拟记录？","将移除 ${sample.fullDate()} 的一条内测样本。云端备份保留，可点「恢复全部报告」取回。","移除本机样本",{removeSample=null}) {
                removeSample=null
                begin {
                    val link=links[sample.id] ?: throw BackupFailure(422)
                    val (active,backups)=api.list()
                    if(!BuildConfig.DEVICE_LAB || active.id!=owner.id || link.source!=LAB_RIDE ||
                        backups.none{it.id==link.remote && it.sha256==link.hash && it.reportHash!=null})throw BackupFailure(422)
                    nav.tracker.delete(sample){ctx.hint("本机样本已移除，云端备份已保留")}
                }
            }
        }
        if(enable)Confirm(if(BuildConfig.DEVICE_LAB)"自动备份模拟骑行？" else "自动备份今后的骑行？",
            if(BuildConfig.DEVICE_LAB)"同意后，此账号新生成的模拟轨迹、时间、车型和分段将自动上传至新加坡隔离环境。真实 GPS 和导入文件不上传。可随时关闭并删除备份。"
            else "开启后，新保存的 GPS 骑行会在联网时自动上传到${serviceRegion}。内容包含精确位置、时间、海拔、车型与分趟成绩，仅当前账号可用。照片和草稿不上传。可随时关闭，云端数据可单独删除。",
            "同意并开启",{enable=false}){
            enable=false
            begin { RideSync.allow(ctx,owner.id);automatic=true }
        }
        recover?.let { selected ->
            Confirm("恢复 ${selected.size} 份骑行报告？","报告将保存在这台设备，退出账号后仍可查看。跳过已有记录，遇到冲突不覆盖。","恢复",{recover=null}){
                recover=null
                begin {
                    restoring="正在恢复 0 / ${selected.size}"
                    val count=try{
                        api.restoreReports(owner.id,selected,nav.tracker.db){done->restoring="正在恢复 $done / ${selected.size}"}
                    }finally{
                        restoring=""
                        nav.tracker.reloadHistory()
                    }
                    ctx.hint("新增 ${count.added} 条，已存在 ${count.existing} 条，失败 ${count.failed} 条")
                    if(count.failed>0)problem="部分报告未能恢复，请检查网络或同一时间的本机记录后重试。"
                }
            }
        }
        LaunchedEffect(canUpload) { if (!canUpload) saving = null }
        if (canUpload) saving?.let { ride ->
            Confirm("备份这条轨迹？",
                if(BuildConfig.DEVICE_LAB)"本机已保存 ${ride.kmText} km 模拟骑行。确认后将模拟轨迹、用时、车型和分段上传至新加坡隔离环境，仅内测账号 ${owner.lastFour} 可查看。"
                else "${ride.fullDate()}，${ride.kmText} km。精确位置、时间、海拔、里程、车型与分趟成绩将上传并存储在${serviceRegion}，仅尾号 ${owner.lastFour} 的账号可查看和删除。照片与草稿不会上传。",
                "确认备份", { saving = null }) {
                saving = null
                begin {
                    val saved = try{api.uploadConfirmed(owner.id, nav.tracker.db, ride)}
                        catch(e:CancellationException){throw e}
                        catch(e:Exception){
                            withContext(Dispatchers.IO){nav.tracker.db.markManualFailure(ride.id,owner.id)}
                            throw e
                        }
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
                    withContext(Dispatchers.IO){nav.tracker.db.reconcile(owner.id,rows)}
                    preview = null
                    ctx.hint("已删除备份")
                }
            }
        }
    }
}
