package com.tertiaryinfotech.hrportal.data

import kotlinx.serialization.Serializable

/**
 * No Pay Leave cap status as the server reports it (`getNplStatus` in the web app): the cap is a
 * flat 14 days a year with no proration (since 20 Nov 2026), and [remaining] = cap - used - pending.
 * The app always shows the server's numbers; it never computes the cap itself.
 */
@Serializable
data class NplStatus(
    @Serializable(with = FlexNumberSerializer::class) val cap: Double = 0.0,
    @Serializable(with = FlexNumberSerializer::class) val used: Double = 0.0,
    @Serializable(with = FlexNumberSerializer::class) val pending: Double = 0.0,
    @Serializable(with = FlexNumberSerializer::class) val remaining: Double = 0.0,
)

/** The `POST /api/leave` error body. Every field is optional: older errors only carry `error`. */
@Serializable
data class LeaveErrorBody(
    val error: String? = null,
    val code: String? = null,
    val alAvailable: Double? = null,
    val excessDays: Double? = null,
    val npl: NplStatus? = null,
    val suggestedLeaveTypeCode: String? = null,
    val requested: Double? = null,
)

/** Why the server refused a leave request, with what the form needs to offer a way forward. */
sealed interface LeaveRejection {
    val message: String

    /** AL beyond the balance (+ advance + Off In Lieu): the rest must be No Pay Leave. */
    data class AlExceedsBalance(
        override val message: String,
        val alAvailable: Double,
        val excessDays: Double,
        val npl: NplStatus?,
        val suggestedLeaveTypeCode: String,
    ) : LeaveRejection

    /** Interns have no paid MC: their sick leave is No Pay Leave. */
    data class InternMcNotPaid(
        override val message: String,
        val suggestedLeaveTypeCode: String,
    ) : LeaveRejection

    /** The request is more than the No Pay Leave left this year. */
    data class NplCapExceeded(
        override val message: String,
        val npl: NplStatus?,
        val requested: Double?,
    ) : LeaveRejection
}

/** Thrown by [HrmsApi.applyLeave] for the coded refusals above; anything else stays an [ApiException]. */
class LeaveRejectedException(val rejection: LeaveRejection) : Exception(rejection.message)

object LeaveErrors {
    const val AL_EXCEEDS_BALANCE = "AL_EXCEEDS_BALANCE"
    const val INTERN_MC_NOT_PAID = "INTERN_MC_NOT_PAID"
    const val NPL_CAP_EXCEEDED = "NPL_CAP_EXCEEDED"
    const val NPL_CODE = "NPL"

    /** Parses a `POST /api/leave` error body. Null when it isn't JSON or carries no known `code`. */
    fun parse(body: String?): LeaveRejection? {
        if (body.isNullOrBlank()) return null
        val e = try {
            HrmsJson.decodeFromString(LeaveErrorBody.serializer(), body)
        } catch (_: Exception) {
            return null
        }
        val suggested = e.suggestedLeaveTypeCode?.takeIf { it.isNotBlank() } ?: NPL_CODE
        return when (e.code) {
            AL_EXCEEDS_BALANCE -> LeaveRejection.AlExceedsBalance(
                message = e.error ?: "This is more annual leave than you have available. Apply for the rest as No Pay Leave.",
                alAvailable = e.alAvailable ?: 0.0,
                excessDays = e.excessDays ?: 0.0,
                npl = e.npl,
                suggestedLeaveTypeCode = suggested,
            )
            INTERN_MC_NOT_PAID -> LeaveRejection.InternMcNotPaid(
                message = e.error ?: "Interns do not have paid medical leave. Apply for sick leave as No Pay Leave.",
                suggestedLeaveTypeCode = suggested,
            )
            NPL_CAP_EXCEEDED -> LeaveRejection.NplCapExceeded(
                message = e.error ?: "This is more No Pay Leave than you have left this year.",
                npl = e.npl,
                requested = e.requested,
            )
            else -> null
        }
    }
}

/** Pure leave rules the form applies before it talks to the server (mirrors `leave-policy.ts`). */
object LeaveRules {
    val MEDICAL_CODES = setOf("MC", "SL", "MEDICAL")

    /**
     * Only for wording when the server sent no cap: No Pay Leave is a flat 14 days a year for staff
     * and interns, with no proration (web `NPL_ANNUAL_CAP_DAYS`, 20 Nov 2026). Never used to decide.
     */
    const val NPL_ANNUAL_CAP_DAYS = 14.0
    const val INTERN_SICK_REASON = "Sick leave (MC)"

    /** An intern is a user whose roles are exactly ["INTERN"]; admins also hold INTERN to switch views. */
    fun isIntern(roles: List<String>?, role: String? = null): Boolean =
        if (roles != null) roles.size == 1 && roles[0] == "INTERN" else role == "INTERN"

    /**
     * Who must clock in and out every workday (web `mustClockIn` in `attendance-policy.ts`, 20 Nov 2026):
     * interns (roles exactly ["INTERN"]) and accountants who hold none of ADMIN, HR or MANAGER.
     * Case-insensitive. Without a roles list, the primary [role] decides.
     */
    fun mustClockIn(roles: List<String>?, role: String? = null): Boolean {
        val r = (roles ?: listOfNotNull(role)).map { it.trim().uppercase() }
        if (r.size == 1 && r[0] == "INTERN") return true
        return "ACCOUNTANT" in r && r.none { it in CLOCK_EXEMPT_ROLES }
    }

    private val CLOCK_EXEMPT_ROLES = setOf("ADMIN", "HR", "MANAGER")

    /** Approver roles (web `hasAdminAccess`): the primary role (session `role`, else the first) is ADMIN, HR or MANAGER. */
    fun isApprover(roles: List<String>?, role: String? = null): Boolean =
        (role ?: roles?.firstOrNull() ?: "STAFF").trim().uppercase() in CLOCK_EXEMPT_ROLES

    /**
     * The primary role is ADMIN (the two directors): the only people who may pass or fail a probation or change
     * the CCP tick (web `session.user.role === "ADMIN"`, 16 Dec 2026). HR and managers approve leave but not this.
     */
    fun isAdmin(roles: List<String>?, role: String? = null): Boolean =
        (role ?: roles?.firstOrNull() ?: "STAFF").trim().uppercase() == "ADMIN"

    /**
     * Accountants without an approver role (web view "accountant"): finance only, no leave, MC or time off
     * (web sidebar `noAccountant`; Alfred, 22 Nov 2026).
     */
    fun isAccountant(roles: List<String>?, role: String? = null): Boolean {
        val r = (roles ?: listOfNotNull(role)).map { it.trim().uppercase() }
        return "ACCOUNTANT" in r && r.none { it in CLOCK_EXEMPT_ROLES }
    }

    fun isMedical(code: String?): Boolean = code != null && code.uppercase() in MEDICAL_CODES

    /** The reason an intern's sick leave carries once it goes in as No Pay Leave (as the web form does). */
    fun internSickReason(reason: String): String {
        val r = reason.trim()
        return when {
            r.isEmpty() || r == INTERN_SICK_REASON -> INTERN_SICK_REASON
            r.startsWith(INTERN_SICK_REASON) -> r
            else -> "$INTERN_SICK_REASON — $r"
        }
    }

    /** The id of the leave type with [code] (e.g. "NPL") among the types the app already loaded. */
    fun typeIdFor(types: List<LeaveType>, code: String): String? =
        types.firstOrNull { it.code.equals(code, ignoreCase = true) }?.id

    /** The No Pay Leave cap and remaining days from the `/api/mobile/leave` balances (proRated = cap, the server's figure). */
    fun nplFromBalances(balances: List<LeaveBalance>): NplStatus? {
        val b = balances.firstOrNull { it.code == NPL_CODE_ROW } ?: return null
        val cap = b.proRated ?: return null
        return NplStatus(cap = cap, used = b.used, pending = b.pending, remaining = b.available)
    }

    private const val NPL_CODE_ROW = "NPL"
}
