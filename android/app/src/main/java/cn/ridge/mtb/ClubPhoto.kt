package cn.ridge.mtb

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.runtime.saveable.rememberSaveable
import java.util.UUID
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.ByteArrayOutputStream
import java.io.InputStream
import kotlin.math.roundToInt

internal const val clubPhotoLimit=1024*1024
internal const val clubPhotoSide=1440
internal fun clubPhotoSize(width:Int,height:Int):Pair<Int,Int>{
    require(width>0 && height>0 && width.toLong()*height<=150_000_000L)
    val ratio=minOf(1.0,clubPhotoSide.toDouble()/maxOf(width,height))
    return maxOf(1,(width*ratio).roundToInt()) to maxOf(1,(height*ratio).roundToInt())
}

internal fun readClubJpeg(input:InputStream,limit:Int):ByteArray {
    val data=ByteArrayOutputStream()
    val buffer=ByteArray(8192)
    while(true){
        val n=input.read(buffer)
        if(n<0)break
        require(n>0 && n<=limit-data.size())
        data.write(buffer,0,n)
    }
    return data.toByteArray().also{require(it.size>=4 && it[0]==(-1).toByte() && it[1]==(-40).toByte() &&
        it[it.size-2]==(-1).toByte() && it.last()==(-39).toByte())}
}

internal fun selectedBitmap(ctx:Context,uri:Uri):Bitmap {
    require(uri.scheme=="content")
    val resolver=ctx.contentResolver
    if(Build.VERSION.SDK_INT>=28){
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver,uri)){decoder,info,_->
            val (w,h)=clubPhotoSize(info.size.width,info.size.height)
            require(!info.isAnimated)
            decoder.setTargetSize(w,h)
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
        }
    }
    fun open()=requireNotNull(resolver.openInputStream(uri))
    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    open().use{BitmapFactory.decodeStream(it,null,opts)}
    val (width,height)=clubPhotoSize(opts.outWidth,opts.outHeight)
    var sample=1
    while(maxOf(opts.outWidth,opts.outHeight)/sample>clubPhotoSide*3/2)sample*=2
    opts.inJustDecodeBounds=false
    opts.inSampleSize=sample
    val orientation=runCatching{open().use{ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION,1)}}.getOrDefault(1)
    val bitmap=open().use{requireNotNull(BitmapFactory.decodeStream(it,null,opts))}
    val matrix=Matrix().apply{
        when(orientation){
            2->setScale(-1f,1f)
            3->setRotate(180f)
            4->setScale(1f,-1f)
            5->{setRotate(90f);postScale(-1f,1f)}
            6->setRotate(90f)
            7->{setRotate(270f);postScale(-1f,1f)}
            8->setRotate(270f)
        }
        preScale(width.toFloat()/bitmap.width,height.toFloat()/bitmap.height)
    }
    return Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,matrix,true).also{
        if(it!==bitmap)bitmap.recycle()
    }
}

// Draft images are separate EXIF-free copies. Only this prefix may be removed
// by the draft editor. Older post_ and ride_ originals always belong to Store.
private val ownImage=Regex("draft_[0-9a-f-]{36}[.]jpg")
internal fun Store.deleteDraftPhotos(media:List<String>){
    media.filter(ownImage::matches).forEach{file(it).delete()}
}

internal suspend fun Store.importDraftImage(uri:Uri)=withContext(Dispatchers.IO){
    val bitmap=selectedBitmap(ctx,uri)
    val name="draft_${UUID.randomUUID()}.jpg"
    try{storeBitmap(bitmap,name)}catch(e:Exception){
        file(name).delete()
        throw e
    }finally{bitmap.recycle()}
}

internal fun perPhotoBudget(count:Int):Int{
    require(count in 1..MAX_PHOTOS)
    return minOf(clubPhotoLimit,1200*1024/count)
}

private fun Store.encodeForClub(name:String,budget:Int):ByteArray {
    val path=file(name).path
    val options=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeFile(path,options)
    val (w,h)=clubPhotoSize(options.outWidth,options.outHeight)
    options.inJustDecodeBounds=false
    while(maxOf(options.outWidth,options.outHeight)/options.inSampleSize.coerceAtLeast(1)>clubPhotoSide*2)
        options.inSampleSize=options.inSampleSize.coerceAtLeast(1)*2
    val source=requireNotNull(BitmapFactory.decodeFile(path,options))
    val bytes=ByteArrayOutputStream()
    try{
        for(factor in listOf(1f,.76f,.54f,.34f)){
            val resized=Bitmap.createScaledBitmap(source,(w*factor).roundToInt().coerceAtLeast(1),
                (h*factor).roundToInt().coerceAtLeast(1),true)
            try{
                for(q in listOf(87,72,56)){
                    bytes.reset()
                    check(resized.compress(Bitmap.CompressFormat.JPEG,q,bytes))
                    if(bytes.size()<=budget)return bytes.toByteArray()
                }
            }finally{if(source!==resized)resized.recycle()}
        }
        throw IllegalArgumentException("image too large")
    }finally{source.recycle()}
}

internal suspend fun Store.clubPictures(files:List<String>):List<ByteArray> = withContext(Dispatchers.IO){
    files.map{
        ensureActive()
        require(validClubFilename(it))
        encodeForClub(it,perPhotoBudget(files.size))
    }
}

private val clubImageSlots=Semaphore(2)

@Composable
internal fun ClubPostPhoto(id:Long,detail:Boolean,api:ClubApi,open:()->Unit,count:Int=1){
    var preview by remember(id){mutableStateOf(false)}
    val pager=rememberPagerState(pageCount={count})
    val nav=LocalNav.current
    val key="club-$id"
    var selected by rememberSaveable(id){mutableIntStateOf(nav.browse.photos.page(key,count))}
    LaunchedEffect(id,count){
        pager.scrollToPage(selected.coerceIn(0,count-1))
        snapshotFlow{pager.settledPage}.collect{
            selected=it
            nav.browse.photos.update(key,it,count)
        }
    }
    Box(Modifier.fillMaxWidth().panel(15,Soft)){
        HorizontalPager(pager,Modifier.fillMaxWidth().aspectRatio(1.32f),userScrollEnabled=count>1){i->
            ClubFrame(id,i,api,full=false,fit=detail,onTap={
                if(detail)preview=true else {nav.browse.photos.update(key,i,count);open()}
            })
        }
        if(count>1)Label("${pager.currentPage+1} / $count",12,Snow,true,
            Modifier.align(Alignment.TopEnd).padding(11.dp).panel(16,Night.copy(.7f)).padding(10.dp,5.dp))
    }
    if(preview)Dialog(onDismissRequest={preview=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
        Box(Modifier.fillMaxSize().background(Night),contentAlignment=Alignment.Center){
            val large=rememberPagerState(initialPage=pager.currentPage,pageCount={count})
            HorizontalPager(large,Modifier.fillMaxSize()){index->
                ClubFrame(id,index,api,full=true,fit=true,onTap={preview=false})
            }
            LaunchedEffect(large){
                snapshotFlow{large.settledPage}.collect{pager.scrollToPage(it)}
            }
            if(count>1)Label("${large.currentPage+1} / $count",14,Snow,true,
                Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(24.dp))
            RoundIcon(Ic.Back,"返回",mod=Modifier.align(Alignment.TopStart).statusBarsPadding().padding(12.dp),
                tint=Snow,bg=Night.copy(.78f)){preview=false}
        }
    }
    Gap(12)
}

@Composable
private fun ClubFrame(id:Long,index:Int,api:ClubApi,full:Boolean,fit:Boolean,onTap:()->Unit){
    var retry by remember(id,index){mutableIntStateOf(0)}
    var photo by remember(id,index,retry){mutableStateOf<Bitmap?>(null)}
    var error by remember(id,index,retry){mutableStateOf(false)}
    LaunchedEffect(id,index,retry){
        try{
            photo=clubImageSlots.withPermit{
                withContext(Dispatchers.IO){
                    val data=api.image(id,!full,index)
                    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
                    BitmapFactory.decodeByteArray(data,0,data.size,opts)
                    require(opts.outWidth in 1..clubPhotoSide && opts.outHeight in 1..clubPhotoSide)
                    requireNotNull(BitmapFactory.decodeByteArray(data,0,data.size))
                }
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error=true}
    }
    val image=photo
    if(image==null){
        Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
            if(error)Label("照片未载入，点此重试",14,if(full)Snow else Body,true,Modifier.touch{retry++}.padding(14.dp))
            else CircularProgressIndicator(Modifier.size(24.dp),color=Accent,strokeWidth=2.dp)
        }
    }else Image(image.asImageBitmap(),"动态照片 ${index+1}",Modifier.fillMaxSize()
            .touch(if(full)"关闭照片" else if(fit)"放大照片" else "查看图文动态",action=onTap),
            contentScale=if(fit)ContentScale.Fit else ContentScale.Crop)
}
