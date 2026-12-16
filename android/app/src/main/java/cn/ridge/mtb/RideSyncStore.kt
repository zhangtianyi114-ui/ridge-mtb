package cn.ridge.mtb

import android.database.sqlite.SQLiteDatabase
import androidx.core.database.sqlite.transaction
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal enum class SyncState(val label:String) {
    LOCAL("仅本机"), WAITING("等待同步"), SYNCED("已同步"), FAILED("同步失败")
}
internal data class RideLink(
    val localId:Long, val key:String, val source:String, val owner:String?,
    val generation:String?, val state:SyncState, val remote:String?, val hash:String?
)
internal fun createSyncTables(db:SQLiteDatabase) {
    // Deliberately separate from rides: the original recorder REPLACEs the summary on each fix.
    db.execSQL("""CREATE TABLE ride_link(ride INTEGER PRIMARY KEY, record_key TEXT UNIQUE NOT NULL,
        source TEXT NOT NULL, owner TEXT, generation TEXT, state TEXT NOT NULL DEFAULT 'LOCAL',
        remote TEXT, hash TEXT)""")
    db.execSQL("CREATE INDEX link_remote ON ride_link(owner,remote)")
    db.rawQuery("SELECT id FROM rides",null).use { rows ->
        while(rows.moveToNext()) db.execSQL("INSERT INTO ride_link(ride,record_key,source) VALUES(?,?,'legacy')",
            arrayOf(rows.getLong(0),UUID.randomUUID().toString()))
    }
}
internal val syncRevision=MutableStateFlow(0L)
internal fun refreshLinks(){syncRevision.update{it+1}}
internal fun Journal.links():Map<Long,RideLink> = readableDatabase.rawQuery(
    "SELECT ride,record_key,source,owner,generation,state,remote,hash FROM ride_link",null
).use{ c -> buildMap {
    while(c.moveToNext())put(c.getLong(0),RideLink(c.getLong(0),c.getString(1),c.getString(2),c.getString(3),
        c.getString(4),SyncState.valueOf(c.getString(5)),c.getString(6),c.getString(7)))
} }
internal fun Journal.setSync(id:Long, state:SyncState) {
    writableDatabase.execSQL("UPDATE ride_link SET state=? WHERE ride=? AND state='WAITING'",
        arrayOf(state.name,id))
    refreshLinks()
}
internal fun Journal.markSynced(id:Long,owner:UUID,entry:BackupEntry){
    writableDatabase.execSQL("""UPDATE ride_link SET owner=?,remote=?,hash=?,state='SYNCED'
        WHERE ride=? AND (owner IS NULL OR owner=?)""",arrayOf(owner.toString(),entry.id,entry.sha256,id,owner.toString()))
    refreshLinks()
}
internal fun Journal.reconcile(owner:UUID,entries:List<BackupEntry>){
    val byRemote=entries.associateBy{it.id}
    writableDatabase.transaction {
        links().values.filter{it.owner==owner.toString() && it.remote!=null && it.state==SyncState.SYNCED}.forEach {
            if(byRemote[it.remote]?.sha256!=it.hash)execSQL(
                "UPDATE ride_link SET state='LOCAL',remote=NULL WHERE ride=? AND remote=?",arrayOf(it.localId,it.remote))
        }
    }
    refreshLinks()
}
internal fun Journal.saveExternal(ride:Ride,points:List<Fix>,source:String,owner:UUID?=null,entry:BackupEntry?=null):Boolean {
    require(ride.canBackUp() && ride.fixes==points.size)
    val hash=entry?.sha256 ?: backupSHA256(encodeBackup(ride,points))
    val changed=writableDatabase.transaction {
        val existing=rawQuery("SELECT id,saved FROM rides WHERE id=?",arrayOf(ride.id.toString())).use {
            if(it.moveToFirst()) it.getInt(1) else null
        }
        if(existing!=null){
            val old=saved().find{it.id==ride.id}
            if(old==null || !old.canBackUp() || backupSHA256(encodeBackup(old,points(ride.id)))!=hash)
                throw IllegalArgumentException("time conflict")
            if(entry!=null && owner!=null && links()[ride.id]?.owner==owner.toString())markSynced(ride.id,owner,entry)
            return@transaction false
        }
        commit(ride,finished=true)
        compileStatement("INSERT INTO fixes(ride,lat,lon,altitude,accuracy,wall,mono,split,active,speed,descent) VALUES(?,?,?,?,0,?,?,?,?,?,?)").use { stmt ->
            for(p in points){
                stmt.clearBindings()
                stmt.bindLong(1,ride.id);stmt.bindDouble(2,p.lat);stmt.bindDouble(3,p.lon)
                p.altitude?.let{stmt.bindDouble(4,it)}
                stmt.bindLong(5,p.whenMs);stmt.bindLong(6,p.monoMs);stmt.bindLong(7,if(p.startSegment)1L else 0L)
                p.activeMs?.let{stmt.bindLong(8,it)};p.deviceMps?.let{stmt.bindDouble(9,it)}
                p.downM?.let{stmt.bindDouble(10,it)}
                check(stmt.executeInsert()!=-1L)
            }
        }
        execSQL("""UPDATE ride_link SET source=?,owner=?,record_key=?,hash=?,remote=?,state=? WHERE ride=?""",
            arrayOf(source,owner?.toString(),entry?.recordId ?: UUID.randomUUID().toString(),hash,
                entry?.id,if(entry==null)"LOCAL" else "SYNCED",ride.id))
        true
    }
    refreshLinks()
    return changed
}

internal fun Journal.markManualFailure(id:Long,owner:UUID) {
    // Do not disturb a queued retry or clear a confirmed remote backup on failure.
    writableDatabase.execSQL("""UPDATE ride_link SET state='FAILED'
        WHERE ride=? AND state='LOCAL' AND (owner IS NULL OR owner=?)""",arrayOf(id,owner.toString()))
    refreshLinks()
}
