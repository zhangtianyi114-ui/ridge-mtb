package cn.ridge.mtb
import org.junit.Assert.*
import org.junit.Test

class ClubTextTest {
    @Test fun rejectBlanksControlCharactersAndOverlongMessages(){
        assertFalse(validClubText("   "))
        assertFalse(validClubText("林道\u0000"))
        assertFalse(validClubText("山".repeat(601)))
        assertFalse(validClubText("\u202eabc"))
        assertTrue(validClubText("🚵".repeat(600)))
        assertTrue(validClubText("林道\n入口"))
    }
}
