package cn.ridge.mtb

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

@Composable
internal fun SmsForm(
    phone: String, editPhone: (String)->Unit,
    code: String, editCode: (String)->Unit, flow: SmsChallenge?,
    idle:Boolean, consent:Boolean, send:()->Unit, verify:()->Unit,
    consentRow:@Composable ()->Unit, actionLabel:String="验证码登录"
){
    val focus=LocalFocusManager.current
    var now by remember(flow){ mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(flow){
        while(flow!=null && flow.valid(now)){
            delay(500)
            now=SystemClock.elapsedRealtime()
        }
    }
    val remaining=flow?.waitSeconds(now)?:0
    val ready=flow!=null && flow.phone==phone && flow.valid(now)
    val canVerify=ready && validSms(code) && idle && consent
    val correctNumber=validPhone(phone)
    val canSend=idle && correctNumber && remaining==0 && consent
    val colors=TextFieldDefaults.colors(focusedContainerColor=Soft,unfocusedContainerColor=Soft,
        focusedIndicatorColor=Color.Transparent,unfocusedIndicatorColor=Color.Transparent,
        disabledIndicatorColor=Color.Transparent,focusedTextColor=Paper,unfocusedTextColor=Paper)
    val style=LocalTextStyle.current.copy(fontFamily=Digits,fontSize=18.sp)
    TextField(value=phone,onValueChange={input->
        val value=domesticNumber(input)
        if(value.all { it in '0'..'9' } && value.length<=11)editPhone(value)
    },modifier=Modifier.fillMaxWidth().semantics{contentDescription="手机号"},
        enabled=idle, singleLine=true,colors=colors,shape=RoundedCornerShape(14.dp),
        prefix={Label("+86  ",16,Body,true)},placeholder={Label("手机号",15,Muted)},textStyle=style,
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Phone,imeAction=ImeAction.Next))
    if(phone.length==11 && !correctNumber) {
        Gap(7)
        TextBlock("请输入正确的中国大陆手机号。",Alert,13)
    }
    Gap(10)
    TextField(value=code,onValueChange={v->if(v.all{it in '0'..'9'}&&v.length<=6)editCode(v)},
        modifier=Modifier.fillMaxWidth().semantics{contentDescription="短信验证码"},
        enabled=idle,singleLine=true,colors=colors,shape=RoundedCornerShape(14.dp),textStyle=style,
        placeholder={Label("6 位验证码",15,Muted)},
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.NumberPassword,imeAction=ImeAction.Done),
        keyboardActions=KeyboardActions(onDone={ focus.clearFocus(); if(canVerify)verify() }),
        trailingIcon={
            TextButton(enabled=canSend,onClick={focus.clearFocus();send()}){
                Label(when{remaining>0->"${remaining} 秒后重发";flow==null->"获取验证码";else->"重新获取"},
                    14,if(canSend) Accent else Muted,true)
            }
        })
    if(flow!=null) {
        Gap(7)
        TextBlock(if(ready)"验证码已发至尾号 ${phone.takeLast(4)} 的手机。"
            else "验证码已过期，请重新获取。",if(ready)Muted else Alert,13)
    }
    Gap(10)
    consentRow()
    Gap(8)
    Action(actionLabel, Modifier.fillMaxWidth(),enabled=canVerify){
        focus.clearFocus()
        verify()
    }
}
