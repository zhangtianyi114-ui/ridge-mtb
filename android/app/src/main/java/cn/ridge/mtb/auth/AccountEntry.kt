package cn.ridge.mtb

import android.content.Context
import android.content.ContextWrapper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.io.IOException
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private tailrec fun Context.hostActivity(): ComponentActivity? = when (this) {
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.hostActivity()
    else -> null
}

// Serialize even across an Activity recreation, in particular while a server
// response is being encrypted to disk.
internal val accountLock = Mutex()
private enum class Work(val label: String) {
    Invite("正在登录内测账号"), Send("正在发送验证码"), Restore("正在确认登录状态"), Open("正在验证本机号码"), Verify("正在登录"), Exit("正在退出")
}

private const val SMS_NOTICE =
    "https://terms.alicdn.com/legal-agreement/terms/privacy_policy_full/20230922101800634/20230922101800634.html"

// Read-only. Opening or closing this sheet never changes consent or starts verification.
@Composable
internal fun LoginPrivacySheet(close: () -> Unit) {
    val context=LocalContext.current
    Sheet("登录与隐私",close) {
        Column(Modifier.fillMaxWidth().padding(horizontal=20.dp)) {
            Gap(8)
            TextBlock("手机号用于验证身份和登录。首次验证成功后，RIDGE 会为你创建账号。不登录也能记录骑行。仅在使用备份、发帖和车队等账号服务时需要登录。退出后仍能继续未完成的骑行，查看本机轨迹和导出 GPX。")
            Gap(16)
            Label("短信登录",16,bold=true)
            Gap(6)
            TextBlock("获取验证码时，RIDGE 会把手机号提供给阿里云，由其发送短信。登录时，RIDGE 会通过该服务核对手机号和验证码。为防止重复发送，RIDGE 会根据手机号和网络地址生成标识，记录请求时间和验证次数。")
            Gap(16)
            Label("本机号码一键登录",16,bold=true)
            Gap(6)
            TextBlock("选择一键登录后，阿里云号码认证服务会与运营商核对本机号码。验证时可能临时使用移动网络，并读取网络类型、IP 地址、运营商、设备型号、系统版本和 SIM 卡状态等信息。若改用页面内的短信验证，还会使用你输入的手机号和验证码。")
            Gap(16)
            Label("服务与数据存储",16,bold=true)
            Gap(6)
            TextBlock("RIDGE 在${serviceRegion}接收并处理手机号和验证信息。账号资料中会保留由手机号生成的标识、号码后四位、注册时间和最近登录时间，不保存完整手机号。")
            Gap(16)
            Label("登录状态与骑行数据",16,bold=true)
            Gap(6)
            TextBlock("为统计活跃账号，成功使用账号服务时会按北京时间记下日期和账号标识，同一天只计一次。记录保留 35 天，注销账号时一并删除。此项统计不包含位置、轨迹或照片。")
            Gap(10)
            TextBlock("登录状态最长保留 30 天，可在「我的」中退出。登录不会自动上传轨迹、照片或动态。你在骑友圈发布的图文和互动对登录用户可见。车队名称、地区和简介对登录用户可见，队员名单和约骑详情仅队友可见。自动备份需单独开启，仅本人可取回。退出账号后，手机上保存的骑行和照片仍会保留。")
            Gap(14)
            listOf("号码认证服务隐私权政策" to FUSION_NOTICE,"短信认证组件隐私权政策" to SMS_NOTICE).forEach { (title,url) ->
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).touch("在浏览器中打开$title"){
                    context.openLoginNotice(url)
                },verticalAlignment=V) {
                    Label(title,14,Accent,true,Modifier.weight(1f),lines=2)
                    Glyph(Ic.Arrow,15,Accent)
                }
            }
            Gap(10)
            Action("返回",Modifier.fillMaxWidth(),bg=Soft,tint=Paper,action=close)
        }
    }
}

@Composable
internal fun AccountEntry(onSignedIn:(()->Unit)?=null) {
    AccountPrompt(onSignedIn=onSignedIn)
}

@Composable
internal fun AccountEntry(onSignedOut:()->Unit,onSignedIn:(()->Unit)?) {
    AccountPrompt(onSignedOut=onSignedOut,onSignedIn=onSignedIn)
}

@Composable
internal fun RideLogin(onClose:()->Unit,onSignedIn:()->Unit) {
    AccountPrompt(onClose=onClose,onSignedIn=onSignedIn)
}

@Composable
private fun AccountPrompt(onClose:(()->Unit)?=null,onSignedOut:(()->Unit)?=null,onSignedIn:(()->Unit)?) {
    if (!serviceConfigured) {
        TextBlock("离线内测版未连接账号服务。可直接骑行、导入文件和查看本机报告。", Muted, 14, Modifier.padding(16.dp))
        return
    }
    val ctx = LocalContext.current
    val activity = ctx.hostActivity()
    val nav = LocalNav.current
    val visible = onClose == null && (nav.tab == Tab.Me && nav.atRoot || nav.top=="settings")
    val repo = remember(ctx.applicationContext) {
        AccountRepository(SessionVault(ctx.applicationContext), RidgeAuthApi())
    }
    var status by remember { mutableStateOf(AccountStatus()) }
    var work by remember { mutableStateOf<Work?>(null) }
    var show by remember { mutableStateOf(onClose!=null) }
    var notice by remember { mutableStateOf(false) }
    var confirmation by remember { mutableStateOf(false) }
    var accepted by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var activeJob by remember { mutableStateOf<Job?>(null) }
    val scope = rememberCoroutineScope()
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var challenge by remember { mutableStateOf<SmsChallenge?>(null) }
    var methods by remember { mutableStateOf<LoginMethods?>(null) }
    var retry by remember { mutableIntStateOf(0) }
    val carrier=remember{ BuildConfig.FUSION_SCHEME.isNotEmpty() && supportsFusion() }
    var loading by remember { mutableStateOf(false) }
    LaunchedEffect(show,retry,status.account==null,status.pendingLogout) {
        if(!BuildConfig.DEVICE_LAB && show && status.account==null && !status.pendingLogout) {
            loading=true
            message=null
            try {
                val offered=withContext(Dispatchers.IO){repo.methods()}
                methods=offered.copy(fusion=offered.fusion && carrier)
                if(offered.fusion && !carrier && !offered.sms)
                    message="这台手机不支持一键登录，短信登录暂不可用。"
            } catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){methods=null;message="暂时无法登录，请检查网络后重试。"}
            finally{loading=false}
        }
    }
    fun clearInputs(){
        notice=false
        accepted=false
        challenge=null
        phone=""
        code=""
    }

    fun perform(task: Work) {
        if (work != null) return
        val submittedPhone=phone
        val submittedCode=code
        val flow=challenge
        val completingLogout=task==Work.Exit || (task==Work.Restore && status.pendingLogout)
        if(task in setOf(Work.Open, Work.Send, Work.Verify, Work.Invite) && !accepted)return
        if(task==Work.Invite && (!BuildConfig.DEVICE_LAB || !validInvite(submittedCode)))return
        if(task==Work.Send && (!validPhone(phone) || (flow?.waitSeconds(android.os.SystemClock.elapsedRealtime())?:0)>0))return
        if(task==Work.Verify && (flow==null || flow.phone!=submittedPhone))return
        work = task
        message = null
        activeJob = scope.launch {
            try {
                status = accountLock.withLock {
                    when (task) {
                        Work.Invite -> withContext(NonCancellable+Dispatchers.IO) {
                            repo.signInWithInvite(submittedCode)
                        }
                        Work.Send -> {
                            val issued=withContext(Dispatchers.IO){repo.sendCode(submittedPhone)}
                            if(show && submittedPhone==phone){challenge=issued;code=""}
                            status
                        }
                        Work.Verify -> withContext(NonCancellable+Dispatchers.IO) {
                            repo.signIn(requireNotNull(flow),submittedCode,android.os.SystemClock.elapsedRealtime())
                        }
                        Work.Open -> authenticate(activity ?: throw LoginIssue(LoginIssue.Reason.UNSUPPORTED), repo) {
                            work = Work.Verify
                        }
                        Work.Exit -> withContext(Dispatchers.IO) { repo.logout() }
                        else -> withContext(Dispatchers.IO) { repo.restore() }
                    }
                }
                if (task == Work.Exit && status.account == null) onSignedOut?.invoke()
                if (task == Work.Open || task == Work.Verify || task == Work.Invite) {
                    val acceptedResult=show
                    clearInputs()
                    show = false
                    ctx.hint("已登录 RIDGE")
                    if(acceptedResult)onSignedIn?.invoke()
                } else if (completingLogout && !status.pendingLogout && show) {
                    show = false
                    ctx.hint("已退出登录，骑行记录已保留")
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                val reason=(error as? LoginIssue)?.reason
                if(task==Work.Verify)code=""
                if(reason==LoginIssue.Reason.EXHAUSTED)challenge=null
                message = if(task==Work.Verify && reason==LoginIssue.Reason.REJECTED)
                    "验证码有误或已过期，请核对最新一条短信。" else loginMessage(error,task,methods)
                if (!show && task != Work.Restore) message?.let(ctx::hint)
            } finally {
                work = null
            }
        }
    }

    DisposableEffect(activity, visible) {
        val observer = LifecycleEventObserver { _, event ->
            if (visible && event == Lifecycle.Event.ON_RESUME &&
                (!show || status.account != null || status.pendingLogout)) perform(Work.Restore)
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }
    LaunchedEffect(visible, status.account) {
        val end = status.account?.expiresAt ?: return@LaunchedEffect
        if (visible) {
            delay((end.toEpochMilli() - Instant.now().toEpochMilli()).coerceAtLeast(0))
            perform(Work.Restore)
        }
    }
    val account = status.account
    if(onClose==null)Chip(when {
        work != null -> work!!.label
        status.pendingLogout -> "退出待确认"
        status.expired -> "重新登录"
        account == null -> if(BuildConfig.DEVICE_LAB)"内测登录" else "登录"
        status.offline -> "待确认 · " + account.lastFour
        else -> (if(BuildConfig.DEVICE_LAB)"内测 " else "尾号 ") + account.lastFour
    }, account == null && work == null && !status.pendingLogout) {
        if (work == null) {
            clearInputs()
            methods=null
            show = true
        }
    }
    fun close() {
        if (work == Work.Open) activeJob?.cancel()
        show = false
        clearInputs()
        message = null
        onClose?.invoke()
    }
    if (show && notice) LoginPrivacySheet { notice=false }
    else if (show) Sheet(if(onClose!=null)"登录 RIDGE" else if (account == null && !status.pendingLogout) "登录 RIDGE" else "我的账号", ::close) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Gap(6)
            if (status.pendingLogout) {
                Label("这台手机已退出登录", 18, bold = true)
                Gap(8)
                TextBlock("还需联网确认。联网后点下方按钮，或重新打开「我的」即可重试。")
                Gap(18)
                Action("重试", Modifier.fillMaxWidth(), enabled = work == null) { perform(Work.Restore) }
            } else if (account == null) {
                val available=methods
                if (BuildConfig.DEVICE_LAB) {
                    InviteForm(code,{code=it;message=null},work==null,accepted,{accepted=it}) { perform(Work.Invite) }
                } else if (loading || available==null && message==null){
                    Row(Modifier.fillMaxWidth().height(68.dp),verticalAlignment=V) {
                        CircularProgressIndicator(Modifier.size(18.dp),color=Accent,strokeWidth=2.dp)
                        Gap(12);Label("正在获取登录方式",14,Body)
                    }
                } else if(available?.available!=true){
                    if(message==null)TextBlock("暂时无法登录。你仍可查看本机轨迹和导出 GPX。")
                    Gap(16)
                    Action("重试",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){retry++}
                } else {
                    TextBlock("首次登录将自动注册。",Body,14)
                    Gap(16)
                    val consentRow:@Composable ()->Unit={
                        val focus=LocalFocusManager.current
                        Row(Modifier.fillMaxWidth().heightIn(min=44.dp).touch {
                            focus.clearFocus()
                            notice=true
                        },verticalAlignment=V){
                            Label("登录与隐私",14,Accent,true,Modifier.weight(1f))
                            Glyph(Ic.Arrow,15,Accent)
                        }
                        Row(Modifier.fillMaxWidth().heightIn(min=48.dp)
                            .toggleable(accepted,enabled=work==null,role=Role.Checkbox,onValueChange={accepted=it}),
                            verticalAlignment=V){
                            Checkbox(checked=accepted,onCheckedChange=null)
                            Gap(10)
                            TextBlock("我已阅读并同意《登录与隐私》，同意在${serviceRegion}处理手机号和验证信息。",Body,13)
                        }
                    }
                    if(available.sms){
                        SmsForm(phone,{if(it!=phone){phone=it;code="";challenge=null;message=null}},
                            code,{code=it;message=null},challenge,work==null,accepted,
                            {perform(Work.Send)},{perform(Work.Verify)},consentRow)
                    } else consentRow()
                    if (available.fusion){
                        Gap(10)
                        Action("本机号码一键登录", Modifier.fillMaxWidth(), Ic.Me,
                            bg=if(available.sms) Soft else cn.ridge.mtb.PrimaryFill,tint=if(available.sms)Paper else cn.ridge.mtb.OnPrimaryFill,
                            enabled=accepted && work==null){perform(Work.Open)}
                    }
                    if(status.expired)TextBlock("登录已过期，请重新登录。",Muted,13)
                }
                Gap(8)
                Action("暂不登录",Modifier.fillMaxWidth(),bg=Near,tint=Body,
                    enabled=work!=Work.Verify && work!=Work.Send && work!=Work.Invite,height=44,textSize=14,action=::close)
            } else {
                Row(verticalAlignment = V) {
                    Glyph(Ic.Badge, 23, Accent)
                    Gap(10)
                    Label((if(BuildConfig.DEVICE_LAB)"内测账号 " else "手机尾号 ") + account.lastFour, 21, bold = true)
                }
                Gap(8)
                if (status.offline) {
                    TextBlock("暂时无法确认登录状态，请检查网络后重试。", Sunny, 14)
                    Gap(10)
                    Action("重新连接", Modifier.fillMaxWidth(), enabled = work == null) { perform(Work.Restore) }
                    Gap(12)
                }
                TextBlock("草稿、收藏和骑行记录保存在这台手机上。换账号后仍能看到。")
                Gap(20)
                Action("退出登录", Modifier.fillMaxWidth(), bg = Soft, tint = Alert, enabled = work == null) {
                    confirmation = true
                }
            }
            work?.let {
                Gap(12)
                Row(verticalAlignment = V) {
                    CircularProgressIndicator(Modifier.size(16.dp), color = Accent, strokeWidth = 2.dp)
                    Gap(10)
                    Label(it.label, 14, Body)
                }
            }
            message?.let { Gap(12); TextBlock(it, Sunny, 14) }
            Gap(8)
        }
    }
    if (confirmation) Confirm("退出登录？", "这台手机上的骑行记录、照片和草稿会保留。",
        "退出登录", { confirmation = false }) {
        confirmation = false
        perform(Work.Exit)
    }
}

private fun loginMessage(e: Exception,task: Work,methods: LoginMethods?): String? {
    val smsOption=if(methods?.sms==true)"可改用短信登录。" else ""
    return when ((e as? LoginIssue)?.reason) {
    LoginIssue.Reason.DAILY -> "过去 24 小时内验证码请求已达上限。" +
        if(methods?.fusion==true)"可尝试本机号码一键登录。" else "请稍后再试。"
    LoginIssue.Reason.EXHAUSTED -> "验证次数已用完，请重新获取验证码。"
    LoginIssue.Reason.REJECTED -> if(task==Work.Invite)"内测码无效，请核对后重试。" else "未能验证手机号，请重试。"
    LoginIssue.Reason.THROTTLED -> "操作过于频繁，请稍后再试。"
    LoginIssue.Reason.CLOSED -> "这种登录方式暂不可用。"
    LoginIssue.Reason.NOT_READY -> "暂时无法登录，请稍后再试。"
    LoginIssue.Reason.UNSUPPORTED -> "这台手机不支持一键登录。"+smsOption
    LoginIssue.Reason.STORAGE -> "无法保存登录状态，请检查手机存储空间。"
    LoginIssue.Reason.TIMEOUT -> "验证超时，请重新登录。"
    LoginIssue.Reason.CANCELLED -> null
    LoginIssue.Reason.SDK -> "一键登录失败，请检查 SIM 卡和移动网络。"+smsOption
    else -> when {
        task==Work.Exit -> "无法确认是否已退出，请重新打开「我的」查看。"
        task==Work.Restore -> "无法确认登录状态，请稍后重试。"
        task==Work.Send -> "未能确认验证码是否发出，请稍后重试。"
        e is IOException -> "暂时无法登录，请检查网络后重试。"
        else -> "登录失败，请稍后重试。"
    }
    }
}
