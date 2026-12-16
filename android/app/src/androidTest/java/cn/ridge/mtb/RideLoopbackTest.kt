package cn.ridge.mtb

import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.net.ssl.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assume.assumeTrue
import org.junit.Test

// Run only via TestAndroidLoopback on a disposable emulator and temporary PostgreSQL database.
class RideLoopbackTest {
    @Test fun privateDataRoundTrip() {
        val args=InstrumentationRegistry.getArguments()
        assumeTrue(args.containsKey("fixture"))
        check(BuildConfig.DEBUG && serviceOrigin=="https://127.0.0.1:19463")
        val fixture=JSONObject(String(Base64.getUrlDecoder().decode(args.getString("fixture"))))
        val instrument=InstrumentationRegistry.getInstrumentation()
        val app=instrument.targetContext.applicationContext as RidgeApp
        val networks=app.getSystemService(android.net.ConnectivityManager::class.java)
        val vault=SessionVault(app)
        val db=app.journal
        check(vault.read()==null && db.unfinished()==null && db.links().values.none{it.owner!=null})
        fun session(key:String):LoginSession {
            val raw=fixture.getJSONObject(key)
            val a=raw.getJSONObject("account")
            return LoginSession(Account(UUID.fromString(a.getString("id")),a.getString("lastFour"),
                Instant.parse(a.getString("expiresAt"))),raw.getString("sessionToken"))
        }
        val first=session("first")
        val owner=first.account.id
        val cert=CertificateFactory.getInstance("X.509").generateCertificate(
            Base64.getDecoder().decode(fixture.getString("cert")).inputStream())
        val store=KeyStore.getInstance(KeyStore.getDefaultType()).apply{load(null);setCertificateEntry("fixture",cert)}
        val tm=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply{init(store)}
        val original=HttpsURLConnection.getDefaultSSLSocketFactory()
        val start=1762234500000L
        val later=start+86400000L
        check(listOf(start,start+1,later).none{it in db.links()})
        val points=List(31){i->Fix(30.0+i*.0002,120.0,100.0-i,4f,start+i*4000,start+i*4000,startSegment=i==0)}
        val ride=importTrack(points,"gpx").ride!!.copy(setup=RideSetup(RideMode.DH,"山地车"),
            laps=listOf(Lap(0,120000,0.0,665.0,30.0,20.0,true,true)),photo="local-only.jpg")
        try {
            HttpsURLConnection.setDefaultSSLSocketFactory(SSLContext.getInstance("TLS").apply{init(null,tm.trustManagers,null)}.socketFactory)
            SQLiteDatabase.create(null).use{old->
                old.execSQL("CREATE TABLE rides(id INTEGER PRIMARY KEY, saved INTEGER)")
                old.execSQL("CREATE TABLE fixes(seq INTEGER PRIMARY KEY, ride INTEGER)")
                old.execSQL("INSERT INTO rides VALUES(1,0),(2,1)")
                db.onUpgrade(old,1,4)
                old.rawQuery("SELECT count(*) FROM ride_link WHERE owner IS NULL AND state='LOCAL' AND source='legacy'",null).use{
                    check(it.moveToFirst() && it.getInt(0)==2)
                }
            }
            runBlocking {
                check(db.saveExternal(ride,points,"gpx") && !db.saveExternal(ride,points,"gpx"))
                check(db.links()[start]?.state==SyncState.LOCAL)
                check(runCatching{db.saveExternal(ride.copy(distance=80.0),points,"gpx")}.isFailure)
                check(db.routes().none{db.route(it.id)==routePoints(routeBytes(points))})
                val local=db.storeRoute("测试",points)
                check(local==db.storeRoute("重复导入",points) && db.route(local)!!.all{it.whenMs==0L})
                db.writableDatabase.delete("private_routes","id=?",arrayOf(local.toString()))
                db.remove(start)
                vault.write(first)
                check(RideSync.capture(app)?.generation==null)
                RideSync.allow(app,owner)
                val g=checkNotNull(RideSync.capture(app)?.generation)
                try{
                    withTimeout(12000){while(networks.activeNetwork!=null)delay(300)}
                    for(p in points)db.commit(ride,p,owner=owner.toString(),generation=g)
                    db.commit(ride,finished=true,owner=owner.toString(),generation=g)
                    val link=db.links().getValue(start)
                    check(link.state==SyncState.WAITING)
                    RideSync.schedule(app,link)
                    RideSync.schedule(app,link)
                    delay(1500)
                    check(db.links()[start]?.state==SyncState.WAITING && db.points(start).size==31)
                }finally{
                    withContext(Dispatchers.IO){
                        val c=java.net.URL("$serviceOrigin/test/reconnect").openConnection() as HttpsURLConnection
                        try{c.connectTimeout=5000;c.readTimeout=10000;check(c.responseCode==204)}finally{c.disconnect()}
                    }
                }
                withTimeout(105000){
                    while(db.links()[start]?.state==SyncState.WAITING)delay(500)
                }
                check(db.links()[start]?.state==SyncState.SYNCED)
                val api=RideBackupApi(app)
                val item=api.list().second.single()
                check(api.uploadConfirmed(owner,db,ride).id==item.id)
                check(api.list().second.size==1)
                db.remove(start)
                check(api.restore(owner,item,db))
                check(!api.restore(owner,item,db))
                val restored=db.saved().single{it.id==start}
                check(restored.photo.isBlank() && restored.laps==ride.laps && restored.setup==ride.setup)
                check(restored.durationMs==ride.durationMs && restored.ascent==ride.ascent && db.points(start).size==31)
                val imported=ride.copy(id=later,photo="",setup=RideSetup(RideMode.ROAD,"公路车"))
                check(db.saveExternal(imported,points.map{it.copy(whenMs=it.whenMs+86400000L)},"fit"))
                check(db.links().getValue(later).owner==null && db.links().getValue(later).state==SyncState.LOCAL)
                val another=api.uploadConfirmed(owner,db,imported)
                val all=api.list().second
                check(all.size==2)
                db.remove(start);db.remove(later)
                check(api.restoreReports(owner,all,db)==RestoreCount(2,0,0))
                check(api.restoreReports(owner,all,db)==RestoreCount(0,2,0))
                check(db.saved().single{it.id==later}.setup==imported.setup)
                api.deleteConfirmed(owner,another)
                val queued=ride.copy(id=start+1)
                db.commit(queued,finished=true,owner=owner.toString(),generation=g)
                vault.write(session("second"))
                check(db.links()[queued.id]?.state==SyncState.LOCAL && RideSync.capture(app)?.generation==null)
                check(api.list().second.isEmpty())
                check(runCatching{api.uploadConfirmed(session("second").account.id,db,restored)}.exceptionOrNull() is BackupFailure)
                vault.write(first)
                api.deleteConfirmed(owner,item)
                val left=api.list().second
                check(left.isEmpty())
                db.reconcile(owner,left)
                check(db.links()[start]?.state==SyncState.LOCAL)
                val draft=ClubDraft(text="隔离测试 · 林道")
                val box=ClubDraftBox(app.store)
                box.save(draft)
                check(ClubDraftBox(app.store).find(draft.id,null)==draft)
                val jpeg=ByteArrayOutputStream().apply{
                    Bitmap.createBitmap(160,120,Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.JPEG,90,this)
                }.toByteArray()
                val club=ClubApi(app)
                var progress=0
                suspend fun publish()=club.send("publish",clientId=draft.client,body=draft.text,pictures=listOf(jpeg),
                    owner=owner,progress={progress=it}).getLong("id")
                val post=publish()
                check(progress==100 && publish()==post && club.image(post,true).isNotEmpty())
                box.remove(draft)
                check(box.find(draft.id,null)==null)
                check(club.routes(owner,JSONObject().put("action","list")).getJSONArray("items").length()==0)
            }
        } finally {
            vault.clear()
            db.remove(start);db.remove(start+1);db.remove(later)
            HttpsURLConnection.setDefaultSSLSocketFactory(original)
        }
    }
}
