package com.tertiaryinfotech.hrportal.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Team → person records (web 25 Nov 2026): Leave / MC / No Pay Leave balance tiles; clock-in only for interns. */
class RecordsBalanceTest {
    private fun decode(json: String): EmployeeRecords = HrmsJson.decodeFromString(json)

    private val base = """
        "employee": {"id":"e1","employeeCode":"E0005","name":"Jyoti"},
        "attendance": {"days": [], "totalHours": 0, "daysWorked": 0},
        "leave": [
          {"id":"l1","leaveType":"Annual Leave","leaveCode":"AL","startDate":"2026-11-16T00:00:00Z","endDate":"2026-11-17T00:00:00Z","days":2,"dayType":"FULL_DAY","status":"APPROVED"},
          {"id":"l2","leaveType":"No Pay Leave","leaveCode":"NPL","startDate":"2026-10-01T00:00:00Z","endDate":"2026-10-01T00:00:00Z","days":1,"dayType":"FULL_DAY","status":"APPROVED"}
        ]
    """

    @Test fun decodesBalancesAndTileText() {
        val r = decode("""{$base, "intern": false, "mustClockIn": false, "balances": [
          {"code":"AL","name":"Annual Leave","taken":5,"pending":0,"available":7,"allowance":12},
          {"code":"MC","name":"MC","taken":1.5,"pending":0,"available":12.5,"allowance":14},
          {"code":"NPL","name":"No Pay Leave","taken":1,"pending":0,"available":13,"allowance":14}
        ]}""")
        val b = r.balances!!
        assertEquals("5 taken", b[0].takenText)
        assertEquals("7/12 balance", b[0].balanceText)
        assertEquals("12.5/14 balance", b[1].balanceText)
        assertTrue(b[1].isMedical)
        assertTrue(b[2].isNoPay)
        assertEquals(listOf("l2"), r.noPayLeave.map { it.id })
    }

    @Test fun decodesPaybacksAndClaims() {
        val r = decode("""{$base, "paybacks": [
          {"id":"pb1","nplDate":"2026-11-11T00:00:00.000Z","workDate":"2026-11-22T00:00:00.000Z","days":1,"note":null,"status":"PENDING","approver":null,"approvedAt":null,"rejectionReason":null,"createdAt":"2026-11-23T01:00:00.000Z"}
        ], "claims": [
          {"id":"c1","description":"Grab to client","amount":28.4,"currency":"SGD","category":"Travel","categoryCode":"TRV","expenseDate":"2026-11-20T00:00:00.000Z","status":"APPROVED","receiptUrl":null,"driveWebViewLink":null,"approver":"Alfred Ang","approvedAt":null,"rejectionReason":null,"createdAt":null}
        ]}""")
        assertEquals("PENDING", r.paybacks!!.single().status)
        assertEquals(28.4, r.claims!!.single().amount, 0.001)
        assertNull(decode("{$base}").claims)
    }

    @Test fun clockHistoryOnlyForPeopleWhoClockIn() {
        assertFalse(decode("""{$base, "intern": false, "mustClockIn": false}""").showsClock)
        assertTrue(decode("""{$base, "intern": true, "mustClockIn": true}""").showsClock)
        val old = decode("{$base}")
        assertNull(old.balances)
        assertTrue(old.showsClock)
    }

    // MARK: - "Month for pay" (GET /api/mobile/employees/{id}/pay-month, web 26 Nov 2026)

    private fun payMonth(json: String): PayMonthSummary = HrmsJson.decodeFromString(json)

    @Test fun payMonthDecodesAStaffMonthIntoFourTiles() {
        val p = payMonth("""{"month":"2026-09","intern":false,"annualLeaveDays":2,"noPayLeaveDays":1.5,"mcDays":1,
            "mcPaid":true,"mcLabel":"Paid MC","paybackDays":0.5}""")
        assertEquals("2026-09", p.month)
        assertEquals(
            listOf(
                listOf("Annual Leave", "2 days", "Taken this month (paid)"),
                listOf("No Pay Leave", "1.5 days", "Taken this month (deducted)"),
                listOf("Paid MC", "1 day", "Taken this month (paid)"),
                listOf("Payback", "0.5 days", "Off days worked this month, added back"),
            ),
            p.tiles.map { listOf(it.label, it.value, it.hint) },
        )
        assertEquals(listOf(0xF59E0BL, 0x64748BL, 0xEC4899L, 0x10B981L), p.tiles.map { it.color })
    }

    /** Balance today under each leave card and how it is worked out (web 5d96bbc). Mirrors iOS testPayMonthShowsBalancesAndHowTheyAreWorkedOut. */
    @Test fun payMonthShowsBalancesAndHowTheyAreWorkedOut() {
        val intern = payMonth("""{"month":"2026-11","intern":true,"annualLeaveDays":1,"noPayLeaveDays":0,"mcDays":0,"mcPaid":false,
            "mcLabel":"No Pay MC","paybackDays":0,"balances":{"annualLeave":2,"annualLeaveWorking":{"yearly":7,"months":8,
            "internship":true,"earned":4,"carriedOver":0,"used":2},"noPayLeave":11,"noPayLeaveCap":14,"mc":null,"offInLieu":null}}""")
        assertEquals("2 days", intern.tiles[0].balance)
        assertEquals("7 × 8 mo of internship ÷ 12 = 4 days earned − 2 days used", intern.tiles[0].working)
        assertEquals(listOf("11 days", "14 a year, not prorated"), listOf(intern.tiles[1].balance, intern.tiles[1].working))
        assertEquals(listOf("11 days", "Interns have no paid MC: it comes out of No Pay Leave"), listOf(intern.tiles[2].balance, intern.tiles[2].working))
        assertEquals(null, intern.tiles[3].balance)
        val staff = payMonth("""{"month":"2026-11","intern":false,"annualLeaveDays":0,"noPayLeaveDays":0,"mcDays":0,"mcPaid":true,
            "mcLabel":"Paid MC","paybackDays":0,"balances":{"annualLeave":5.5,"annualLeaveWorking":{"yearly":12,"months":10,
            "internship":false,"earned":10,"carriedOver":2,"used":6.5},"noPayLeave":14,"noPayLeaveCap":14,"mc":9,"offInLieu":1}}""")
        assertEquals("12 × 10 mo ÷ 12 = 10 days earned + 2 days carried − 6.5 days used · plus 1 day Off In Lieu", staff.tiles[0].working)
        assertEquals(listOf("9 days", "Prorated by months served"), listOf(staff.tiles[2].balance, staff.tiles[2].working))
        assertEquals(null, payMonth("""{"month":"2026-11","paybackDays":0}""").tiles[0].balance)
    }

    /** Time Off and Clock In/Out cards (Alfred, 2 Dec 2026; web b1b4225). Mirrors iOS testPayMonthShowsTimeOffAndClockDays. */
    @Test fun payMonthShowsTimeOffAndClockDays() {
        val intern = payMonth("""{"month":"2026-11","intern":true,"annualLeaveDays":0,"noPayLeaveDays":0,"mcDays":0,
            "mcPaid":false,"mcLabel":"No Pay MC","paybackDays":0,"timeOffDays":1,"timeOffHours":2.5,"clockDays":20,"mustClockIn":true}""")
        assertEquals(
            listOf(listOf("Time Off", "1 day", "2.5 h approved"), listOf("Clock In/Out", "20 days", "Days clocked in")),
            intern.tiles.takeLast(2).map { listOf(it.label, it.value, it.hint) },
        )
        val staff = payMonth("""{"month":"2026-11","intern":false,"annualLeaveDays":0,"noPayLeaveDays":0,"mcDays":0,
            "mcPaid":true,"mcLabel":"Paid MC","paybackDays":0,"timeOffDays":0,"timeOffHours":0,"clockDays":0,"mustClockIn":false}""")
        assertEquals("Not required to clock in", staff.tiles.last().hint)
        assertEquals(4, payMonth("""{"month":"2026-11","paybackDays":0}""").tiles.size)
    }

    @Test fun payMonthInternMcIsNoPayAndDeducted() {
        val p = payMonth("""{"month":"2026-11","intern":true,"annualLeaveDays":0,"noPayLeaveDays":0,"mcDays":2,
            "mcPaid":false,"mcLabel":"No Pay MC","paybackDays":0,"extra":"ignored"}""")
        assertTrue(p.intern)
        assertEquals(Triple("No Pay MC", "2 days", "Taken this month (deducted)"), p.tiles[2].let { Triple(it.label, it.value, it.hint) })
        assertEquals("0 days", p.tiles[0].value)
    }

    @Test fun payMonthDaysUpToTwoDecimalsWithoutTrailingZeros() {
        assertEquals("0 days", PayMonthSummary.days(0.0))
        assertEquals("1 day", PayMonthSummary.days(1.0))
        assertEquals("2 days", PayMonthSummary.days(2.0))
        assertEquals("10 days", PayMonthSummary.days(10.0))
        assertEquals("2.5 days", PayMonthSummary.days(2.5))
        assertEquals("0.25 days", PayMonthSummary.days(0.25))
        assertEquals("1.33 days", PayMonthSummary.days(4.0 / 3))
        assertEquals("1 day", PayMonthSummary.days(0.999))
    }
}
