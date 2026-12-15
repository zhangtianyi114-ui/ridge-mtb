package cn.ridge.mtb

internal data class LoginMethods(val fusion: Boolean = false, val sms: Boolean = false) {
    val available get() = fusion || sms
}

internal fun domesticNumber(input: String): String {
    val compact=input.filterNot { it.isWhitespace() || it=='-' || it=='(' || it==')' }
    return when {
        compact.startsWith("+86") -> compact.drop(3)
        compact.startsWith("86") && compact.length==13 -> compact.drop(2)
        else -> compact
    }
}
internal fun validPhone(value: String) = value.matches(Regex("1[3-9][0-9]{9}"))
internal fun validSms(value: String) = value.matches(Regex("[0-9]{6}"))

// Keep the phone and challenge in memory only. Use elapsed time for the timer.
internal class SmsChallenge(val phone: String, val flowId: String, private val issuedAt: Long,
                            private val expiresIn: Int, private val resendIn: Int) {
    init {
        require(isOpaqueToken(flowId) && validPhone(phone))
        require(expiresIn in 60..600 && resendIn in 1..expiresIn)
    }
    private fun remaining(seconds:Int, now: Long): Int {
        val elapsed=now-issuedAt
        if(elapsed<0) return 0
        return ((seconds*1000L-elapsed+999L)/1000L).coerceAtLeast(0L).toInt()
    }
    fun waitSeconds(now: Long) = remaining(resendIn,now)
    fun valid(now: Long) = remaining(expiresIn,now)>0
}
