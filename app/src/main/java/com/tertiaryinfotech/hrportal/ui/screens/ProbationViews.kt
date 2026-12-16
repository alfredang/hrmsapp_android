package com.tertiaryinfotech.hrportal.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tertiaryinfotech.hrportal.data.Ccp
import com.tertiaryinfotech.hrportal.data.HrmsApi
import com.tertiaryinfotech.hrportal.data.Probation
import com.tertiaryinfotech.hrportal.data.ProbationResponse
import com.tertiaryinfotech.hrportal.data.ProbationText
import com.tertiaryinfotech.hrportal.data.ProbationTone
import com.tertiaryinfotech.hrportal.ui.components.BannerKind
import com.tertiaryinfotech.hrportal.ui.components.Card
import com.tertiaryinfotech.hrportal.ui.components.StatusBanner
import com.tertiaryinfotech.hrportal.ui.components.StatusPill
import com.tertiaryinfotech.hrportal.ui.components.TintButton
import com.tertiaryinfotech.hrportal.ui.components.toneColor
import com.tertiaryinfotech.hrportal.ui.theme.Brand
import com.tertiaryinfotech.hrportal.util.Fmt
import kotlinx.coroutines.launch
import kotlin.coroutines.cancellation.CancellationException

// Probation and the Career Conversion Programme (Alfred, 16 Dec 2026). The server sends the phase, the dates, the
// label and one ready-made sentence; these blocks only lay them out. Used by My Profile and Team → a person.

/** Heading with the status pill on the right. */
@Composable
private fun BlockHeader(title: String, pill: String?, tone: ProbationTone?) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(title, color = Brand.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.weight(1f))
        if (pill != null) StatusPill(pill, if (tone != null) toneColor(tone) else Brand.TextSecondary)
    }
}

@Composable
private fun DateLine(label: String, day: String?) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(label, color = Brand.TextSecondary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(Fmt.date(day), color = Brand.TextPrimary, fontWeight = FontWeight.Medium, fontSize = 15.sp)
    }
}

@Composable
private fun DetailText(text: String) {
    if (text.isNotBlank()) Text(text, color = Brand.TextSecondary, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
}

/** Probation: the label as a coloured pill, start and end dates, and the server's sentence. */
@Composable
fun ProbationBlock(p: Probation) {
    Column(modifier = Modifier.testTag("probation.block"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BlockHeader("Probation", p.pillLabel.takeIf { p.shown }, p.tone)
        if (p.shown) {
            if (p.start != null) DateLine("Start", p.start)
            if (p.end != null) DateLine("End", p.end)
        }
        DetailText(p.detail)
    }
}

/** Career Conversion Programme: label, start, end and the server's sentence. */
@Composable
fun CcpBlock(c: Ccp) {
    Column(modifier = Modifier.testTag("ccp.block"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BlockHeader("Career Conversion Programme", c.pillLabel, if (c.over) null else ProbationTone.BLUE)
        if (c.start != null) DateLine("Start", c.start)
        if (c.end != null) DateLine("End", c.end)
        DetailText(c.detail)
    }
}

/**
 * Team → a person: the "Probation and CCP" card. Status pill, dates and sentence; for an admin ([canAct], role
 * ADMIN: the server refuses anyone else) Pass / Fail while a decision is open and the CCP switch. Fail asks first,
 * because it terminates the account. After each call the card shows the server's answer; a refusal shows its
 * `error`. Hidden for interns and directors not on CCP, for anyone the server refuses, and on an older server.
 */
@Composable
fun ProbationCcpCard(employeeId: String, canAct: Boolean) {
    var data by remember(employeeId) { mutableStateOf<ProbationResponse?>(null) }
    var busy by remember(employeeId) { mutableStateOf<String?>(null) }
    var error by remember(employeeId) { mutableStateOf<String?>(null) }
    var confirmFail by remember(employeeId) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(employeeId) {
        try {
            data = HrmsApi.probation(employeeId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // 404 on an older server, 403 for a non-admin approver: no card.
        }
    }

    val d = data?.takeIf { it.showsCard } ?: return
    val probation = d.probation
    val ccp = d.ccp

    fun run(what: String, call: suspend () -> ProbationResponse) {
        if (busy != null) return
        busy = what; error = null
        scope.launch {
            try {
                data = call()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = e.message ?: "Could not save the change."
            } finally {
                busy = null
            }
        }
    }

    Card(modifier = Modifier.testTag("records.probation")) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Probation and CCP", color = Brand.TextSecondary, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            error?.let { StatusBanner(BannerKind.Error, it) }

            if (probation != null && probation.applies) {
                ProbationBlock(probation)
                if (!probation.decidedBy.isNullOrBlank() && probation.decidedAt != null) {
                    Text(
                        "Decided by ${probation.decidedBy} on ${Fmt.date(probation.decidedAt)}",
                        color = Brand.TextMuted, fontSize = 12.sp,
                    )
                }
                if (canAct && probation.canDecide) {
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TintButton(
                            "Pass probation", Icons.Filled.CheckCircle, Brand.Green, busy == "pass",
                            Modifier.weight(1f).testTag("records.probation.pass"),
                        ) { run("pass") { HrmsApi.decideProbation(employeeId, pass = true) } }
                        TintButton(
                            "Fail probation", Icons.Filled.Cancel, Brand.Red, busy == "fail",
                            Modifier.weight(1f).testTag("records.probation.fail"),
                        ) { if (busy == null) confirmFail = true }
                    }
                }
            }

            if (ccp != null && (ccp.ccp || canAct)) {
                if (probation?.applies == true) Box(Modifier.fillMaxWidth().height(1.dp).background(Brand.Border))
                if (ccp.ccp) CcpBlock(ccp)
                if (canAct) {
                    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("On the CCP", color = Brand.TextPrimary, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                            Text("Career Conversion Programme: one year from the start date.", color = Brand.TextSecondary, fontSize = 12.sp)
                        }
                        Switch(
                            checked = ccp.ccp,
                            enabled = busy == null,
                            onCheckedChange = { on -> run("ccp") { HrmsApi.setCcp(employeeId, on) } },
                            colors = SwitchDefaults.colors(checkedTrackColor = Brand.Primary),
                            modifier = Modifier.testTag("records.probation.ccp"),
                        )
                    }
                }
            }
        }
    }

    if (confirmFail) {
        AlertDialog(
            onDismissRequest = { confirmFail = false },
            title = { Text("Fail probation?") },
            text = { Text(ProbationText.failWarning(d.name)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmFail = false
                    run("fail") { HrmsApi.decideProbation(employeeId, pass = false) }
                }) { Text("Fail and terminate", color = Brand.Red, fontWeight = FontWeight.SemiBold) }
            },
            dismissButton = { TextButton(onClick = { confirmFail = false }) { Text("Cancel") } },
        )
    }
}
