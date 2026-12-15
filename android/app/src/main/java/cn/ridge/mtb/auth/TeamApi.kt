package cn.ridge.mtb

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.time.Instant
import javax.net.ssl.HttpsURLConnection

internal data class TeamInfo(
    val id: Long, val name: String, val city: String, val intro: String,
    val count: Int, val joined: Boolean, val captain: Boolean
)
internal data class TeamMember(val name: String, val mine: Boolean, val captain: Boolean)
internal data class TeamList(val items: List<TeamInfo>, val cursor: Long)
internal data class TeamDetail(val team: TeamInfo, val members: List<TeamMember>, val cursor: Long)
internal data class TeamDraft(val name: String = "", val city: String = "", val intro: String = "") {
    fun valid() = validTeamText(name, 2, 30) && validTeamText(city, 1, 24) && validTeamText(intro, 0, 180, true)
}
internal fun validTeamText(raw: String, min: Int, max: Int, multiline: Boolean = false): Boolean {
    val text = raw.trim()
    if (text.codePointCount(0, text.length) !in min..max) return false
    var i = 0
    while (i < text.length) {
        val c = text.codePointAt(i)
        if (c == 0xfffd || c == 0x2028 || c == 0x2029 ||
            Character.getType(c) == Character.FORMAT.toInt() ||
            Character.getType(c) == Character.SURROGATE.toInt() ||
            Character.isISOControl(c) && !(multiline && c == 10)) return false
        i += Character.charCount(c)
    }
    return true
}
internal class TeamError(val status: Int, val reason: String = "") : IOException()

internal fun teamMessage(error: Exception): String {
    val code = error as? TeamError
    return when (code?.status) {
        400 -> if (code.reason == "invalid_start") "请选择未来的出发时间" else "请检查填写的内容"
        403 -> if (code.reason == "organizer_only") "只有发起人能取消约骑" else "请先加入车队"
        404 -> if (code.reason == "team_missing") "这支车队已解散" else "暂时无法访问车队，请稍后再试"
        409 -> when (code.reason) {
            "name_taken" -> "这个队名已被使用，请换一个"
            "outing_closed" -> "约骑已开始或取消，请刷新"
            "membership_changed" -> "成员有变动，请刷新后再试"
            else -> "请刷新车队列表，确认是否已创建"
        }
        503 -> if (code.reason == "feature_paused") "暂时无法创建车队，请稍后再试" else "暂时无法同步车队，请稍后再试"
        429 -> "操作太频繁，请稍后再试"
        else -> "暂时无法同步车队，请检查网络后重试"
    }
}

internal class TeamApi(context: Context) {
    private val vault = SessionVault(context.applicationContext)
    private fun read(input: InputStream): JSONObject = input.bufferedReader().use { reader ->
        val raw = StringBuilder()
        val buffer = CharArray(2048)
        while (true) {
            val n = reader.read(buffer)
            if (n < 0) break
            if (raw.length + n > 65536) throw IOException()
            raw.append(buffer, 0, n)
        }
        JSONObject(raw.toString())
    }

    private suspend fun send(action: String, body: JSONObject): JSONObject = withContext(Dispatchers.IO) {
        val session = accountLock.withLock { vault.read() }?.takeIf {
            !it.pendingLogout && it.account.expiresAt > Instant.now()
        } ?: throw TeamError(401)
        val data = body.put("action", action).toString().toByteArray()
        val conn = URL("https://trails.maplezhang.top/v1/community/teams").openConnection() as HttpsURLConnection
        try {
            conn.requestMethod = "POST"
            conn.useCaches = false
            conn.doOutput = true
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 4500
            conn.readTimeout = 13000
            conn.setRequestProperty("X-Ridge-Channel", BuildConfig.DISTRIBUTION)
            conn.setRequestProperty("Authorization", "Bearer " + session.token)
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.setFixedLengthStreamingMode(data.size)
            conn.outputStream.use { it.write(data) }
            val status = conn.responseCode
            if (status != 200) {
                val reason = runCatching { conn.errorStream?.let { read(it).optString("error") } }.getOrNull()
                throw TeamError(status, reason.orEmpty())
            }
            read(conn.inputStream)
        } finally {
            conn.disconnect()
        }
    }

    suspend fun outings(id: Long, cursor: Long): TeamOutings {
        val page = send("outings", JSONObject().put("id", id).put("cursor", cursor))
        val rows = page.getJSONArray("items")
        require(rows.length() <= 20)
        return TeamOutings(List(rows.length()) { i ->
            val r = rows.getJSONObject(i)
            TeamOuting(r.getLong("event"), r.getLong("start"), r.getString("title"),
                r.getString("meeting"), r.getString("notes"), r.getString("host"),
                r.getBoolean("organizing"), r.getBoolean("attending"), r.getBoolean("canceled"), r.getInt("count"))
        }, page.getLong("cursor"))
    }

    suspend fun plan(id: Long, draft: TeamOutingDraft, key: String) {
        require(draft.valid())
        val result = send("plan", JSONObject().put("id", id).put("start", draft.start)
            .put("title", draft.title.trim()).put("meeting", draft.meeting.trim())
            .put("notes", draft.notes.trim()).put("clientId", key))
        require(result.getLong("event") > 0)
    }

    suspend fun respond(id: Long, item: TeamOuting) {
        val result = send(item.action(), JSONObject().put("id", id).put("event", item.event))
        require(result.getLong("event") == item.event)
    }

    private fun info(t: JSONObject) = TeamInfo(
        t.getLong("id"), t.getString("name"), t.getString("city"), t.getString("intro"),
        t.getInt("count"), t.getBoolean("joined"), t.getBoolean("captain")
    ).also { require(it.id > 0 && it.count >= 0 && (!it.captain || it.joined)) }

    suspend fun list(query: String, mine: Boolean, cursor: Long): TeamList {
        val page = send("list", JSONObject().put("q", query.trim()).put("mine", mine).put("cursor", cursor))
        val rows = page.getJSONArray("items")
        require(rows.length() <= 20)
        return TeamList(List(rows.length()) { info(rows.getJSONObject(it)) }, page.getLong("cursor"))
    }

    suspend fun detail(id: Long, cursor: Long): TeamDetail {
        val page = send("detail", JSONObject().put("id", id).put("cursor", cursor))
        val team = info(page.getJSONObject("team"))
        val rows = page.getJSONArray("members")
        require(team.id == id && rows.length() <= 20 && (team.joined || rows.length() == 0))
        return TeamDetail(team, List(rows.length()) { i ->
            val r = rows.getJSONObject(i)
            TeamMember(r.getString("name"), r.getBoolean("mine"), r.getBoolean("captain"))
        }, page.getLong("cursor"))
    }

    suspend fun create(draft: TeamDraft, client: String): Long {
        require(draft.valid())
        return send("create", JSONObject().put("name", draft.name.trim()).put("city", draft.city.trim())
            .put("intro", draft.intro.trim()).put("clientId", client)).getLong("id").also { require(it > 0) }
    }

    suspend fun membership(team: TeamInfo) {
        val body = JSONObject().put("id", team.id)
        if (team.joined && team.count == 1) body.put("close", true)
        val result = send(if (team.joined) "leave" else "join", body)
        require(result.getLong("id") == team.id)
    }
}

internal data class TeamOuting(
    val event: Long, val start: Long, val title: String, val meeting: String, val notes: String, val host: String,
    val organizing: Boolean, val attending: Boolean, val canceled: Boolean, val count: Int
) {
    fun action(): String {
        require(!canceled)
        return when {
            organizing -> "cancel"
            attending -> "withdraw"
            else -> "attend"
        }
    }
}

internal data class TeamOutings(val items: List<TeamOuting>, val cursor: Long)
internal data class TeamOutingDraft(
    val start: Long, val title: String = "", val meeting: String = "", val notes: String = ""
) {
    fun valid() = start > 0 && validTeamText(title, 2, 40) &&
        validTeamText(meeting, 1, 100) && validTeamText(notes, 0, 300, true)
}
