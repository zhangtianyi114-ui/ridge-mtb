package cn.ridge.mtb

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp

@Composable
internal fun InviteForm(code:String, edit:(String)->Unit, idle:Boolean, accepted:Boolean,
                        consent:(Boolean)->Unit, login:()->Unit) {
    val focus = LocalFocusManager.current
    val ready = validInvite(code) && idle && accepted
    TextBlock("输入个人内测码即可登录，换手机时请用同一个码。无需手机号或短信。",Body,14)
    Gap(14)
    TextField(value=code,onValueChange={ raw ->
        val next=cleanInvite(raw)
        if (next.length<=24) edit(next)
    },modifier=Modifier.fillMaxWidth().semantics { contentDescription="内测码" },
        enabled=idle,singleLine=true,shape=RoundedCornerShape(14.dp),
        visualTransformation=PasswordVisualTransformation(),
        colors=TextFieldDefaults.colors(focusedContainerColor=Soft,unfocusedContainerColor=Soft,
            focusedIndicatorColor=Color.Transparent,unfocusedIndicatorColor=Color.Transparent,
            focusedTextColor=Paper,unfocusedTextColor=Paper),
        keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password,imeAction=ImeAction.Done),
        keyboardActions=KeyboardActions(onDone={focus.clearFocus();if(ready)login()}),
        placeholder={Label("24 位内测码",15,Muted)},trailingIcon={Label("${code.length}/24",12,Muted)})
    Gap(10)
    Row(Modifier.fillMaxWidth().heightIn(min=52.dp)
        .toggleable(accepted,enabled=idle,role=Role.Checkbox,onValueChange={ focus.clearFocus(); consent(it) }),
        verticalAlignment=V) {
        Checkbox(checked=accepted,onCheckedChange=null)
        Gap(10)
        TextBlock("我同意在新加坡隔离环境验证内测码并保存测试账号。仅使用模拟骑行测试备份。",Body,13)
    }
    Gap(12)
    Action("登录内测账号",Modifier.fillMaxWidth(),enabled=ready){focus.clearFocus();login()}
}
