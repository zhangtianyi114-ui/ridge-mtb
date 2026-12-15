package cn.ridge.mtb

import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class ControlWireTest {
    private val file="https://trails.maplezhang.top/releases/ridge-18.apk"
    private val google="https://play.google.com/store/apps/details?id=cn.ridge.mtb"
    private val huawei="https://appgallery.huawei.com/app/C123456"
    private val raw="""{"revision":1,"channel":"preview","ttlSeconds":3600,"notice":"林道维护","features":{"publishing":true,"teamCreation":false,"cloudBackup":true,"weather":false},"update":{"code":18,"name":"0.8.1","minimum":17,"url":"$file","notes":"天气改进"}}"""
    private val now=Instant.parse("2026-12-15T10:00:00Z").toEpochMilli()
    private fun reject(input:String,channel:String="preview"){
        assertTrue(runCatching{parseRelease(input,channel)}.isFailure)
    }
    @Test fun releasedVersionRequiresBothARealDestinationAndHigherCode(){
        val cfg=parseRelease(raw,"preview")
        assertEquals(AppFeatures(true,false,true,false),cfg.features)
        assertEquals("林道维护",cfg.notice)
        assertTrue(cfg.update.recommended(16))
        assertFalse(cfg.update.recommended(17))
        assertTrue(cfg.update.available(17))
        assertFalse(cfg.update.available(18))
        assertFalse(cfg.update.available(19))
        val unpublished=raw.replace(file,"").replace("\"minimum\":17","\"minimum\":0")
        assertFalse(parseRelease(unpublished,"preview").update.available(10))
        reject(raw.replace(file,""))
    }
    @Test fun rejectsMixedChannelsAndMalformedLinks(){
        assertTrue(trustedRelease("preview",18,file))
        assertTrue(trustedRelease("play",18,google))
        assertTrue(trustedRelease("china",18,huawei))
        assertFalse(trustedRelease("play",18,file))
        assertFalse(trustedRelease("preview",18,huawei))
        assertFalse(trustedRelease("china",18,google))
        assertFalse(trustedRelease("preview",17,file))
        assertFalse(trustedRelease("unknown",18,file))
        assertFalse(trustedRelease("play",18,google+"&utm_source=other"))
        assertFalse(trustedRelease("china",18,huawei+"#hello"))
        listOf("file:///sdcard/update.apk","https://trails.maplezhang.top@elsewhere.com/releases/ridge-18.apk",
            file.replace(".top",".top.test"),file.replace("https","http"),file+"?key=1",file+"#",
            file.replace("ridge-","../releases/ridge-"),file.replace(".top",".top:443"),
            file.replace(".top",".tоp"),"market://details?id=cn.ridge.mtb").forEach{reject(raw.replace(file,it))}
        reject(raw,"play")
        reject(raw,"china")
        assertEquals("play",parseRelease(raw.replace("preview","play").replace(file,google),"play").channel)
        assertEquals("china",parseRelease(raw.replace("preview","china").replace(file,huawei),"china").channel)
    }
    @Test fun validatesFieldTypesBoundsAndDuplicates(){
        listOf(
            raw.replace("true","1"),raw.replace("true","\"true\""),raw.replace("\"weather\":false","\"extra\":false"),
            raw.replace("\"code\":18","\"code\":18.0"),raw.replace("\"code\":18","\"code\":\"18\""),
            raw.replace("\"code\":18","\"code\":2147483648"),raw.replace("3600","99999"),raw.replace("3600","0"),
            raw.replace("\"minimum\":17","\"minimum\":19"),raw.replace("0.8.1","10000.12.2"),raw.replace("0.8.1","1.β.3"),
            raw.replace("\"revision\":1","\"revision\":1,\"revision\":2"),
            raw.replace("\"weather\":false","\"weather\":true,\"weather\":false"),
            raw+"{}",raw.replace("林道维护","\\u202e"),raw.replace("林道维护","x".repeat(161)),
            raw.replace("天气改进","🌨".repeat(601)),raw.replace("天气改进","\\u0000")
        ).forEach{reject(it)}
        assertEquals("🌨".repeat(160),parseRelease(raw.replace("林道维护","🌨".repeat(160)),"preview").notice)
    }
    @Test fun expiryRollbackAndTamperedCacheAreHandledLocally(){
        val entry=CheckedRelease(parseRelease(raw,"preview"),now)
        val cache=entry.persist(raw)
        assertEquals(entry,restoredRelease(cache,"preview",now))
        assertEquals(entry,restoredRelease(cache,"preview",now+3_599_999))
        assertNull(restoredRelease(cache,"preview",now+3_600_000))
        assertNull(restoredRelease(cache,"preview",now-1))
        assertNull(restoredRelease(cache,"play",now))
        assertNull(restoredRelease(cache.dropLast(10),"preview",now))
        assertNull(restoredRelease("","preview",now))
    }
    @Test fun bodyReaderEnforcesByteLimitAndUtf8(){
        assertEquals(raw,releaseBody(raw.byteInputStream()))
        assertTrue(runCatching{releaseBody("☂".repeat(6000).byteInputStream())}.isFailure)
        assertTrue(runCatching{releaseBody(byteArrayOf(0xff.toByte()).inputStream())}.isFailure)
    }
    @Test fun contributionIsVoluntaryAndContainsOnlyTheAgreedFields(){
        val id=UUID.randomUUID().toString()
        assertFalse(shouldPulse("","",0L,now))
        assertTrue(shouldPulse(id,"",0L,now))
        assertFalse(shouldPulse(id,"2026-12-15",0L,now))
        assertFalse(shouldPulse(id,"",now-799_999L,now))
        assertTrue(shouldPulse(id,"2026-12-14",now-900_000L,now))
        assertEquals("""{"channel":"preview","code":17,"installation":"$id"}""",pulsePayload("preview",17,id))
        listOf("",id+"oops","00000000-0000-0000-0000-000000000000","android-id").forEach{
            assertTrue(runCatching{pulsePayload("preview",17,it)}.isFailure)
        }
        assertTrue(runCatching{pulsePayload("unknown",17,id)}.isFailure)
    }
}
