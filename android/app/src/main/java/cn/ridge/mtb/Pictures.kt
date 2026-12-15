package cn.ridge.mtb

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Community, detail and the route list often show the same 1 MP WebP at once.
// Keep decoded resources by byte cost and never decode them during layout.
private object PhotoMemory {
    private val limit=(Runtime.getRuntime().maxMemory()/9).coerceIn(12L shl 20,40L shl 20).toInt()
    val images=object : LruCache<Any,Bitmap>(limit) {
        override fun sizeOf(key:Any,value:Bitmap)=value.allocationByteCount
    }
    val locks=Array(8){Any()}
}

@Composable
internal fun rememberRideBitmap(id:Int,file:String?=null,maxEdge:Int=0):Bitmap? {
    val app=LocalContext.current.applicationContext as RidgeApp
    val key:Any=if(file==null)id else file to maxEdge
    val bitmap by key(key) {
        produceState(PhotoMemory.images.get(key),key){
            if(value==null) value=withContext(Dispatchers.IO) {
                synchronized(PhotoMemory.locks[key.hashCode() and 7]){
                    PhotoMemory.images.get(key)?:runCatching {
                        val decoded=if(file!=null) {
                            val path=app.store.file(file).path
                            val options=BitmapFactory.Options()
                            if(maxEdge>0) {
                                options.inJustDecodeBounds=true
                                BitmapFactory.decodeFile(path,options)
                                options.inJustDecodeBounds=false
                                options.inSampleSize=1
                                while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize>maxEdge)
                                    options.inSampleSize*=2
                            }
                            BitmapFactory.decodeFile(path,options)
                        }else BitmapFactory.decodeResource(app.resources,id)
                        decoded?.also {
                            it.prepareToDraw()
                            PhotoMemory.images.put(key,it)
                        }
                    }.getOrNull()
                }
            }
        }
    }
    return bitmap
}

@Composable
internal fun RideImage(id:Int,desc:String?,mod:Modifier,scale:ContentScale=ContentScale.Crop,
                       file:String?=null,maxEdge:Int=1280) {
    val bitmap=rememberRideBitmap(id,file,maxEdge)
    Box(mod.background(Soft)) {
        bitmap?.let { img ->
            Image(remember(img){img.asImageBitmap()},desc,Modifier.fillMaxSize(),contentScale=scale)
        }
    }
}
