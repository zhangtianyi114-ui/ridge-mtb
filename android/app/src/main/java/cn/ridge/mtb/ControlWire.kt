package cn.ridge.mtb

import com.google.gson.Strictness
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.StringReader
import java.net.URL
import java.nio.ByteBuffer
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Only four optional entry points can be paused. Local rides and data access
 * are deliberately outside this model, even below a recommended version. */
internal data class AppFeatures(
    val publishing:Boolean=true,
    val teamCreation:Boolean=true,
    val cloudBackup:Boolean=true,
    val weather:Boolean=true
)

internal data class AppRelease(
    val code:Int,
    val name:String,
    val minimum:Int,
    val url:String,
    val notes:String
) {
    fun available(installed:Int)=code>installed && url.isNotEmpty()
    fun recommended(installed:Int)=available(installed) && installed<minimum
}

internal data class ReleaseConfig(
    val revision:Long,
    val channel:String,
    val ttlSeconds:Int,
    val notice:String,
    val features:AppFeatures,
    val update:AppRelease
)

internal data class CheckedRelease(val config:ReleaseConfig,val checkedAt:Long) {
    fun fresh(now:Long)=checkedAt>0 && now>=checkedAt && now-checkedAt<config.ttlSeconds*1000L
    fun persist(body:String)="$checkedAt\n$body"
}

private const val host="https://trails.maplezhang.top"
private val channels=setOf("preview","play","china")
private val version=Regex("""(?:0|[1-9][0-9]{0,3})(?:\.(?:0|[1-9][0-9]{0,3})){2}""")
private val appGallery=Regex("""https://appgallery\.huawei\.com/app/C[0-9]{1,20}""")
private val number=Regex("0|[1-9][0-9]*")
private const val MAX_BODY=16*1024
private const val MAX_CODE=2_100_000_000

// Exact strings avoid differences between URI parsers. No redirects are
// followed by this client. Only an explicit tap opens the external app.
internal fun trustedRelease(channel:String,code:Int,url:String):Boolean {
    if(code !in 1..MAX_CODE)return false
    return when(channel){
        "preview"->url=="$host/releases/ridge-$code.apk"
        "play"->url=="https://play.google.com/store/apps/details?id=cn.ridge.mtb"
        "china"->appGallery.matches(url)
        else->false
    }
}

private inline fun JsonReader.fields(read:(String)->Unit) {
    beginObject()
    val seen=mutableSetOf<String>()
    while(hasNext()){
        val key=nextName()
        require(seen.add(key))
        read(key)
    }
    endObject()
}

private fun JsonReader.integer(low:Long,high:Long):Long {
    require(peek()==JsonToken.NUMBER)
    val value=nextString()
    require(number.matches(value))
    return value.toLong().also{require(it in low..high)}
}

private fun JsonReader.flag():Boolean {
    require(peek()==JsonToken.BOOLEAN)
    return nextBoolean()
}

private fun JsonReader.copyText(limit:Int):String {
    require(peek()==JsonToken.STRING)
    val raw=nextString()
    require(raw.codePointCount(0,raw.length)<=limit)
    val text=raw.replace("\r\n","\n")
    // Reject unpaired surrogates, bidi overrides and hidden formatting controls.
    require(Charsets.UTF_8.newEncoder().canEncode(text))
    require(text.none{(it!='\n' && it.isISOControl()) || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069'})
    return text
}

private fun JsonReader.features():AppFeatures {
    var publishing:Boolean?=null
    var team:Boolean?=null
    var backup:Boolean?=null
    var weather:Boolean?=null
    fields{
        when(it){
            "publishing"->publishing=flag()
            "teamCreation"->team=flag()
            "cloudBackup"->backup=flag()
            "weather"->weather=flag()
            else->skipValue()
        }
    }
    return AppFeatures(requireNotNull(publishing),requireNotNull(team),requireNotNull(backup),requireNotNull(weather))
}

private fun JsonReader.release(channel:String):AppRelease {
    var code:Int?=null
    var name:String?=null
    var minimum:Int?=null
    var url:String?=null
    var notes:String?=null
    fields{
        when(it){
            "code"->code=integer(1,MAX_CODE.toLong()).toInt()
            "name"->name=copyText(14)
            "minimum"->minimum=integer(0,MAX_CODE.toLong()).toInt()
            "url"->url=copyText(128)
            "notes"->notes=copyText(600)
            else->skipValue()
        }
    }
    val update=AppRelease(requireNotNull(code),requireNotNull(name),requireNotNull(minimum),requireNotNull(url),requireNotNull(notes))
    require(version.matches(update.name) && update.minimum<=update.code)
    require(if(update.url.isEmpty())update.minimum==0 else trustedRelease(channel,update.code,update.url))
    return update
}

internal fun parseRelease(body:String,channel:String):ReleaseConfig {
    require(channel in channels && body.length<=MAX_BODY)
    return JsonReader(StringReader(body)).use{r->
        r.strictness=Strictness.STRICT
        var revision:Long?=null
        var expected:String?=null
        var ttl:Int?=null
        var notice:String?=null
        var features:AppFeatures?=null
        var update:AppRelease?=null
        r.fields{
            when(it){
                "revision"->revision=r.integer(1,Long.MAX_VALUE)
                "channel"->expected=r.copyText(16)
                "ttlSeconds"->ttl=r.integer(60,3600).toInt()
                "notice"->notice=r.copyText(160)
                "features"->features=r.features()
                "update"->update=r.release(channel)
                else->r.skipValue()
            }
        }
        require(r.peek()==JsonToken.END_DOCUMENT && expected==channel)
        ReleaseConfig(requireNotNull(revision),channel,requireNotNull(ttl),requireNotNull(notice),
            requireNotNull(features),requireNotNull(update))
    }
}

internal fun restoredRelease(raw:String,channel:String,now:Long):CheckedRelease? {
    if(raw.isEmpty())return null
    return runCatching {
        val saved=raw.substringBefore('\n').toLong()
        if(saved<=0 || now<saved || now-saved>=3600_000L)return null
        CheckedRelease(parseRelease(raw.substringAfter('\n'),channel),saved).takeIf{it.fresh(now)}
    }.getOrNull()
}

internal fun pulsePayload(channel:String,code:Int,installation:String):String {
    require(channel in channels && code in 1..MAX_CODE)
    val id=UUID.fromString(installation)
    require(id.version()==4 && id.variant()==2 && id.toString()==installation)
    return """{"channel":"$channel","code":$code,"installation":"$id"}"""
}

internal fun releaseBody(input:InputStream):String=input.use{
    val buffer=ByteArray(2048)
    val out=ByteArrayOutputStream()
    while(true){
        val n=it.read(buffer)
        if(n<0)break
        require(out.size()+n<=MAX_BODY)
        out.write(buffer,0,n)
    }
    Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(out.toByteArray())).toString()
}

private fun connection(path:String)=(URL("$serviceOrigin/v1/app/$path").openConnection() as HttpsURLConnection).apply{
    instanceFollowRedirects=false
    useCaches=false
    connectTimeout=3200
    readTimeout=4800
    setRequestProperty("Accept","application/json")
    setRequestProperty("Cache-Control","no-store")
    setRequestProperty("User-Agent","RIDGE")
}

// Update checks never read an account, statistics preference or installation ID.
internal suspend fun fetchRelease(channel:String):Pair<CheckedRelease,String> = withContext(Dispatchers.IO){
    require(channel in channels)
    val api=connection("config/$channel")
    try{
        api.requestMethod="GET"
        require(api.responseCode==200)
        val body=releaseBody(api.inputStream)
        val checked=CheckedRelease(parseRelease(body,channel),System.currentTimeMillis())
        checked to checked.persist(body)
    }finally{api.disconnect()}
}

internal suspend fun sendPulse(channel:String,code:Int,installation:String)=withContext(Dispatchers.IO){
    val bytes=pulsePayload(channel,code,installation).toByteArray(Charsets.UTF_8)
    val api=connection("pulse")
    try{
        api.requestMethod="POST"
        api.doOutput=true
        api.setRequestProperty("Content-Type","application/json; charset=utf-8")
        api.setFixedLengthStreamingMode(bytes.size)
        currentCoroutineContext().ensureActive()
        api.outputStream.use{
            currentCoroutineContext().ensureActive()
            it.write(bytes)
        }
        require(api.responseCode==204)
    }finally{api.disconnect()}
}
