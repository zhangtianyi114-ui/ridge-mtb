package cn.ridge.mtb

import org.junit.Assert.*
import org.junit.Test

class TeamTest {
    @Test fun validatesTeamDataByCodePoint() {
        assertTrue(TeamDraft("石径 MTB", "安吉", "周末林道\n新手友好").valid())
        assertTrue(TeamDraft("🚵".repeat(30), "山", "骑".repeat(180)).valid())
        assertFalse(TeamDraft("🚵".repeat(31), "山").valid())
        assertFalse(TeamDraft(" 山 ", "杭州").valid())
        assertFalse(TeamDraft("林道", "   ").valid())
        assertFalse(TeamDraft("林道", "市".repeat(25)).valid())
        assertFalse(TeamDraft("林道", "杭州", "骑".repeat(181)).valid())
        for (c in listOf('\u0000', '\u202e', '\u200b', '\ufffd', '\ud800', '\u2028', '\n')) {
            assertFalse(TeamDraft("石${c}径", "杭州").valid())
        }
        assertTrue(validTeamText("%_MTB", 0, 48))
        assertFalse(validTeamText("长".repeat(49), 0, 48))
    }
    @Test fun distinguishesStaleMembershipAndUnavailableFeature() {
        assertTrue(teamMessage(TeamError(409, "membership_changed")).contains("成员"))
        assertTrue(teamMessage(TeamError(409, "name_taken")).contains("队名"))
        assertTrue(teamMessage(TeamError(404, "team_missing")).contains("解散"))
        assertFalse(teamMessage(TeamError(404)).contains("解散"))
    }

    @Test fun outingValidationAndActions() {
        val draft = TeamOutingDraft(1234L, "周末林道", "公园东门", "自带水和头盔")
        assertTrue(draft.valid())
        assertFalse(draft.copy(meeting = " ").valid())
        assertFalse(draft.copy(start = -1).valid())
        assertFalse(draft.copy(title = "山".repeat(41)).valid())
        assertFalse(draft.copy(notes = "水".repeat(301)).valid())
        val ride = TeamOuting(1, draft.start, draft.title, draft.meeting, draft.notes, "队友", false, false, false, 1)
        assertEquals("attend", ride.action())
        assertEquals("withdraw", ride.copy(attending = true).action())
        assertEquals("cancel", ride.copy(organizing = true, attending = true).action())
        assertTrue(runCatching { ride.copy(canceled = true).action() }.isFailure)
    }
}
