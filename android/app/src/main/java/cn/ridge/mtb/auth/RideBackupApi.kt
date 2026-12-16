package cn.ridge.mtb

import android.content.Context
import java.io.IOException
import java.net.URL
import java.time.Instant
import java.util.Base64
import java.util.UUID
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

internal class BackupFailure(val status: Int, val featurePaused: Boolean = false) : IOException()

internal data class RestoreCount(val added:Int,val existing:Int,val failed:Int)

internal class RideBackupApi(private val context: Context) {
    private val vault = SessionVault(context.applicationContext)

    private suspend fun session(owner: UUID?): LoginSession = accountLock.withLock {
        vault.read()?.takeIf { !it.pendingLogout && it.account.expiresAt > Instant.now() &&
            (owner == null || owner == it.account.id) } ?: throw BackupFailure(401)
    }

    private suspend fun send(owner: UUID, body: JSONObject, autoGeneration:String?=null): JSONObject {
        val bytes = body.toString().toByteArray()
        val session = session(owner)
        currentCoroutineContext().ensureActive()
        val conn = URL("$serviceOrigin/v2/rides/backup").openConnection() as HttpsURLConnection
        try {
            conn.requestMethod = "POST"
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 5000
            conn.readTimeout = 15000
            conn.doOutput = true
            conn.setRequestProperty("X-Ridge-Channel", BuildConfig.DISTRIBUTION)
            conn.setRequestProperty("Authorization", "Bearer " + session.token)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.outputStream.use { out ->
                var offset=0
                while(offset<bytes.size){
                    currentCoroutineContext().ensureActive()
                    if(autoGeneration!=null && autoGeneration!=RideSync.generation(context,owner.toString()))
                        throw BackupFailure(403)
                    val n=minOf(bytes.size-offset,65536)
                    out.write(bytes,offset,n)
                    offset+=n
                }
            }
            val status = conn.responseCode
            if (status != 200) {
                val paused = status == 503 && runCatching {
                    conn.errorStream?.bufferedReader()?.use { reader ->
                        val buf = CharArray(512)
                        var length = 0
                        while (length < buf.size) {
                            val n = reader.read(buf, length, buf.size - length)
                            if (n < 0) break
                            length += n
                        }
                        length in 1 until buf.size && JSONObject(String(buf, 0, length)).optString("error") == "feature_paused"
                    } == true
                }.getOrDefault(false)
                throw BackupFailure(status, paused)
            }
            val raw = conn.inputStream.bufferedReader().use { reader ->
                val buf = CharArray(8192)
                buildString {
                    while (true) {
                        val n = reader.read(buf)
                        if (n < 0) break
                        if (length + n > 2 * 1024 * 1024) throw IOException()
                        append(buf, 0, n)
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            session(owner)
            return JSONObject(raw)
        } finally {
            conn.disconnect()
        }
    }

    private fun info(row: JSONObject) = BackupEntry(row.getString("id"), row.getLong("startMs"),
        row.getLong("distanceMm"), row.getInt("samples"), row.getString("sha256"),
        row.optString("recordId").takeIf{it.isNotEmpty()},row.optString("reportSha256").takeIf{it.isNotEmpty()},row.optInt("reportBytes"))

    suspend fun checkAccount(owner: UUID) = withContext(Dispatchers.IO) { session(owner); Unit }

    suspend fun list(): Pair<Account, List<BackupEntry>> = withContext(Dispatchers.IO) {
        val owner = session(null).account
        val rows = send(owner.id, JSONObject().put("action", "list")).getJSONArray("items")
        require(rows.length() <= BACKUP_TRACK_LIMIT)
        owner to List(rows.length()) { info(rows.getJSONObject(it)) }
    }

    suspend fun uploadConfirmed(owner: UUID, db: Journal, ride: Ride, automatic:Boolean=false): BackupEntry = withContext(Dispatchers.IO) {
        session(owner)
        // Recheck the journal after confirmation; never back up the in-memory ride.
        if (!ride.canBackUp() || db.saved().none { it == ride }) throw BackupFailure(422)
        val link=db.links()[ride.id] ?: throw BackupFailure(422)
        if(link.owner!=null && link.owner!=owner.toString())throw BackupFailure(403)
        val report=ride.cloudReport()
        val packet = encodeBackup(ride, db.points(ride.id))
        if(BuildConfig.DEVICE_LAB && (link.source!=LAB_RIDE || !matchesSample(ride,packet)))throw BackupFailure(403)
        val checksum = backupSHA256(packet)
        if(automatic && !link.canSend(RideSync.capture(context)))throw BackupFailure(403)
        val row = info(send(owner, JSONObject().put("action", "put").put("confirmed", true)
            .put("recordId",link.key).put("report",Base64.getEncoder().encodeToString(report))
            .put("reportSha256",backupSHA256(report)).put("packet", Base64.getEncoder().encodeToString(packet)).put("sha256", checksum),if(automatic)link.generation else null))
        if (row.sha256 != checksum || row.startMs != ride.id || row.samples != ride.fixes) throw BackupFailure(502)
        if(row.reportHash!=backupSHA256(report))throw BackupFailure(502)
        db.markSynced(ride.id,owner,row)
        row
    }

    suspend fun download(owner: UUID, item: BackupEntry): List<Fix> = withContext(Dispatchers.IO) {
        val raw = send(owner, JSONObject().put("action", "get").put("id", item.id))
        if (raw.getString("id") != item.id || raw.getString("sha256") != item.sha256) throw BackupFailure(502)
        decodeBackup(item, Base64.getDecoder().decode(raw.getString("packet")))
    }

    suspend fun restore(owner:UUID,item:BackupEntry,db:Journal):Boolean=withContext(Dispatchers.IO){
        require(item.reportHash!=null)
        val raw=send(owner,JSONObject().put("action","get").put("id",item.id))
        require(raw.getString("id")==item.id && raw.getString("recordId")==item.recordId &&
            raw.getString("sha256")==item.sha256 && raw.getString("reportSha256")==item.reportHash)
        val points=decodeBackup(item,Base64.getDecoder().decode(raw.getString("packet")))
        val ride=restoreReport(item,Base64.getDecoder().decode(raw.getString("report")))
        accountLock.withLock{
            val login=vault.read()
            if(!login.canOwnRide(Instant.now()) || login?.account?.id!=owner)throw BackupFailure(401)
            val source=if(BuildConfig.DEVICE_LAB && matchesSample(ride,encodeBackup(ride,points))) LAB_RIDE else "cloud"
            db.saveExternal(ride,points,source,owner,item)
        }
    }

    suspend fun restoreReports(owner:UUID,selected:List<BackupEntry>,db:Journal,progress:(Int)->Unit={}):RestoreCount {
        var added=0
        var failed=0
        selected.forEachIndexed{i,item->
            try{if(restore(owner,item,db))added++}
            catch(e:CancellationException){throw e}
            catch(e:Exception){
                if(e is BackupFailure && e.status==401)throw e
                failed++
            }
            progress(i+1)
        }
        return RestoreCount(added,selected.size-added-failed,failed)
    }

    suspend fun deleteConfirmed(owner: UUID, item: BackupEntry) = withContext(Dispatchers.IO) {
        val raw = send(owner, JSONObject().put("action", "delete").put("confirmed", true).put("id", item.id))
        require(raw.getString("id") == item.id)
    }
}
