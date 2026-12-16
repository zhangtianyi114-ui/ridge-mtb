package cn.ridge.mtb

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.URL
import java.time.Instant
import java.util.UUID
import javax.net.ssl.HttpsURLConnection

internal class RidgeAuthApi : AccountRemote {
    private val base = "$serviceOrigin/v1/auth/"

    override fun invite(code: String): LoginSession = parse {
        check(BuildConfig.DEVICE_LAB && validInvite(code))
        val json = request("invite", payload = JSONObject().put("code", code))
        LoginSession(account(json.getJSONObject("account")), json.getString("sessionToken"))
    }

    override fun methods() = parse {
        val json=request("options")
        LoginMethods(json.getBoolean("fusion"),json.getBoolean("sms"))
    }

    override fun sms(phone: String) = parse {
        val start=android.os.SystemClock.elapsedRealtime()
        val json=request("sms/send",payload=JSONObject().put("phone",phone))
        SmsChallenge(phone,json.getString("flowId"),start,json.getInt("expiresIn"),json.getInt("resendIn"))
    }

    override fun verifySms(challenge: SmsChallenge, code: String) = parse {
        val json=request("sms/verify",payload=JSONObject().put("phone",challenge.phone)
            .put("flowId",challenge.flowId).put("code",code))
        LoginSession(account(json.getJSONObject("account")),json.getString("sessionToken"))
    }

    override fun start(): FusionStart = parse {
        val json = request("fusion/start")
        val flow = json.getString("flowId")
        val token = json.getString("authToken")
        require(isOpaqueToken(flow) && token.isNotBlank() && json.getInt("expiresIn") >= 600)
        FusionStart(flow, token)
    }

    override fun verify(flowId: String, proof: String): LoginSession = parse {
        val json = request("fusion/verify", payload = JSONObject()
            .put("flowId", flowId).put("verifyToken", proof))
        LoginSession(account(json.getJSONObject("account")), json.getString("sessionToken"))
    }

    private fun closure(session: LoginSession, action: String, data: JSONObject = JSONObject()) = parse {
        request("account/close", session.token, data.put("action", action))
    }

    fun closureSms(session: LoginSession, phone: String): SmsChallenge {
        require(validPhone(phone) && phone.endsWith(session.account.lastFour))
        val start=android.os.SystemClock.elapsedRealtime()
        val data=closure(session,"send",JSONObject().put("phone",phone))
        return SmsChallenge(phone,data.getString("flowId"),start,data.getInt("expiresIn"),data.getInt("resendIn"))
    }

    private fun closureTicket(session: LoginSession, action: String, payload: JSONObject): ClosureTicket {
        val start=android.os.SystemClock.elapsedRealtime()
        val data=closure(session,action,payload)
        val tail=data.getString("lastFour")
        if (tail!=session.account.lastFour) throw WrongClosureAccount()
        return ClosureTicket(data.getString("ticket"),session.account.id,session.token,tail,start,data.getInt("expiresIn"))
    }

    fun verifyClosureSms(session: LoginSession, flow: SmsChallenge, code: String): ClosureTicket {
        require(flow.valid(android.os.SystemClock.elapsedRealtime()) && validSms(code) &&
            flow.phone.endsWith(session.account.lastFour))
        return closureTicket(session,"verify",JSONObject().put("phone",flow.phone)
            .put("code",code).put("flowId",flow.flowId))
    }

    fun startClosureCarrier(session: LoginSession): FusionStart {
        val data=closure(session,"carrier/start")
        val flow=data.getString("flowId")
        val token=data.getString("authToken")
        require(isOpaqueToken(flow) && token.isNotBlank() && data.getInt("expiresIn") >= 600)
        return FusionStart(flow,token)
    }

    fun verifyClosureCarrier(session: LoginSession, flow: FusionStart, proof: String) =
        closureTicket(session,"carrier/verify",JSONObject().put("flowId",flow.flowId).put("verifyToken",proof))

    fun deleteConfirmed(session: LoginSession,ticket: String,phrase: String): Boolean {
        require(isOpaqueToken(ticket) && phrase==CLOSE_WORD)
        return closure(session,"confirm",JSONObject().put("ticket",ticket).put("confirm",phrase)).getBoolean("deleted")
    }

    override fun me(token: String): Account = parse { account(request("me", token)) }
    override fun logout(token: String) { parse { request("logout", token) } }

    private fun account(obj: JSONObject) = Account(UUID.fromString(obj.getString("id")),
        obj.getString("lastFour"), Instant.parse(obj.getString("expiresAt")))

    private fun <T> parse(block: () -> T): T = try {
        block()
    } catch (e: IOException) {
        throw e
    } catch (_: Exception) {
        throw LoginIssue(LoginIssue.Reason.NETWORK)
    }

    private fun limited(input: InputStream): String = input.use {
        val result = ByteArrayOutputStream()
        val buffer = ByteArray(2048)
        while (true) {
            val n = it.read(buffer)
            if (n < 0) break
            if (result.size() + n > 32768) throw IOException()
            result.write(buffer, 0, n)
        }
        result.toString("UTF-8")
    }

    private fun request(path: String, token: String? = null, payload: JSONObject? = null): JSONObject {
        val connection = URL(base + path).openConnection() as HttpsURLConnection
        try {
            connection.apply {
                requestMethod = if (path == "me" || path == "options") "GET" else "POST"
                instanceFollowRedirects = false
                useCaches = false
                connectTimeout = 4000
                readTimeout = 15000
                setRequestProperty("Accept", "application/json")
                setRequestProperty("Cache-Control", "no-store")
                if (token != null) setRequestProperty("Authorization", "Bearer $token")
                if (requestMethod == "POST") {
                    val data = payload?.toString()?.toByteArray() ?: byteArrayOf()
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    setFixedLengthStreamingMode(data.size)
                    outputStream.use { it.write(data) }
                }
            }
            val code = connection.responseCode
            if (code == 204 && path == "logout") return JSONObject()
            if (code == 200 && path != "logout") return JSONObject(limited(connection.inputStream))
            val error=runCatching {
                connection.errorStream?.let { JSONObject(limited(it)).optString("error") }
            }.getOrNull()
            if (path=="account/close" && code==403 && error=="account_mismatch") throw WrongClosureAccount()
            val reason = when (code) {
                401 -> if(error=="code_exhausted") LoginIssue.Reason.EXHAUSTED else LoginIssue.Reason.REJECTED
                404, 405 -> LoginIssue.Reason.NOT_READY
                429 -> if(error=="daily_limit") LoginIssue.Reason.DAILY else LoginIssue.Reason.THROTTLED
                503 -> if(error=="preview_closed") LoginIssue.Reason.CLOSED else LoginIssue.Reason.NETWORK
                else -> LoginIssue.Reason.NETWORK
            }
            throw LoginIssue(reason)
        } finally { connection.disconnect() }
    }
}
