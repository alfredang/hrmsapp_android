package com.tertiaryinfotech.hrportal.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Probation and CCP (web 16 Dec 2026): lenient parsing with and without the new fields, pill and tag rules. */
class ProbationTest {
    private val onProbation = """{"applies":true,"phase":"ON_PROBATION","restricted":true,"start":"2026-10-07","end":"2027-01-06",
        "daysLeft":22,"label":"On probation","detail":"On probation 7 Oct 2026 to 6 Jan 2027 (22 days left).",
        "decidedAt":null,"decidedBy":null,"canDecide":true}"""
    private val ccpActive = """{"ccp":true,"phase":"ACTIVE","start":"2026-10-07","end":"2027-10-06","label":"CCP",
        "detail":"Career Conversion Programme: 7 Oct 2026 to 6 Oct 2027."}"""
    private val noCcp = """{"ccp":false,"phase":"NONE","start":null,"end":null,"label":"Not on CCP","detail":"Not on the Career Conversion Programme."}"""

    private fun probation(phase: String, applies: Boolean = true, label: String = "") =
        Probation(applies = applies, phase = phase, label = label)

    // MARK: - Parsing

    @Test fun profileDecodesProbationAndCcp() {
        val p = HrmsJson.decodeFromString<ProfileResponse>(
            """{"employee":{"id":"e1","name":"Sarah Lim","probation":$onProbation,"ccp":$ccpActive}}""",
        ).employee!!
        val pr = p.probation!!
        assertTrue(pr.applies)
        assertTrue(pr.restricted)
        assertTrue(pr.canDecide)
        assertEquals("ON_PROBATION", pr.phase)
        assertEquals("2026-10-07", pr.start)
        assertEquals("2027-01-06", pr.end)
        assertEquals(22, pr.daysLeft)
        assertEquals("On probation", pr.pillLabel)
        assertNull(pr.decidedBy)
        assertTrue(p.ccp!!.ccp)
        assertEquals("2027-10-06", p.ccp!!.end)
    }

    @Test fun profileFromAnOlderServerHasNoProbation() {
        val p = HrmsJson.decodeFromString<ProfileResponse>("""{"employee":{"id":"e1","name":"Sarah Lim","status":"ACTIVE"}}""").employee!!
        assertNull(p.probation)
        assertNull(p.ccp)
    }

    @Test fun halfSentObjectsStillDecode() {
        // Unknown keys, nulls for defaulted fields and missing fields never fail the whole response.
        val p = HrmsJson.decodeFromString<ProfileResponse>(
            """{"employee":{"id":"e1","probation":{"applies":true,"phase":"PASSED","daysLeft":null,"label":null,"extra":1},"ccp":{}}}""",
        ).employee!!
        assertEquals("PASSED", p.probation!!.phase)
        assertEquals(0, p.probation!!.daysLeft)
        assertEquals("Probation passed", p.probation!!.pillLabel)
        assertFalse(p.ccp!!.ccp)
        assertNull(p.ccp!!.teamTag)
    }

    @Test fun employeesDecodeWithAndWithoutTheFields() {
        val r = HrmsJson.decodeFromString<EmployeesResponse>(
            """{"isAdmin":true,"employees":[
              {"id":"e2","name":"Daniel Tan","intern":false,"probation":$onProbation,"ccp":$ccpActive},
              {"id":"e5","name":"Amanda Halim","intern":true,"probation":{"applies":false,"phase":"NONE"},"ccp":$noCcp},
              {"id":"e7","name":"Staff On Old Server","intern":false},
              {"id":"e8","name":"Seen By A Non Admin","probation":null,"ccp":null}]}""",
        ).employees
        assertEquals(listOf("On probation", "CCP"), r[0].tags.map { it.label })
        assertEquals(listOf(ProbationTone.AMBER, ProbationTone.BLUE), r[0].tags.map { it.tone })
        assertTrue(r[1].tags.isEmpty())
        assertNull(r[2].probation)
        assertTrue(r[2].tags.isEmpty())
        assertTrue(r[3].tags.isEmpty())
    }

    @Test fun personEndpointDecodesAndDecidesWhetherTheCardShows() {
        val staff = HrmsJson.decodeFromString<ProbationResponse>(
            """{"employeeId":"e2","name":"Daniel Tan","status":"ACTIVE","startDate":"2026-10-07T00:00:00.000Z","probation":$onProbation,"ccp":$noCcp}""",
        )
        assertEquals("Daniel Tan", staff.name)
        assertTrue(staff.showsCard)
        assertTrue(staff.probation!!.canDecide)

        val failed = HrmsJson.decodeFromString<ProbationResponse>(
            """{"employeeId":"e2","name":"Daniel Tan","status":"TERMINATED","startDate":null,
               "probation":{"applies":true,"phase":"FAILED","restricted":false,"start":"2026-10-07","end":"2027-01-06","daysLeft":0,
               "label":"Probation failed","detail":"x","decidedAt":"2026-12-16T02:00:00.000Z","decidedBy":"Alfred Ang","canDecide":false},"ccp":$noCcp}""",
        )
        assertEquals("TERMINATED", failed.status)
        assertFalse(failed.probation!!.canDecide)
        assertEquals("Alfred Ang", failed.probation!!.decidedBy)
        assertEquals(ProbationTone.RED, failed.probation!!.tone)

        // Interns and directors not on CCP: no card. An intern ticked as CCP still shows it.
        val intern = """{"applies":false,"phase":"NONE","restricted":false,"label":"No probation","detail":"Interns have no probation period."}"""
        assertFalse(HrmsJson.decodeFromString<ProbationResponse>("""{"employeeId":"e5","probation":$intern,"ccp":$noCcp}""").showsCard)
        assertTrue(HrmsJson.decodeFromString<ProbationResponse>("""{"employeeId":"e5","probation":$intern,"ccp":$ccpActive}""").showsCard)
        // A server that answers without the objects: no card.
        assertFalse(HrmsJson.decodeFromString<ProbationResponse>("""{"employeeId":"e5"}""").showsCard)
        assertFalse(HrmsJson.decodeFromString<ProbationResponse>("{}").showsCard)
    }

    @Test fun requestBodiesAlwaysCarryTheirField() {
        // Defaults are not encoded, so these fields have none (a body of {} would be refused).
        assertEquals("""{"action":"fail"}""", HrmsJson.encodeToString(ProbationDecisionBody.serializer(), ProbationDecisionBody("fail")))
        assertEquals("""{"ccp":false}""", HrmsJson.encodeToString(CcpBody.serializer(), CcpBody(false)))
    }

    // MARK: - Pill

    @Test fun pillColourFollowsThePhase() {
        assertEquals(ProbationTone.AMBER, probation("ON_PROBATION").tone)
        assertEquals(ProbationTone.AMBER, probation("NOT_STARTED").tone)
        assertEquals(ProbationTone.RED, probation("REVIEW_DUE").tone)
        assertEquals(ProbationTone.RED, probation("FAILED").tone)
        assertEquals(ProbationTone.GREEN, probation("PASSED").tone)
        assertEquals(ProbationTone.AMBER, probation("on_probation").tone)
    }

    @Test fun nothingIsShownWithoutAProbationPeriod() {
        for (p in listOf(probation("NONE"), probation("EXEMPT"), probation("ON_PROBATION", applies = false), Probation())) {
            assertFalse(p.shown)
            assertNull(p.tone)
            assertNull(p.teamTag)
        }
        assertTrue(probation("PASSED").shown)
    }

    @Test fun pillUsesTheServerLabelElseAPlainOne() {
        assertEquals("Probation ended: decision due", probation("REVIEW_DUE", label = "Probation ended: decision due").pillLabel)
        assertEquals("Probation ended: decision due", probation("REVIEW_DUE").pillLabel)
        assertEquals("Probation not started", probation("NOT_STARTED").pillLabel)
        assertEquals("Probation failed", probation("FAILED").pillLabel)
    }

    // MARK: - Team tags

    @Test fun teamTagsFollowThePhases() {
        assertEquals(TeamTag("On probation", ProbationTone.AMBER), probation("ON_PROBATION").teamTag)
        assertEquals(TeamTag("On probation", ProbationTone.AMBER), probation("NOT_STARTED").teamTag)
        assertEquals(TeamTag("Probation ended", ProbationTone.RED), probation("REVIEW_DUE").teamTag)
        assertNull(probation("PASSED").teamTag)
        assertNull(probation("FAILED").teamTag)

        assertEquals(TeamTag("CCP", ProbationTone.BLUE), Ccp(ccp = true, phase = "ACTIVE").teamTag)
        assertEquals(TeamTag("CCP", ProbationTone.BLUE), Ccp(ccp = true, phase = "NOT_STARTED").teamTag)
        assertNull(Ccp(ccp = true, phase = "OVER").teamTag)
        assertNull(Ccp(ccp = false, phase = "ACTIVE").teamTag)
        assertTrue(Ccp(ccp = true, phase = "OVER").over)
        assertEquals("CCP (over)", Ccp(ccp = true, phase = "OVER", label = "CCP (over)").pillLabel)

        assertEquals(
            listOf("Probation ended", "CCP"),
            teamTags(probation("REVIEW_DUE"), Ccp(ccp = true, phase = "ACTIVE")).map { it.label },
        )
        assertTrue(teamTags(null, null).isEmpty())
    }

    // MARK: - Apply leave

    @Test fun applyLeaveReadsTheProbationNotice() {
        val r = ApplyLeaveResult.parse(
            """{"id":"lr1","status":"PENDING","days":"1.0","convertedToNpl":true,"onProbation":true,
               "notice":"You are on probation, so there is no paid leave or paid MC yet. This request is filed as No Pay Leave."}""",
        )
        assertTrue(r.convertedToNpl)
        assertTrue(r.onProbation)
        assertEquals("You are on probation, so there is no paid leave or paid MC yet. This request is filed as No Pay Leave.", r.message)
        // The flag without the sentence still tells the person.
        assertEquals(ProbationText.FILED, ApplyLeaveResult.parse("""{"onProbation":true,"convertedToNpl":true}""").message)
    }

    @Test fun anOrdinaryOrUnreadableLeaveAnswerHasNoNotice() {
        // An older server, or a request that was not converted.
        assertNull(ApplyLeaveResult.parse("""{"id":"lr1","status":"PENDING","employee":{"name":"x"}}""").message)
        // An intern's MC filed as No Pay Leave: converted, but not because of probation.
        val intern = ApplyLeaveResult.parse("""{"id":"lr1","convertedToNpl":true}""")
        assertTrue(intern.convertedToNpl)
        assertFalse(intern.onProbation)
        assertNull(intern.message)
        for (body in listOf(null, "", "   ", "OK", "[]", "<html>", """{"onProbation":"maybe"}""")) {
            assertEquals(ApplyLeaveResult(), ApplyLeaveResult.parse(body))
        }
    }

    // MARK: - Who may decide

    @Test fun onlyThePrimaryRoleAdminDecides() {
        assertTrue(LeaveRules.isAdmin(listOf("ADMIN", "HR", "TRAINER_ADMIN"), "ADMIN"))
        assertTrue(LeaveRules.isAdmin(listOf("ADMIN")))
        assertFalse(LeaveRules.isAdmin(listOf("HR"), "HR"))
        assertFalse(LeaveRules.isAdmin(listOf("MANAGER", "STAFF"), "MANAGER"))
        assertFalse(LeaveRules.isAdmin(listOf("STAFF"), "STAFF"))
        assertFalse(LeaveRules.isAdmin(null, null))
    }

    @Test fun failWarningSaysTheAccountIsTerminated() {
        val w = ProbationText.failWarning("Daniel Tan")
        assertTrue(w.contains("Daniel Tan"))
        assertTrue(w.contains("terminates the account"))
        assertTrue(w.contains("no longer sign in"))
        assertTrue(ProbationText.failWarning("").contains("this person"))
    }
}
