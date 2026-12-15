package cn.ridge.mtb

import java.io.IOException
import java.time.Instant
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class AccountClosureTest {
    private val now=Instant.parse("2026-12-14T08:00:00Z")
    private val account=Account(UUID.randomUUID(),"0199",now.plusSeconds(600))
    private val session=LoginSession(account,"A".repeat(43))
    private val ticket=ClosureTicket("B".repeat(43),account.id,session.token,account.lastFour,20,300)
    private val replacement=LoginSession(account,"C".repeat(43))
    private class FakeVault(private var saved:LoginSession?):AccountVault {
        override fun read()=saved
        override fun write(session:LoginSession){saved=session}
        override fun clear(){saved=null}
    }
    @Test fun checksSessionAndConfirmationAtSubmission(){
        assertTrue(ticket.permits(session,CLOSE_WORD,300019,now))
        assertFalse(ticket.permits(session,CLOSE_WORD,300020,now))
        assertFalse(ticket.permits(session,CLOSE_WORD,19,now))
        assertFalse(ticket.permits(session,CLOSE_WORD,20,account.expiresAt))
        assertFalse(ticket.permits(session,"注销",20,now))
        assertFalse(ticket.permits(session,"注销账号 ",20,now))
        assertTrue(session.matchesClosureSession(session,now))
        for(invalid in listOf(null,replacement,LoginSession(account,session.token,true),
            LoginSession(account.copy(id=UUID.randomUUID()),session.token),
            LoginSession(account.copy(lastFour="0191"),session.token))){
            assertFalse(invalid.matchesClosureSession(session,now))
            assertFalse(ticket.permits(invalid,CLOSE_WORD,20,now))
            assertThrows(WrongClosureAccount::class.java){
                confirmClosure(FakeVault(invalid),ticket,CLOSE_WORD,20,now){_,_,_->error("unexpected request")}
            }
        }
    }
    @Test fun failedDeliveryLeavesVaultIntact(){
        val vault=FakeVault(session)
        assertThrows(IOException::class.java){
            confirmClosure(vault,ticket,CLOSE_WORD,30,now){_,_,_->throw IOException()}
        }
        assertSame(session,vault.read())
        assertThrows(IOException::class.java){
            confirmClosure(vault,ticket,CLOSE_WORD,30,now){_,_,_->false}
        }
        assertSame(session,vault.read())
    }
    @Test fun clearOnlyOriginalSessionAfterAcknowledgement(){
        val vault=FakeVault(session)
        confirmClosure(vault,ticket,CLOSE_WORD,30,now){s,t,word->
            assertSame(session,s);assertEquals(ticket.value,t);assertEquals(CLOSE_WORD,word);true
        }
        assertNull(vault.read())
        vault.write(session)
        confirmClosure(vault,ticket,CLOSE_WORD,30,now){_,_,_->vault.write(replacement);true}
        assertSame(replacement,vault.read())
    }
    @Test fun rejectsMalformedTicketAndKeepsSecretsOutOfText(){
        assertThrows(IllegalArgumentException::class.java){ClosureTicket("B",account.id,session.token,"0199",20,300)}
        assertThrows(IllegalArgumentException::class.java){ClosureTicket(ticket.value,account.id,session.token,"0199",20,301)}
        assertFalse(ticket.toString().contains(ticket.value))
        assertFalse(ticket.toString().contains(session.token))
    }
}
