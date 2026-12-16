package cn.ridge.mtb

import java.io.IOException
import java.time.Instant
import java.util.UUID

internal class LoginIssue(val reason: Reason) : IOException() {
    enum class Reason { REJECTED, THROTTLED, CLOSED, NOT_READY, UNSUPPORTED, NETWORK, STORAGE, TIMEOUT, CANCELLED, SDK, DAILY, EXHAUSTED }
}

// Deliberately keep secrets out of data class toString, saved UI state and logs.
internal class FusionStart(val flowId: String, val token: String)
internal data class Account(val id: UUID, val lastFour: String, val expiresAt: Instant) {
    init { require(lastFour.matches(Regex("[0-9]{4}"))) }
}
internal class LoginSession(val account: Account, val token: String, val pendingLogout: Boolean = false) {
    init { require(isOpaqueToken(token)) }
}
internal fun cleanInvite(value: String) = value.filterNot { it.isWhitespace() || it == '-' }.uppercase(java.util.Locale.ROOT)
internal fun validInvite(code: String) = code.matches(Regex("[2-9A-HJ-NP-Z]{24}"))
internal fun isOpaqueToken(value: String) = value.matches(Regex("[A-Za-z0-9_-]{43}"))
internal data class AccountStatus(
    val account: Account? = null,
    val offline: Boolean = false,
    val pendingLogout: Boolean = false,
    val expired: Boolean = false
)

internal interface AccountRemote {
    fun invite(code: String): LoginSession = throw LoginIssue(LoginIssue.Reason.UNSUPPORTED)
    fun methods(): LoginMethods
    fun sms(phone: String): SmsChallenge
    fun verifySms(challenge: SmsChallenge, code: String): LoginSession
    fun start(): FusionStart
    fun verify(flowId: String, proof: String): LoginSession
    fun me(token: String): Account
    fun logout(token: String)
}
internal interface AccountVault {
    fun read(): LoginSession?
    fun write(session: LoginSession)
    fun clear()
}

// All calls run serially on an IO dispatcher. No reference to rides or the local profile.
internal class AccountRepository(
    private val vault: AccountVault,
    private val remote: AccountRemote,
    private val now: () -> Instant = Instant::now
) {
    fun methods() = remote.methods()

    fun signInWithInvite(code: String): AccountStatus {
        if (!validInvite(code)) throw LoginIssue(LoginIssue.Reason.REJECTED)
        if (vault.read()?.pendingLogout == true && restore().pendingLogout)
            throw LoginIssue(LoginIssue.Reason.NETWORK)
        return save(remote.invite(code))
    }

    fun sendCode(phone: String): SmsChallenge {
        require(validPhone(phone))
        if (vault.read()?.pendingLogout == true && restore().pendingLogout)
            throw LoginIssue(LoginIssue.Reason.NETWORK)
        return remote.sms(phone).also { require(it.phone==phone) }
    }

    fun signIn(challenge: SmsChallenge, code: String, elapsedMs: Long): AccountStatus {
        if(!validSms(code) || !challenge.valid(elapsedMs)) throw LoginIssue(LoginIssue.Reason.REJECTED)
        val fresh=remote.verifySms(challenge,code)
        if (fresh.account.lastFour != challenge.phone.takeLast(4)) {
            runCatching { remote.logout(fresh.token) }
            throw LoginIssue(LoginIssue.Reason.REJECTED)
        }
        return save(fresh)
    }

    fun start(): FusionStart {
        if (vault.read()?.pendingLogout == true && restore().pendingLogout)
            throw LoginIssue(LoginIssue.Reason.NETWORK)
        return remote.start()
    }

    fun finish(flow: FusionStart, proof: String): AccountStatus {
        return save(remote.verify(flow.flowId, proof))
    }

    private fun save(fresh: LoginSession): AccountStatus {
        if (fresh.pendingLogout || fresh.account.expiresAt <= now()) throw LoginIssue(LoginIssue.Reason.REJECTED)
        try {
            vault.write(fresh)
        } catch (_: Exception) {
            runCatching { remote.logout(fresh.token) }
            throw LoginIssue(LoginIssue.Reason.STORAGE)
        }
        return AccountStatus(account = fresh.account)
    }

    fun restore(): AccountStatus {
        val saved = vault.read() ?: return AccountStatus()
        if (saved.account.expiresAt <= now()) {
            vault.clear()
            return AccountStatus(expired = !saved.pendingLogout)
        }
        if (saved.pendingLogout) return revoke(saved)
        val account = try {
            remote.me(saved.token)
        } catch (e: IOException) {
            if (e is LoginIssue && e.reason == LoginIssue.Reason.REJECTED) {
                vault.clear()
                return AccountStatus(expired = true)
            }
            // Cached information is for display only. It grants no network access.
            return AccountStatus(saved.account, offline = true)
        }
        if (account.id != saved.account.id || account.expiresAt <= now()) {
            vault.clear()
            return AccountStatus(expired = true)
        }
        return AccountStatus(account)
    }

    fun logout(): AccountStatus {
        val saved = vault.read() ?: return AccountStatus()
        // Persist the logout intent before attempting the network request, so
        // even a process restart without connectivity cannot restore the account.
        vault.write(LoginSession(saved.account, saved.token, pendingLogout = true))
        return revoke(saved)
    }

    private fun revoke(saved: LoginSession): AccountStatus {
        try {
            remote.logout(saved.token)
        } catch (e: IOException) {
            if (e !is LoginIssue || e.reason != LoginIssue.Reason.REJECTED)
                return AccountStatus(pendingLogout = true)
        }
        vault.clear()
        return AccountStatus()
    }
}
