package cn.ridge.mtb

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.viewinterop.AndroidView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewOutcomeReceiver
import androidx.webkit.WebViewStartUpConfig
import androidx.webkit.WebViewStartUpResult
import androidx.webkit.WebViewStartupException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.withTimeoutOrNull

private const val gearHost="appassets.androidplatform.net"

// Only initialise the local rendering engine. No Activity, page, or user content is cached.
// Both callers run on the main thread. A quick tap joins the same process-wide startup.
private var engine:CompletableDeferred<Boolean>?=null
internal fun prepareGearEngine(app:android.app.Application):CompletableDeferred<Boolean>{
    engine?.let{return it}
    val result=CompletableDeferred<Boolean>()
    engine=result
    val background=Dispatchers.IO.asExecutor()
    val config=WebViewStartUpConfig.Builder { task->
        background.execute {
            try { task.run() }
            catch (_:RuntimeException) { result.complete(false) }
        }
    }.build()
    try {
        WebViewCompat.startUpWebView(app,config,
            object:WebViewOutcomeReceiver<WebViewStartUpResult,WebViewStartupException>{
                override fun onResult(value:WebViewStartUpResult){result.complete(true)}
                override fun onError(error:WebViewStartupException){result.complete(false)}
            })
    }catch (_:RuntimeException){result.complete(false)}
    return result
}
private val gearPath=Regex("/gear/[a-zA-Z0-9_-]+\\.(jpg|webp|html)")

// The bundled manual runs on its own origin. No native bridge, remote scripts,
// content providers or arbitrary files are exposed to the document.
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun Equipment(){
    val nav=LocalNav.current
    var attempt by remember{mutableIntStateOf(0)}
    var available by remember(attempt){mutableStateOf<Boolean?>(null)}
    LaunchedEffect(attempt){
        val pending=prepareGearEngine(nav.app)
        available=withTimeoutOrNull(8000){pending.await()}?:false
    }
    if(available!=true){
        Column(Modifier.fillMaxSize()){
            Bar("装备手册",nav::back)
            if(available==null)androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth(),color=Accent)
            if(available==false)Empty(Ic.File,"无法打开装备手册","请检查手机的网页显示组件是否可用。","重试"){
                engine=null
                attempt++
            }
        }
        return
    }
    var manual by rememberSaveable{mutableStateOf<String?>(null)}
    var view by remember { mutableStateOf<WebView?>(null) }
    var picker by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val choose=rememberLauncherForActivityResult(ActivityResultContracts.GetContent()){ uri->
        picker?.onReceiveValue(uri?.takeIf{it.scheme=="content"}?.let{arrayOf(it)})
        picker=null
    }
    val theme=(if(Daylight)"light" else "dark") + (if(nav.store.flag("contrast"))"-contrast" else "")
    val base=Base.toArgb()
    fun leave(){ if(nav.top=="gear")nav.back() }
    BackHandler(enabled=nav.top=="gear" && manual==null){
        val page=view
        if(page==null)leave()
        else page.evaluateJavascript("typeof ridgeBack==='function' && ridgeBack()"){
            if(it!="true" && view===page)leave()
        }
    }
    Box(Modifier.fillMaxSize().navigationBarsPadding()){
    AndroidView(modifier=Modifier.fillMaxSize(),factory={context->
        val assets=context.assets
        WebView(context).apply{
            view=this
            setBackgroundColor(base)
            settings.apply {
                javaScriptEnabled=true
                domStorageEnabled=true
                allowFileAccess=false
                allowContentAccess=false
                mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically=false
            }
            webViewClient=object:WebViewClient(){
                override fun shouldInterceptRequest(v:WebView,r:WebResourceRequest):WebResourceResponse{
                    val url=r.url
                    val path=url.path.orEmpty()
                    if(url.scheme=="https" && url.authority==gearHost && gearPath.matches(path)){
                        val type=when(path.substringAfterLast('.')){
                            "html"->"text/html"
                            "jpg"->"image/jpeg"
                            else->"image/webp"
                        }
                        val data=runCatching{assets.open(path.drop(1))}.getOrNull()
                        if(data!=null)return WebResourceResponse(type,if(type=="text/html")"UTF-8" else null,data)
                    }
                    return WebResourceResponse("text/plain","UTF-8",403,"Unavailable",emptyMap(),null)
                }
                override fun shouldOverrideUrlLoading(v:WebView,r:WebResourceRequest):Boolean{
                    if(!r.isForMainFrame || !r.hasGesture() || r.url.scheme!="https")return true
                    if(r.url.authority==gearHost){
                        if(r.url.path=="/exit")leave()
                        val book=when(r.url.path){"/manual/0"->0;"/manual/1"->1;else->return true}
                        val index=r.url.fragment?.removePrefix("page=")?.toIntOrNull()?:1
                        manual="$book/$index"
                    } else runCatching{
                        context.startActivity(Intent(Intent.ACTION_VIEW,r.url).addCategory(Intent.CATEGORY_BROWSABLE))
                    }.onFailure{nav.app.hint("未找到可打开链接的浏览器")}
                    return true
                }
            }
            webChromeClient=object:WebChromeClient(){
                override fun onShowFileChooser(v:WebView,cb:ValueCallback<Array<Uri>>,params:FileChooserParams):Boolean{
                    picker?.onReceiveValue(null)
                    picker=cb
                    runCatching{choose.launch("image/*")}.onFailure{
                        picker=null
                        cb.onReceiveValue(null)
                        nav.app.hint("暂时无法选择照片")
                    }
                    return true
                }
            }
            loadUrl("https://$gearHost/gear/index.html?$theme")
        }
    },onRelease={
        picker?.onReceiveValue(null)
        picker=null
        view=null
        it.stopLoading()
        it.destroy()
    },update={it.visibility=if(manual==null)android.view.View.VISIBLE else android.view.View.INVISIBLE})
    manual?.let{key->
        ManualReader(key.substringBefore('/').toInt(),key.substringAfter('/').toInt()){manual=null}
    }
    }
}
