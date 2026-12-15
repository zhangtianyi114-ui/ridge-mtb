package cn.ridge.mtb

import java.io.IOException
import java.time.Instant
import java.util.UUID

// No phone, SMS code or ticket enters a Parcelable or a data-class toString.
internal class WrongClosureAccount : IOException()
internal class ClosureTicket(
    val value: String, private val owner: UUID, private val session: String,
    val lastFour: String, private val issuedAt: Long, seconds: Int
) {
    init {
        require(isOpaqueToken(value) && isOpaqueToken(session) && seconds in 1..300)
        require(lastFour.matches(Regex("[0-9]{4}")) && issuedAt >= 0)
    }
    private val ttl = seconds * 1000L
    fun live(elapsed: Long) = elapsed >= issuedAt && elapsed-issuedAt < ttl
    fun permits(saved: LoginSession?, word: String, elapsed: Long, now: Instant): Boolean =
        word == CLOSE_WORD && live(elapsed) && saved != null && !saved.pendingLogout &&
            saved.token == session && saved.account.id == owner && saved.account.lastFour == lastFour &&
            saved.account.expiresAt > now
}

internal const val CLOSE_WORD = "注销账号"
internal const val PUBLIC_CLOSURE_PAGE = "https://trails.maplezhang.top/account-delete"

internal fun LoginSession?.matchesClosureSession(expected: LoginSession, now: Instant): Boolean =
    this != null && !pendingLogout && !expected.pendingLogout && token == expected.token &&
        account.id == expected.account.id && account.lastFour == expected.account.lastFour &&
        account.expiresAt > now && expected.account.expiresAt > now

// Caller holds the same accountLock as login/logout. Never clear a replacement
// session, and never treat loss of connectivity as successful account deletion.
internal fun confirmClosure(
    vault: AccountVault, ticket: ClosureTicket, phrase: String, elapsed: Long, now: Instant,
    submit: (LoginSession, String, String) -> Boolean
) {
    val saved = vault.read()
    if (saved == null || !ticket.permits(saved, phrase, elapsed, now)) throw WrongClosureAccount()
    if (!submit(saved, ticket.value, phrase)) throw IOException()
    if (vault.read()?.token == saved.token) vault.clear()
}
