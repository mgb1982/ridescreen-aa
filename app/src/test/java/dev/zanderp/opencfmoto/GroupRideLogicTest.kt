// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class GroupRideLogicTest {
    // ---------------------------------------------------------------- codes

    @Test fun codeAcceptsAnyCaseDashAndSpaces() {
        assertEquals("K7QM3WXD", GroupRideLogic.normalizeCode("K7QM-3WXD"))
        assertEquals("K7QM3WXD", GroupRideLogic.normalizeCode("k7qm3wxd"))
        assertEquals("ABCDEFGH", GroupRideLogic.normalizeCode(" abcd efgh "))
        assertEquals("ABCDEFGH", GroupRideLogic.normalizeCode("ABCD\tEFGH"))
    }

    @Test fun codeRejectsWrongSymbolsLengthAndNonAscii() {
        assertNull(GroupRideLogic.normalizeCode("K7QM-3WX"))        // 7
        assertNull(GroupRideLogic.normalizeCode("K7QM-3WXDA"))      // 9
        assertNull(GroupRideLogic.normalizeCode("I7QM-3WXD"))       // I, L, O, 0 and 1 are not in the alphabet
        assertNull(GroupRideLogic.normalizeCode("L7QM-3WXD"))
        assertNull(GroupRideLogic.normalizeCode("O7QM-3WXD"))
        assertNull(GroupRideLogic.normalizeCode("07QM-3WXD"))
        assertNull(GroupRideLogic.normalizeCode("17QM-3WXD"))
        assertNull(GroupRideLogic.normalizeCode("ßBCD-EFGH"))       // would fold to SS
        assertNull(GroupRideLogic.normalizeCode("K7QM–3WXD"))       // en dash
        assertNull(GroupRideLogic.normalizeCode(""))
        assertNull(GroupRideLogic.normalizeCode(null))
        assertNull(GroupRideLogic.normalizeCode("A".repeat(40)))
    }

    @Test fun codeIsShownWithADashAfterTheFourthSymbol() {
        assertEquals("K7QM-3WXD", GroupRideLogic.displayCode("K7QM3WXD"))
        assertEquals("K7QM-3WXD", GroupRideLogic.displayCode("k7qm-3wxd"))
        assertEquals("K7Q", GroupRideLogic.displayCode("K7Q"))
    }

    @Test fun typingKeepsOnlyCodeSymbolsUpperCaseWithTheDash() {
        // The whole invitation, as it arrives by chat.
        for (m in listOf(
            "Únete a mi grupo en RideScreen. Código: K7QM-3WXD (en la app, toca «Unirme con código»).",
            "Tritt meiner Gruppe in RideScreen bei. Code: K7QM-3WXD (in der App „Mit Code beitreten“ tippen).",
            "Vente! https://ridescreen.app/g/K7QM-3WXD y trae casco", "el código es k7qm-3wxd",
        )) assertEquals(m, "K7QM-3WXD", GroupRideLogic.formatTyping(m))
        assertEquals("", GroupRideLogic.formatTyping("Nos vemos el jueves en la gasolinera"))   // no code: nothing, not a false one
        assertEquals("", GroupRideLogic.formatTyping(""))
        assertEquals("K7Q", GroupRideLogic.formatTyping("k7q"))
        assertEquals("K7QM", GroupRideLogic.formatTyping("k7qm"))
        assertEquals("K7QM-3", GroupRideLogic.formatTyping("k7qm3"))
        assertEquals("K7QM-3WXD", GroupRideLogic.formatTyping("k7qm 3wxd"))
        assertEquals("K7QM-3WXD", GroupRideLogic.formatTyping("K7QM-3WXD-EXTRA9"))   // at most 8
        assertEquals("K7QM-3WXD", GroupRideLogic.formatTyping("K7QM-3WXD"))          // stable when applied twice
        assertEquals("ABCD", GroupRideLogic.formatTyping("AB0I1CLOD"))               // 0 I 1 L O are dropped
    }

    @Test fun pastedLinkGivesItsCode() {
        assertEquals("K7QM-3WXD", GroupRideLogic.formatTyping("https://ridescreen.app/g/K7QM-3WXD"))
    }

    @Test fun scanAcceptsTheBareCodeOrALinkEndingInSlashGSlashCode() {
        assertEquals("K7QM3WXD", GroupRideLogic.codeFromScan("K7QM-3WXD"))
        assertEquals("K7QM3WXD", GroupRideLogic.codeFromScan("  k7qm3wxd \n"))
        assertEquals("K7QM3WXD", GroupRideLogic.codeFromScan("https://ridescreen.app/g/K7QM-3WXD"))
        assertEquals("K7QM3WXD", GroupRideLogic.codeFromScan("https://ridescreen.app/g/k7qm3wxd?x=1#y"))
        assertEquals("K7QM3WXD", GroupRideLogic.codeFromScan("https://example.org/a/g/K7QM-3WXD/"))
        assertNull(GroupRideLogic.codeFromScan("https://ridescreen.app/g/"))
        assertNull(GroupRideLogic.codeFromScan("https://ridescreen.app/x/K7QM-3WXD"))
        assertNull(GroupRideLogic.codeFromScan("WIFI:S:bike;T:WPA;P:secret;;"))
        assertNull(GroupRideLogic.codeFromScan("x".repeat(400)))
        assertNull(GroupRideLogic.codeFromScan(null))
        assertNull(GroupRideLogic.codeFromScan(""))
    }

    // ---------------------------------------------------------------- names

    @Test fun nameIsTrimmedAndCollapsed() {
        assertEquals("Manel", GroupRideLogic.cleanDisplay("  Manel  "))
        assertEquals("Juan Carlos", GroupRideLogic.cleanDisplay("Juan    Carlos"))
        assertEquals("Rider", GroupRideLogic.cleanDisplay(""))
        assertEquals("Rider", GroupRideLogic.cleanDisplay("   "))
        assertEquals("Rider", GroupRideLogic.cleanDisplay(null))
    }

    @Test fun nameDropsTheMarkupCharacters() {
        assertEquals("bAna/b", GroupRideLogic.cleanDisplay("<b>Ana</b>"))
        assertEquals("scriptalert(", GroupRideLogic.cleanDisplay("<script>alert(1)</script>"))      // markup gone, then cut to 12
        assertEquals("AB", GroupRideLogic.cleanDisplay("A&\"'`\\B"))
        assertEquals("Rider", GroupRideLogic.cleanDisplay("<>&\"'`\\"))
    }

    @Test fun nameStripsControlBidiZeroWidthSoftHyphenTagAndPrivateUseAsTheServerDoes() {
        // Stripped characters become a space (the server replaces them), then spaces collapse.
        assertEquals("a b", GroupRideLogic.cleanDisplay("a\nb"))
        assertEquals("a b", GroupRideLogic.cleanDisplay("a\u0000b"))
        assertEquals("a b", GroupRideLogic.cleanDisplay("a​b"))       // zero-width space
        assertEquals("a b", GroupRideLogic.cleanDisplay("a‮b"))       // right-to-left override
        assertEquals("a b", GroupRideLogic.cleanDisplay("a⁦b"))       // isolate
        assertEquals("a b", GroupRideLogic.cleanDisplay("a­b"))       // soft hyphen
        assertEquals("a b", GroupRideLogic.cleanDisplay("a﻿b"))       // byte order mark
        assertEquals("a b", GroupRideLogic.cleanDisplay("ab"))       // private use
        assertEquals("a b", GroupRideLogic.cleanDisplay("a\uD83Cb"))       // lone surrogate
        assertEquals("a b", GroupRideLogic.cleanDisplay("a" + String(Character.toChars(0xE0041)) + "b")) // tag character
        assertEquals("a b", GroupRideLogic.cleanDisplay("a b"))
    }

    @Test fun nameKeepsZeroWidthJoinerAndNonJoiner() {
        val family = "👨‍👩‍👧"      // man, woman, girl joined
        assertEquals(family, GroupRideLogic.cleanDisplay(family))
        assertEquals("a‌b", GroupRideLogic.cleanDisplay("a‌b"))
        // The rider-with-helmet style sequence also survives.
        val helmet = "🏍️‍♂️"
        assertEquals(helmet, GroupRideLogic.cleanDisplay(helmet))
    }

    @Test fun nameIsCutToTwelveVisibleCharactersNotCodePoints() {
        assertEquals("juan carlos", GroupRideLogic.cleanDisplay("juan carlos pérez"))    // 12 clusters, trailing space trimmed
        assertEquals("abcdefghijkl", GroupRideLogic.cleanDisplay("abcdefghijklmnop"))
        val twelveEmoji = "🏍".repeat(14)
        assertEquals("🏍".repeat(12), GroupRideLogic.cleanDisplay(twelveEmoji))
        // Combining marks and flags are one visible character each.
        val accents = "é".repeat(12) + "xyz"
        assertEquals(12, GroupRideLogic.clusters(GroupRideLogic.cleanDisplay(accents)).size)
        val flags = "🇪🇸".repeat(13)                                     // 13 Spanish flags
        assertEquals("🇪🇸".repeat(12), GroupRideLogic.cleanDisplay(flags))
    }

    @Test fun aClusterKeepsAtMostTwelveCodePoints() {
        val zalgo = "a" + "́".repeat(40)
        val cleaned = GroupRideLogic.cleanDisplay(zalgo)
        assertEquals(12, cleaned.codePointCount(0, cleaned.length))
    }

    @Test fun nameIsNormalisedToNfc() {
        assertEquals("é", GroupRideLogic.cleanDisplay("é"))
    }

    @Test fun veryLongInputIsCutBeforeWork() {
        assertEquals("abcdefghijkl", GroupRideLogic.cleanDisplay("abcdefghijkl" + "x".repeat(5000)))
    }

    // ---------------------------------------------------------------- initials and colours

    @Test fun initialsFromWords() {
        assertEquals("MA", GroupRideLogic.initials("Manel"))
        assertEquals("AR", GroupRideLogic.initials("Ana Ruiz"))
        assertEquals("AZ", GroupRideLogic.initials("Ana M Zárate"))               // first and last word
        assertEquals("B", GroupRideLogic.initials("B"))
        assertEquals("ÉL", GroupRideLogic.initials("élan"))
        assertEquals("42", GroupRideLogic.initials("42"))
        assertEquals("?", GroupRideLogic.initials("--- ..."))
        assertEquals("RI", GroupRideLogic.initials(""))                           // empty is "Rider"
    }

    @Test fun initialsOfAnEmojiNameIsTheEmojiAlone() {
        assertEquals("🏍", GroupRideLogic.initials("🏍 Manel"))
        val family = "👨‍👩"
        assertEquals(family, GroupRideLogic.initials("$family Lola"))
        assertEquals("A🏍", GroupRideLogic.initials("Ana 🏍"))
    }

    @Test fun colourIsFnv1aOfTheIdModuloTwelve() {
        // 32-bit FNV-1a (offset 2166136261, prime 16777619) of the UTF-8 id, computed independently.
        assertEquals(3, GroupRideLogic.colourIndex("HT4N2R"))
        assertEquals(4, GroupRideLogic.colourIndex("P9CE5A"))
        assertEquals(1, GroupRideLogic.colourIndex(""))
        assertEquals(4, GroupRideLogic.colourIndex("a"))                // 0xE40C292C is the published FNV-1a of "a"
        assertEquals(5, GroupRideLogic.colourIndex("ZZZZZZ"))
        assertEquals(12, GroupRideConfig.PALETTE.size)
    }

    @Test fun paletteIsTheIphoneOne() {
        assertEquals(0xE4572E, GroupRideConfig.PALETTE[0])
        assertEquals(0x6C5CE7, GroupRideConfig.PALETTE[5])
        assertEquals(0x7E9A00, GroupRideConfig.PALETTE[11])
        assertEquals(0xFF2E86DE.toInt(), GroupMark.colourOf(4))
        assertEquals(GroupMark.colourOf(1), GroupMark.colourOf(13))     // an index wraps
    }

    // ---------------------------------------------------------------- URLs and bodies

    @Test fun urlsFollowTheContractRoutes() {
        val base = "https://w.example.workers.dev/"
        assertEquals("https://w.example.workers.dev/v2/grp", GroupRideLogic.url(base, GroupCall.CREATE, null))
        assertEquals("https://w.example.workers.dev/v2/grp/K7QM3WXD/join", GroupRideLogic.url(base, GroupCall.JOIN, "k7qm-3wxd"))
        assertEquals("https://w.example.workers.dev/v2/grp/K7QM3WXD/pos", GroupRideLogic.url(base, GroupCall.POS, "K7QM3WXD"))
        assertEquals("https://w.example.workers.dev/v2/grp/K7QM3WXD/leave", GroupRideLogic.url(base, GroupCall.LEAVE, "K7QM3WXD"))
        assertEquals("https://w.example.workers.dev/v2/grp/K7QM3WXD/end", GroupRideLogic.url(base, GroupCall.END, "K7QM3WXD"))
        assertNull(GroupRideLogic.url(base, GroupCall.POS, "nope"))
        assertNull(GroupRideLogic.url("", GroupCall.CREATE, null))
    }

    @Test fun createAndJoinBodiesCarryOnlyTheCleanedName() {
        val b = GroupRideLogic.displayBody("  <Manel>  ")
        assertEquals("Manel", b.getString("display"))
        assertEquals(1, b.length())
    }

    @Test fun positionBodyHasFiveDecimalsIntegerSpeedAndSkewedTimestamp() {
        val b = GroupRideLogic.positionBody(41.388794321, 2.158991234, speedMps = 17.2, courseDegrees = 90.4, fixMs = 1_795_960_000_000L, skewMs = 412L)
        assertEquals(41.38879, b.getDouble("lat"), 0.0)
        assertEquals(2.15899, b.getDouble("lon"), 0.0)
        assertEquals(62, b.getInt("spd"))
        assertEquals(90, b.getInt("hdg"))
        assertEquals(1_795_960_000_412L, b.getLong("ts"))
    }

    @Test fun positionBodyWithoutAFixIsEmptyJson() {
        assertEquals("{}", GroupRideLogic.positionBody(null, null, 0.0, null, 1L, 0L).toString())
        assertEquals("{}", GroupRideLogic.positionBody(41.0, null, 0.0, null, 1L, 0L).toString())
        assertEquals("{}", GroupRideLogic.positionBody(95.0, 2.0, 0.0, null, 1L, 0L).toString())   // out of range
        assertEquals("{}", GroupRideLogic.positionBody(Double.NaN, 2.0, 0.0, null, 1L, 0L).toString())
    }

    @Test fun headingIsLeftOutWhenUnknownOrTooSlow() {
        assertFalse(GroupRideLogic.positionBody(41.0, 2.0, 10.0, null, 1L, 0L).has("hdg"))
        assertFalse(GroupRideLogic.positionBody(41.0, 2.0, 10.0, -1.0, 1L, 0L).has("hdg"))
        assertFalse(GroupRideLogic.positionBody(41.0, 2.0, 0.4, 120.0, 1L, 0L).has("hdg"))        // under 1 m/s
        assertEquals(0, GroupRideLogic.positionBody(41.0, 2.0, 10.0, 360.0, 1L, 0L).getInt("hdg")) // 360 is 0
        assertEquals(359, GroupRideLogic.positionBody(41.0, 2.0, 10.0, 359.4, 1L, 0L).getInt("hdg"))
    }

    @Test fun speedIsClampedAndIntegerKmh() {
        assertEquals(0, GroupRideLogic.speedKmh(-1.0))
        assertEquals(0, GroupRideLogic.speedKmh(Double.NaN))
        assertEquals(36, GroupRideLogic.speedKmh(10.0))
        assertEquals(400, GroupRideLogic.speedKmh(500.0))
    }

    // ---------------------------------------------------------------- answers (the contract's worked example)

    private val created = """{"code":"K7QM-3WXD","riderId":"HT4N2R","token":"Zr0mAAAAAAAAAAAAAAAAAAAAAAAAAAAA","expiresAt":1796000000000,"creator":"HT4N2R",
        "limits":{"riders":12,"maxHours":12,"codeLength":8,"nameChars":12,"posMinGapMs":3000,"stoppedAfterMs":60000,"lostAfterMs":45000},"proto":1}"""
    private val joined = """{"riderId":"P9CE5A","token":"Qk1xBBBBBBBBBBBBBBBBBBBBBBBBBBBB","expiresAt":1796000000000,"creator":"HT4N2R","proto":1}"""
    private val pos = """{"members":[
          {"id":"HT4N2R","n":"Manel","lat":41.38879,"lon":2.15899,"spd":62,"hdg":90,"ts":1795960000000,"st":"moving"},
          {"id":"P9CE5A","n":"Berta","lat":null,"lon":null,"spd":null,"hdg":null,"ts":null,"st":"lost"}],
        "you":"HT4N2R","creator":"HT4N2R","expiresAt":1796000000000,"serverTs":1795960000412,"proto":1}"""

    @Test fun decodesTheCreateAnswerOfTheContract() {
        val c = GroupRideLogic.parseCreated(created)!!
        assertEquals("K7QM3WXD", c.code)
        assertEquals("HT4N2R", c.riderId)
        assertEquals("Zr0mAAAAAAAAAAAAAAAAAAAAAAAAAAAA", c.token)
        assertEquals(1_796_000_000_000L, c.expiresAtMs)
        assertEquals("HT4N2R", c.creator)
        assertEquals(GroupLimits(12, 12, 8, 12, 3000, 60000, 45000), c.limits)
    }

    @Test fun decodesTheJoinAnswerOfTheContract() {
        val j = GroupRideLogic.parseJoined(joined)!!
        assertEquals("P9CE5A", j.riderId)
        assertEquals("HT4N2R", j.creator)
        assertEquals(1_796_000_000_000L, j.expiresAtMs)
    }

    @Test fun decodesThePosAnswerOfTheContract() {
        val p = GroupRideLogic.parsePos(pos)!!
        assertEquals("HT4N2R", p.you)
        assertEquals("HT4N2R", p.creator)
        assertEquals(1_796_000_000_000L, p.expiresAtMs)
        assertEquals(1_795_960_000_412L, p.serverTsMs)
        assertFalse(p.throttled)
        assertEquals(2, p.members.size)
        val manel = p.members[0]
        assertEquals("Manel", manel.name)
        assertEquals(41.38879, manel.lat!!, 0.0)
        assertEquals(2.15899, manel.lon!!, 0.0)
        assertEquals(62, manel.speedKmh)
        assertEquals(90, manel.heading)
        assertEquals(1_795_960_000_000L, manel.tsMs)
        assertEquals(GroupMemberState.MOVING, manel.state)
        val berta = p.members[1]
        assertEquals("Berta", berta.name)
        assertNull(berta.lat); assertNull(berta.lon); assertNull(berta.speedKmh); assertNull(berta.heading); assertNull(berta.tsMs)
        assertFalse(berta.hasPosition)
        assertEquals(GroupMemberState.LOST, berta.state)
    }

    @Test fun answersWithoutCreatorStillDecode() {
        val noCreator = pos.replace(""""creator":"HT4N2R",""", "")
        assertNull(GroupRideLogic.parsePos(noCreator)!!.creator)
        assertNull(GroupRideLogic.parseJoined(joined.replace(""""creator":"HT4N2R",""", ""))!!.creator)
        assertNull(GroupRideLogic.parseCreated(created.replace(""""creator":"HT4N2R",""", ""))!!.creator)
    }

    @Test fun unknownFieldsAreIgnoredInEveryAnswer() {
        val extra = pos.replace(""""proto":1}""", """"proto":1,"future":{"a":[1,2]},"throttled":true}""")
            .replace(""""st":"moving"}""", """"st":"moving","battery":80,"extra":null}""")
        val p = GroupRideLogic.parsePos(extra)!!
        assertTrue(p.throttled)
        assertEquals(2, p.members.size)
        assertNotNull(GroupRideLogic.parseCreated(created.replace(""""proto":1}""", """"proto":1,"new":"x"}""")))
        assertNotNull(GroupRideLogic.parseJoined(joined.replace(""""proto":1}""", """"proto":1,"new":true}""")))
    }

    @Test fun aLostRiderKeepsItsLastKnownPosition() {
        val lost = """{"members":[{"id":"A1","n":"Ana","lat":41.1,"lon":2.1,"spd":0,"hdg":10,"ts":1795959000000,"st":"lost"}],"you":"B2","serverTs":1795960000000}"""
        val m = GroupRideLogic.parsePos(lost)!!.members.single()
        assertEquals(GroupMemberState.LOST, m.state)
        assertTrue(m.hasPosition)
        assertEquals(1_795_959_000_000L, m.tsMs)
    }

    @Test fun positionsNeedBothCoordinatesAndMustBeInRange() {
        fun one(fields: String) = GroupRideLogic.parsePos("""{"members":[{"id":"A1","n":"Ana",$fields,"st":"moving"}],"you":"A1"}""")!!.members.single()
        assertFalse(one(""""lat":41.1,"lon":null""").hasPosition)
        assertFalse(one(""""lat":"41.1","lon":2.1""").hasPosition)        // a string is not a number
        assertFalse(one(""""lat":95,"lon":2.1""").hasPosition)
        assertFalse(one(""""lat":41.1,"lon":181""").hasPosition)
        assertTrue(one(""""lat":41.1,"lon":2.1""").hasPosition)
        assertEquals(400, one(""""lat":41.1,"lon":2.1,"spd":9999""").speedKmh)
        assertEquals(0, one(""""lat":41.1,"lon":2.1,"hdg":360""").heading)
    }

    @Test fun membersAreKeyedByIdAndTheFirstOfARepeatedIdWins() {
        val dup = """{"members":[{"id":"A1","n":"First","st":"moving"},{"id":"A1","n":"Second","st":"lost"},{"n":"NoId"},{"id":"B2","n":"Bea","st":"stopped"}],"you":"A1"}"""
        val p = GroupRideLogic.parsePos(dup)!!
        assertEquals(listOf("A1", "B2"), p.members.map { it.id })
        assertEquals("First", p.members[0].name)
        assertEquals(GroupMemberState.STOPPED, p.members[1].state)
    }

    @Test fun anUnknownStateIsTreatedAsLostAndNamesAreCleaned() {
        val p = GroupRideLogic.parsePos("""{"members":[{"id":"A1","n":"<b>Ana</b>","st":"hovering"},{"id":"B2","st":"left"}],"you":"A1"}""")!!
        assertEquals(GroupMemberState.LOST, p.members[0].state)
        assertEquals("bAna/b", p.members[0].name)
        assertEquals("Rider", p.members[1].name)
        assertEquals(GroupMemberState.LEFT, p.members[1].state)
    }

    @Test fun brokenAnswersDecodeToNull() {
        assertNull(GroupRideLogic.parsePos(null))
        assertNull(GroupRideLogic.parsePos(""))
        assertNull(GroupRideLogic.parsePos("<html>"))
        assertNull(GroupRideLogic.parsePos("""{"members":[]}"""))                 // no `you`
        assertNull(GroupRideLogic.parsePos("""{"you":"A1"}"""))                   // no members
        assertNull(GroupRideLogic.parseCreated("""{"code":"K7QM-3WXD"}"""))
        assertNull(GroupRideLogic.parseCreated(created.replace("K7QM-3WXD", "short")))
        assertNull(GroupRideLogic.parseJoined("""{"riderId":"P9CE5A","token":"x"}"""))
    }

    @Test fun limitsFallBackToTheContractValues() {
        assertEquals(GroupLimits(), GroupRideLogic.parseLimits(null))
        assertEquals(GroupLimits(), GroupRideLogic.parseLimits(JSONObject("""{"riders":-3,"maxHours":"x"}""")))
        assertEquals(8, GroupRideLogic.parseLimits(JSONObject("""{"riders":8}""")).riders)
    }

    @Test fun errorAnswersDecode() {
        val e = GroupRideLogic.parseError("""{"error":"too_many_attempts","retryMs":15000,"proto":1}""")
        assertEquals("too_many_attempts", e.code)
        assertEquals(15_000L, e.retryMs)
        assertEquals(1_795_960_000_412L, GroupRideLogic.parseError("""{"error":"bad_ts","serverTs":1795960000412}""").serverTsMs)
        assertNull(GroupRideLogic.parseError("not json").code)
        assertNull(GroupRideLogic.parseError(null).code)
    }

    // ---------------------------------------------------------------- the client action for every status

    private fun out(call: GroupCall, status: Int, body: String? = null) = GroupRideLogic.outcome(call, status, body)
    private fun err(code: String, extra: String = "") = """{"error":"$code","proto":1$extra}"""

    @Test fun okIsAny2xx() {
        assertEquals(GroupOutcome.Ok, out(GroupCall.POS, 200))
        assertEquals(GroupOutcome.Ok, out(GroupCall.CREATE, 200))
    }

    @Test fun badRequestsMapToTheContractActions() {
        assertEquals(GroupOutcome.WrongCode, out(GroupCall.JOIN, 400, err("bad_code")))
        assertEquals(GroupOutcome.DropFix, out(GroupCall.POS, 400, err("bad_pos", ""","serverTs":1""")))
        assertEquals(GroupOutcome.DropFix, out(GroupCall.POS, 400, err("bad_json")))
        assertEquals(GroupOutcome.Bug, out(GroupCall.JOIN, 400, err("bad_json")))
        assertEquals(GroupOutcome.Resync(1_795_960_000_412L), out(GroupCall.POS, 400, err("bad_ts", ""","serverTs":1795960000412""")))
        assertEquals(GroupOutcome.DropFix, out(GroupCall.POS, 400, err("bad_ts")))      // no serverTs to sync from
        assertEquals(GroupOutcome.Bug, out(GroupCall.POS, 400, err("bad_proto")))
        assertEquals(GroupOutcome.Bug, out(GroupCall.POS, 400, "garbage"))
        assertEquals(GroupOutcome.Bug, out(GroupCall.POS, 413, err("too_large")))
    }

    @Test fun unauthorisedMeansTheDeviceIsNoLongerAMember() {
        assertEquals(GroupOutcome.NotMember, out(GroupCall.POS, 401, err("bad_token")))
        assertEquals(GroupOutcome.NotMember, out(GroupCall.LEAVE, 401, err("bad_token")))
        assertEquals(GroupOutcome.NotMember, out(GroupCall.END, 401, err("bad_token")))
    }

    @Test fun endByANonCreatorIsForbidden() {
        assertEquals(GroupOutcome.NotCreator, out(GroupCall.END, 403, err("not_creator")))
        assertEquals(GroupOutcome.NotCreator, out(GroupCall.END, 403))
        assertEquals(GroupOutcome.Bug, out(GroupCall.POS, 403, err("whatever")))
    }

    @Test fun unknownGroupAndEndedMeanTheGroupIsOver() {
        assertEquals(GroupOutcome.GroupOver, out(GroupCall.POS, 404, err("unknown_group")))
        assertEquals(GroupOutcome.GroupOver, out(GroupCall.LEAVE, 404, err("unknown_group")))
        assertEquals(GroupOutcome.GroupOver, out(GroupCall.END, 404, err("unknown_group")))
        assertEquals(GroupOutcome.GroupOver, out(GroupCall.POS, 410, err("ended")))
        assertEquals(GroupOutcome.WrongCode, out(GroupCall.JOIN, 404, err("unknown_group")))
        assertEquals(GroupOutcome.WrongCode, out(GroupCall.JOIN, 410, err("ended")))
    }

    @Test fun aWrongRouteOr404FromAProxyDoesNotMakeTheRiderLoseTheGroup() {
        assertEquals(GroupOutcome.Backoff, out(GroupCall.POS, 404, err("not_found")))
        assertEquals(GroupOutcome.Backoff, out(GroupCall.POS, 404, "<html>not found</html>"))
        assertEquals(GroupOutcome.Backoff, out(GroupCall.POS, 405, err("method")))
    }

    @Test fun fullGroup() {
        assertEquals(GroupOutcome.Full, out(GroupCall.JOIN, 409, err("full")))
        assertEquals(GroupOutcome.Backoff, out(GroupCall.JOIN, 409, err("exists")))   // internal, never reaches an app
    }

    @Test fun updateRequired() {
        assertEquals(GroupOutcome.UpgradeRequired, out(GroupCall.POS, 426, err("upgrade_required", ""","min":2,"max":3""")))
        assertEquals(GroupOutcome.UpgradeRequired, out(GroupCall.CREATE, 426))
    }

    @Test fun tooManyRequestsWaitForRetryMsOrSixtySeconds() {
        assertEquals(GroupOutcome.Wait(15_000L), out(GroupCall.JOIN, 429, err("too_many_attempts", ""","retryMs":15000""")))
        assertEquals(GroupOutcome.Wait(3_000L), out(GroupCall.POS, 429, err("too_many_attempts", ""","retryMs":10""")))      // never under 3 s
        assertEquals(GroupOutcome.Wait(600_000L), out(GroupCall.POS, 429, err("too_many_attempts", ""","retryMs":99999999""")))
        assertEquals(GroupOutcome.Wait(60_000L), out(GroupCall.POS, 429, err("too_many_attempts")))
        assertEquals(GroupOutcome.Wait(60_000L), out(GroupCall.POS, 429))
        assertEquals(GroupOutcome.Busy, out(GroupCall.CREATE, 429, err("rate_limited")))
        assertEquals(GroupOutcome.Busy, out(GroupCall.CREATE, 429, err("busy")))
        assertEquals(GroupOutcome.Wait(60_000L), out(GroupCall.JOIN, 429, err("busy")))
    }

    @Test fun serverErrorsAndNoNetworkBackOffAndKeepTheToken() {
        assertEquals(GroupOutcome.Backoff, out(GroupCall.POS, 500, err("server")))
        assertEquals(GroupOutcome.Backoff, out(GroupCall.POS, 503, err("unavailable")))
        assertEquals(GroupOutcome.Backoff, out(GroupCall.POS, 502))
        assertEquals(GroupOutcome.Backoff, out(GroupCall.POS, 0))
        assertEquals(GroupOutcome.Backoff, out(GroupCall.POS, 418, err("teapot_new_code")))   // anything unknown is a generic failure
    }

    @Test fun whatTheScreenSaysForEachOutcome() {
        assertNull(GroupRideLogic.issue(GroupOutcome.Ok))
        assertNull(GroupRideLogic.issue(GroupOutcome.DropFix))
        assertNull(GroupRideLogic.issue(GroupOutcome.Resync(1L)))
        assertEquals(GroupIssue.WRONG_CODE, GroupRideLogic.issue(GroupOutcome.WrongCode))
        assertEquals(GroupIssue.ENDED, GroupRideLogic.issue(GroupOutcome.GroupOver))
        assertEquals(GroupIssue.FULL, GroupRideLogic.issue(GroupOutcome.Full))
        assertEquals(GroupIssue.REMOVED, GroupRideLogic.issue(GroupOutcome.NotMember))
        assertEquals(GroupIssue.NOT_CREATOR, GroupRideLogic.issue(GroupOutcome.NotCreator))
        assertEquals(GroupIssue.UPDATE_NEEDED, GroupRideLogic.issue(GroupOutcome.UpgradeRequired))
        assertEquals(GroupIssue.WAITING, GroupRideLogic.issue(GroupOutcome.Wait(1000L)))
        assertEquals(GroupIssue.BUSY, GroupRideLogic.issue(GroupOutcome.Busy))
        assertEquals(GroupIssue.NOT_REACHABLE, GroupRideLogic.issue(GroupOutcome.Backoff))
        assertEquals(GroupIssue.NOT_REACHABLE, GroupRideLogic.issue(GroupOutcome.Bug))
    }

    @Test fun onlyGroupOverAndUnauthorisedEndTheMembership() {
        assertTrue(GroupRideLogic.endsMembership(GroupOutcome.GroupOver, GroupCall.POS))
        assertTrue(GroupRideLogic.endsMembership(GroupOutcome.NotMember, GroupCall.POS))
        assertTrue(GroupRideLogic.endsMembership(GroupOutcome.GroupOver, GroupCall.END))
        assertFalse(GroupRideLogic.endsMembership(GroupOutcome.Backoff, GroupCall.POS))
        assertFalse(GroupRideLogic.endsMembership(GroupOutcome.Wait(1000L), GroupCall.POS))
        assertFalse(GroupRideLogic.endsMembership(GroupOutcome.UpgradeRequired, GroupCall.POS))
        assertFalse(GroupRideLogic.endsMembership(GroupOutcome.NotMember, GroupCall.JOIN))
        assertFalse(GroupRideLogic.endsMembership(GroupOutcome.GroupOver, GroupCall.CREATE))
    }

    // ---------------------------------------------------------------- cadence, back-off and the clock

    @Test fun cadenceIsTenSecondsMovingAndThirtyStopped() {
        assertEquals(10_000L, GroupRideLogic.cadenceMs(true))
        assertEquals(30_000L, GroupRideLogic.cadenceMs(false))
        assertTrue(GroupRideLogic.isMoving(2))
        assertFalse(GroupRideLogic.isMoving(1))
        assertFalse(GroupRideLogic.isMoving(null))
    }

    @Test fun backoffDoublesFromTenToSixtySecondsAndResets() {
        assertEquals(0L, GroupRideLogic.backoffMs(0))
        assertEquals(10_000L, GroupRideLogic.backoffMs(1))
        assertEquals(20_000L, GroupRideLogic.backoffMs(2))
        assertEquals(40_000L, GroupRideLogic.backoffMs(3))
        assertEquals(60_000L, GroupRideLogic.backoffMs(4))
        assertEquals(60_000L, GroupRideLogic.backoffMs(50))
    }

    @Test fun nextDelayNeverGoesUnderThreeSecondsNorUnderTheBackoff() {
        // No network at all: never more than 20 s moving, so that coming out of a tunnel I am back before "no signal".
        assertEquals(20_000L, GroupRideLogic.nextDelayMs(moving = true, failures = 9, offline = true))
        assertEquals(15_000L, GroupRideLogic.nextDelayMs(moving = true, failures = 9, offline = true, chance = 1.0))
        assertEquals(30_000L, GroupRideLogic.nextDelayMs(moving = false, failures = 9, offline = true, chance = 1.0))
        assertEquals(60_000L, GroupRideLogic.nextDelayMs(moving = true, failures = 9, offline = false, chance = 1.0))
        // Nobody is known to be on the move once this phone has had no answer; I am still who I was.
        val on = GroupMember("a", "A", 41.0, 2.0, null, null, null, GroupMemberState.MOVING)
        assertEquals(
            listOf(GroupMemberState.LOST, GroupMemberState.MOVING, GroupMemberState.LEFT),
            GroupRideLogic.silent(listOf(on, on.copy(id = "me"), on.copy(id = "c", state = GroupMemberState.LEFT)), "me").map { it.state },
        )
        assertEquals(10_000L, GroupRideLogic.nextDelayMs(moving = true, failures = 0))
        assertEquals(30_000L, GroupRideLogic.nextDelayMs(moving = false, failures = 0))
        assertEquals(20_000L, GroupRideLogic.nextDelayMs(moving = true, failures = 2))
        assertEquals(40_000L, GroupRideLogic.nextDelayMs(moving = false, failures = 3))      // 30 s cadence < 40 s back-off
        assertEquals(60_000L, GroupRideLogic.nextDelayMs(moving = true, failures = 0, extraWaitMs = 60_000L))
        assertEquals(10_000L, GroupRideLogic.nextDelayMs(moving = true, failures = 0, extraWaitMs = 3_000L))
        assertTrue(GroupRideLogic.nextDelayMs(moving = true, failures = 0) >= GroupRideConfig.MIN_GAP_MS)
    }

    @Test fun onlyAFreshFixIsSent() {
        assertTrue(GroupRideLogic.fixIsUsable(0))
        assertTrue(GroupRideLogic.fixIsUsable(45_000))
        assertFalse(GroupRideLogic.fixIsUsable(45_001))
        assertFalse(GroupRideLogic.fixIsUsable(120_000))
        assertFalse(GroupRideLogic.fixIsUsable(-60_000))       // a fix from the future: the clock is wrong, send nothing
    }

    @Test fun clockSkewIsServerMinusDevice() {
        assertEquals(412L, GroupRideLogic.skewMs(1_795_960_000_412L, 1_795_960_000_000L))
        assertEquals(-5_000L, GroupRideLogic.skewMs(1_000_000L, 1_005_000L))
        // A fix stamped by the device is sent in server time.
        val body = GroupRideLogic.positionBody(41.0, 2.0, 5.0, null, fixMs = 1_005_000L, skewMs = -5_000L)
        assertEquals(1_000_000L, body.getLong("ts"))
    }

    @Test fun ageUsesTheServerClockEstimate() {
        assertEquals(60, GroupRideLogic.ageSeconds(tsMs = 940_000L, nowMs = 1_000_000L, skewMs = 0L))
        assertEquals(60, GroupRideLogic.ageSeconds(tsMs = 1_940_000L, nowMs = 1_000_000L, skewMs = 1_000_000L))
        assertEquals(0, GroupRideLogic.ageSeconds(tsMs = 2_000_000L, nowMs = 1_000_000L, skewMs = 0L))   // never negative
    }

    @Test fun ageIsShownInTheNearestUnit() {
        assertEquals(GroupAge(GroupAgeUnit.NOW, 0), GroupRideLogic.age(4))
        assertEquals(GroupAge(GroupAgeUnit.SECONDS, 5), GroupRideLogic.age(5))
        assertEquals(GroupAge(GroupAgeUnit.SECONDS, 59), GroupRideLogic.age(59))
        assertEquals(GroupAge(GroupAgeUnit.MINUTES, 1), GroupRideLogic.age(60))
        assertEquals(GroupAge(GroupAgeUnit.MINUTES, 59), GroupRideLogic.age(3599))
        assertEquals(GroupAge(GroupAgeUnit.HOURS, 2), GroupRideLogic.age(7300))
    }

    // ---------------------------------------------------------------- geometry

    @Test fun distanceAndBearing() {
        assertEquals(1111.95, GroupRideLogic.distanceMeters(41.38879, 2.15899, 41.39879, 2.15899), 0.5)
        assertEquals(111_194.9, GroupRideLogic.distanceMeters(0.0, 0.0, 0.0, 1.0), 1.0)
        assertEquals(0.0, GroupRideLogic.distanceMeters(41.0, 2.0, 41.0, 2.0), 0.0)
        assertEquals(90.0, GroupRideLogic.bearingDegrees(0.0, 0.0, 0.0, 1.0), 1e-6)
        assertEquals(0.0, GroupRideLogic.bearingDegrees(0.0, 0.0, 1.0, 0.0), 1e-6)
        assertEquals(180.0, GroupRideLogic.bearingDegrees(1.0, 0.0, 0.0, 0.0), 1e-6)
        assertEquals(270.0, GroupRideLogic.bearingDegrees(0.0, 1.0, 0.0, 0.0), 1e-6)
    }

    @Test fun aheadAndBehindAreRelativeToMyCourse() {
        assertEquals(GroupRelation.AHEAD, GroupRideLogic.relation(bearing = 10.0, heading = 0.0, distance = 500.0))
        assertEquals(GroupRelation.AHEAD, GroupRideLogic.relation(bearing = 350.0, heading = 5.0, distance = 500.0))   // across north
        assertEquals(GroupRelation.AHEAD, GroupRideLogic.relation(bearing = 90.0, heading = 0.0, distance = 500.0))    // exactly sideways counts as ahead
        assertEquals(GroupRelation.BEHIND, GroupRideLogic.relation(bearing = 181.0, heading = 0.0, distance = 500.0))
        assertEquals(GroupRelation.BEHIND, GroupRideLogic.relation(bearing = 10.0, heading = 190.0, distance = 500.0))
        assertEquals(GroupRelation.NEAR, GroupRideLogic.relation(bearing = 10.0, heading = 0.0, distance = 29.0))
        assertEquals(GroupRelation.NEAR, GroupRideLogic.relation(bearing = 10.0, heading = null, distance = 5.0))
        assertEquals(GroupRelation.UNKNOWN, GroupRideLogic.relation(bearing = 10.0, heading = null, distance = 500.0))
    }

    @Test fun distanceTextRoundsLikeADash() {
        val loc = Locale.US
        assertEquals("42 m", GroupRideLogic.distanceText(42.4, false, loc))
        assertEquals("850 m", GroupRideLogic.distanceText(851.0, false, loc))
        assertEquals("990 m", GroupRideLogic.distanceText(994.0, false, loc))
        assertEquals("1.2 km", GroupRideLogic.distanceText(1_200.0, false, loc))
        assertEquals("1,2 km", GroupRideLogic.distanceText(1_200.0, false, Locale("es", "ES")))
        assertEquals("0 m", GroupRideLogic.distanceText(-3.0, false, loc))
        assertTrue(GroupRideLogic.distanceText(5_000.0, true, loc).endsWith("mi"))
    }

    // ---------------------------------------------------------------- the list and the dash marks

    private fun member(id: String, name: String, lat: Double?, lon: Double?, st: GroupMemberState, ts: Long? = 1_000_000L, spd: Int? = 50) =
        GroupMember(id, name, lat, lon, if (lat == null) null else spd, if (lat == null) null else 0, if (lat == null) null else ts, st)

    // I am at (41.0, 2.0) heading north. 0.001 degree of latitude is about 111 m.
    private fun infos(members: List<GroupMember>, nowMs: Long = 1_000_000L) =
        GroupRideLogic.infos(members, "ME", 41.0, 2.0, 0.0, nowMs, 0L)

    @Test fun listOrderIsYouFirstThenNearestThenLostThenNoPosition() {
        val list = infos(
            listOf(
                member("N1", "Nina", null, null, GroupMemberState.LOST),
                member("F1", "Far", 41.05, 2.0, GroupMemberState.MOVING),
                member("L1", "Lost", 41.002, 2.0, GroupMemberState.LOST),
                member("ME", "Manel", 41.0, 2.0, GroupMemberState.MOVING),
                member("C1", "Close", 41.001, 2.0, GroupMemberState.MOVING),
            ),
        )
        assertEquals(listOf("ME", "C1", "F1", "L1", "N1"), list.map { it.id })
        assertTrue(list[0].isYou)
        assertNull(list[0].distanceMeters)
    }

    @Test fun listCarriesDistanceDirectionAndAge() {
        val list = infos(
            listOf(member("ME", "Manel", 41.0, 2.0, GroupMemberState.MOVING), member("A1", "Ana", 41.01, 2.0, GroupMemberState.MOVING, ts = 940_000L)),
            nowMs = 1_000_000L,
        )
        val ana = list.single { it.id == "A1" }
        assertEquals(1111.95, ana.distanceMeters!!, 1.0)
        assertEquals(0.0, ana.bearingDegrees!!, 1e-6)
        assertEquals(GroupRelation.AHEAD, ana.relation)
        assertEquals(60, ana.ageSeconds)
        assertEquals("AN", ana.initials)
        assertEquals(GroupRideLogic.colourIndex("A1"), ana.colourIndex)
    }

    @Test fun withoutMyOwnFixThereAreNoDistances() {
        val list = GroupRideLogic.infos(
            listOf(member("A1", "Ana", 41.01, 2.0, GroupMemberState.MOVING)), "ME", null, null, null, 1_000_000L, 0L,
        )
        assertNull(list.single().distanceMeters)
        assertEquals(GroupRelation.UNKNOWN, list.single().relation)
    }

    @Test fun dashShowsTheNearestSixThenCountsTheRest() {
        val others = (1..9).map { member("R$it", "Rider $it", 41.0 + it * 0.001, 2.0, GroupMemberState.MOVING) }
        val list = infos(listOf(member("ME", "Manel", 41.0, 2.0, GroupMemberState.MOVING)) + others.reversed())
        val marks = GroupRideLogic.dashMarks(list)
        assertEquals(listOf("R1", "R2", "R3", "R4", "R5", "R6"), marks.marks.map { it.id })
        assertEquals(3, marks.more)
        assertEquals(9, GroupRideLogic.allMarks(list).size)       // the phone's map is not capped
    }

    @Test fun dashLeavesOutYouTheLeftTheNoPositionAndTheLongLost() {
        val list = infos(
            listOf(
                member("ME", "Manel", 41.0, 2.0, GroupMemberState.MOVING),
                member("A1", "Ana", 41.001, 2.0, GroupMemberState.MOVING),
                member("L1", "Left", 41.002, 2.0, GroupMemberState.LEFT),
                member("N1", "None", null, null, GroupMemberState.LOST),
                member("O1", "Old", 41.003, 2.0, GroupMemberState.LOST, ts = 1_000_000L - 601_000L),
                member("G1", "Grey", 41.004, 2.0, GroupMemberState.LOST, ts = 1_000_000L - 599_000L),
            ),
        )
        val marks = GroupRideLogic.dashMarks(list)
        assertEquals(listOf("A1", "G1"), marks.marks.map { it.id })
        assertEquals(0, marks.more)
        assertTrue(marks.marks[1].lost)
        assertFalse(marks.marks[0].lost)
    }

    @Test fun markCarriesInitialsStableColourAndDistance() {
        val list = infos(listOf(member("ME", "Manel", 41.0, 2.0, GroupMemberState.MOVING), member("P9CE5A", "Berta Díaz", 41.01, 2.0, GroupMemberState.MOVING)))
        val mark = GroupRideLogic.dashMarks(list).marks.single()
        assertEquals("BD", mark.initials)
        assertEquals(4, mark.colourIndex)
        assertEquals(GroupMark.colourOf(4), mark.colour)
        assertEquals(1111.95, mark.distanceMeters, 1.0)
    }

    @Test fun ridersWhoLeftDoNotCount() {
        val members = listOf(member("A", "A", 1.0, 1.0, GroupMemberState.MOVING), member("B", "B", null, null, GroupMemberState.LEFT), member("C", "C", null, null, GroupMemberState.LOST))
        assertEquals(2, GroupRideLogic.activeCount(members))
    }

    // ---------------------------------------------------------------- time left, storage, share

    @Test fun timeLeft() {
        assertEquals(3600 * 11 + 60 * 59, GroupRideLogic.remainingSeconds(expiresAtMs = 43_140_000L, nowMs = 0L))
        assertEquals(0, GroupRideLogic.remainingSeconds(expiresAtMs = 1_000L, nowMs = 5_000L))
        assertTrue(GroupRideLogic.isExpired(1_000L, 1_000L))
        assertFalse(GroupRideLogic.isExpired(1_001L, 1_000L))
        assertEquals("11:59", GroupRideLogic.remainingText(3600 * 11 + 60 * 59 + 59))
        assertEquals("0:05", GroupRideLogic.remainingText(300))
        assertEquals("0:00", GroupRideLogic.remainingText(-5))
    }

    @Test fun theStoredGroupRoundTrips() {
        val s = GroupSession("K7QM3WXD", "HT4N2R", "tok", 1_796_000_000_000L, "Manel", creator = "HT4N2R", createdHere = true)
        assertEquals(s, GroupRideLogic.sessionFromJson(GroupRideLogic.sessionToJson(s)))
        val noCreator = GroupSession("K7QM3WXD", "P9CE5A", "tok2", 1_796_000_000_000L, "Berta")
        assertEquals(noCreator, GroupRideLogic.sessionFromJson(GroupRideLogic.sessionToJson(noCreator)))
        assertNull(GroupRideLogic.sessionFromJson(null))
        assertNull(GroupRideLogic.sessionFromJson("{}"))
        assertNull(GroupRideLogic.sessionFromJson("""{"code":"bad","riderId":"x","token":"y","expiresAt":1}"""))
    }

    @Test fun theHiddenRidersAreKeptWithTheGroup() {
        val s = GroupSession("K7QM3WXD", "HT4N2R", "tok", 1_796_000_000_000L, "Manel", hidden = setOf("P9CE5A", "B2"))
        assertEquals(s, GroupRideLogic.sessionFromJson(GroupRideLogic.sessionToJson(s)))
        // A group saved before this existed, and one with nobody hidden, say nothing about it.
        assertFalse(GroupRideLogic.sessionToJson(s.copy(hidden = emptySet())).contains("hidden"))
    }

    @Test fun aHiddenRiderHasNoNicknameNorPhotoButStays() {
        fun m(id: String, name: String) = GroupMember(id, name, 41.0, 2.0, 50, 90, 1L, GroupMemberState.MOVING, avatarRev = "r1")
        val all = listOf(m("me", "Manel"), m("a", "Rude"), m("b", "Bea"))
        val seen = GroupRideLogic.maskHidden(all, setOf("a", "me"), "me", "Rider")
        assertEquals(listOf("Manel", "Rider", "Bea"), seen.map { it.name })
        assertEquals(listOf("r1", null, "r1"), seen.map { it.avatarRev })
        assertEquals(all[1].copy(name = "Rider", avatarRev = null), seen[1])
        assertEquals(3, GroupRideLogic.activeCount(seen))
        assertEquals(all, GroupRideLogic.maskHidden(all, emptySet(), "me", "Rider"))
    }

    @Test fun aReportCarriesTheNicknameTheIdAndTheTimeOnly() {
        val at = 1_798_324_745_678L
        val body = GroupRideLogic.reportBody("Rude & Co", "P9CE5A", at)
        assertEquals("Nickname: Rude & Co\nMember id: P9CE5A\nTime (UTC): 2026-12-26T22:39:05Z\n", body)
        assertEquals("hola@ridescreen.app\n\n$body", GroupRideLogic.reportText("Rude & Co", "P9CE5A", at))
        val uri = GroupRideLogic.reportUri("Rude & Co", "P9CE5A", at)
        assertTrue(uri.startsWith("mailto:hola@ridescreen.app?subject=RideScreen%20group%3A%20report%20of%20a%20rider&body="))
        assertTrue(uri.contains("Rude%20%26%20Co%0A"))
        assertEquals(1, uri.count { it == '&' })
        assertFalse(uri.contains('+'))
    }

    @Test fun theStoredGroupNeverTravelsInAUrl() {
        val s = GroupSession("K7QM3WXD", "HT4N2R", "SECRET-TOKEN", 1L, "Manel")
        for (call in GroupCall.values()) assertFalse(GroupRideLogic.url("https://w.example", call, s.code).orEmpty().contains(s.token))
    }

    @Test fun onlyTheCurrentCreatorMayEnd() {
        assertTrue(GroupRideLogic.isCreator("HT4N2R", "HT4N2R", createdHere = false))
        assertFalse(GroupRideLogic.isCreator("HT4N2R", "P9CE5A", createdHere = true))      // the server's word wins
        assertTrue(GroupRideLogic.isCreator("P9CE5A", "P9CE5A", createdHere = false))      // a creator who changed
        assertTrue(GroupRideLogic.isCreator(null, "HT4N2R", createdHere = true))           // no answer carries it yet
        assertFalse(GroupRideLogic.isCreator(null, "P9CE5A", createdHere = false))
    }

    @Test fun shareTextHasTheCodeOnly() {
        val text = GroupRideLogic.shareText("K7QM3WXD", "Join my group. Code: %1\$s (tap Join)")
        assertEquals("Join my group. Code: K7QM-3WXD (tap Join)", text)
        assertFalse(text.contains("http"))
    }

    @Test fun contractLimitsAreTheConfigured() {
        assertEquals(1, GroupRideConfig.PROTO)
        assertEquals(31, GroupRideConfig.ALPHABET.length)
        assertEquals(8, GroupRideConfig.CODE_LENGTH)
        assertEquals(12, GroupRideConfig.MAX_NAME_CHARS)
        assertEquals(6, GroupRideConfig.MAX_DASH_MARKS)
    }
}
