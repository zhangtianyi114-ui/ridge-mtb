package cn.ridge.mtb

import android.content.Context
import android.content.ContextWrapper
import android.os.SystemClock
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
import java.time.Instant
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock

private tailrec fun Context.closureHost(): ComponentActivity? = when(this){
    is ComponentActivity -> this
    is ContextWrapper -> baseContext.closureHost()
    else -> null
}

private enum class SafetyPanel { Main, Blocks, About, Verify }

@Composable
internal fun SafetySettingsRow(){
    var page by remember { mutableStateOf<SafetyPanel?>(null) }
    val ctx=LocalContext.current
    val nav=LocalNav.current
    val vault=remember { SessionVault(ctx.applicationContext) }
    var account by remember { mutableStateOf<LoginSession?>(null) }
    var loading by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    RowItem(Ic.Lock,"账号与隐私","已屏蔽的骑友、注销账号"){
        loading=true
        account=null
        page=SafetyPanel.Main
    }
    fun close(){ account=null; page=null }
    LaunchedEffect(page,revision){
        if(page!=SafetyPanel.Main)return@LaunchedEffect
        loading=true
        failed=false
        try{
            account=withContext(Dispatchers.IO){accountLock.withLock{vault.read()}}
                ?.takeIf{!it.pendingLogout && it.account.expiresAt>Instant.now()}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true;account=null}
        finally{loading=false}
    }
    val session=account
    when(page){
        null->Unit
        SafetyPanel.Main->Sheet("账号与隐私",::close){
            if(loading)Label("正在读取账号…",14,Muted,mod=Modifier.padding(18.dp))
            else if(failed)Label("无法读取账号，点此重试",14,Alert,true,Modifier.touch{revision++}.padding(18.dp))
            else if(session!=null){
                Label("手机尾号 "+session.account.lastFour,14,Muted,mod=Modifier.padding(18.dp,9.dp))
                RowItem(Ic.Me,"已屏蔽的骑友","查看名单或解除屏蔽"){page=SafetyPanel.Blocks}
                RuleLine(Modifier.padding(horizontal=18.dp))
            }else TextBlock("未登录时也可以查看注销说明，或在网页上验证原手机号后注销。",Muted,14,Modifier.padding(18.dp,8.dp))
            RowItem(Ic.Trash,"注销账号","查看会删除和保留的内容"){page=SafetyPanel.About}
        }
        SafetyPanel.Blocks->if(session!=null)BlockedRiders(session){page=SafetyPanel.Main}
        SafetyPanel.About->Sheet("注销账号",{page=SafetyPanel.Main}){
            Column(Modifier.fillMaxWidth().padding(horizontal=19.dp)){
                Label("注销后无法恢复",17,Alert,true)
                Gap(7)
                TextBlock("账号、个人资料、动态和评论、已发布照片、互动记录及轨迹备份会删除，所有设备上的登录都会失效。请先导出要保留的轨迹。")
                Gap(11)
                TextBlock("你将退出车队，发起的约骑及报名记录会删除。仍有成员的车队保留，只有你一人的车队会解散。")
                Gap(11)
                Label("这台手机上的内容",16,bold=true)
                Gap(5)
                TextBlock("本机的骑行记录、照片、草稿和收藏会保留，换账号后仍能查看。")
                Gap(10)
                TextBlock("短信防滥用记录保留约 25 至 31 小时。常规灾备副本在后续备份成功后按 14 天轮换。",Muted,13)
                Gap(16)
                if(session!=null){
                    Action("验证尾号 "+session.account.lastFour+" 的手机号",Modifier.fillMaxWidth()){
                        page=SafetyPanel.Verify
                    }
                    Gap(9)
                }
                Action("在网页上申请注销",Modifier.fillMaxWidth(),bg=Soft,tint=Paper){
                    ctx.openLoginNotice(PUBLIC_CLOSURE_PAGE)
                }
                Gap(8)
                Action("暂不注销",Modifier.fillMaxWidth(),bg=Near,tint=Body,action=::close)
            }
        }
        SafetyPanel.Verify->if(session!=null){
            ClosureForm(session,vault,{page=SafetyPanel.About}){
                close()
                ctx.hint("账号已注销，本机骑行记录已保留")
                nav.root(Tab.Me,reset=true)
            }
        }
    }
}

@Composable
private fun BlockedRiders(session: LoginSession,back:()->Unit){
    val ctx=LocalContext.current
    val api=remember { ClubApi(ctx) }
    val owner=session.account.id
    val scope=rememberCoroutineScope()
    var list by remember { mutableStateOf(emptyList<BlockedRider>()) }
    var error by remember { mutableStateOf("") }
    var before by remember { mutableLongStateOf(0L) }
    var busy by remember { mutableStateOf(false) }
    var remove by remember { mutableStateOf<BlockedRider?>(null) }
    fun update(work:suspend ()->Unit){
        if(busy)return
        error=""
        busy=true
        scope.launch {
            try{work()}
            catch(e:CancellationException){throw e}
            catch(e:Exception){
                error=if((e as? ClubError)?.status==401)"请重新登录再查看。" else "暂时无法同步，请重试。"
            }finally{busy=false}
        }
    }
    fun load(cursor: Long=0L)=update {
        val (page,next)=api.blocked(owner,cursor)
        list=if(cursor==0L)page else (list+page).distinctBy{it.id}
        before=next
    }
    LaunchedEffect(owner){load()}
    Sheet("已屏蔽的骑友",back){
        Column(Modifier.fillMaxWidth().padding(horizontal=18.dp)){
            TextBlock("在骑友圈里，你们看不到彼此的动态、评论和主页，也不会收到彼此的互动消息。车队和约骑不受影响。",Muted,14)
            Gap(10)
            if(list.isEmpty() && error.isEmpty() && !busy)TextBlock("还没有屏蔽任何人。点动态或评论下的「更多」可屏蔽对方。")
            list.forEach{entry->
                Row(Modifier.fillMaxWidth().heightIn(min=56.dp),verticalAlignment=V){
                    Label(entry.name,15,Paper,true,Modifier.weight(1f))
                    Gap(8)
                    Label("解除屏蔽",14,Accent,true,Modifier.touch{if(!busy)remove=entry}.padding(10.dp,14.dp))
                }
                RuleLine()
            }
            if(busy)Label("正在同步…",14,Muted,mod=Modifier.padding(vertical=12.dp))
            if(error.isNotEmpty()){
                TextBlock(error,Sunny)
                Gap(8)
                Action("重新加载",Modifier.fillMaxWidth()){load()}
            }else if(before>0)Action("加载更多",Modifier.fillMaxWidth(),bg=Soft,tint=Paper,enabled=!busy){load(before)}
        }
    }
    remove?.let{entry->
        Confirm("解除屏蔽？","你和「"+entry.name+"」将可以在骑友圈互相查看和互动。","解除屏蔽",{remove=null}){
            remove=null
            update{
                api.unblock(owner,entry.id)
                list=list.filterNot{it.id==entry.id}
                ctx.hint("已解除屏蔽")
            }
        }
    }
}

private enum class Closing(val label:String){
    Options("正在获取验证方式"), Send("正在发送验证码"), SMS("正在验证手机号"),
    Carrier("正在验证本机号码"), Delete("正在注销账号")
}

private fun closureError(e:Exception,task:Closing):String{
    if(e is WrongClosureAccount)return "手机号或登录状态与当前账号不符，请核对后重新验证。"
    if(task==Closing.Delete)return "未能确认注销结果。请先联网查看登录状态，再决定是否重试。"
    return when((e as? LoginIssue)?.reason){
        LoginIssue.Reason.REJECTED->if(task==Closing.SMS)"验证码有误、已过期或登录失效，请重新验证。" else "登录或验证已失效，请重新登录。"
        LoginIssue.Reason.EXHAUSTED->"验证次数已用完，请重新获取验证码。"
        LoginIssue.Reason.DAILY->"过去 24 小时的短信次数已用完，请稍后再试。"
        LoginIssue.Reason.THROTTLED->"操作过于频繁，请稍后再试。"
        LoginIssue.Reason.CLOSED->"当前验证方式暂不可用，请稍后再试。"
        LoginIssue.Reason.CANCELLED->"已取消验证，账号仍然保留。"
        LoginIssue.Reason.SDK,LoginIssue.Reason.UNSUPPORTED->"无法验证本机号码，请改用短信验证。"
        else->"暂时无法完成验证，请检查网络后重试。"
    }
}

@Composable
private fun ClosureForm(session:LoginSession,vault:SessionVault,back:()->Unit,done:()->Unit){
    val ctx=LocalContext.current
    val focus=LocalFocusManager.current
    val scope=rememberCoroutineScope()
    val api=remember { RidgeAuthApi() }
    var methods by remember { mutableStateOf<LoginMethods?>(null) }
    var phone by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var flow by remember { mutableStateOf<SmsChallenge?>(null) }
    var accepted by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var task by remember { mutableStateOf<Closing?>(null) }
    var ticket by remember { mutableStateOf<ClosureTicket?>(null) }
    var phrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val tail=session.account.lastFour
    fun reset(){
        ticket=null;flow=null;phrase="";code="";phone="";confirm=false;accepted=false
    }
    fun useTicket(value:ClosureTicket){
        reset()
        ticket=value
    }
    fun execute(action:Closing){
        if(task!=null)return
        if(action!=Closing.Options && action!=Closing.Delete && !accepted)return
        val current=ticket
        val word=phrase
        val sent=flow
        val input=phone
        val digits=code
        if(action==Closing.Delete && (current==null || word!=CLOSE_WORD || !confirm))return
        confirm=false
        task=action
        error=""
        focus.clearFocus()
        scope.launch {
            try{
                accountLock.withLock {
                    val valid=withContext(Dispatchers.IO){vault.read().matchesClosureSession(session,Instant.now())}
                    if(!valid)throw WrongClosureAccount()
                    when(action){
                        Closing.Options->{
                            val supported=withContext(Dispatchers.IO){api.methods()}
                            methods=supported.copy(fusion=supported.fusion && BuildConfig.FUSION_SCHEME.isNotEmpty() && supportsFusion())
                        }
                        Closing.Send->{
                            flow=withContext(Dispatchers.IO){api.closureSms(session,input)}
                            code=""
                        }
                        Closing.SMS->useTicket(withContext(Dispatchers.IO){
                            api.verifyClosureSms(session,requireNotNull(sent),digits)
                        })
                        Closing.Carrier->{
                            val activity=ctx.closureHost()?:throw LoginIssue(LoginIssue.Reason.UNSUPPORTED)
                            useTicket(carrierChallenge(activity,{api.startClosureCarrier(session)},{}){f,proof->
                                api.verifyClosureCarrier(session,f,proof)
                            })
                        }
                        Closing.Delete->withContext(Dispatchers.IO+NonCancellable){
                            confirmClosure(vault,requireNotNull(current),word,SystemClock.elapsedRealtime(),Instant.now(),api::deleteConfirmed)
                        }
                    }
                }
                if(action==Closing.Delete){reset();done()}
            }catch(cancel:CancellationException){throw cancel}
            catch(e:Exception){
                if(action==Closing.Delete)reset()
                if(action==Closing.SMS)code=""
                if((e as? LoginIssue)?.reason==LoginIssue.Reason.EXHAUSTED)flow=null
                error=closureError(e,action)
            }finally{task=null}
        }
    }
    LaunchedEffect(session){execute(Closing.Options)}
    val issued=ticket
    LaunchedEffect(issued){
        if(issued==null)return@LaunchedEffect
        while(issued.live(SystemClock.elapsedRealtime()))delay(500)
        if(task!=Closing.Delete){reset();error="验证已过期，请重新验证。"}
    }
    val idle=task==null
    if(notice){
        LoginPrivacySheet{notice=false}
        return
    }
    Sheet(if(issued==null)"验证本人身份" else "确认注销",{if(task!=Closing.Delete)back()}){
        Column(Modifier.fillMaxWidth().padding(horizontal=18.dp)){
            val options=methods
            if(issued!=null){
                Label("手机尾号 "+issued.lastFour,17,Paper,true)
                Gap(10)
                TextBlock("注销会删除账号和线上内容，无法恢复。本机骑行记录会保留。请在 5 分钟内输入「注销账号」四个字。")
                Gap(12)
                Field(phrase,"输入「注销账号」"){if(idle)phrase=it.take(12)}
                Gap(15)
                Action("注销账号",Modifier.fillMaxWidth(),bg=Soft,tint=Alert,enabled=idle && phrase==CLOSE_WORD){
                    focus.clearFocus()
                    confirm=true
                }
            }else if(options?.available==true){
                TextBlock("请验证尾号 $tail 的手机号。验证通过后还需你本人确认，才会注销账号。")
                Gap(12)
                val agreement:@Composable ()->Unit={
                    Label("查看《登录与隐私》",14,Accent,true,Modifier.touch{if(idle){focus.clearFocus();notice=true}}.padding(vertical=12.dp))
                    Row(Modifier.fillMaxWidth().heightIn(min=46.dp)
                        .toggleable(accepted,enabled=idle,role=Role.Checkbox,onValueChange={accepted=it}),verticalAlignment=V){
                        Checkbox(checked=accepted,onCheckedChange=null)
                        Gap(10)
                        TextBlock("我同意为本次身份核验跨境处理手机号和验证信息。",Body,13)
                    }
                }
                if(options.sms){
                    if(phone.length==11 && !phone.endsWith(tail)){
                        TextBlock("请填写尾号 $tail 的手机号。",Alert,13);Gap(6)
                    }
                    SmsForm(phone,{if(phone!=it){phone=it;code="";flow=null;error=""}},
                        code,{code=it;error=""},flow,idle,accepted && phone.endsWith(tail),
                        {execute(Closing.Send)},{execute(Closing.SMS)},agreement,"验证手机号")
                }else agreement()
                if(options.fusion){
                    Gap(10)
                    Action("验证本机号码",Modifier.fillMaxWidth(),Ic.Me,bg=Soft,tint=Paper,enabled=idle && accepted){
                        execute(Closing.Carrier)
                    }
                }
            }else if(idle){
                if(error.isEmpty())TextBlock("暂时无法验证身份，请稍后重试。")
                Action("重新获取验证方式",Modifier.fillMaxWidth()){execute(Closing.Options)}
            }
            task?.let{
                Row(Modifier.padding(vertical=12.dp),verticalAlignment=V){
                    CircularProgressIndicator(Modifier.size(18.dp),color=Accent,strokeWidth=2.dp)
                    Gap(8);Label(it.label,14,Body)
                }
            }
            if(error.isNotEmpty())TextBlock(error,Sunny,14,Modifier.padding(vertical=8.dp))
            Gap(8)
            Action("暂不注销",Modifier.fillMaxWidth(),bg=Near,tint=Body,enabled=task!=Closing.Delete,action=back)
        }
    }
    if(confirm && issued!=null)Confirm("永久注销尾号 $tail 的账号？","所有设备都会退出登录，账号和线上内容无法恢复。",
        "确认注销",{confirm=false}){execute(Closing.Delete)}
}
