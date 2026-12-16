package cn.ridge.mtb

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

class Journal(context:Context):SQLiteOpenHelper(context,"tracks.db",null,4) {
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("""CREATE TABLE rides(id INTEGER PRIMARY KEY, trail INTEGER, duration INTEGER,
            distance REAL, climb REAL, top REAL, photo TEXT, fixes INTEGER, saved INTEGER DEFAULT 0, stats TEXT)""")
        db.execSQL("""CREATE TABLE fixes(seq INTEGER PRIMARY KEY, ride INTEGER, lat REAL,
            lon REAL, altitude REAL, accuracy REAL, wall INTEGER, mono INTEGER, split INTEGER,
            active INTEGER, speed REAL, descent REAL)""")
        db.execSQL("CREATE INDEX ride_order ON fixes(ride,seq)")
        createSyncTables(db)
        createRoutes(db)
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int){
        if(oldVersion<4) createRoutes(db)
        if(oldVersion<3) createSyncTables(db)
        if(oldVersion<2) {
            // Preserve every ride, including an unfinished one. New values stay
            // NULL on historical samples, for which only an estimate is possible.
            db.execSQL("ALTER TABLE rides ADD COLUMN stats TEXT")
            db.execSQL("ALTER TABLE fixes ADD COLUMN active INTEGER")
            db.execSQL("ALTER TABLE fixes ADD COLUMN speed REAL")
            db.execSQL("ALTER TABLE fixes ADD COLUMN descent REAL")
        }
    }
    private fun Cursor.ride()=Ride(getLong(0),getInt(1),getLong(2),getDouble(3),
        getDouble(4),getDouble(5),getString(6)?:"",getInt(7)).withStats(getString(getColumnIndexOrThrow("stats")))
    fun unfinished() = readableDatabase.rawQuery(
        "SELECT * FROM rides WHERE saved=0 ORDER BY id DESC LIMIT 1",null
    ).use{if(it.moveToFirst()) it.ride() else null}
    fun saved()=readableDatabase.rawQuery(
        "SELECT * FROM rides WHERE saved=1 ORDER BY id DESC",null
    ).use{c -> buildList { while(c.moveToNext()) add(c.ride()) }}
    fun commit(r:Ride,fix:Fix?=null,finished:Boolean=false,owner:String?=null,generation:String?=null) {
        val db=writableDatabase
        db.beginTransaction()
        try{
            val entry=ContentValues().apply {
                put("stats",r.encodeStats())
                put("id",r.id);put("trail",r.trail);put("duration",r.durationMs)
                put("distance",r.distance);put("climb",r.ascent);put("top",r.topKph)
                put("photo",r.photo);put("fixes",r.fixes);put("saved",if(finished)1 else 0)
            }
            db.insertWithOnConflict("rides",null,entry,SQLiteDatabase.CONFLICT_REPLACE).also { check(it!=-1L) }
            db.execSQL("""INSERT OR IGNORE INTO ride_link(ride,record_key,source,owner,generation)
                VALUES(?,?,?,?,?)""",arrayOf(r.id,UUID.randomUUID().toString(),if(r.isDemo)"demo" else "gps",owner,generation))
            if(finished && r.canBackUp() && owner!=null && generation!=null){
                db.execSQL("UPDATE ride_link SET state='WAITING' WHERE ride=? AND owner=? AND generation=? AND source='gps'",
                    arrayOf(r.id,owner,generation))
            }
            fix?.let{p->
                db.insertOrThrow("fixes",null,ContentValues().apply {
                    put("ride",r.id);put("lat",p.lat);put("lon",p.lon)
                    if(p.altitude!=null) put("altitude",p.altitude)
                    put("accuracy",p.accuracy);put("wall",p.whenMs);put("mono",p.monoMs)
                    put("split",if(p.startSegment)1 else 0)
                    p.activeMs?.let{put("active",it)}
                    p.deviceMps?.let{put("speed",it)}
                    p.downM?.let{put("descent",it)}
                })
            }
            db.setTransactionSuccessful()
        }finally{db.endTransaction()}
    }
    fun remove(id:Long){
        writableDatabase.apply {
            beginTransaction()
            try{
                delete("ride_link","ride=?",arrayOf("$id"))
                delete("fixes","ride=?",arrayOf("$id"))
                delete("rides","id=?",arrayOf("$id"))
                setTransactionSuccessful()
            }finally{endTransaction()}
        }
    }
    fun points(id:Long) = readableDatabase.rawQuery(
        "SELECT lat,lon,altitude,accuracy,wall,mono,split,active,speed,descent FROM fixes WHERE ride=? ORDER BY seq",arrayOf("$id")
    ).use{c->buildList {
        while(c.moveToNext())add(Fix(c.getDouble(0),c.getDouble(1),if(c.isNull(2))null else c.getDouble(2),
            c.getFloat(3),c.getLong(4),c.getLong(5),deviceMps=if(c.isNull(8))null else c.getDouble(8),
            startSegment=c.getInt(6)!=0,activeMs=if(c.isNull(7))null else c.getLong(7),
            downM=if(c.isNull(9))null else c.getDouble(9)))
    }}
}

data class Report(val title:String,val copy:String,val by:String,val whenMs:Long,
    val postId:String?=null,val marker:Float?=null,val media:List<String> = emptyList(),val heading:String=title,
    val observedAt:Long=whenMs)
data class Reply(val name:String,val copy:String,val whenMs:Long)

private fun JSONArray.eachObject()=List(length()){getJSONObject(it)}
class Store(val ctx:Context) {
    private val prefs=ctx.getSharedPreferences("ridge-local",Context.MODE_PRIVATE)
    private val flags=mutableStateMapOf<String,Boolean>()
    private val entries=mutableStateMapOf<String,String>()
    init{
        prefs.all.forEach{(k,v)->when(v){is Boolean->flags[k]=v;is String->entries[k]=v}}
    }
    fun flag(k:String,default:Boolean=false)=flags[k]?:default
    fun toggle(k:String,default:Boolean=false):Boolean {
        val next=!flag(k,default)
        set(k,next)
        return next
    }
    fun set(k:String,b:Boolean){
        flags[k]=b
        prefs.edit().putBoolean(k,b).apply()
    }
    fun set(k:String,v:String) {
        entries[k]=v
        prefs.edit().putString(k,v).apply()
    }
    fun str(k:String,default:String="")=entries[k]?:default
    fun rideSetup():RideSetup {
        val mode=RideMode.parse(str("ride-mode"))
        return RideSetup(mode,str("ride-bike","自行车"),flag("auto-${mode.name}",mode.downhill))
    }
    val name get()=str("name","山野骑手")
    val city get()=str("city","杭州")
    private fun rows(k:String)=runCatching {JSONArray(str(k,"[]")).eachObject()}.getOrDefault(emptyList())
    private fun add(k:String,obj:JSONObject) = set(k,JSONArray(listOf(obj)+rows(k)).toString())
    private fun JSONObject.strings(key:String):List<String> {
        val array=optJSONArray(key)?:return emptyList()
        return List(array.length()){array.optString(it)}.filter{it.isNotBlank()}
    }
    private fun JSONObject.media()=strings("images").ifEmpty{listOfNotNull(optString("file").takeIf{it.isNotBlank()})}

    private var lastPostsKey:Pair<String,String>?=null
    private var lastPosts:List<Post> = emptyList()
    private var renderedAt=0L
    fun posts():List<Post> {
        val key=str("posts") to name
        val clock=System.currentTimeMillis()
        // Preserve only explicit bookmarks and follows from the retired demo feed.
        // Resolve these flags outside the cache so an unbookmark applies immediately.
        val archive=samples.filter { p->
            flag("save-${p.id}") || flag("author-${p.author}",flag("follow-${p.id}"))
        }.map{it.archivedSample()}
        if(key==lastPostsKey && clock-renderedAt in 0L..30000L)return lastPosts+archive
        val parsed=rows("posts").map{p->
            val t=p.optInt("trail",-1).takeIf{trailById(it)!=null}
            val thumb=t?.let{trailFor(it).photo}?:R.drawable.bike
            val files=p.media()
            val category=Category.parse(p.optString("category"))
            val scope=Visibility.parse(p.optString("visibility"))
            val demo=p.optBoolean("demo")
            val kind=if(p.has("category"))category.title else "动态"
            val subtitle=kind+" · "+if(demo)"模拟试骑" else scope.title
            val time=p.getLong("time")
            Post(p.getString("id"),name,R.drawable.bike,ago(time),subtitle,p.getString("title"),p.getString("copy"),
                t,files.map{sampleMedia[it]?:thumb}.ifEmpty{listOf(thumb)},p.optInt("seconds"),
                localPhoto=files.firstOrNull()?.localImage().orEmpty(),mine=true,
                distance=if(p.has("km"))p.getDouble("km") else null,climb=if(p.has("up"))p.getInt("up")else null,
                media=files,category=category,visibility=scope,details=p.strings("details"),
                runs=p.optInt("runs"),bestMs=p.optLong("best").takeIf{it>0},
                trackId=p.optLong("track").takeIf{it!=0L},condition=p.optString("condition"),
                marker=p.optDouble("position",-1.0).toFloat().takeIf{it in 0f..1f},created=time,simulated=demo,downhill=p.optBoolean("downhill"),
                descent=if(p.has("down"))p.getInt("down") else null)
        }
        lastPostsKey=key;lastPosts=parsed;renderedAt=clock
        return parsed+archive
    }

    internal fun publish(draft:Publication):String {
        require(draft.valid)
        val id=UUID.randomUUID().toString()
        add("posts",JSONObject().apply{
            put("id",id);put("time",System.currentTimeMillis());put("title",draft.title.trim());put("copy",draft.body.trim())
            put("category",draft.category.name);put("visibility",draft.visibility.name)
            put("trail",draft.route?:-1);put("images",JSONArray(draft.media));put("details",JSONArray(draft.labels))
            if(draft.category==Category.CONDITION){
                put("condition",draft.condition)
                put("position",draft.position.toDouble())
            }
            // Only a local reference is permitted. Raw GPS samples and the
            // matching gates used for personal bests never enter a post.
            draft.trackId?.let{put("track",it)}
            draft.linkedRide?.let{ride->
                put("demo",ride.isDemo)
                if(ride.hasDistance)put("km",ride.km)
                put("downhill",ride.setup.mode.downhill)
                if(ride.hasElevation){
                    put("up",ride.upText.toInt())
                    put("down",ride.downText.toInt())
                }
                put("seconds",ride.seconds);put("runs",ride.laps.size)
                ride.laps.lastOrNull{it.improved}?.let{put("best",it.duration)}
            }
        })
        return id
    }

    fun deletePost(id:String) {
        val posts=rows("posts")
        val photos=posts.find{it.optString("id")==id}?.media().orEmpty()
        val keep=posts.filter{it.optString("id")!=id}
        set("posts",JSONArray(keep).toString())
        set("replies-$id","[]")
        listOf("like","save","shared","confirmed").forEach{set("$it-$id",false)}
        val used=keep.flatMap{it.media()}.toSet()
        photos.filter{it.startsWith("post_") && it !in used}.forEach{file(it).delete()}
    }
    fun reply(id:String,text:String) {
        add("replies-$id",JSONObject().apply{
            put("time",System.currentTimeMillis());put("text",text)
        })
    }
    fun replies(id:String)=rows("replies-$id").map{Reply(name,it.getString("text"),it.getLong("time"))}
    fun report(t:Int,title:String,body:String,position:Float,ageMinutes:Int=0){
        add("reports-$t",JSONObject().apply {
            val now=System.currentTimeMillis()
            put("time",now);put("observedAt",now-ageMinutes.coerceIn(0,120)*60000L)
            put("title",title);put("body",body);put("position",position.toDouble())
        })
    }
    fun removeLocalReport(t:Int,time:Long){
        val key="reports-$t"
        val raw=JSONArray(str(key,"[]"))
        for(i in 0 until raw.length()){
            if(raw.getJSONObject(i).getLong("time")==time){
                raw.remove(i)
                set(key,raw.toString())
                return
            }
        }
    }
    fun reports(t:Int):List<Report>{
        val old=rows("reports-$t").map{Report(it.getString("title"),it.getString("body"),name,it.getLong("time"),
            marker=it.optDouble("position",-1.0).toFloat().takeIf{m->m in 0f..1f},
            observedAt=it.optLong("observedAt",it.getLong("time")))}
        val linked=posts().filter{it.category==Category.CONDITION && it.trail==t && it.visibility==Visibility.PUBLIC}
            .map{Report(it.condition,it.body,it.author,it.created,it.id,it.marker,it.media,it.title)}
        return (old+linked).sortedByDescending{it.whenMs}
    }
    fun file(name:String)=File(ctx.filesDir,name.substringAfterLast('/'))
    fun copyPostPhoto(filename:String):String {
        if(filename.isBlank()) return ""
        val out="post_${UUID.randomUUID()}.jpg"
        return runCatching{file(filename).copyTo(file(out));out}.getOrDefault("")
    }

    // Store a downsampled image, without the source photo's EXIF/GPS tags.
    fun storeBitmap(b:Bitmap,name:String):String {
        val out=file(name)
        out.outputStream().use{check(b.compress(Bitmap.CompressFormat.JPEG,90,it))}
        return name
    }
    suspend fun importPhoto(uri:Uri)=withContext(Dispatchers.IO) {
        runCatching {
            val o=BitmapFactory.Options().apply{inJustDecodeBounds=true}
            ctx.contentResolver.openInputStream(uri).use{ BitmapFactory.decodeStream(it,null,o) }
            require(o.outWidth>0 && o.outHeight>0)
            var n=1
            while(maxOf(o.outWidth,o.outHeight)/n>2048)n*=2
            o.inSampleSize=n;o.inJustDecodeBounds=false
            val bitmap=ctx.contentResolver.openInputStream(uri).use{requireNotNull(BitmapFactory.decodeStream(it,null,o))}
            val orientation=ctx.contentResolver.openInputStream(uri).use {
                val exif=androidx.exifinterface.media.ExifInterface(requireNotNull(it))
                exif.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,1)
            }
            val matrix=android.graphics.Matrix().apply{
                when(orientation){
                    2->setScale(-1f,1f)
                    3->setRotate(180f)
                    4->setScale(1f,-1f)
                    5->{setRotate(90f);postScale(-1f,1f)}
                    6->setRotate(90f)
                    7->{setRotate(270f);postScale(-1f,1f)}
                    8->setRotate(270f)
                }
            }
            val upright=if(matrix.isIdentity)bitmap else Bitmap.createBitmap(bitmap,0,0,bitmap.width,bitmap.height,matrix,true)
            storeBitmap(upright,"post_${UUID.randomUUID()}.jpg")
        }.getOrNull()
    }
}
