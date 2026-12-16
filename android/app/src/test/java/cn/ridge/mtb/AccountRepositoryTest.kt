package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.time.Instant
import java.util.UUID

class AccountRepositoryTest {
    private val now = Instant.parse("2026-12-14T03:00:00Z")
    private val profile = Account(UUID.randomUUID(), "0001", now.plusSeconds(300))
    private val session = LoginSession(profile, "a".repeat(43))
    private val vault = object : AccountVault {
        var state: LoginSession? = null
        var locked = false
        override fun read() = state
        override fun write(session: LoginSession) {
            if (locked) throw IOException()
            state = session
        }
        override fun clear() { state = null }
    }
    private val remote = object : AccountRemote {
        var calls = 0
        var revokeCalls = 0
        var failure: IOException? = null
        var who = profile
        fun check() {
            calls++
            failure?.let { throw it }
        }
        override fun invite(code: String): LoginSession {
            check()
            assertTrue(validInvite(code))
            return session
        }
        override fun methods()=LoginMethods(fusion=true,sms=true)
        override fun sms(phone: String): SmsChallenge {
            check()
            return SmsChallenge(phone,"b".repeat(43),1000,300,60)
        }
        override fun verifySms(challenge: SmsChallenge,code: String): LoginSession {
            check()
            if(code!="012345")throw LoginIssue(LoginIssue.Reason.REJECTED)
            return session
        }
        override fun start(): FusionStart {
            check()
            return FusionStart("b".repeat(43), "auth")
        }
        override fun verify(flowId: String, proof: String): LoginSession {
            check()
            assertEquals("b".repeat(43), flowId)
            assertEquals("proof", proof)
            return session
        }
        override fun me(token: String): Account {
            check()
            assertEquals(session.token, token)
            return who
        }
        override fun logout(token: String) {
            assertEquals(session.token, token)
            revokeCalls++
            check()
        }
    }
    private val repo = AccountRepository(vault, remote) { now }

    @Test fun inviteRequiresFullCodeAndHonorsPendingLogout() {
        val code=cleanInvite(" abcd-2345 efgh-6789 jkmn-pqrs ")
        assertTrue(validInvite(code))
        assertFalse(validInvite(code.dropLast(1)+"0"))
        assertThrows(LoginIssue::class.java){repo.signInWithInvite("123456")}
        assertEquals(0,remote.calls)
        assertEquals(profile,repo.signInWithInvite(code).account)
        remote.failure=IOException()
        assertTrue(repo.logout().pendingLogout)
        assertThrows(LoginIssue::class.java){repo.signInWithInvite(code)}
        assertTrue(vault.read()!!.pendingLogout)
        remote.failure=null
        assertEquals(profile,repo.signInWithInvite(code).account)
        assertFalse(vault.read()!!.pendingLogout)
    }

    @Test fun guestDoesNotContactProvider() {
        assertEquals(AccountStatus(), repo.restore())
        assertEquals(AccountStatus(), repo.logout())
        assertEquals(0, remote.calls)
    }
    @Test fun loginRestoreLogoutAndRedaction() {
        val flow = repo.start()
        assertNull(vault.read())
        assertEquals(profile, repo.finish(flow, "proof").account)
        assertFalse(session.toString().contains(session.token))
        assertFalse(flow.toString().contains(flow.token))
        assertEquals(profile, repo.restore().account)
        assertEquals(AccountStatus(), repo.logout())
        assertNull(vault.read())
        assertEquals(1, remote.revokeCalls)
    }
    @Test fun failedVerificationNeverPersistsSession() {
        val flow = repo.start()
        remote.failure = LoginIssue(LoginIssue.Reason.REJECTED)
        assertThrows(LoginIssue::class.java) { repo.finish(flow, "proof") }
        assertNull(vault.read())
    }
    @Test fun disconnectIsDifferentFromExpiration() {
        vault.state = session
        remote.failure = IOException()
        assertEquals(AccountStatus(profile, offline = true), repo.restore())
        assertSame(session, vault.state)
        remote.failure = LoginIssue(LoginIssue.Reason.REJECTED)
        assertEquals(AccountStatus(expired = true), repo.restore())
        assertNull(vault.state)
    }
    @Test fun expiredSessionCannotBeRestoredOffline() {
        vault.state = LoginSession(profile.copy(expiresAt = now), session.token)
        assertTrue(repo.restore().expired)
        assertNull(vault.state)
        assertEquals(0, remote.calls)
    }
    @Test fun serverIdentityChangeDoesNotSwitchAccount() {
        vault.state = session
        remote.who = profile.copy(id = UUID.randomUUID())
        assertTrue(repo.restore().expired)
        assertNull(vault.state)
    }
    @Test fun offlineLogoutSurvivesRestartAndRetries() {
        vault.state = session
        remote.failure = IOException()
        assertEquals(AccountStatus(pendingLogout = true), repo.logout())
        assertTrue(vault.read()!!.pendingLogout)
        val restarted = AccountRepository(vault, remote) { now }
        assertNull(restarted.restore().account)
        assertThrows(LoginIssue::class.java) { restarted.start() }
        remote.failure = null
        assertEquals(AccountStatus(), restarted.restore())
        assertNull(vault.state)
        assertEquals(4, remote.revokeCalls)
    }
    @Test fun storageFailureRevokesFreshSession() {
        vault.locked = true
        val issue = assertThrows(LoginIssue::class.java) { repo.finish(repo.start(), "proof") }
        assertEquals(LoginIssue.Reason.STORAGE, issue.reason)
        assertNull(vault.read())
        assertEquals(1, remote.revokeCalls)
    }
    @Test fun malformedFieldsAreRejected() {
        assertFalse(isOpaqueToken("bad"))
        assertFalse(isOpaqueToken("a".repeat(42) + "\n"))
        assertThrows(IllegalArgumentException::class.java) { profile.copy(lastFour = "13800001234") }
        assertThrows(IllegalArgumentException::class.java) { LoginSession(profile, "bad") }
    }

    @Test fun smsChecksRecipientAndExpiryBeforePersisting() {
        val phone=domesticNumber("+86 139-0000-0001")
        val c=repo.sendCode(phone)
        assertTrue(repo.methods().available)
        assertFalse(c.toString().contains(phone))
        assertFalse(c.toString().contains(c.flowId))
        assertEquals(60,c.waitSeconds(1001))
        assertEquals(1,c.waitSeconds(60999))
        assertEquals(0,c.waitSeconds(61000))
        assertFalse(c.valid(999))
        assertTrue(c.valid(300999))
        assertFalse(c.valid(301000))
        assertThrows(LoginIssue::class.java) {repo.signIn(c,"012345",301000)}
        assertThrows(LoginIssue::class.java) {repo.signIn(c,"１２３４５６",2000)}
        assertEquals(1,remote.calls)
        assertThrows(LoginIssue::class.java) {repo.signIn(c,"123456",2000)}
        assertNull(vault.read())
        assertEquals(profile,repo.signIn(c,"012345",2001).account)
        assertSame(session,vault.read())
    }
    @Test fun smsRejectsWrongAccountAndInvalidInput() {
        for(number in listOf("123","1390000000x","13900000001 ","+12345678900"))
            assertThrows(IllegalArgumentException::class.java){repo.sendCode(number)}
        assertEquals(0,remote.calls)
        val c=repo.sendCode("13900000002")
        assertThrows(LoginIssue::class.java){repo.signIn(c,"012345",2000)}
        assertEquals(1,remote.revokeCalls)
        assertNull(vault.read())
    }
    @Test fun smsStorageFailureRevokesRemoteSession() {
        val c=repo.sendCode("13900000001")
        vault.locked=true
        assertEquals(LoginIssue.Reason.STORAGE,assertThrows(LoginIssue::class.java){
            repo.signIn(c,"012345",2000)
        }.reason)
        assertNull(vault.read())
        assertEquals(1,remote.revokeCalls)
    }
}
