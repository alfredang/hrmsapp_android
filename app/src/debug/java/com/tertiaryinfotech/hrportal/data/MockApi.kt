package com.tertiaryinfotech.hrportal.data

import android.content.Context
import android.util.Log
import kotlinx.serialization.encodeToString
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import java.io.File

/**
 * Debug-only stand-in for the HRMS backend, the Android counterpart of iOS `-uiPreview`, so screens
 * can be checked on an emulator without production data or credentials. Off unless the file exists:
 *
 *   adb shell run-as com.tertiaryinfotech.hrportal sh -c 'echo admin > files/ui_preview'
 *
 * Content is admin, staff, intern or signedout. Writes are logged under the tag "MockApi", not sent.
 * Admin also holds TRAINER_ADMIN (Trainers tab). `POST /api/leave` answers like the real server's
 * coded refusals so the No Pay Leave flows can be previewed: AL → AL_EXCEEDS_BALANCE, MC from an
 * intern → INTERN_MC_NOT_PAID, NPL over 4 days → NPL_CAP_EXCEEDED; anything else succeeds.
 *
 * Probation and CCP (16 Dec 2026): Team → Daniel Tan (e2) is on probation, Priya Nair (e3) has a decision due and
 * is on the CCP; Pass / Fail and the CCP switch change the mock's state until the app restarts (admin only, 403
 * otherwise). To preview a person on probation applying for leave (staff preview):
 *   adb shell run-as com.tertiaryinfotech.hrportal sh -c 'touch files/on_probation'
 * My Profile then says "On probation", Apply leave shows the notice, and `POST /api/leave` answers
 * `convertedToNpl` + `onProbation` + `notice` instead of the coded refusals. Without the file a staff profile
 * shows "Probation passed" and the CCP.
 */
object MockApi {
    fun install(builder: OkHttpClient.Builder, context: Context) {
        val flag = File(context.filesDir, "ui_preview")
        if (!flag.exists()) return
        val role = flag.readText().trim().ifEmpty { "admin" }
        builder.addInterceptor(Interceptor { chain ->
            val request = chain.request()
            val path = request.url.encodedPath
            var body: String? = null
            if (request.method != "GET") {
                body = request.body?.let { b ->
                    if (b.contentType()?.subtype == "form-data") "[multipart ${b.contentLength()} bytes]"
                    else Buffer().also { b.writeTo(it) }.readUtf8()
                }
                Log.i("MockApi", "${request.method} $path $body")
            }
            val onProbation = role == "staff" && File(context.filesDir, "on_probation").exists()
            // Probation: the server files the request as No Pay Leave and says so (No Pay Leave and Off In Lieu stay as they are).
            val probationLeave = request.method == "POST" && path == "/api/leave" && onProbation &&
                "\"lt-npl\"" !in body.orEmpty() && "\"lt-ot\"" !in body.orEmpty()
            val leaveError = if (request.method == "POST" && path == "/api/leave" && !probationLeave) leaveRefusal(body.orEmpty(), role) else null
            val probation = PROBATION_PATH.matchEntire(path)?.let { probationCall(it.groupValues[1], request.method, body.orEmpty(), role) }
            if (probation != null) {
                return@Interceptor Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(probation.first).message(if (probation.first == 200) "OK" else "Error")
                    .body(probation.second.toResponseBody("application/json".toMediaType())).build()
            }
            val json = leaveError ?: if (probationLeave) PROBATION_LEAVE else if (path == "/api/mobile/profile") profile(role, onProbation) else if (path == "/api/public/app-version") appVersion(context) else respond(path, request.method, role, request.url.queryParameter("view")) { request.url.queryParameter(it) }
            val code = when {
                leaveError != null -> 400
                path == "/api/mobile/employees" && role != "admin" -> 403
                path == "/api/mobile/cpf-submissions" && !cpfRole(role) -> 403
                json == null -> 404
                else -> 200
            }
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code == 200) "OK" else "Error")
                .body((json ?: if (code == 403) "{\"error\":\"Forbidden\"}" else "{\"error\":\"Not mocked\"}").toResponseBody("application/json".toMediaType()))
                .build()
        })
    }

    /**
     * Force update: no forcing unless `files/force_update` exists, which pretends Play has 99.0 live:
     *   adb shell run-as com.tertiaryinfotech.hrportal sh -c 'touch files/force_update'
     */
    private fun appVersion(context: Context): String {
        val live = if (File(context.filesDir, "force_update").exists()) "\"99.0\"" else "null"
        return """{"ios":{"liveVersion":null,"storeUrl":"https://apps.apple.com/app/id6759821144"},""" +
            """"android":{"liveVersion":$live,"storeUrl":"https://play.google.com/store/apps/details?id=com.tertiaryinfotech.hrportal"}}"""
    }

    private fun respond(path: String, method: String, role: String, view: String? = null, query: (String) -> String? = { null }): String? = when {
        path == "/api/auth/session" -> if (role == "signedout") "null" else session(role)
        path.startsWith("/api/auth/") -> "{\"csrfToken\":\"mock\",\"url\":\"\"}"
        method != "GET" -> "{\"url\":\"/api/uploads/mock.jpg\",\"fileName\":\"mock.jpg\",\"id\":\"x\"}"
        path == "/api/mobile/summary" -> summary(role, view)
        path == "/api/mobile/leave" -> LEAVE
        path == "/api/public-holidays" -> HOLIDAYS
        path == "/api/mobile/expenses" -> EXPENSES
        // Admins and accountants also get the CPF statement each payslip came from (null for staff, as on the server).
        path == "/api/mobile/payslips" -> if (cpfRole(role)) PAYSLIPS_WITH_CPF else PAYSLIPS
        path == "/api/mobile/cpf-submissions" -> if (cpfRole(role)) CPF_SUBMISSIONS else null
        path == "/api/mobile/approvals" -> APPROVALS
        // `intern` goes to approvers only, as on the real server.
        // Admins only since 22 Nov 2026 (403 for everyone else, as on the server).
        path == "/api/mobile/employees" && role != "admin" -> null
        path == "/api/mobile/sops" -> SOPS
        path == "/api/mobile/employees" -> EMPLOYEES.replace("ISADMIN", (role == "admin").toString())
            .let { if (role == "admin") it else it.replace(Regex(",\"intern\":(true|false)"), "") }
            // Probation and CCP go to admins only (null otherwise), from the same state the person page changes.
            .replace(Regex("PROBATION_(e\\d+)")) { m ->
                if (role == "admin") "\"probation\":${probationJson(m.groupValues[1])},\"ccp\":${ccpJson(m.groupValues[1])}"
                else "\"probation\":null,\"ccp\":null"
            }
        // Team → person "Month for pay" (web 26 Nov 2026); Amanda Halim (e5) is the intern case.
        path.startsWith("/api/mobile/employees/") && path.endsWith("/pay-month") -> payMonth(path, query("month"))
        path.startsWith("/api/mobile/employees/") -> RECORDS
        path == "/api/mobile/profile" -> profile(role, false)
        path == "/api/mobile/attendance" -> ATTENDANCE
        path == "/api/mobile/attendance/history" -> HISTORY
        path == "/api/mobile/attendance/summary" -> ATTENDANCE_SUMMARY
        path == "/api/mobile/leave-summary" -> LEAVE_SUMMARY
        path == "/api/mobile/team-calendar" -> if (role == "admin") TEAM_CALENDAR else TEAM_CALENDAR_STAFF
        path == "/api/mobile/calendar" -> CALENDAR
        path == "/api/notifications" -> NOTIFICATIONS
        path == "/api/time-off" -> if (role == "admin") TIME_OFF_ALL else TIME_OFF
        path == "/api/attendance/corrections" -> CORRECTIONS
        path == "/api/timesheet/admin" -> OIL
        path == "/api/timesheet" -> TIMESHEET
        path == "/api/mobile/trainers" -> TRAINERS
        path.startsWith("/api/mobile/trainers/") -> TRAINER
        // Finance details (the accountant Home's Finance card). Reconciliation amounts are Decimal strings, as on the server.
        path == "/api/mobile/finance/transactions" -> if (query("direction") == "CREDIT") INCOME else EXPENSES_BANK
        path == "/api/mobile/finance/statements" -> STATEMENTS
        path == "/api/accounting/reconciliation" -> RECON_RUNS
        path.startsWith("/api/accounting/reconciliation/") -> RECON_DETAIL
        else -> null
    }

    private fun cpfRole(role: String) = role == "admin" || role == "accountant"

    /** The month's pay figures; only November 2026 has any, like the mock calendar. */
    private fun payMonth(path: String, month: String?): String {
        val m = month ?: "2026-11"
        val intern = path.contains("/e5/")
        val nov = m == "2026-11"
        val al = if (nov && !intern) 2 else 0
        val npl = if (nov && !intern) 2 else 0
        val mc = if (nov && intern) 2 else 0
        val payback = if (nov && !intern) 1 else 0
        return """{"month":"$m","intern":$intern,"annualLeaveDays":$al,"noPayLeaveDays":$npl,"mcDays":$mc,""" +
            """"mcPaid":${!intern},"mcLabel":"${if (intern) "No Pay MC" else "Paid MC"}","paybackDays":$payback,""" +
            """"timeOffDays":${if (nov) 1 else 0},"timeOffHours":${if (nov) 3 else 0},"clockDays":${if (nov && intern) 20 else 0},""" +
            """"mustClockIn":$intern,"balances":{"annualLeave":${if (intern) 2 else 5.5},"annualLeaveWorking":""" +
            (if (intern) """{"yearly":7,"months":8,"internship":true,"earned":4,"carriedOver":0,"used":2}"""
            else """{"yearly":12,"months":10,"internship":false,"earned":10,"carriedOver":2,"used":6.5}""") +
            ""","noPayLeave":${if (intern) 11 else 12},"noPayLeaveCap":14,"mc":${if (intern) "null" else "9"},"offInLieu":${if (intern) "null" else "1"}}}"""
    }

    // MARK: - Probation and CCP (web 16 Dec 2026)

    private val PROBATION_PATH = Regex("/api/employees/([^/]+)/probation")

    /** What `POST /api/leave` answers for someone on probation: the request, filed as No Pay Leave. */
    private const val PROBATION_LEAVE = """{"id":"lr-new","status":"PENDING","convertedToNpl":true,"onProbation":true,
        "notice":"You are on probation, so there is no paid leave or paid MC yet. This request is filed as No Pay Leave."}"""

    private const val UNPAID_RULE = "No paid leave and no paid MC during probation: every leave and MC is No Pay Leave."

    /** One person's mock probation: [phase] as the server names it; interns and the signed-in admin have none. */
    private class MockProbation(var phase: String, val start: String?, val end: String?, var ccp: Boolean, val name: String, var status: String = "ACTIVE")

    private val probationState = mutableMapOf(
        "e1" to MockProbation("PASSED", "2024-03-01", "2024-05-31", true, "Sarah Lim"),
        "e2" to MockProbation("ON_PROBATION", "2026-10-07", "2027-01-06", false, "Daniel Tan"),
        "e3" to MockProbation("REVIEW_DUE", "2026-09-01", "2026-11-30", true, "Priya Nair Binte Abdul Rahman Krishnamurthy"),
        "e5" to MockProbation("NONE", null, null, false, "Amanda Halim"),
        "e6" to MockProbation("NONE", null, null, false, "Kenneth Wang"),
    )

    private fun q(s: String?) = if (s == null) "null" else "\"$s\""

    private fun probationJson(id: String): String {
        val p = probationState[id] ?: return "null"
        val applies = p.phase != "NONE"
        val (label, detail) = when (p.phase) {
            "ON_PROBATION" -> "On probation" to "On probation 7 Oct 2026 to 6 Jan 2027 (22 days left). $UNPAID_RULE"
            "REVIEW_DUE" -> "Probation ended: decision due" to "Probation ended on 30 Nov 2026. Waiting for a director to pass or fail it. $UNPAID_RULE"
            "PASSED" -> "Probation passed" to "Probation passed."
            "FAILED" -> "Probation failed" to "Probation failed. The account is terminated."
            else -> "No probation" to "Interns have no probation period."
        }
        val open = p.phase == "ON_PROBATION" || p.phase == "REVIEW_DUE"
        val decided = p.phase == "PASSED" || p.phase == "FAILED"
        return """{"applies":$applies,"phase":"${p.phase}","restricted":$open,"start":${q(p.start)},"end":${q(p.end)},""" +
            """"daysLeft":${if (p.phase == "ON_PROBATION") 22 else 0},"label":"$label","detail":"$detail",""" +
            """"decidedAt":${if (decided) "\"2026-12-16T02:00:00.000Z\"" else "null"},"decidedBy":${if (decided) "\"Alfred Ang\"" else "null"},"canDecide":$open}"""
    }

    private fun ccpJson(id: String): String {
        val p = probationState[id] ?: return "null"
        if (!p.ccp) return """{"ccp":false,"phase":"NONE","start":null,"end":null,"label":"Not on CCP","detail":"Not on the Career Conversion Programme."}"""
        // One year from the start date; Sarah Lim's (2024) is over.
        val start = p.start ?: "2026-09-01"
        val end = java.time.LocalDate.parse(start).plusYears(1).minusDays(1).toString()
        val over = end < "2026-12-16"
        return """{"ccp":true,"phase":"${if (over) "OVER" else "ACTIVE"}","start":"$start","end":"$end","label":"${if (over) "CCP (over)" else "CCP"}",""" +
            """"detail":"Career Conversion Programme: $start to $end.${if (over) " The CCP period is over." else ""}"}"""
    }

    /** GET (admin, or the person: e1), POST `{action}` and PATCH `{ccp}` (admin only), as the real route answers. */
    private fun probationCall(id: String, method: String, body: String, role: String): Pair<Int, String> {
        val p = probationState[id] ?: return 404 to """{"error":"Employee not found"}"""
        val admin = role == "admin"
        when (method) {
            "GET" -> if (!admin && id != "e1") return 403 to """{"error":"Forbidden"}"""
            "POST" -> {
                if (!admin) return 403 to """{"error":"Only an admin can pass or fail a probation."}"""
                if (p.phase != "ON_PROBATION" && p.phase != "REVIEW_DUE")
                    return 400 to """{"error":"There is no probation to decide for this person.","code":"NOTHING_TO_DECIDE"}"""
                if ("\"fail\"" in body) { p.phase = "FAILED"; p.status = "TERMINATED" } else p.phase = "PASSED"
            }
            "PATCH" -> {
                if (!admin) return 403 to """{"error":"Only an admin can change probation or CCP."}"""
                p.ccp = Regex("\"ccp\":\\s*true").containsMatchIn(body)
            }
            else -> return 404 to """{"error":"Not mocked"}"""
        }
        return 200 to """{"employeeId":"$id","name":"${p.name}","status":"${p.status}","startDate":${p.start?.let { "\"${it}T00:00:00.000Z\"" } ?: "null"},""" +
            """"probation":${probationJson(id)},"ccp":${ccpJson(id)}}"""
    }

    private const val NPL_STATUS = "{\"cap\":7,\"used\":1,\"pending\":2,\"remaining\":4}"

    /** The real server's coded refusals, keyed off the mock leave type ids. */
    private fun leaveRefusal(body: String, role: String): String? = when {
        "\"lt-al\"" in body ->
            """{"error":"You have 6 day(s) of annual leave available, so 2 day(s) of this request exceed your balance. Apply for the extra days as No Pay Leave (4 day(s) left this year).","code":"AL_EXCEEDS_BALANCE","alAvailable":6,"excessDays":2,"npl":$NPL_STATUS,"suggestedLeaveTypeCode":"NPL"}"""
        "\"lt-mc\"" in body && role == "intern" ->
            """{"error":"Interns do not have paid medical leave. Please apply for sick leave as No Pay Leave and attach your medical certificate.","code":"INTERN_MC_NOT_PAID","suggestedLeaveTypeCode":"NPL"}"""
        "\"lt-npl\"" in body && Regex("\"startDate\":\"(\\d{4}-\\d{2}-\\d{2})\".*\"endDate\":\"(\\d{4}-\\d{2}-\\d{2})\"").find(body)?.let { m ->
            val (s, e) = m.destructured
            java.time.LocalDate.parse(e).toEpochDay() - java.time.LocalDate.parse(s).toEpochDay() >= 4
        } == true ->
            """{"error":"This request (5 day(s)) is more than your remaining No Pay Leave (4 of 7 day(s)).","code":"NPL_CAP_EXCEEDED","npl":$NPL_STATUS,"requested":5}"""
        else -> null
    }

    private fun session(role: String): String {
        val r = role.uppercase()
        // Admin also holds TRAINER_ADMIN (the View As menu then lists Trainer Admin), as Alfred's account does.
        val roles = if (r == "ADMIN") "\"ADMIN\",\"HR\",\"TRAINER_ADMIN\"" else "\"$r\""
        // The admin preview signs in as Alfred's address: role previews (View As Staff / Intern / Accountant) are his only.
        val email = if (r == "ADMIN") "angch@tertiaryinfotech.com" else "sarah.lim@example.com"
        return """{"user":{"id":"u1","email":"$email","name":"Sarah Lim","role":"$r","roles":[$roles],"employeeId":"e1"}}"""
    }

    /** Accountants and an approver previewing the accountant Home (`?view=accountant`) get the finance tiles. */
    private const val FINANCE = """{"pendingClaims":2,"pendingClaimsAmount":486.4,"incomeMonth":182400,"incomeYtd":2104900,
        "expensesMonth":141250,"expensesYtd":1688300,"monthLabel":"Nov","year":2026,"incomeCountMonth":172,"expenseCountMonth":107,
        "statementImports":33,"statementLatestDate":"2026-11-16","statementLastImportedAt":"2026-11-16T05:21:55.243Z",
        "reconciliation":{"status":"COMPLETED","periodStart":"2026-10-01","periodEnd":"2026-10-31","matched":268,"toReview":4,
        "createdAt":"2026-11-02T03:00:00.000Z"}}"""

    private fun summary(role: String, view: String?) = """{"name":"Sarah Lim","role":"${role.uppercase()}","isAdmin":${role == "admin"},"canManageTrainers":${role == "admin"},
        "alAvailable":6,"mcAvailable":12,"otRemaining":1.5,"expenseYtd":428.5,"pendingLeaves":3,"pendingClaims":2,
        "leaveSummary":[{"label":"Paid leave taken","value":"5 days"},{"label":"Annual leave balance","value":"6 days"},
          {"label":"MC taken","value":"2 days"},{"label":"No-pay leave taken","value":"1 day","hint":"11 of 14 left"}],
        "financeKpis":${if (role == "accountant" || (role == "admin" && view == "accountant")) FINANCE else "null"},
        "trainerKpis":${if (role == "admin") "{\"total\":5,\"aclp\":3,\"nonAclp\":2}" else "null"},
        "employment":${if (role != "admin" || view in setOf("staff", "intern", "accountant")) EMPLOYMENT else "null"}}"""

    private const val DUTIES = """["Plan and run the monthly class schedule","Prepare course materials and attendance records",
        "Answer learner questions before and after class"]"""
    private const val EMPLOYMENT = """{"id":"e1","employeeId":"E0007","startDate":"1 Mar 2024","employmentType":"Full Time",
        "department":"Operations","managers":["Mei Ling Goh"],"position":"Training Executive","responsibilities":$DUTIES}"""

    /** Staff: probation passed and on the CCP, or on probation with `files/on_probation`. Interns and the admin: none. */
    private fun profileProbation(role: String, onProbation: Boolean): String = when {
        role == "staff" && onProbation ->
            """"probation":{"applies":true,"phase":"ON_PROBATION","restricted":true,"start":"2026-10-07","end":"2027-01-06","daysLeft":22,
               "label":"On probation","detail":"On probation 7 Oct 2026 to 6 Jan 2027 (22 days left). $UNPAID_RULE","decidedAt":null,"decidedBy":null,"canDecide":true},
               "ccp":{"ccp":false,"phase":"NONE","start":null,"end":null,"label":"Not on CCP","detail":"Not on the Career Conversion Programme."}"""
        role == "staff" ->
            """"probation":{"applies":true,"phase":"PASSED","restricted":false,"start":"2024-03-01","end":"2024-05-31","daysLeft":0,
               "label":"Probation passed","detail":"Probation 1 Mar 2024 to 31 May 2024: passed.","decidedAt":"2024-06-03T02:00:00.000Z","decidedBy":"Alfred Ang","canDecide":false},
               "ccp":{"ccp":true,"phase":"ACTIVE","start":"2026-03-01","end":"2027-02-28","label":"CCP","detail":"Career Conversion Programme: 1 Mar 2026 to 28 Feb 2027."}"""
        else ->
            """"probation":{"applies":false,"phase":"${if (role == "intern") "NONE" else "EXEMPT"}","restricted":false,"start":null,"end":null,"daysLeft":0,
               "label":"No probation","detail":"${if (role == "intern") "Interns" else "Directors"} have no probation period.","decidedAt":null,"decidedBy":null,"canDecide":false},
               "ccp":{"ccp":false,"phase":"NONE","start":null,"end":null,"label":"Not on CCP","detail":"Not on the Career Conversion Programme."}"""
    }

    private fun profile(role: String, onProbation: Boolean) = """{"employee":{"id":"e1","employeeId":"E0007","name":"Sarah Lim","email":"sarah.lim@example.com",
        "phone":"+65 9123 4567","position":"Training Executive","department":"Operations","employmentType":"FULL_TIME",
        "nationality":"SINGAPOREAN","gender":"FEMALE","educationLevel":"DEGREE","dateOfBirth":null,"startDate":"2024-03-01",
        "status":"ACTIVE","roles":["${role.uppercase()}"],"role":"${role.uppercase()}",
        "workdays":${if (role == "intern") "[1,2,3]" else "[1,2,3,4,5]"},"officeHours":"9am to 6pm","managers":["Mei Ling Goh"],"jobResponsibilities":$DUTIES,
        ${profileProbation(role, onProbation)}}}"""

    private const val LEAVE = """{
      "balances":[
        {"code":"AL","name":"Annual Leave","paid":true,"entitlement":14,"carriedOver":1,"used":3,"pending":1,"earned":0,"proRated":9,"available":6},
        {"code":"MC","name":"Medical Leave","paid":true,"entitlement":14,"used":2,"pending":0,"available":12},
        {"code":"NPL","name":"No Pay Leave","paid":false,"entitlement":0,"used":1,"pending":2,"proRated":7,"available":4},
        {"code":"CL","name":"Compassionate Leave","paid":true,"entitlement":3,"available":3},
        {"code":"AL_OT","name":"Off In Lieu","paid":true,"earned":2,"used":0.5,"available":1.5}
      ],
      "types":[
        {"id":"lt-al","code":"AL","name":"Annual Leave","paid":true,"defaultDays":7},
        {"id":"lt-cl","code":"CL","name":"Compassionate Leave","paid":true,"defaultDays":3},
        {"id":"lt-mc","code":"MC","name":"Medical Leave","paid":true,"defaultDays":14},
        {"id":"lt-npl","code":"NPL","name":"No Pay Leave","paid":false,"defaultDays":7},
        {"id":"lt-ot","code":"AL_OT","name":"Off In Lieu","paid":true,"defaultDays":0}
      ],
      "requests":[
        {"id":"r1","leaveType":"No Pay Leave","leaveCode":"NPL","startDate":"2026-11-24","endDate":"2026-11-25","days":2,"dayType":"FULL_DAY","status":"PENDING","reason":"Family matters","createdAt":"2026-11-08T02:00:00.000Z"},
        {"id":"r2","leaveType":"Annual Leave","leaveCode":"AL","startDate":"2026-10-12","endDate":"2026-10-14","days":3,"dayType":"FULL_DAY","status":"APPROVED","reason":"School holidays with the kids","createdAt":"2026-09-20T02:00:00.000Z"},
        {"id":"r3","leaveType":"Medical Leave","leaveCode":"MC","startDate":"2026-09-03","endDate":"2026-09-04","days":2,"dayType":"FULL_DAY","status":"APPROVED"},
        {"id":"r4","leaveType":"Compassionate Leave","leaveCode":"CL","startDate":"2026-08-03","endDate":"2026-08-03","days":1,"dayType":"FULL_DAY","status":"REJECTED","rejectionReason":"Please use annual leave"}
      ]}"""

    private const val HOLIDAYS = """{"dates":["2026-12-25","2027-01-01"]}"""

    private const val EXPENSES = """{"approvedTotal":428.5,
      "categories":[{"id":"c1","code":"TRAVEL","name":"Travel"},{"id":"c2","code":"MEALS","name":"Meals"},{"id":"c3","code":"MEDICAL","name":"Medical Claim"}],
      "claims":[
        {"id":"x1","description":"Taxi to client site","amount":32.5,"currency":"SGD","category":"Travel","expenseDate":"2026-11-02","status":"PENDING"},
        {"id":"x2","description":"Clinic visit","amount":45,"currency":"SGD","category":"Medical Claim","expenseDate":"2026-10-18","status":"APPROVED","receiptUrl":"/api/uploads/r.jpg"},
        {"id":"x3","description":"Team lunch","amount":120,"currency":"SGD","category":"Meals","expenseDate":"2026-09-30","status":"REJECTED","rejectionReason":"Missing receipt details"}
      ]}"""

    private const val PAYSLIPS = """{"payslips":[
        {"id":"p1","payPeriodStart":"2026-10-01","payPeriodEnd":"2026-10-31","paymentDate":"2026-10-31","grossSalary":4706.9,"cpfEmployee":900,"cpfEmployer":765,"unpaidLeaveDays":1,"unpaidLeaveDeduction":206.9,"paybackDays":1,"paybackAmount":206.9,"netSalary":3600,"status":"PAID","pdfPath":"/x.pdf"},
        {"id":"p2","payPeriodStart":"2026-09-01","payPeriodEnd":"2026-09-30","paymentDate":"2026-09-30","grossSalary":4500,"cpfEmployee":900,"cpfEmployer":765,"netSalary":3600,"status":"PAID","pdfPath":"/y.pdf"}
      ]}"""

    private const val PAYSLIPS_WITH_CPF = """{"payslips":[
        {"id":"p1","payPeriodStart":"2026-10-01","payPeriodEnd":"2026-10-31","paymentDate":"2026-10-31","grossSalary":4706.9,"cpfEmployee":900,"cpfEmployer":765,"unpaidLeaveDays":1,"unpaidLeaveDeduction":206.9,"paybackDays":1,"paybackAmount":206.9,"netSalary":3600,"status":"PAID","pdfPath":"/x.pdf",
         "cpfSubmission":{"id":"cpf10","name":"CPF EZPay Oct 2026.pdf","periodLabel":"October 2026","downloadPath":"/api/payroll/cpf-submission/files/cpf10"}},
        {"id":"p2","payPeriodStart":"2026-09-01","payPeriodEnd":"2026-09-30","paymentDate":"2026-09-30","grossSalary":4500,"cpfEmployee":900,"cpfEmployer":765,"netSalary":3600,"status":"PAID","pdfPath":"/y.pdf","cpfSubmission":null}
    ]}"""

    private const val CPF_SUBMISSIONS = """{"cpfSubmissions":[
        {"id":"cpf11","name":"CPF EZPay Nov 2026.pdf","month":11,"year":2026,"periodLabel":"November 2026","sizeBytes":421888,"uploadedAt":"2026-11-26T02:15:00.000Z","downloadPath":"/api/payroll/cpf-submission/files/cpf11"},
        {"id":"cpf10","name":"CPF EZPay Oct 2026.pdf","month":10,"year":2026,"periodLabel":"October 2026","sizeBytes":409600,"uploadedAt":"2026-10-28T03:40:00.000Z","downloadPath":"/api/payroll/cpf-submission/files/cpf10"},
        {"id":"cpfx","name":"scan_0042.pdf","month":null,"year":null,"periodLabel":null,"sizeBytes":null,"uploadedAt":null,"downloadPath":"/api/payroll/cpf-submission/files/cpfx"}
    ]}"""

    private const val APPROVALS = """{
      "leaves":[
        {"id":"l1","employee":"Daniel Tan","leaveType":"No Pay Leave","leaveCode":"NPL","startDate":"2026-11-24","endDate":"2026-11-27","days":4,"dayType":"FULL_DAY","reason":"Personal trip to visit family overseas; flights already booked for the 24th, returning on the 27th night.","createdAt":"2026-11-08T03:00:00.000Z"},
        {"id":"l2","employee":"Sarah Lim","leaveType":"Annual Leave","leaveCode":"AL","startDate":"2026-12-22","endDate":"2026-12-24","days":2.5,"dayType":"FULL_DAY","reason":"Year-end holiday","createdAt":"2026-11-07T06:30:00.000Z"},
        {"id":"l3","employee":"Kenneth Wang","leaveType":"Medical Leave","leaveCode":"MC","startDate":"2026-11-06","endDate":"2026-11-06","days":1,"dayType":"FULL_DAY","reason":"Fever and sore throat, MC attached","documentUrl":"/api/uploads/mc.jpg","createdAt":"2026-11-06T02:10:00.000Z"}],
      "claims":[{"id":"c1","employee":"Amanda Halim","category":"Travel","description":"Grab to venue for the Python class at Woods Square","amount":18.4,"expenseDate":"2026-11-03","createdAt":"2026-11-04T01:00:00.000Z"}]}"""

    private const val EMPLOYEES = """{"isAdmin":ISADMIN,"employees":[
        {"id":"e1","employeeId":"E0007","name":"Sarah Lim","position":"Training Executive","department":"Operations","email":"sarah.lim@example.com","phone":"+65 9123 4567","employmentType":"FULL_TIME","intern":false,PROBATION_e1},
        {"id":"e2","employeeId":"E0012","name":"Daniel Tan","position":"Developer","department":"Technology","email":"daniel.tan@example.com","employmentType":"PART_TIME","intern":false,PROBATION_e2},
        {"id":"e3","employeeId":"E0015","name":"Priya Nair Binte Abdul Rahman Krishnamurthy","position":"Course Consultant","department":null,"email":"priya.nair@example.com","employmentType":"CONTRACT","intern":false,PROBATION_e3},
        {"id":"e5","employeeId":"I0002","name":"Amanda Halim","position":"Intern","department":"Technology","email":"amanda.halim@example.com","employmentType":"INTERN","intern":true,PROBATION_e5},
        {"id":"e6","employeeId":"I0012","name":"Kenneth Wang","position":"Intern","department":"Operations","email":"kenneth.wang@example.com","employmentType":"INTERN","intern":true,PROBATION_e6}]}"""

    private const val RECORDS = """{"employee":{"id":"e2","employeeCode":"E0012","name":"Daniel Tan","position":"Developer","department":"Technology","employmentType":"FULL_TIME"},
      "attendance":{"days":[{"id":"d1","date":"2026-11-05","clockIn":"2026-11-05T01:05:00.000Z","clockOut":"2026-11-05T10:02:00.000Z","hours":8.95}],"totalHours":8.95,"daysWorked":1},
      "leave":[{"id":"r3","leaveType":"Medical Leave","leaveCode":"MC","startDate":"2026-09-03","endDate":"2026-09-04","days":2,"status":"APPROVED"},
               {"id":"r1","leaveType":"No Pay Leave","leaveCode":"NPL","startDate":"2026-11-24","endDate":"2026-11-27","days":4,"status":"PENDING"}]}"""

    private const val ATTENDANCE = """{"today":null,"recent":[]}"""

    private const val HISTORY = """{"month":"2026-11","days":[
        {"id":"d1","date":"2026-11-05","clockIn":"2026-11-05T01:05:00.000Z","clockOut":"2026-11-05T10:02:00.000Z","hours":8.95},
        {"id":"d2","date":"2026-11-04","clockIn":"2026-11-04T01:00:00.000Z","clockOut":"2026-11-04T10:00:00.000Z","hours":9}],"totalHours":17.95,"daysWorked":2}"""

    private const val ATTENDANCE_SUMMARY = """{"month":"2026-11","totalHours":70.5,"employees":[
        {"id":"e5","name":"Amanda Halim","employeeCode":"I0002","isIntern":true,"daysWorked":4,"totalHours":32,"lastPunchDate":"2026-11-05","clockedInNow":true},
        {"id":"e6","name":"Kenneth Wang","employeeCode":"I0012","isIntern":true,"daysWorked":4,"totalHours":29.5,"lastPunchDate":"2026-11-05"},
        {"id":"e2","name":"Daniel Tan","employeeCode":"E0012","isIntern":false,"daysWorked":1,"totalHours":9,"lastPunchDate":"2026-11-04"}]}"""

    private const val CORRECTIONS = """[
        {"id":"pc1","employeeId":"e5","employeeName":"Amanda Halim","employeeCode":"I0002","date":"2026-11-05","kind":"CLOCK_OUT",
         "requestedClockIn":null,"requestedClockOut":"2026-11-05T10:00:00.000Z","currentClockIn":"2026-11-05T01:02:00.000Z","currentClockOut":null,
         "reason":"Forgot to clock out after the evening class.","status":"PENDING","rejectionReason":null,"createdAt":"2026-11-06T01:00:00.000Z"}]"""

    private const val OIL = """[
        {"id":"oil1","employeeId":"e6","employeeCode":"I0012","employeeName":"Kenneth Wang","date":"2026-11-08","dayName":"Sun","isPublicHoliday":true,"hours":8,"otCredited":0,"status":"PENDING","adminComment":null},
        {"id":"oil2","employeeId":"e2","employeeCode":"E0012","employeeName":"Daniel Tan","date":"2026-11-01","dayName":"Sat","isPublicHoliday":false,"hours":4,"otCredited":0.5,"status":"APPROVED","adminComment":null}]"""

    private const val LEAVE_SUMMARY = """{"company":"Demo","month":"2026-11","balancesYear":2026,
      "totals":{"headcount":{"staff":2,"interns":1,"total":3},"employeesWithLeave":2,
        "byLeaveType":[{"code":"AL","name":"Annual Leave","approvedDays":4,"pendingDays":2,"employeesOnLeave":2},{"code":"NPL","name":"No Pay Leave","approvedDays":1,"pendingDays":4,"employeesOnLeave":1}],
        "mc":{"approvedDays":3,"pendingDays":0,"employeesOnMc":2},"timeOff":{"approvedHours":3,"pendingHours":1}},
      "employees":[
        {"employeeId":"E0007","name":"Sarah Lim","category":"STAFF","position":"Training Executive","department":"Operations","mcDays":2,
         "leaveTaken":{"MC":{"approved":2,"pending":0},"NPL":{"approved":1,"pending":4}},
         "requests":[{"leaveType":"NPL","leaveTypeName":"No Pay Leave","status":"PENDING","startDate":"2026-11-24","endDate":"2026-11-27","totalDays":4,"daysInMonth":4}],
         "balances":[{"code":"AL","name":"Annual Leave","entitlement":7,"usedYtd":1,"pending":0,"available":6},{"code":"MC","name":"Medical Leave","entitlement":14,"usedYtd":2,"pending":0,"available":12}]},
        {"employeeId":"I0002","name":"Amanda Halim","category":"INTERN","position":"Intern","mcDays":1,"leaveTaken":{"MC":{"approved":1,"pending":0}},
         "requests":[],"timeOff":{"approvedHours":3,"pendingHours":1,"requests":[]},"balances":[]}
      ]}"""

    /** Approver view: `group` on each entry and the roster of active people. Evan Pang has left, so he is not in `people`. */
    private const val TEAM_CALENDAR = """{"year":2026,"canSeeTypes":true,"entries":[
        {"id":"t1","employeeId":"e2","employeeName":"Daniel Tan","startDate":"2026-11-10","endDate":"2026-11-12","days":3,"leaveType":"No Pay Leave","category":"NO_PAY_LEAVE","group":"staff"},
        {"id":"t2","employeeId":"e1","employeeName":"Sarah Lim","startDate":"2026-11-19","endDate":"2026-11-19","days":1,"leaveType":"Annual Leave","category":"ANNUAL_LEAVE","isSelf":true,"group":"staff"},
        {"id":"t3","employeeId":"e2","employeeName":"Daniel Tan","startDate":"2026-11-26","endDate":"2026-11-27","days":2,"leaveType":"Annual Leave","category":"ANNUAL_LEAVE","group":"staff"},
        {"id":"t4","employeeId":"e5","employeeName":"Amanda Halim","startDate":"2026-11-17","endDate":"2026-11-18","days":2,"leaveType":"Medical Leave","category":"MEDICAL_LEAVE","group":"intern"},
        {"id":"t5","employeeId":"e9","employeeName":"Evan Pang","startDate":"2026-11-03","endDate":"2026-11-03","days":1,"leaveType":"Annual Leave","category":"ANNUAL_LEAVE","group":"intern"}],
      "people":[{"id":"e5","name":"Amanda Halim","intern":true,"workdays":[1,2,3]},{"id":"e2","name":"Daniel Tan","intern":false,"workdays":[1,2,3,4,5]},
                {"id":"e6","name":"Kenneth Wang","intern":true,"workdays":[1,2,3,4]},{"id":"e3","name":"Priya Nair","intern":false,"workdays":[]},{"id":"e1","name":"Sarah Lim","intern":false,"workdays":[1,2,3,4,5]}],
      "timeOff":[{"id":"to4","employeeId":"e5","employeeName":"Amanda Halim","date":"2026-11-13","startTime":"14:00","endTime":"16:00","hours":2,"offDay":false,"isSelf":false,"group":"intern"},
                 {"id":"to5","employeeId":"e5","employeeName":"Amanda Halim","date":"2026-11-20","startTime":"09:00","endTime":"18:00","hours":0,"offDay":true,"isSelf":false,"group":"intern"}],
      "birthdays":[{"id":"bd-e3-2026","employeeId":"e3","name":"Priya Nair","date":"2026-11-24T04:00:00.000Z"}],
      "paybacks":[{"id":"pb1","employeeId":"e2","leaveRequestId":"t1","nplDate":"2026-11-10T00:00:00.000Z","workDate":"2026-11-14T00:00:00.000Z","days":1,"isSelf":false}],
      "ownWorkdays":[1,2,3,4,5],
      "holidays":[{"id":"h1","title":"\uD83E\uDE94 Deepavali","startDate":"2026-11-08","endDate":"2026-11-08"}]}"""

    /** Everyone else: only their own leave, MC, NPL and time off plus the holidays (server, 22 Nov 2026); `people` null. */
    private const val TEAM_CALENDAR_STAFF = """{"year":2026,"canSeeTypes":false,"entries":[
        {"id":"t2","employeeId":"e1","employeeName":"Sarah Lim","startDate":"2026-11-19","endDate":"2026-11-19","days":1,"leaveType":"Annual Leave","category":"ANNUAL_LEAVE","isSelf":true,"group":null}],
      "people":null,
      "timeOff":[{"id":"to6","employeeId":"e1","employeeName":"Sarah Lim","date":"2026-11-25","startTime":"14:00","endTime":"16:00","hours":2,"offDay":false,"isSelf":true,"group":null}],
      "birthdays":null,
      "ownWorkdays":[1,2,3,4,5],
      "holidays":[{"id":"h1","title":"Deepavali","startDate":"2026-11-08","endDate":"2026-11-08"}]}"""

    private const val CALENDAR = """{"events":[{"id":"ev1","title":"Deepavali","startDate":"2026-11-08","endDate":"2026-11-08","allDay":true,"type":"HOLIDAY"}]}"""

    private const val NOTIFICATIONS = """[{"id":"n1","title":"Leave approved","message":"Your annual leave was approved.","type":"LEAVE_APPROVED","read":false,"link":"/leave","createdAt":"2026-11-05T02:00:00.000Z"}]"""

    private const val TIME_OFF_ALL = """[
        {"id":"to2","employeeId":"e5","date":"2026-11-12","startTime":"14:00","endTime":"17:00","hours":3,"reason":"EXAMS","reasonDetail":"Final-year exam: Data Structures paper at NTU","status":"PENDING","createdAt":"2026-11-07T04:00:00.000Z","employee":{"name":"Amanda Halim"}},
        {"id":"to3","employeeId":"e6","date":"2026-11-10","startTime":"09:00","endTime":"11:00","hours":2,"reason":"EMERGENCY","status":"PENDING","createdAt":"2026-11-09T23:30:00.000Z","employee":{"name":"Kenneth Wang"}},
        {"id":"to4","employeeId":"e5","date":"2026-10-21","startTime":"10:00","endTime":"12:00","hours":2,"reason":"OTHERS","reasonDetail":"Dental appointment","status":"APPROVED","createdAt":"2026-10-15T04:00:00.000Z","employee":{"name":"Amanda Halim"}}]"""

    private const val TIME_OFF = """[{"id":"to1","date":"2026-11-07","startTime":"10:00","endTime":"12:00","hours":2,"reason":"UNPAID_LEAVE","status":"PENDING"}]"""

    private const val TIMESHEET = """{"isLocked":false,"days":[
        {"date":"2026-11-02","dayName":"Mon","hours":0,"isNonWorkDay":false,"isSubmittable":false},
        {"date":"2026-11-07","dayName":"Sat","hours":8,"status":"PENDING","isNonWorkDay":true,"isSubmittable":true},
        {"date":"2026-11-08","dayName":"Sun","hours":0,"isNonWorkDay":true,"isSubmittable":true,"isPublicHoliday":true,"phName":"Deepavali"}]}"""

    /** The Standard Operating Procedures (iOS PreviewData `sops`). */
    private const val SOPS = """{"sops":[
        {"slug":"apply-leave","title":"Applying for leave","category":"Human Resources",
         "summary":"How staff and interns apply for annual leave, MC and other leave in the HRMS.",
         "purpose":"Keep leave fair, recorded and approved before it is taken.","scope":"All staff and interns.","owner":"HR",
         "triggers":["You plan to take leave","You are unwell (MC)"],
         "steps":[{"title":"Check your balance","detail":"Open Leave and check the days left.","owner":"Employee"},
                  {"title":"Apply in the HRMS","detail":"Pick the type and dates; attach the MC for medical leave.",
                   "items":["Annual leave at least 3 days ahead","MC on the day"],"owner":"Employee","timing":"Before the leave",
                   "links":[{"label":"Open Leave on the web","href":"/leave"}]},
                  {"title":"Approval","detail":"Your approver decides in the HRMS; you get a notification.","owner":"Approver",
                   "timing":"Within 2 working days","note":"Leave is not approved until the status says Approved."}],
         "references":[{"label":"HR mailbox","value":"hr@tertiaryinfotech.com","href":"mailto:hr@tertiaryinfotech.com"},
                       {"label":"Policy","value":"Employee handbook, section 4"}],
         "source":"HR policy as the HRMS enforces it","updatedAt":"2026-11-22"},
        {"slug":"class-setup","title":"Setting up a class","category":"Operations",
         "summary":"Create the class run, assign the trainer and publish it for registration.","owner":"Operations",
         "steps":[{"title":"Create the class run","detail":"Enter dates, venue and trainer in the TMS.","owner":"Course administrator"},
                  {"title":"Publish","detail":"Open the run for registration.","owner":"Course administrator"}],
         "source":"POM section 3.1"},
        {"slug":"assessment-appeal","title":"Handling an assessment appeal","category":"Assessment",
         "summary":"Receive, review and decide on a learner's appeal against an assessment result.","owner":"Assessment manager",
         "steps":[{"title":"Receive the appeal","detail":"Log it within 1 working day.","timing":"Within 1 working day"}],
         "source":"POM section 5.4"}]}"""

    private const val INCOME = """{"month":"2026-11","direction":"CREDIT","count":3,"total":18240.5,"transactions":[
        {"id":"bt1","paymentDate":"2026-11-14","title":"SKILLSFUTURE SINGAPORE","amount":12500,"direction":"CREDIT","type":"Grant","paymentType":"GIRO","paymentRef":"SSG-88123","invoiceNo":"INV-2026-1102","status":"RECORDED","rawDescription":"GIRO SKILLSFUTURE SINGAPORE\nTGS-2023012345 CLAIM","statementRef":"DBS Nov 2026"},
        {"id":"bt2","paymentDate":"2026-11-10","title":"","amount":"5240.50","direction":"CREDIT","type":"Course fee","status":"UNRECORDED","rawDescription":"FAST PAYMENT ACME PTE LTD\nPython for Finance","remarks":"Match to INV-2026-1088"},
        {"id":"bt3","paymentDate":"2026-11-03","title":"INTEREST","amount":500,"direction":"CREDIT","type":"Interest","status":"RECORDED"}]}"""

    private const val EXPENSES_BANK = """{"month":"2026-11","direction":"DEBIT","count":2,"total":3410,"transactions":[
        {"id":"bt4","paymentDate":"2026-11-12","title":"WOODS SQUARE RENT","amount":3200,"direction":"DEBIT","type":"Rent","paymentType":"GIRO","status":"RECORDED"},
        {"id":"bt5","paymentDate":"2026-11-05","title":"GOOGLE WORKSPACE","amount":210,"direction":"DEBIT","type":"Software","status":"UNRECORDED"}]}"""

    private const val STATEMENTS = """{"imports":[
        {"batchId":"b2","importedAt":"2026-11-16T05:21:55.243Z","from":"2026-11-01","to":"2026-11-16","credits":96,"debits":61,"creditTotal":104200.4,"debitTotal":"81200.10","statementRef":"DBS 072-xxxx Nov 2026"},
        {"batchId":"b1","importedAt":"2026-11-02T03:00:00.000Z","from":"2026-10-01","to":"2026-10-31","credits":176,"debits":110,"creditTotal":182400,"debitTotal":141250}]}"""

    private const val RECON_RUN = """{"id":"rr1","periodStart":"2026-10-01","periodEnd":"2026-10-31","status":"COMPLETED","bankCount":272,"qbCount":270,
        "matchedCount":268,"mismatchCount":1,"unmatchedBankCount":2,"unmatchedQbCount":1,"reviewedCount":0,"matchRate":"98.5","createdAt":"2026-11-02T03:00:00.000Z"}"""

    private val RECON_RUNS = """{"runs":[$RECON_RUN,
        {"id":"rr0","periodStart":"2026-09-01","periodEnd":"2026-09-30","status":"COMPLETED","bankCount":250,"qbCount":250,"matchedCount":250,"mismatchCount":0,
         "unmatchedBankCount":0,"unmatchedQbCount":0,"reviewedCount":0,"matchRate":100,"createdAt":"2026-10-02T03:00:00.000Z"}]}"""

    private val RECON_DETAIL = """{"run":$RECON_RUN,"items":[
        {"id":"ri1","status":"AMOUNT_MISMATCH","bankDate":"2026-10-14","bankAmount":"1250.00","bankDirection":"CREDIT","bankDescription":"FAST PAYMENT ACME PTE LTD","qbTxnType":"Payment","qbDate":"2026-10-14","qbAmount":"1200.00","qbDirection":"CREDIT","qbDocNumber":"1088","qbPayee":"Acme Pte Ltd","amountDifference":"50.00","dayDifference":0,"reviewed":false},
        {"id":"ri2","status":"UNMATCHED_BANK","bankDate":"2026-10-20","bankAmount":"88.20","bankDirection":"DEBIT","bankDescription":"NETS GRAB 1234","reviewed":false},
        {"id":"ri3","status":"UNMATCHED_QB","qbTxnType":"Expense","qbDate":"2026-10-28","qbAmount":"45.00","qbDirection":"DEBIT","qbDocNumber":"E-77","qbPayee":"Stationery Co","reviewed":true,"reviewNote":"Paid in cash"},
        {"id":"ri4","status":"MATCHED","bankDate":"2026-10-05","bankAmount":"3200.00","bankDirection":"DEBIT","bankDescription":"WOODS SQUARE RENT","qbTxnType":"Bill Payment","qbDate":"2026-10-05","qbAmount":"3200.00","qbDirection":"DEBIT","qbPayee":"Woods Square","reviewed":false}]}"""

    private const val TRAINERS = """{"count":5,"trainers":[
        {"id":"tr1","name":"TAN WEI MING","nickname":"Wei Ming","phone":"+65 9123 4567","email":"weiming.tan@example.com","trainerType":"ACLP","status":"Active","inTms":true,
         "trainingCerts":["ACLP","ACTA"],"certifications":["PMP","CCAR-F"],"skills":["Power BI","Python","Agile"],"education":"MSc Business Analytics, NUS",
         "financeBackground":true,"ibfFitDeclaration":true,"classesCount":34,"lastClassDate":"2026-10-28","courseTitles":["Data Analytics with Power BI"]},
        {"id":"tr2","name":"NUR AISYAH BINTE RAHMAN","phone":"+65 8234 5678","email":"aisyah@example.com","trainerType":"non-ACLP","status":"Active","inTms":true,
         "trainingCerts":["ACTA"],"certifications":["AWS Solutions Architect"],"skills":["Cloud","Docker"],"financeBackground":false,"ibfFitDeclaration":false,
         "classesCount":12,"lastClassDate":"2026-09-15","courseTitles":["AWS Cloud Practitioner"]},
        {"id":"tr4","name":"GOH SIEW LING","phone":"+65 8345 6789","email":"siewling.goh@example.com","trainerType":"ACLP","status":"Active","inTms":true,
         "trainingCerts":["ACLP"],"certifications":["Scrum Master"],"skills":["Agile","Leadership"],"financeBackground":false,"ibfFitDeclaration":false,
         "classesCount":8,"lastClassDate":"2026-10-02","courseTitles":["Agile Project Management"]},
        {"id":"tr5","name":"MUTHU KUMAR","email":"muthu.kumar@example.com","trainerType":"non-ACLP","status":"Active","inTms":false,
         "trainingCerts":[],"certifications":["CISSP"],"skills":["Cybersecurity"],"financeBackground":false,"ibfFitDeclaration":false,
         "classesCount":3,"lastClassDate":"2026-07-21","courseTitles":["Cybersecurity Essentials"]},
        {"id":"tr3","name":"LIM KAH HENG (DR)","email":"kh.lim@example.com","trainerType":"Applicant","status":"Applicant","inTms":false,
         "trainingCerts":["DACE"],"certifications":["CFA"],"skills":["Corporate Finance","Excel"],"financeBackground":true,"ibfFitDeclaration":false,
         "classesCount":0,"lastClassDate":null,"courseTitles":[]}
      ]}"""

    private const val TRAINER = """{"trainer":{"id":"tr1","name":"TAN WEI MING","nickname":"Wei Ming","nric":"S8123456D","phone":"+65 9123 4567",
        "email":"weiming.tan@example.com","secondaryEmail":"wm.tan@example.org","nationality":"Singaporean","linkedinUrl":"linkedin.com/in/example",
        "trainerType":"ACLP","status":"Active","inTms":true,"trainingCerts":["ACLP","ACTA"],"certifications":["PMP","CCAR-F","Tableau Desktop Specialist"],
        "skills":["Power BI","Python","Agile","Data Storytelling"],"education":"MSc Business Analytics, National University of Singapore",
        "experience":["Senior Data Analyst, DBS Bank (2016 - 2022)","Freelance trainer, analytics and BI (2022 - present)"],
        "summary":"Analytics trainer with ten years in banking data teams.","financeBackground":true,"financeEvidence":["DBS employment letter.pdf"],
        "ibfFitDeclaration":true,"ibfFitFiles":["IBF Fit and Proper - Tan Wei Ming.pdf"],"actaFolder":"TAN WEI MING","evidenceFiles":["ACLP cert.pdf","ACTA cert.pdf"],
        "courses":[{"title":"Data Analytics with Power BI","code":"TGS-2023012345","classes":21,"first":"2023-02-06","last":"2026-10-28"},
                   {"title":"Python for Finance","code":"TGS-2024056789","classes":13,"first":"2024-04-15","last":"2026-08-19"}],
        "recentClasses":[{"start":"2026-10-28","title":"Data Analytics with Power BI","run":42,"status":"Completed"},
                         {"start":"2026-08-19","title":"Python for Finance","run":"17","status":"Completed"}],
        "calendarClasses":[],"classesCount":34,"lastClassDate":"2026-10-28","adminNotes":null}}"""
}

