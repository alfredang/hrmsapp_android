package com.tertiaryinfotech.hrportal.data

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** My Employment and Job Responsibilities (web 26 Dec 2026): `summary.employment`, `profile.managers|jobResponsibilities`. */
class EmploymentTest {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true; isLenient = true }

    @Test
    fun `decodes the details and builds the rows in the web order`() {
        val e = json.decodeFromString<DashboardSummary>(
            """{"name":"A","employment":{"id":"x","employeeId":"E0014","startDate":"8 Jun 2026","employmentType":"Full Time",
               "department":"Training","managers":["TAN SOIK CHING"],"position":"Trainer","responsibilities":["Support training","Handle PEI"]}}""",
        ).employment!!
        assertEquals(
            listOf(
                "Employee ID" to "E0014", "Start date" to "8 Jun 2026", "Employment type" to "Full Time",
                "Department" to "Training", "Manager" to "TAN SOIK CHING",
            ),
            e.rows(),
        )
        assertEquals(listOf("Support training", "Handle PEI"), e.responsibilities)
    }

    @Test
    fun `blanks show a dash and several managers are listed together`() {
        assertEquals(listOf("E1", "—", "—", "—", "—"), MyEmployment(employeeId = "E1", managers = emptyList()).rows().map { it.second })
        assertEquals("Managers" to "A, B", MyEmployment(managers = listOf("A", "B")).rows().last())
    }

    @Test
    fun `an older server shows nothing new`() {
        assertNull(json.decodeFromString<DashboardSummary>("""{"name":"A"}""").employment)
        assertNull(json.decodeFromString<DashboardSummary>("""{"name":"A","employment":null}""").employment)
        val p = json.decodeFromString<ProfileResponse>("""{"employee":{"id":"e1"}}""").employee!!
        assertNull(p.managers)
        assertNull(p.jobResponsibilities)
    }
}
