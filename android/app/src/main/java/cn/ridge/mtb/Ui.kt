package cn.ridge.mtb

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.core.*
import androidx.compose.animation.Crossfade
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import androidx.core.graphics.PathParser

val Lime = Color(0xFFBFFA4D)
val Ink = Color(0xFF11160B)
val Night = Color(0xFF07080A)
val Digits = FontFamily(Font(R.font.digits, FontWeight.Bold))
val InterfaceFont = FontFamily(Font(R.font.body, FontWeight.Normal), Font(R.font.headline, FontWeight.SemiBold))
val Wordmark = FontFamily(Font(R.font.logo, FontWeight.Black, FontStyle.Italic))
val H = Alignment.CenterHorizontally
val V = Alignment.CenterVertically

@Composable
internal fun RidgeTheme(store:Store,content:@Composable () -> Unit) {
    val daylight=Appearance.read(store).light(isSystemInDarkTheme())
    val contrast=store.flag("contrast")
    val palette=remember(daylight,contrast){ridgeColors(daylight,contrast)}
    val scheme=remember(palette){
        val defaults=if(daylight) lightColorScheme() else darkColorScheme()
        val c=palette
        defaults.copy(primary=c.accent,onPrimary=if(daylight)Color.White else Ink,
            secondary=c.accent,onSecondary=if(daylight)Color.White else Ink,
            background=c.base,surface=c.tile,surfaceContainer=c.tile,surfaceContainerHigh=c.soft,
            surfaceVariant=c.soft,primaryContainer=c.moss,onPrimaryContainer=c.accent,
            secondaryContainer=c.moss,onSecondaryContainer=c.accent,outlineVariant=c.rule,
            onSurface=c.title,onBackground=c.title,onSurfaceVariant=c.muted,outline=c.rule,
            error=c.alert,scrim=Color.Black)
    }
    CompositionLocalProvider(LocalRidgeColors provides palette){
        MaterialTheme(colorScheme=scheme,content=content)
    }
}

fun Context.hint(message:String) {
    Toast.makeText(applicationContext,message,Toast.LENGTH_SHORT).show()
}

fun Context.sharePlain(value:String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,value)
    runCatching { startActivity(Intent.createChooser(send,"分享到")) }
        .onFailure { hint("未找到可用的分享应用") }
}

fun Modifier.touch(label:String?=null, action:()->Unit):Modifier =
    clickable(interactionSource=null, indication=PressMotion, role=Role.Button, onClickLabel=label, onClick=action)
@Composable fun Modifier.panel(radius:Int=18)=panel(radius,Near)
fun Modifier.panel(radius:Int=18, color:Color)=clip(RoundedCornerShape(radius.dp)).background(color)
fun Modifier.desc(label:String) = semantics { contentDescription=label }

@Composable fun Gap(n:Int) = Spacer(Modifier.size(n.dp))
@Composable fun RuleLine(mod:Modifier=Modifier) = HorizontalDivider(mod,if(LocalRidgeColors.current.highContrast)1.dp else .5.dp,Rule)
@Composable fun Label(s:String,size:Int=14,c:Color=Paper,bold:Boolean=false,mod:Modifier=Modifier,
                       lines:Int=1, align:TextAlign?=null, family:FontFamily?=null) {
    Text(s,modifier=mod,fontSize=size.sp,color=c,fontWeight=if(bold) FontWeight.SemiBold else FontWeight.Normal,
        letterSpacing=(if(size>=20) (-.022) else 0.0).em,
        fontFamily=family?:InterfaceFont,maxLines=lines,overflow=TextOverflow.Ellipsis,
        lineHeight=(size*1.39f).sp,textAlign=align)
}
@Composable fun TextBlock(s:String,c:Color=Body,size:Int=14,mod:Modifier=Modifier) =
    Text(s,mod,color=c,fontFamily=InterfaceFont,fontSize=size.sp,lineHeight=(size*1.58f).sp)

@Composable fun Num(s:String,size:Int, mod:Modifier=Modifier,c:Color=Paper,unit:String="",unitSize:Int=14) {
    BoxWithConstraints(mod) {
        val width=s.sumOf { ch->when(ch){'.'->.28;':'->.27;' '->.24;else->.633} }
        val space=unit.length*unitSize*.61+if(unit.isNotEmpty())3 else 0
        val available=with(androidx.compose.ui.platform.LocalDensity.current){maxWidth.toSp().value}
        val fitted=if(constraints.hasBoundedWidth) minOf(size.toFloat(),((available-space)/width.coerceAtLeast(.5)).toFloat().coerceAtLeast(10f)) else size.toFloat()
        Text(buildAnnotatedString {
            append(s)
            if (unit.isNotEmpty()) withStyle(SpanStyle(fontSize=unitSize.sp,color=if(c==Accent)Accent else Body,
                    letterSpacing=(-.015).em,fontFamily=InterfaceFont, fontWeight=FontWeight.SemiBold)) { append("\u2009$unit") }
        },fontSize=fitted.sp,fontFamily=Digits,fontWeight=FontWeight.Bold,maxLines=1,
            color=c,softWrap=false,letterSpacing=(-.047).em,
            style=TextStyle(fontFeatureSettings="tnum",platformStyle=PlatformTextStyle(includeFontPadding=false),
                lineHeight=(fitted*1.10f).sp))
    }
}
@Composable fun Logo() {
    Row(verticalAlignment=V) {
        Image(painterResource(R.drawable.ic_ridge),null,Modifier.size(39.dp),colorFilter=if(Daylight)ColorFilter.tint(Accent) else null)
        Text("RIDGE",color=Paper,fontSize=34.sp,fontFamily=Wordmark, fontStyle=FontStyle.Italic,
            fontWeight=FontWeight.Black,letterSpacing=(-.8).sp,modifier=Modifier.padding(start=2.dp,end=4.dp))
    }
}

enum class Ic(val data:String) {
    Settings("M9.8 2.2h4.4l.6 2.4 2.1 1.2 2.4-.7 2.2 3.8-1.8 1.8v2.6l1.8 1.8-2.2 3.8-2.4-.7-2.1 1.2-.6 2.4H9.8l-.6-2.4-2.1-1.2-2.4.7-2.2-3.8 1.8-1.8v-2.6L2.5 8.9l2.2-3.8 2.4.7 2.1-1.2ZM15.5 12a3.5 3.5 0 1 0-7 0 3.5 3.5 0 1 0 7 0"),
    Appearance("M22 12a10 10 0 1 0-20 0 10 10 0 1 0 20 0M12 5v14a7 7 0 0 0 0-14Z"),
    Chart("M4 20v-6m5 6V8m5 12V11m5 9V3"),
    Cloud("M6.6 18H6a4.7 4.7 0 1 1 .4-9.4A6.25 6.25 0 0 1 18.5 10a4 4 0 0 1-.5 8h-.7M12 21V11m-3.8 3.6L12 11l3.8 3.6"),
    Bike("M9.5 16a4 4 0 1 1-8 0 4 4 0 1 1 8 0m13 0a4 4 0 1 1-8 0 4 4 0 1 1 8 0M5.5 16l4.3-8h6.5L12 16H5.5ZM12 16 8.3 5M6 5h4M18.5 16 15 4h3"),
    Search("M19 10.6A8.1 8.1 0 1 0 2.8 10.6A8.1 8.1 0 1 0 19 10.6M16.5 16.4l5.1 5.1"),
    Bell("M5 12V9a7 7 0 0 1 14 0v3q0 3 2.4 5.6H2.6Q5 15 5 12M9.5 21Q12 23.8 14.5 21"),
    Plus("M4 12h16M12 4v16"),
    Minus("M4 12h16"),
    Pin("M12 22C7.5 17.3 4.2 13.6 4.2 9.3a7.8 7.8 0 0 1 15.6 0C19.8 13.6 16.5 17.3 12 22ZM14.6 9.5a2.6 2.6 0 1 1-5.2 0 2.6 2.6 0 1 1 5.2 0"),
    Arrow("M9 5l7 7-7 7"), Back("M15.5 4 7.5 12l8 8"), Down("M5 9l7 7 7-7"),
    More("M4 12h.1m7.9 0h.1m7.9 0h.1"),
    Heart("M12 20.6C9.6 18.9 1.9 14.2 1.9 8.5a5.35 5.35 0 0 1 10.1-2.6 5.35 5.35 0 0 1 10.1 2.6c0 5.7-7.7 10.4-10.1 12.1Z"),
    Comment("M12 2a10 9.2 0 0 1 0 18.4 12 12 0 0 1-4.6-1L2 21l1.6-5.1A10 9.2 0 0 1 12 2z"),
    Plane("M2.2 11.6 21.7 2.4 16 22l-5.3-6.3L2.2 11.6ZM10.7 15.7l11-13.3M10.7 15.7 9.5 21l3.3-2.7"),
    Share("M5 10H3.8v10c0 .9.9 1.5 1.7 1.5h13c1 0 1.7-.7 1.7-1.5V10H19M12 15V2m-5.1 5L12 2l5.1 5"),
    Save("M5 4.8A2 2 0 0 1 7 2.8h10a2 2 0 0 1 2 2V21l-7-4.7L5 21z"),
    Map("M2 5 8.6 2.2 15.4 5.1 22 2.3v16.5l-6.6 2.9-6.8-2.9L2 21.6ZM8.6 2.2v16.6m6.8-13.7v16.6"),
    Rec("M21 12A9 9 0 1 1 3 12A9 9 0 1 1 21 12Z"),
    Team("M8.6 12.5A4.4 4.4 0 1 0 8.6 3.7a4.4 4.4 0 0 0 0 8.8ZM1.4 21.2q.2-6 7.2-6t7.2 6M16 4.3a4.1 4.1 0 0 1 0 7.8m1.7 3.5q4.9 1 5 5.3"),
    Me("M16.8 7.5a4.8 4.8 0 1 0-9.6 0 4.8 4.8 0 1 0 9.6 0M3.65 21.2c.2-4.2 3.7-6.6 8.35-6.6s8.15 2.4 8.35 6.6"),
    Layers("M12 2 1.8 7.5 12 13l10.2-5.5ZM2 12l10 5.3L22 12M2 16.7 12 22l10-5.3"),
    Locate("M12 1v3M1 12h3M12 20v3m8-11h3M20 12A8 8 0 1 1 4 12A8 8 0 1 1 20 12Z"),
    Download("M12 2v13m-5.2-5.4 5.2 5.2 5.2-5.2M3 15v4q0 2 2 2h14q2 0 2-2v-4"),
    Nav("M1.8 11 21 2 14 22l-3.3-8.5Z"),
    Turn("M6 21V11q0-4 4-4h11m-5-5 5 5-5 5"),
    Ahead("M12 21 12 3M5 10 12 3 19 10"),
    Speaker("M2 9h4l6-5v16l-6-5H2ZM16 8q3.6 4 0 8m3-11q6 7 0 14"),
    Silent("M2 9h4l6-5v16l-6-5H2ZM16 9l6 6m0-6-6 6"),
    Camera("M4.5 6.8h3L9.2 4h5.6l1.7 2.8h3q2.6 0 2.6 2.5v8.3q0 2.5-2.6 2.5h-15q-2.6 0-2.6-2.5V9.3q0-2.5 2.6-2.5zM16.1 13a4.1 4.1 0 1 1-8.2 0 4.1 4.1 0 1 1 8.2 0"),
    Lock("M6 10h12Q20 10 20 12V20Q20 22 18 22H6Q4 22 4 20V12Q4 10 6 10ZM7.2 10V7a4.8 4.8 0 0 1 9.6 0v3M12 15v2.2"),
    Unlock("M6 10h12Q20 10 20 12V20Q20 22 18 22H6Q4 22 4 20V12Q4 10 6 10ZM7.2 10V7a4.8 4.8 0 0 1 9.6 0M12 15v2.2"),
    Trail("M6.7 19H15a3.5 3.5 0 0 0 0-7H9a3.5 3.5 0 0 1 0-7H17M6.7 19a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0M22.2 5a2.5 2.5 0 1 1-5 0 2.5 2.5 0 1 1 5 0"),
    Peak("M1 19 9.7 4l5 8.7L17 9.1l6 9.9H1ZM7.2 8.4l2.5 2.1 2.7-1.8"),
    Clock("M21.4 12a9.4 9.4 0 1 1-18.8 0 9.4 9.4 0 1 1 18.8 0M12 6v6l4.3 2.3"),
    Pause("M4 4Q4 3 5 3H9V21H5Q4 21 4 20ZM15 3H19Q20 3 20 4V20Q20 21 19 21H15Z"),
    Play("M5 3L21 12 5 21Z"), Stop("M4 4H20V20H4Z"),
    Star("M12 1.6 15.1 8 22 9 17 13.9 18.2 20.8 12 17.5 5.8 20.8 7 13.9 2 9 8.9 8Z"),
    Check("M3 12l6 6L21 5"), Close("M5 5l14 14M5 19 19 5"),
    Edit("M4 16 16 4 20 8 8 20 3 21ZM14 6 18 10M16 4l2-2 4 4-2 2"),
    Flag("M4 22V4q4-3 8-1t8 0v11q-4 2-8 0t-8 1"),
    Trash("M3 6h18M10 3h4M6 6l1 15h10l1-15M10 10v7M14 10v7"),
    Info("M21.4 12a9.4 9.4 0 1 1-18.8 0 9.4 9.4 0 1 1 18.8 0M12 11v6M12 7v.3"),
    Expand("M3 9V3h6M15 3h6v6M3 15v6h6M15 21h6v-6"),
    List("M4 5h.3M4 12h.3M4 19h.3M9 5h12M9 12h12M9 19h12"),
    Badge("M12 2l8 3v6q0 7-8 11-8-4-8-11V5ZM8.5 11.4 11 14l5-5"),
    File("M5 2h9l5 5v15H5ZM14 2v6h5M9 13h6M9 17h4")
}

@Composable fun Glyph(ic:Ic,n:Int=22,color:Color=Paper,solid:Boolean=false,mod:Modifier=Modifier,stroke:Float=1.9f) {
    val p = remember(ic) { PathParser.createPathFromPathData(ic.data).asComposePath() }
    Canvas(mod.size(n.dp)){
        scale(size.width/24f,size.height/24f,pivot=Offset.Zero){
            if(solid) drawPath(p,color)
            drawPath(p,color,style=Stroke(if(ic==Ic.More)3.4f else if(solid) 1.1f else stroke,cap=StrokeCap.Round,join=StrokeJoin.Round))
            when(ic){
                Ic.Appearance -> drawArc(color,-90f,180f,true,Offset(5f,5f),androidx.compose.ui.geometry.Size(14f,14f))
                Ic.Comment -> listOf(7f,12f,17f).forEach { drawCircle(if(solid) Ink else color,1.26f,Offset(it,11.5f)) }
                Ic.Rec -> drawCircle(color,5f,Offset(12f,12f))
                Ic.Locate -> drawCircle(color,2.75f,Offset(12f,12f))
                else -> {}
            }
        }
    }
}

@Composable
internal fun Modifier.reactionPulse(chosen:Boolean):Modifier {
    val scale=remember{Animatable(1f)}
    var last by remember{mutableStateOf(chosen)}
    LaunchedEffect(chosen){
        if(last!=chosen){
            last=chosen
            scale.animateTo(if(chosen)1.28f else .90f,tween(73,easing=LinearOutSlowInEasing))
            scale.animateTo(1f,spring(.55f,850f))
        }
    }
    return graphicsLayer {scaleX=scale.value;scaleY=scale.value}
}

@Composable fun RoundIcon(ic:Ic, name:String, mod:Modifier=Modifier, tint:Color=Paper,
              bg:Color=Color.Transparent, filled:Boolean=false, iconSize:Int=22, size:Int=44, action:()->Unit) {
    Box(mod.size(size.dp).clip(CircleShape).background(bg).desc(name).touch(action=action),contentAlignment=Alignment.Center) {
        Glyph(ic,iconSize,tint,filled,mod=if(ic==Ic.Save)Modifier.reactionPulse(filled) else Modifier)
    }
}
@Composable fun Action(text:String, mod:Modifier=Modifier, icon:Ic?=null, bg:Color=PrimaryFill,
                       tint:Color=OnPrimaryFill, enabled:Boolean=true, height:Int=54, textSize:Int=16, action:()->Unit){
    val c=if(enabled)tint else Muted
    Row(mod.heightIn(min=height.dp).clip(CircleShape).background(if(enabled)bg else Soft)
        .clickable(interactionSource=null,indication=PressMotion,enabled=enabled,role=Role.Button,onClick=action).padding(horizontal=10.dp,vertical=6.dp),
        horizontalArrangement=Arrangement.Center,verticalAlignment=V) {
        if(icon!=null){
            if(icon==Ic.Play || icon==Ic.Pause) Crossfade(icon,animationSpec=tween(135),label="Record action"){
                Glyph(it,21,c,true)
            } else Glyph(icon,21,c,icon==Ic.Nav || icon==Ic.Stop)
            Gap(8)
        }
        Label(text,textSize,c,true)
    }
}
@Composable fun Tag(text:String,color:Color=Accent, bg:Color=Moss) {
    Label(text,12,color,true,Modifier.panel(6,bg).padding(horizontal=9.dp,vertical=4.dp))
}
@Composable fun Grade(t:Trail) {
    val c = if(Daylight) listOf(Accent,Blue,Color(0xFF994825))[t.level]
        else listOf(Color(0xFF76EDA0),Blue,Color(0xFFFFAF83))[t.level]
    Row(Modifier.panel(6,c.copy(alpha=.14f)).padding(horizontal=8.dp,vertical=4.dp),verticalAlignment=V){
        Box(Modifier.size(9.dp).background(c,if(t.level==0)CircleShape else RoundedCornerShape(1.dp)))
        Gap(5)
        Label(t.grade,12,c,true)
    }
}
@Composable fun Chip(text:String,active:Boolean,click:()->Unit) {
    Box(Modifier.heightIn(min=44.dp).clip(RoundedCornerShape(16.dp)).touch(action=click), contentAlignment=Alignment.Center){
        Label(text,14,if(active)OnPrimaryFill else Body, active,Modifier.panel(18,if(active)PrimaryFill else Soft)
            .padding(horizontal=15.dp,vertical=8.dp))
    }
}
@Composable fun Bar(title:String, back:(()->Unit)?=null, trailing:@Composable RowScope.()->Unit={}) {
    val root=back==null
    Row(Modifier.fillMaxWidth().padding(start=if(root)18.dp else 5.dp,end=if(root)14.dp else 10.dp)
        .heightIn(min=if(root)68.dp else 56.dp),verticalAlignment=V){
        if(back!=null) RoundIcon(Ic.Back,"返回",tint=Accent,iconSize=24,action=back)
        BoxWithConstraints(Modifier.weight(1f)) {
            val limit=with(androidx.compose.ui.platform.LocalDensity.current){maxWidth.toSp().value}
            val headingSize=if(root) minOf(31,(limit/title.length.coerceAtLeast(1)).toInt().coerceAtLeast(20)) else 19
            Label(title,headingSize,bold=true,mod=Modifier.semantics{heading()},lines=2)
        }
        trailing()
    }
}
@Composable fun RowItem(icon:Ic, title:String, subtitle:String="", color:Color=Paper, action:()->Unit) {
    Row(Modifier.fillMaxWidth().touch(action=action).padding(horizontal=18.dp,vertical=17.dp),verticalAlignment=V){
        Glyph(icon,21,if(color==Paper)Accent else color,stroke=1.8f)
        Gap(13)
        Column(Modifier.weight(1f)){
            Label(title,16,color,true)
            if(subtitle.isNotEmpty()){Gap(3);Label(subtitle,13,Muted,lines=3)}
        }
        Gap(8); Glyph(Ic.Arrow,17,Muted)
    }
}
@Composable fun Field(value:String,placeholder:String, mod:Modifier=Modifier,search:Boolean=false, multi:Boolean=false,change:(String)->Unit){
    val focus=LocalFocusManager.current
    TextField(value,change,mod.fillMaxWidth().semantics{contentDescription=placeholder},
        singleLine=!multi,minLines=if(multi)4 else 1,maxLines=if(multi)7 else 1,
        textStyle=TextStyle(fontSize=15.sp,fontFamily=InterfaceFont,color=Paper,lineHeight=23.sp),
        leadingIcon=if(search) { { Glyph(Ic.Search,21,Muted) } } else null,
        trailingIcon=if(search && value.isNotEmpty()){ {RoundIcon(Ic.Close,"清除",tint=Muted,iconSize=18){change("")}} } else null,
        placeholder={ Label(placeholder,14,Muted,lines=2) },
        colors=TextFieldDefaults.colors(focusedContainerColor=Soft,unfocusedContainerColor=Soft,
            focusedIndicatorColor=Color.Transparent,unfocusedIndicatorColor=Color.Transparent),
        keyboardOptions=KeyboardOptions(imeAction=when{search->ImeAction.Search;multi->ImeAction.Default;else->ImeAction.Done}),
        keyboardActions=KeyboardActions(onDone={focus.clearFocus()},onSearch={focus.clearFocus()}),shape=RoundedCornerShape(16.dp))
}
@Composable fun Empty(icon:Ic,heading:String,copy:String, actionName:String="",act:()->Unit={}) {
    Column(Modifier.fillMaxWidth().padding(30.dp),horizontalAlignment=H){
        Gap(24)
        Box(Modifier.size(64.dp).panel(24,Moss),contentAlignment=Alignment.Center){Glyph(icon,29,Accent)}
        Gap(18);Label(heading,18,bold=true); Gap(8)
        Text(copy,color=Muted,textAlign=TextAlign.Center,fontSize=14.sp,lineHeight=22.sp)
        if(actionName!=""){Gap(20);Action(actionName,height=44,textSize=14,action=act)}
        Gap(18)
    }
}
@Composable fun Thumb(res:Int,mod:Modifier,desc:String?=null) {
    RideImage(res,desc,mod)
}
@Composable fun Avatar(res:Int,size:Int=42) {
    Thumb(res,Modifier.size(size.dp).clip(CircleShape).border(.7.dp,Color.White.copy(.13f),CircleShape))
}
@Composable fun Dot(color:Color=Lime,n:Int=8) = Box(Modifier.size(n.dp).background(color,CircleShape))

@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Sheet(title:String,close:()->Unit, content:@Composable ColumnScope.()->Unit) {
    ModalBottomSheet(modifier=Modifier.statusBarsPadding(),onDismissRequest=close, sheetState=rememberModalBottomSheetState(skipPartiallyExpanded=true),
        containerColor=Near,contentColor=Paper,dragHandle=null) {
        Box(Modifier.fillMaxWidth().padding(top=9.dp),contentAlignment=Alignment.Center){Box(Modifier.size(38.dp,5.dp).panel(4,Muted.copy(.45f)))}
        Row(Modifier.fillMaxWidth().padding(start=20.dp,end=10.dp,top=6.dp),verticalAlignment=V){
            Label(title,20,bold=true,mod=Modifier.weight(1f)); RoundIcon(Ic.Close,"关闭",iconSize=20,tint=Body,action=close)
        }
        Column(Modifier.fillMaxWidth().imePadding().verticalScroll(rememberScrollState()).padding(bottom=20.dp),content=content)
    }
}
@Composable fun Confirm(title:String,explanation:String,button:String,close:()->Unit,run:()->Unit) {
    AlertDialog(onDismissRequest=close,containerColor=Near,title={Label(title,20,bold=true,lines=2)},
        text={TextBlock(explanation)},confirmButton={TextButton(onClick=run){Label(button,16,Alert,true)}},
        dismissButton={TextButton(onClick=close){Label("取消",16,Body)}})
}
