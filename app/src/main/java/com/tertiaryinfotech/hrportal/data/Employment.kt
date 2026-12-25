package com.tertiaryinfotech.hrportal.data

import kotlinx.serialization.Serializable

/**
 * The signed-in person's own employment details and job responsibilities (`summary.employment`, web 26 Dec 2026,
 * `src/lib/my-employment.ts`; iOS `MyEmployment`). The server sends ready-made text ("8 Jun 2026", "Full Time").
 */
@Serializable
data class MyEmployment(
    val employeeId: String = "",
    val startDate: String? = null,
    val employmentType: String? = null,
    val department: String? = null,
    val managers: List<String>? = null,
    val position: String? = null,
    val responsibilities: List<String>? = null,
) {
    /** The rows of the My Employment card, in the web card's order. */
    fun rows(): List<Pair<String, String>> = listOf(
        "Employee ID" to text(employeeId),
        "Start date" to text(startDate),
        "Employment type" to text(employmentType),
        "Department" to text(department),
        managerLabel(managers) to text(managers?.joinToString(", ")),
    )

    companion object {
        fun managerLabel(managers: List<String>?): String = if ((managers?.size ?: 0) > 1) "Managers" else "Manager"
        private fun text(s: String?): String = s?.takeIf { it.isNotBlank() } ?: "\u2014"
    }
}
