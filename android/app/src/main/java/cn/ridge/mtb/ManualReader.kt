package cn.ridge.mtb

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun manualFile(book:Int,page:Int):String{
    require(book in 0..1 && page in 1..(if(book==0)20 else 2))
    return if(book==0)"gear/guide-"+page.toString().padStart(2,'0')+".jpg" else "gear/serial-$page.jpg"
}

@Composable
internal fun ManualReader(book:Int,start:Int,close:()->Unit){
    val count=if(book==0)20 else 2
    var page by rememberSaveable(book,start){mutableIntStateOf(start.coerceIn(1,count))}
    val assets=LocalContext.current.assets
    BackHandler(onBack=close)
    Column(Modifier.fillMaxSize().background(Base)){
        Bar(if(book==0)"前叉使用手册" else "查找序列号",back=close){
            Label("$page / $count",15,Muted,true,Modifier.padding(end=12.dp))
        }
        key(page){
            var failed by remember{mutableStateOf(false)}
            val image by produceState<ImageBitmap?>(null,book,page){
                val decoded=withContext(Dispatchers.IO){
                    runCatching{
                        assets.open(manualFile(book,page)).use{BitmapFactory.decodeStream(it)?.asImageBitmap()}
                    }.getOrNull()
                }
                failed=decoded==null
                value=decoded
            }
            var scale by remember{mutableFloatStateOf(1f)}
            var pan by remember{mutableStateOf(Offset.Zero)}
            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f).graphicsLayer{clip=true},contentAlignment=Alignment.Center){
                val bitmap=image
                if(bitmap==null){
                    if(failed)Label("此页暂时无法显示",14,Muted) else CircularProgressIndicator(color=Accent)
                }else{
                    val w=constraints.maxWidth.toFloat()
                    val h=constraints.maxHeight.toFloat()
                    val fit=minOf(w/bitmap.width,h/bitmap.height)
                    fun zoom(next:Float,offset:Offset=Offset.Zero){
                        scale=next.coerceIn(1f,4f)
                        val dx=((bitmap.width*fit*scale-w)/2).coerceAtLeast(0f)
                        val dy=((bitmap.height*fit*scale-h)/2).coerceAtLeast(0f)
                        pan=Offset(offset.x.coerceIn(-dx,dx),offset.y.coerceIn(-dy,dy))
                    }
                    Image(bitmap,"第 $page 页",Modifier.fillMaxSize()
                        .pointerInput(w,h){detectTapGestures(onDoubleTap={pt->
                            zoom(if(scale>1f)1f else 2.4f,(Offset(w/2,h/2)-pt)*1.4f)
                        })}
                        .pointerInput(w,h){detectTransformGestures{center,delta,factor,_->
                            val next=(scale*factor).coerceIn(1f,4f)
                            val anchor=center-Offset(w/2,h/2)
                            zoom(next,anchor+(pan-anchor)*(next/scale)+delta)
                        }}
                        .graphicsLayer{scaleX=scale;scaleY=scale;translationX=pan.x;translationY=pan.y})
                }
            }
            Row(Modifier.fillMaxWidth().padding(12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                Action("上一页",Modifier.weight(1f),bg=Near,tint=Paper,enabled=page>1,height=48){page--}
                Action(if(scale>1f)"还原" else "放大",Modifier.weight(1f),height=48){
                    pan=Offset.Zero
                    scale=if(scale>1f)1f else 2.4f
                }
                Action("下一页",Modifier.weight(1f),bg=Near,tint=Paper,enabled=page<count,height=48){page++}
            }
        }
    }
}
