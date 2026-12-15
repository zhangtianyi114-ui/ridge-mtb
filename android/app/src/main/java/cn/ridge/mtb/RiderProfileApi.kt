package cn.ridge.mtb

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal const val RIDER_NAME_LENGTH=20
internal const val RIDER_BIO_LENGTH=100
internal fun String.riderLength() = codePointCount(0,length)

internal fun validRiderText(value:String,limit:Int):Boolean {
    if(value.riderLength()>limit)return false
    return value.codePoints().noneMatch {
        Character.isISOControl(it) || it in 0xd800..0xdfff || it==0xfffd || it==0x61c || it==0x200b ||
            it==0x200e || it==0x200f || it in 0x2028..0x202e || it in 0x2066..0x2069 || it==0xfeff
    }
}

internal fun validRiderName(name:String):Boolean = name.isNotBlank() &&
    validRiderText(name,RIDER_NAME_LENGTH) && name.codePoints().anyMatch {
        !Character.isWhitespace(it) && Character.getType(it)!=Character.FORMAT.toInt()
    }

internal enum class RiderImage(val width:Int,val height:Int,val limit:Int) {
    Avatar(384,384,128*1024), Cover(1200,600,384*1024), Thumb(72,72,3072)
}

internal data class RiderCrop(val left:Int,val top:Int,val width:Int,val height:Int,val targetWidth:Int,val targetHeight:Int)

// Crop to the same aspect ratio used by both the editor and the public profile.
internal fun RiderImage.crop(width:Int,height:Int):RiderCrop{
    require(width>0 && height>0)
    val ratio=this.width/this.height
    val h=minOf(height,width/ratio)
    require(h>0)
    val w=h*ratio
    val th=minOf(this.height,h)
    return RiderCrop((width-w)/2,(height-h)/2,w,h,th*ratio,th)
}

internal class RiderUpload(val bitmap:Bitmap,val bytes:ByteArray)
internal class RiderPost(val id:Long,val text:String,val at:Long,val photo:Boolean)
internal class RiderDetails(
    val viewer:UUID,val mine:Boolean,val revision:Long,val name:String,val bio:String,
    val avatar:Bitmap?,val cover:Bitmap?,val posts:List<RiderPost>,val before:Long
)
internal class RiderError(val status:Int):IOException()

internal suspend fun prepareRiderPhoto(ctx:Context,uri:Uri,kind:RiderImage)=withContext(Dispatchers.IO){
    val original=selectedBitmap(ctx.applicationContext,uri)
    val image=try {
        val crop=kind.crop(original.width,original.height)
        Bitmap.createBitmap(crop.targetWidth,crop.targetHeight,Bitmap.Config.ARGB_8888).also { bitmap ->
            val canvas=Canvas(bitmap)
            canvas.drawColor(android.graphics.Color.BLACK)
            canvas.drawBitmap(original,Rect(crop.left,crop.top,crop.left+crop.width,crop.top+crop.height),
                Rect(0,0,bitmap.width,bitmap.height),Paint(Paint.FILTER_BITMAP_FLAG))
        }
    } finally {original.recycle()}
    val data=ByteArrayOutputStream()
    for(quality in listOf(90,82,72,60,47)){
        ensureActive()
        data.reset()
        check(image.compress(Bitmap.CompressFormat.JPEG,quality,data))
        if(data.size()<=kind.limit)return@withContext RiderUpload(image,data.toByteArray())
    }
    throw RiderError(413)
}

internal fun riderImage(encoded:String,kind:RiderImage):Bitmap? {
    if(encoded.isEmpty())return null
    require(encoded.length<=((kind.limit+2)/3)*4)
    val bytes=Base64.getDecoder().decode(encoded)
    require(bytes.size in 1..kind.limit)
    val opts=BitmapFactory.Options().apply{inJustDecodeBounds=true}
    BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
    require(opts.outMimeType=="image/jpeg" && opts.outWidth in 1..kind.width &&
        opts.outHeight in 1..kind.height && opts.outWidth*kind.height==opts.outHeight*kind.width)
    return requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
}

internal class RiderProfileApi(ctx:Context) {
    private val vault=SessionVault(ctx.applicationContext)
    private suspend fun session(viewer:UUID?)=accountLock.withLock{
        vault.read()?.takeIf{ !it.pendingLogout && it.account.expiresAt>Instant.now() &&
            (viewer==null || viewer==it.account.id) } ?: throw RiderError(401)
    }

    // Bind edits, pagination and responses to the account that opened this page.
    private suspend fun request(viewer:UUID?,data:JSONObject):Pair<UUID,JSONObject> {
        val user=session(viewer)
        val bytes=data.toString().toByteArray()
        require(bytes.size<=1024*1024)
        currentCoroutineContext().ensureActive()
        val conn=URL("https://trails.maplezhang.top/v1/community/profile").openConnection() as HttpsURLConnection
        try {
            conn.requestMethod="POST"
            conn.useCaches=false
            conn.doOutput=true
            conn.instanceFollowRedirects=false
            conn.connectTimeout=5000
            conn.readTimeout=14000
            conn.setRequestProperty("Authorization","Bearer "+user.token)
            conn.setRequestProperty("Content-Type","application/json")
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use{it.write(bytes)}
            if(conn.responseCode!=200)throw RiderError(conn.responseCode)
            val raw=conn.inputStream.bufferedReader().use{reader->
                val buffer=CharArray(8192)
                buildString{
                    while(true){
                        val n=reader.read(buffer)
                        if(n<0)break
                        require(length+n<=1024*1024)
                        append(buffer,0,n)
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            session(user.account.id)
            return user.account.id to JSONObject(raw)
        } finally {conn.disconnect()}
    }

    suspend fun fetch(action:String="get",message:Long=0,before:Long=0,viewer:UUID?=null):RiderDetails=
        withContext(Dispatchers.IO){
            val (account,response)=request(viewer,JSONObject().put("action",action).put("message",message).put("before",before))
            val rows=response.optJSONArray("posts")
            require((rows?.length()?:0)<=15)
            val items=List(rows?.length()?:0){ index ->
                val row=checkNotNull(rows).getJSONObject(index)
                RiderPost(row.getLong("id"),row.getString("text"),Instant.parse(row.getString("at")).toEpochMilli(),row.getBoolean("photo"))
            }
            val mine=response.getBoolean("mine")
            require(mine || message>0)
            val kind=if(action=="summary")RiderImage.Thumb else RiderImage.Avatar
            RiderDetails(account,mine,response.optLong("revision"),response.getString("nickname"),response.getString("bio"),
                riderImage(response.optString("avatar"),kind),riderImage(response.optString("cover"),RiderImage.Cover),
                items,response.optLong("before"))
        }

    suspend fun save(base:RiderDetails,name:String,bio:String,avatar:RiderUpload?,cover:RiderUpload?,
                     removeAvatar:Boolean,removeCover:Boolean)=withContext(Dispatchers.IO){
        require(base.mine && validRiderName(name) && validRiderText(bio,RIDER_BIO_LENGTH))
        val data=JSONObject().put("action","save").put("confirmed",true).put("revision",base.revision)
            .put("nickname",name.trim()).put("bio",bio.trim()).put("removeAvatar",removeAvatar).put("removeCover",removeCover)
        avatar?.let{data.put("avatar",Base64.getEncoder().encodeToString(it.bytes))}
        cover?.let{data.put("cover",Base64.getEncoder().encodeToString(it.bytes))}
        val (_,reply)=request(base.viewer,data)
        check(reply.getLong("revision")==base.revision+1)
    }
}
