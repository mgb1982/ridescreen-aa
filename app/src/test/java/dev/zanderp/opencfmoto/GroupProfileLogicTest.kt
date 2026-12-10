package dev.zanderp.opencfmoto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GroupProfileLogicTest {
    private val jpg = "/9j/" + "A".repeat(60)
    private fun m(id: String, rev: String?, state: GroupMemberState = GroupMemberState.MOVING) =
        GroupMember(id, id, null, null, null, null, null, state, rev)

    @Test fun readsCapsAndPhotoRevisionsAndIgnoresTheirAbsence() {
        val old = GroupRideLogic.parsePos("""{"you":"a","members":[{"id":"a","n":"Ana","st":"moving"}]}""")!!
        assertTrue(old.caps.isEmpty())
        assertNull(old.members[0].avatarRev)
        val new = GroupRideLogic.parsePos(
            """{"you":"a","caps":["me","av",7],"members":[{"id":"a","n":"Ana","st":"moving","av":"1a2b3c4d"},{"id":"b","n":"Be","st":"lost","av":null}]}""",
        )!!
        assertEquals(setOf("me", "av"), new.caps)
        assertEquals(listOf("1a2b3c4d", null), new.members.map { it.avatarRev })
    }

    @Test fun routes() {
        assertEquals("https://x/v2/grp/K7QM3WXD/me", GroupRideLogic.url("https://x/", GroupCall.ME, "k7qm-3wxd"))
        assertEquals("https://x/v2/grp/K7QM3WXD/av", GroupRideLogic.url("https://x", GroupCall.AV, "K7QM3WXD"))
    }

    @Test fun bodiesCarryOnlyWhatChanges() {
        assertEquals("""{"display":"Ana"}""", GroupProfileLogic.meBody("Ana", null).toString())
        assertEquals("", GroupProfileLogic.meBody(null, "").getString("av"))
        assertEquals("""{"id":"b"}""", GroupProfileLogic.avBody("b").toString())
    }

    @Test fun onlyASmallJpegIsSentOrAccepted() {
        assertTrue(GroupProfileLogic.isSendable(jpg))
        assertFalse(GroupProfileLogic.isSendable("AAAA" + "A".repeat(60)))
        assertFalse(GroupProfileLogic.isSendable("/9j/" + "A".repeat(GroupProfileLogic.AV_MAX_B64)))
        assertEquals("r1" to jpg, GroupProfileLogic.parseAv("""{"id":"b","rev":"r1","av":"$jpg"}"""))
        assertNull(GroupProfileLogic.parseAv("""{"id":"b","rev":null,"av":null}"""))
        assertNull(GroupProfileLogic.parseAv("""{"id":"b","rev":"r1","av":"<svg/>"}"""))
        assertNull(GroupProfileLogic.parseAv("not json"))
    }

    @Test fun fetchesEachPhotoOncePerRevisionAndNeverMine() {
        val members = listOf(m("me", "r0"), m("b", "r1"), m("c", null), m("d", "r2", GroupMemberState.LEFT), m("e", "r3"))
        assertEquals("b", GroupProfileLogic.nextToFetch(members, "me", emptyMap(), emptySet())!!.id)
        assertEquals("e", GroupProfileLogic.nextToFetch(members, "me", mapOf("b" to "r1"), emptySet())!!.id)
        assertEquals("b", GroupProfileLogic.nextToFetch(members, "me", mapOf("b" to "old", "e" to "r3"), emptySet())!!.id)
        assertNull(GroupProfileLogic.nextToFetch(members, "me", mapOf("e" to "r3"), setOf("b|r1")))
    }

    @Test fun aChangeOfNickOrPhotoChangesTheSignature() {
        val a = GroupProfileLogic.signature("Ana", GroupPhotoSource.BIKE, 5)
        assertFalse(a == GroupProfileLogic.signature("Ana2", GroupPhotoSource.BIKE, 5))
        assertFalse(a == GroupProfileLogic.signature("Ana", GroupPhotoSource.NONE, 5))
        assertFalse(a == GroupProfileLogic.signature("Ana", GroupPhotoSource.BIKE, 6))
    }

    @Test fun theNetworkPositionOnlyFillsInForAQuietGps() {
        assertTrue(GroupKeepAlive.takesFix(newIsGps = true, oldIsGps = true, oldAgeMs = 1_000))
        assertFalse(GroupKeepAlive.takesFix(newIsGps = false, oldIsGps = true, oldAgeMs = 5_000))
        assertTrue(GroupKeepAlive.takesFix(newIsGps = false, oldIsGps = true, oldAgeMs = 25_000))
        assertTrue(GroupKeepAlive.takesFix(newIsGps = false, oldIsGps = false, oldAgeMs = 1_000))
    }

    @Test fun stopsWhenTheGroupHasNoProfileChangesLeft() {
        assertEquals(GroupProfileLogic.MeNext.DONE, GroupProfileLogic.afterMe(200, null))
        assertEquals(GroupProfileLogic.MeNext.DONE, GroupProfileLogic.afterMe(400, "bad_av"))
        assertEquals(GroupProfileLogic.MeNext.DONE, GroupProfileLogic.afterMe(413, "too_large"))
        assertEquals(GroupProfileLogic.MeNext.STOP, GroupProfileLogic.afterMe(429, "profile_limit"))
        assertEquals(GroupProfileLogic.MeNext.RETRY, GroupProfileLogic.afterMe(429, "slow_down"))
        assertEquals(GroupProfileLogic.MeNext.RETRY, GroupProfileLogic.afterMe(0, null))
    }

    @Test fun onlyASmallPictureIsDecoded() {
        assertTrue(GroupProfileLogic.isSmallPicture(96, 96))
        assertFalse(GroupProfileLogic.isSmallPicture(20000, 20000))
        assertFalse(GroupProfileLogic.isSmallPicture(-1, -1))
    }
}
