package cn.ridge.mtb

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

internal enum class CatalogKind(val label:String,val path:String){
    POSTS("动态","community/posts"), TRAILS("路线","trails")
}

internal sealed interface CatalogRow {
    val id:Long
    val title:String
    val date:Instant
    val text:String

    data class Post(
        override val id:Long,override val title:String,override val date:Instant,override val text:String,
        val author:String,val trailId:Long?
    ):CatalogRow

    data class Trail(
        override val id:Long,override val title:String,override val date:Instant,override val text:String,
        val city:String,val difficulty:Int,val distance:Int,val climb:Int,
        val park:ParkTrail?=null, val category:String?=null, val sharedPath:List<Fix> = emptyList()
    ):CatalogRow
}

internal data class CatalogPage(val rows:List<CatalogRow>,val next:Long?)
internal class CatalogUnavailable:IOException()

internal data class CatalogDetail(val row:CatalogRow?,val error:String="")

// A transport failure may leave the current map visible with its open status
// suppressed. A withdrawal, malformed reply or incompatible record clears it.
internal suspend fun refreshCatalogDetail(previous:CatalogRow?,fetch:suspend ()->CatalogRow):CatalogDetail {
    return try {
        val fresh=fetch()
        val track=previous?.parkInfo?.track
        val park=fresh.parkInfo
        if(fresh is CatalogRow.Trail && fresh.id==previous?.id && track!=null && park?.track!=null &&
            track.path.fixes==park.track.path.fixes){
            // A status-only update should not reset the map or weather selection.
            CatalogDetail(fresh.copy(park=park.copy(track=track)))
        }else CatalogDetail(fresh)
    }catch(e:CancellationException){throw e}
    catch(_:CatalogUnavailable){CatalogDetail(null,"找不到这条内容")}
    catch(_:IOException){CatalogDetail(previous?.takeIf{it.parkInfo!=null},"暂时无法加载详情")}
    catch(_:Exception){CatalogDetail(null,"暂时无法加载详情")}
}

// Only the public endpoints accept these IDs. Never reinterpret them as a local
// trail's list index, a local ride ID, or an identifier for a draft post.
internal object PublicCatalog {
    private val BASE="$serviceOrigin/v1/"
    internal fun endpoint(kind:CatalogKind,cursor:Long?=null,id:Long?=null,parksOnly:Boolean=false):String {
        require(!parksOnly || (kind==CatalogKind.TRAILS && id==null))
        require(cursor==null || id==null)
        require((cursor?:1)>0 && (id?:1)>0)
        return BASE+kind.path+when{
            id!=null->"/$id"
            parksOnly->"?park=1"+(cursor?.let{"&cursor=$it"}?:"")
            cursor!=null->"?cursor=$cursor"
            else->""
        }
    }
    private fun JsonObject.required(field:String):String =
        get(field).asString.trim().also{require(it.isNotBlank())}
    private fun JsonObject.identifier(field:String):Long? =
        get(field)?.takeUnless{it.isJsonNull}?.asString?.toLong()?.also{require(it>0)}

    private fun row(kind:CatalogKind,obj:JsonObject,detail:Boolean):CatalogRow {
        val id=requireNotNull(obj.identifier("id"))
        val published=Instant.parse(obj.required("publishedAt"))
        return when(kind){
            CatalogKind.POSTS->CatalogRow.Post(id,obj.required("title"),published,
                obj.get(if(detail)"body" else "preview").asString,obj.required("author"),obj.identifier("trailId"))
            CatalogKind.TRAILS->{
                val distance=obj.get("distanceM").asString.toInt().also{require(it>0)}
                val category=obj["category"]?.asString?.also{require(it in routeTypes)}
                val public=if(category!=null)decodeSubmission(obj,detail,distance) else emptyList()
                CatalogRow.Trail(id,obj.required("name"),published,
                    if(detail)obj.get("description")?.takeUnless{it.isJsonNull}?.asString.orEmpty() else "",obj.required("city"),
                    obj.get("difficulty").asString.toInt().also{require(it in 1..5)},distance,
                    obj.get("ascentM").asString.toInt().also{require(it>=0)},if(category==null)decodePark(obj,detail,distance) else null,category,public)
            }
        }
    }

    internal fun decodePage(kind:CatalogKind,raw:String,cursor:Long?=null):CatalogPage {
        val json=JsonParser.parseString(raw).asJsonObject
        val rows=json.getAsJsonArray("items").map{row(kind,it.asJsonObject,false)}
        require(rows.size<=30 && rows.zipWithNext().all{(a,b)->a.id>b.id})
        if(cursor!=null)require(rows.all{it.id<cursor})
        val next=json.identifier("nextCursor")
        if(next!=null)require(next==rows.lastOrNull()?.id)
        return CatalogPage(rows,next)
    }
    internal fun decodeDetail(kind:CatalogKind,id:Long,raw:String):CatalogRow =
        row(kind,JsonParser.parseString(raw).asJsonObject,true).also{require(it.id==id)}

    private fun read(url:String):String {
        val http=URL(url).openConnection() as HttpsURLConnection
        try {
            http.requestMethod="GET"
            http.connectTimeout=6500
            http.readTimeout=9500
            http.instanceFollowRedirects=false
            http.useCaches=false
            http.setRequestProperty("Accept","application/json")
            when(http.responseCode){
                404->throw CatalogUnavailable()
                200->Unit
                else->throw IOException("Public content unavailable")
            }
            return http.inputStream.bufferedReader(Charsets.UTF_8).use{input->
                val block=CharArray(4096)
                val result=StringBuilder()
                while(true){
                    val count=input.read(block)
                    if(count<0)break
                    if(result.length+count>262144)throw IOException("Oversized response")
                    result.append(block,0,count)
                }
                result.toString()
            }
        } finally { http.disconnect() }
    }
    suspend fun page(kind:CatalogKind,cursor:Long?,parksOnly:Boolean=false)=withContext(Dispatchers.IO){
        decodePage(kind,read(endpoint(kind,cursor,parksOnly=parksOnly)),cursor)
    }
    suspend fun detail(kind:CatalogKind,id:Long)=withContext(Dispatchers.IO){
        decodeDetail(kind,id,read(endpoint(kind,id=id)))
    }
}
