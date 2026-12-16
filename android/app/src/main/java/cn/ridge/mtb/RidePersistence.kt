package cn.ridge.mtb

import org.json.JSONArray
import org.json.JSONObject

private fun LapOrigin.encode()=JSONArray().put(ms).put(meters).put(down)
private fun JSONArray.origin()=LapOrigin(getLong(0),getDouble(1),getDouble(2))

// Kept together in one transaction with the latest fix. This JSON belongs to
// tracks.db, not to a post or to the shared preferences used for the feed.
internal fun Ride.encodeStats():String = JSONObject().apply {
    put("mode",setup.mode.name)
    put("bike",setup.bike)
    put("auto",setup.auto)
    setup.privateId?.let{put("privateRoute",it)}
    setup.guideRoute?.let{put("guideRoute",it)}
    put("down",descent)
    put("moving",movingMs)
    put("elapsed",elapsedMs)
    put("metrics",hasMetrics)
    put("elevation",hasElevation)
    put("distance",hasDistance)
    manualOrigin?.let{put("manual",it.encode())}
    openAuto?.let{put("autoStart",it.encode())}
    put("laps",JSONArray().apply {
        for(lap in laps)put(JSONObject().apply {
            put("from",lap.start);put("to",lap.end)
            put("a",lap.fromM);put("b",lap.toM)
            put("down",lap.descent);put("top",lap.top)
            put("auto",lap.automatic);put("continuous",lap.continuous)
            lap.priorBestMs?.let{put("prior",it)}
            put("path",JSONArray().apply {lap.gates.forEach{put(it.lat);put(it.lon)}})
        })
    })
}.toString()

internal fun Ride.withStats(encoded:String?):Ride {
    val legacy=copy(hasMetrics=false)
    if(encoded.isNullOrEmpty())return legacy
    return runCatching {
        val o=JSONObject(encoded)
        val list=o.optJSONArray("laps")?:JSONArray()
        val laps=List(list.length()){i->
            val item=list.getJSONObject(i)
            val gates=item.optJSONArray("path")?:JSONArray()
            Lap(item.getLong("from"),item.getLong("to"),item.getDouble("a"),item.getDouble("b"),
                item.getDouble("down"),item.getDouble("top"),item.optBoolean("auto"),
                item.optBoolean("continuous"),List(gates.length()/2){j->
                    Gate(gates.getDouble(j*2),gates.getDouble(j*2+1))
                },item.optLong("prior").takeIf{it>0})
        }
        copy(setup=RideSetup(RideMode.parse(o.optString("mode")),o.optString("bike","山地车"),
                o.optBoolean("auto"),o.optInt("guideRoute",-1).takeIf{id->mappedTrails.any{it.id==id}},o.optLong("privateRoute").takeIf{it>0}),descent=o.optDouble("down",0.0),movingMs=o.optLong("moving"),
            elapsedMs=o.optLong("elapsed",durationMs),laps=laps,
            hasMetrics=o.optBoolean("metrics",true),
            hasElevation=o.optBoolean("elevation",hasElevation || o.optDouble("down",0.0)>0),
            hasDistance=o.optBoolean("distance",hasDistance),
            manualOrigin=o.optJSONArray("manual")?.origin(),
            openAuto=o.optJSONArray("autoStart")?.origin())
    }.getOrDefault(legacy)
}

// The cloud extension has an explicit allow-list. Never serialize the full Ride, photo, or local route key.
internal fun Ride.cloudReport():ByteArray {
    val stats=JSONObject(encodeStats())
    val allowed=JSONObject()
    for(key in listOf("mode","bike","auto","down","moving","elapsed","metrics","elevation","distance","laps"))
        allowed.put(key,stats.get(key))
    return JSONObject().put("duration",durationMs).put("ascent",ascent).put("top",topKph)
        .put("stats",allowed).toString().toByteArray().also {require(it.size<=262144)}
}
internal fun restoreReport(entry:BackupEntry,raw:ByteArray):Ride {
    require(entry.reportBytes==raw.size && backupSHA256(raw)==entry.reportHash)
    val report=JSONObject(raw.decodeToString())
    val stats=report.getJSONObject("stats")
    val result=Ride(entry.startMs,durationMs=report.getLong("duration"),distance=entry.distanceMm/1000.0,
        ascent=report.getDouble("ascent"),topKph=report.getDouble("top"),fixes=entry.samples)
        .withStats(stats.toString())
    require(result.durationMs>=0 && result.movingMs in 0..result.durationMs && result.elapsedMs>=result.durationMs)
    require(result.laps.size==stats.getJSONArray("laps").length() && result.setup.bike==stats.getString("bike"))
    require(result.setup.mode.name==stats.getString("mode") && result.setup.guideRoute==null && result.canBackUp())
    return result
}
