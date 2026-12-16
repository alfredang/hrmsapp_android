package com.tertiaryinfotech.hrportal.data

import kotlinx.serialization.Serializable
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.HTTP
import retrofit2.http.Multipart
import retrofit2.http.PATCH
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Url

// MARK: - Request bodies (kotlinx.serialization converter handles these directly)

@Serializable
data class TimesheetEntryBody(val date: String, val hours: Double)

@Serializable
data class SubmitTimesheetBody(val weekStart: String, val entries: List<TimesheetEntryBody>)

@Serializable
data class ApplyLeaveBody(
    val leaveTypeId: String, val startDate: String, val endDate: String,
    val dayType: String, val halfDayPosition: String? = null, val reason: String,
    val documentUrl: String? = null, val documentFileName: String? = null,
    val otDaysUsed: Double? = null,
    /** Annual leave only: borrow from the rest of the year's entitlement. Off, days beyond the
     *  earned balance count as deficit. The server works out the day count itself. */
    val useAdvance: Boolean = false,
)

@Serializable
data class UpdateProfileBody(val personalInfo: Map<String, String>)

@Serializable
data class ChangePasswordBody(val currentPassword: String, val newPassword: String)

/** POST/DELETE /api/mobile/push-token — this device's FCM registration token. */
@Serializable
data class PushTokenBody(
    val token: String,
    // No default value: kotlinx.serialization leaves defaults out of the JSON, and the server
    // rejects a body without `platform` (400), so no Android phone was ever registered.
    val platform: String,
)

/** Optional rejection reason for leave/expense reject (matches the web routes' `{reason}` body). */
@Serializable
data class RejectReasonBody(val reason: String? = null)

/** `POST /api/attendance/corrections/{id}` — action is approve, reject or cancel. */
@Serializable
data class CorrectionActionBody(val action: String, val comment: String? = null)

/** `POST /api/timesheet/admin` — action is APPROVE or REJECT. */
@Serializable
data class OilActionBody(val entryId: String, val action: String, val comment: String? = null)

/** `POST /api/time-off/{id}/approve`. */
@Serializable
data class TimeOffApproveBody(val approvalComment: String? = null)

/** `reasonDetail` is required by the server when [reason] is OTHERS (400 otherwise). */
@Serializable
data class CreateTimeOffBody(
    val date: String, val startTime: String, val endTime: String,
    val reason: String, val reasonDetail: String? = null,
)

@Serializable
data class CreateCalendarEventBody(
    val title: String, val description: String? = null, val startDate: String, val endDate: String,
    val allDay: Boolean = false, val type: String,
)

/**
 * Retrofit definition of the HRMS backend's mobile JSON API (`/api/mobile/...`) plus the handful
 * of pre-existing endpoints the app also reads/writes. Every method returns `Response<T>` (rather
 * than a bare suspend `T`) so `HrmsApi`'s wrapper can inspect the status code and parse the
 * server's `{"error": "..."}` body on failure — identical semantics to the raw-OkHttp version
 * this replaces.
 */
interface HrmsApiService {

    /** `view` (staff | intern | accountant): an approver previewing that role's Home (View As). */
    @GET("api/mobile/summary")
    suspend fun summary(@Query("view") view: String? = null): Response<DashboardSummary>

    // MARK: - Approvals (admin only — MANAGER/HR/ADMIN, enforced server-side with 403)
    @GET("api/mobile/approvals")
    suspend fun approvals(): Response<ApprovalsResponse>

    @POST("api/leave/{id}/approve")
    suspend fun approveLeave(@Path("id") id: String): Response<ResponseBody>

    @POST("api/leave/{id}/reject")
    suspend fun rejectLeave(@Path("id") id: String, @Body body: RejectReasonBody): Response<ResponseBody>

    @POST("api/expenses/{id}/approve")
    suspend fun approveExpense(@Path("id") id: String): Response<ResponseBody>

    @POST("api/expenses/{id}/reject")
    suspend fun rejectExpense(@Path("id") id: String, @Body body: RejectReasonBody): Response<ResponseBody>

    @GET("api/mobile/leave")
    suspend fun leave(): Response<LeaveResponse>

    /** Existing (non-mobile-namespaced) route the web's own leave-request form calls to compute
     *  its working-days preview — same one ported here for the Apply-for-Leave screen. */
    @GET("api/public-holidays")
    suspend fun publicHolidays(@Query("year") year: Int): Response<PublicHolidaysResponse>

    @GET("api/mobile/employees")
    suspend fun employees(): Response<EmployeesResponse>

    /** Approver-or-self — one person's clock-ins, MC and leave (403 otherwise). */
    @GET("api/mobile/employees/{id}/records")
    suspend fun employeeRecords(@Path("id") id: String): Response<EmployeeRecords>

    /** Approver-or-self — the month's Annual Leave, No Pay Leave, MC and Payback days for pay (web 26 Nov 2026). */
    @GET("api/mobile/employees/{id}/pay-month")
    suspend fun payMonth(@Path("id") id: String, @Query("month") month: String): Response<PayMonthSummary>

    /** Probation and CCP for one person (web 16 Dec 2026): the person themselves or an admin; 404 on an older server. */
    @GET("api/employees/{id}/probation")
    suspend fun probation(@Path("id") id: String): Response<ProbationResponse>

    /** Admins (role ADMIN) only: pass or fail the probation. Fail terminates the account. */
    @POST("api/employees/{id}/probation")
    suspend fun decideProbation(@Path("id") id: String, @Body body: ProbationDecisionBody): Response<ProbationResponse>

    /** Admins only: tick or untick the Career Conversion Programme. */
    @PATCH("api/employees/{id}/probation")
    suspend fun setCcp(@Path("id") id: String, @Body body: CcpBody): Response<ProbationResponse>

    @GET("api/mobile/expenses")
    suspend fun expenses(): Response<ExpensesResponse>

    @GET("api/mobile/payslips")
    suspend fun payslips(): Response<PayslipsResponse>

    /** Past CPF EZPay statements, latest first. Admins and accountants only (403 otherwise; 502 if Drive is down). */
    @GET("api/mobile/cpf-submissions")
    suspend fun cpfSubmissions(): Response<CpfSubmissionsResponse>

    @GET("api/mobile/calendar")
    suspend fun calendar(): Response<CalendarResponse>

    /** Company-wide approved leave for the team calendar grid (iOS `HRMSAPI.teamCalendar`).
     *  Only APPROVED leave is returned, and colleagues' leave types are masked server-side. */
    @GET("api/mobile/team-calendar")
    suspend fun teamCalendar(@Query("year") year: Int): Response<TeamCalendarResponse>

    /** Existing (non-mobile-namespaced) route the web's own `/calendar/new` page calls — same
     *  NextAuth session-cookie auth this app already rides for every other call, so no new
     *  mobile-scoped endpoint was needed. */
    @POST("api/calendar")
    suspend fun createCalendarEvent(@Body body: CreateCalendarEventBody): Response<ResponseBody>

    @GET("api/mobile/profile")
    suspend fun profile(): Response<ProfileResponse>

    @GET("api/mobile/attendance")
    suspend fun attendance(): Response<AttendanceResponse>

    @GET("api/mobile/attendance/history")
    suspend fun attendanceHistory(
        @Query("month") month: String,
        @Query("employeeId") employeeId: String?,
    ): Response<AttendanceHistory>

    /** Admin only — the server returns 403 for everyone else. */
    @GET("api/mobile/attendance/summary")
    suspend fun attendanceSummary(@Query("month") month: String): Response<AttendanceSummary>

    /** Admin only — monthly leave + MC summary of all staff and interns (403 for everyone else). */

    @GET("api/mobile/leave-summary")
    suspend fun leaveSummary(@Query("month") month: String): Response<LeaveSummary>

    @POST("api/mobile/attendance/clock-in")
    suspend fun clockIn(): Response<ClockPunchResult>

    @POST("api/mobile/attendance/clock-out")
    suspend fun clockOut(): Response<ClockPunchResult>

    @GET("api/notifications")
    suspend fun notifications(): Response<List<AppNotification>>

    @POST("api/notifications/{id}/read")
    suspend fun markNotificationRead(@Path("id") id: String): Response<ResponseBody>

    /** Bare JSON array — no envelope object (unlike the /api/mobile/... endpoints). */
    @GET("api/time-off")
    suspend fun timeOff(): Response<List<TimeOffRequest>>

    @POST("api/time-off")
    suspend fun createTimeOff(@Body body: CreateTimeOffBody): Response<ResponseBody>

    @POST("api/time-off/{id}/cancel")
    suspend fun cancelTimeOff(@Path("id") id: String): Response<ResponseBody>

    /** Admins: everyone's requests with scope=all (optionally status=PENDING); others: their own. */
    @GET("api/attendance/corrections")
    suspend fun corrections(
        @Query("scope") scope: String?,
        @Query("status") status: String?,
    ): Response<List<AttendanceCorrection>>

    @POST("api/attendance/corrections/{id}")
    suspend fun correctionAction(@Path("id") id: String, @Body body: CorrectionActionBody): Response<ResponseBody>

    /** Admin only — weekend / PH entries of the last 30 days for Off In Lieu approval. */
    @GET("api/timesheet/admin")
    suspend fun oilEntries(): Response<List<OilEntry>>

    @POST("api/timesheet/admin")
    suspend fun oilAction(@Body body: OilActionBody): Response<ResponseBody>

    /** MANAGER / HR / ADMIN — approve or reject someone's hourly time off. */
    /** MANAGER / HR / ADMIN — No Pay Leave payback (web 20 Nov 2026). */
    @POST("api/leave/payback/{id}/approve")
    suspend fun approvePayback(@Path("id") id: String, @Body body: TimeOffApproveBody): Response<ResponseBody>

    @POST("api/leave/payback/{id}/reject")
    suspend fun rejectPayback(@Path("id") id: String, @Body body: RejectReasonBody): Response<ResponseBody>

    @POST("api/time-off/{id}/approve")
    suspend fun approveTimeOff(@Path("id") id: String, @Body body: TimeOffApproveBody): Response<ResponseBody>

    @POST("api/time-off/{id}/reject")
    suspend fun rejectTimeOff(@Path("id") id: String, @Body body: RejectReasonBody): Response<ResponseBody>

    @GET("api/timesheet")
    suspend fun timesheet(@Query("weekStart") weekStart: String?): Response<TimesheetResponse>

    @POST("api/timesheet")
    suspend fun submitTimesheet(@Body body: SubmitTimesheetBody): Response<ResponseBody>

    @POST("api/leave")
    suspend fun applyLeave(@Body body: ApplyLeaveBody): Response<ResponseBody>

    @Multipart
    @POST("api/mobile/claims")
    suspend fun submitClaim(
        @Part("claimType") claimType: RequestBody,
        @Part("categoryId") categoryId: RequestBody?,
        @Part("description") description: RequestBody,
        @Part("amount") amount: RequestBody,
        @Part("expenseDate") expenseDate: RequestBody,
        @Part receipt: MultipartBody.Part,
    ): Response<ResponseBody>

    @POST("api/expenses/{id}/acknowledge")
    suspend fun acknowledgeExpense(@Path("id") id: String): Response<ResponseBody>

    @Multipart
    @POST("api/upload")
    suspend fun uploadFile(@Part file: MultipartBody.Part): Response<UploadResult>

    @PATCH("api/employees/{id}")
    suspend fun updateProfile(@Path("id") employeeId: String, @Body body: UpdateProfileBody): Response<ResponseBody>

    @PATCH("api/profile/password")
    suspend fun changePassword(@Body body: ChangePasswordBody): Response<ResponseBody>

    /** Trainer directory — TRAINER_ADMIN only. `cert`/`tag` repeat; `finance`/`ibfFit` = "1". */
    @GET("api/mobile/trainers")
    suspend fun trainers(
        @Query("q") q: String?,
        @Query("cert") certs: List<String>,
        @Query("tag") tags: List<String>,
        @Query("finance") finance: String?,
        @Query("ibfFit") ibfFit: String?,
        @Query("status") status: String?,
    ): Response<TrainersResponse>

    @GET("api/mobile/trainers/{id}")
    suspend fun trainer(@Path("id") id: String): Response<TrainerDetailResponse>

    /** Read-only trainer contact list — any signed-in user (demo accounts get an empty list). */
    @GET("api/mobile/trainers/contacts")
    suspend fun trainerContacts(@Query("q") q: String?): Response<TrainerContactsResponse>

    /** The Standard Operating Procedures (every signed-in employee). */
    @GET("api/mobile/sops")
    suspend fun sops(): Response<SopsResponse>

    // MARK: - Finance details (admin / accountant; the accountant Home's Finance card)

    /** One month of bank credits (CREDIT, income) or debits (DEBIT, expenses); `month` is yyyy-MM. */
    @GET("api/mobile/finance/transactions")
    suspend fun bankTransactions(
        @Query("direction") direction: String,
        @Query("month") month: String,
    ): Response<BankTransactionsMonth>

    /** Every bank statement import, newest first. */
    @GET("api/mobile/finance/statements")
    suspend fun statementImports(): Response<StatementImportsResponse>

    /** Bank reconciliation runs (the web's Accounting → Reconciliation), newest first. */
    @GET("api/accounting/reconciliation")
    suspend fun reconciliationRuns(): Response<ReconciliationRunsResponse>

    /** One reconciliation run with every line. */
    @GET("api/accounting/reconciliation/{id}")
    suspend fun reconciliation(@Path("id") id: String): Response<ReconciliationDetail>

    @POST("api/mobile/push-token")
    suspend fun registerPushToken(@Body body: PushTokenBody): Response<ResponseBody>

    @HTTP(method = "DELETE", path = "api/mobile/push-token", hasBody = true)
    suspend fun unregisterPushToken(@Body body: PushTokenBody): Response<ResponseBody>

    @Streaming
    @GET
    suspend fun downloadPdf(@Url url: String): Response<ResponseBody>
}

@Serializable
data class ClockPunchResult(val id: String, val clockIn: String? = null, val clockOut: String? = null)
