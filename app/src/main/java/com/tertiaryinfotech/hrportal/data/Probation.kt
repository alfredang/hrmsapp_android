package com.tertiaryinfotech.hrportal.data

import kotlinx.serialization.Serializable

// Probation and the Career Conversion Programme (Alfred, 16 Dec 2026; web `src/lib/probation.ts`).
// The server works everything out (phase, dates, label, detail sentence): the app only shows it.
// Every field is defaulted, so an older server that omits `probation` / `ccp` still decodes.

/** Colour of a probation pill or tag: amber while it runs, red when a decision is due or it failed, green once passed. */
enum class ProbationTone { AMBER, RED, GREEN, BLUE }

/** A small tag on a Team row: "On probation", "Probation ended" or "CCP". */
data class TeamTag(val label: String, val tone: ProbationTone)

/**
 * One person's probation, as `probationJson()` sends it. [phase]: NONE | EXEMPT | NOT_STARTED | ON_PROBATION |
 * REVIEW_DUE | PASSED | FAILED. [restricted] = leave and MC are unpaid now (the server files them as No Pay Leave).
 */
@Serializable
data class Probation(
    /** False for interns and the two directors. */
    val applies: Boolean = false,
    val phase: String = "NONE",
    val restricted: Boolean = false,
    /** "YYYY-MM-DD"; [end] is the last day of probation. */
    val start: String? = null,
    val end: String? = null,
    val daysLeft: Int = 0,
    /** "On probation", "Probation passed", "Probation ended: decision due". */
    val label: String = "",
    /** One ready-made sentence. */
    val detail: String = "",
    val decidedAt: String? = null,
    val decidedBy: String? = null,
    /** A decision is open (on probation, or ended with no decision). Only an admin may make it. */
    val canDecide: Boolean = false,
) {
    private val key: String get() = phase.uppercase()

    /** Shown as a section: probation applies and there is a period on file. */
    val shown: Boolean get() = applies && key != "NONE" && key != "EXEMPT"

    /** Pill colour; null when nothing is [shown]. */
    val tone: ProbationTone?
        get() = if (!shown) null else when (key) {
            "REVIEW_DUE", "FAILED" -> ProbationTone.RED
            "PASSED" -> ProbationTone.GREEN
            else -> ProbationTone.AMBER
        }

    /** The pill text: the server's label, else a plain one for the phase. */
    val pillLabel: String
        get() = label.ifBlank {
            when (key) {
                "NOT_STARTED" -> "Probation not started"
                "ON_PROBATION" -> "On probation"
                "REVIEW_DUE" -> "Probation ended: decision due"
                "PASSED" -> "Probation passed"
                "FAILED" -> "Probation failed"
                else -> "No probation"
            }
        }

    /** Team row tag: "On probation" (running or not started), "Probation ended" (decision due), else none. */
    val teamTag: TeamTag?
        get() = if (!applies) null else when (key) {
            "ON_PROBATION", "NOT_STARTED" -> TeamTag("On probation", ProbationTone.AMBER)
            "REVIEW_DUE" -> TeamTag("Probation ended", ProbationTone.RED)
            else -> null
        }
}

/** The Career Conversion Programme tick, as `ccpJson()` sends it. [phase]: NONE | NOT_STARTED | ACTIVE | OVER. */
@Serializable
data class Ccp(
    val ccp: Boolean = false,
    val phase: String = "NONE",
    val start: String? = null,
    val end: String? = null,
    /** "CCP", "CCP (over)". */
    val label: String = "",
    val detail: String = "",
) {
    private val key: String get() = phase.uppercase()

    val pillLabel: String get() = label.ifBlank { "CCP" }

    /** Grey once the period is over, blue while it runs or before it starts. */
    val over: Boolean get() = key == "OVER"

    /** Team row tag: "CCP" while the programme runs or before it starts. */
    val teamTag: TeamTag?
        get() = if (ccp && (key == "ACTIVE" || key == "NOT_STARTED")) TeamTag("CCP", ProbationTone.BLUE) else null
}

/** The tags of a Team row, probation first. Empty for interns, non-admins and an older server. */
fun teamTags(probation: Probation?, ccp: Ccp?): List<TeamTag> = listOfNotNull(probation?.teamTag, ccp?.teamTag)

/**
 * `GET / POST / PATCH /api/employees/{id}/probation`: the person themselves or an admin for GET; admins only
 * (role ADMIN) for POST `{action: pass|fail}` and PATCH `{ccp}`. Fail sets [status] to TERMINATED.
 */
@Serializable
data class ProbationResponse(
    val employeeId: String = "",
    val name: String = "",
    val status: String = "",
    val startDate: String? = null,
    val probation: Probation? = null,
    val ccp: Ccp? = null,
) {
    /** Hidden for interns and directors not on CCP, and when the server sent neither object. */
    val showsCard: Boolean get() = probation?.applies == true || ccp?.ccp == true
}

/** `POST /api/employees/{id}/probation`. No default: defaults are not encoded. */
@Serializable
data class ProbationDecisionBody(val action: String)

/** `PATCH /api/employees/{id}/probation`. No default: defaults are not encoded. */
@Serializable
data class CcpBody(val ccp: Boolean)

/**
 * What `POST /api/leave` says about a request it accepted. [convertedToNpl]: filed as No Pay Leave (an intern's
 * MC, or anyone on probation); [onProbation] with [notice] when probation is the reason.
 */
@Serializable
data class ApplyLeaveResult(
    val convertedToNpl: Boolean = false,
    val onProbation: Boolean = false,
    val notice: String? = null,
) {
    /** The line to show after submitting, or null for an ordinary request. */
    val message: String?
        get() = notice?.takeIf { it.isNotBlank() } ?: if (onProbation) ProbationText.FILED else null

    companion object {
        /** Lenient: a body that is not the expected JSON (or is empty) is an ordinary accepted request. */
        fun parse(body: String?): ApplyLeaveResult =
            if (body.isNullOrBlank()) ApplyLeaveResult()
            else try {
                HrmsJson.decodeFromString(serializer(), body)
            } catch (_: Exception) {
                ApplyLeaveResult()
            }
    }
}

object ProbationText {
    /** Apply leave, before submitting (the person's `probation.restricted` is true). */
    const val BEFORE_SUBMIT =
        "You are on probation, so there is no paid leave or paid MC yet. This request will be filed as No Pay Leave."

    /** After submitting, when the server sent `onProbation` without its own `notice`. */
    const val FILED =
        "You are on probation, so there is no paid leave or paid MC yet. This request is filed as No Pay Leave."

    /** The confirmation before failing a probation. */
    fun failWarning(name: String): String =
        "This fails the probation of ${name.ifBlank { "this person" }} and terminates the account. " +
            "They can no longer sign in to the web portal or the apps."
}
