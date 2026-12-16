package com.tertiaryinfotech.hrportal.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tertiaryinfotech.hrportal.ui.theme.Brand
import kotlinx.coroutines.launch

/** The glassy card surface used across feature screens (iOS `Card`). */
@Composable
fun Card(
    modifier: Modifier = Modifier,
    padding: Int = 16,
    containerColor: Color = Brand.Surface,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(Brand.CardCorner.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(containerColor)
            .border(1.dp, Brand.Border, shape)
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(padding.dp),
        content = content,
    )
}

/** Small stat tile stacking icon, value, label and an optional [hint] line (iOS `StatTile`). */
@Composable
fun StatTile(
    value: String,
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tint: Color = Brand.Accent,
    onClick: (() -> Unit)? = null,
    hint: String? = null,
) {
    Card(modifier = modifier, onClick = onClick) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
            Text(value, color = Brand.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(label, color = Brand.TextSecondary, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (hint != null) Text(hint, color = Brand.TextMuted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Light status pill: pale tint with a matching stroke and label (web light pills, iOS `StatusPill`). */
@Composable
fun StatusPill(status: String) {
    val color = when (status.uppercase()) {
        "APPROVED", "PAID", "ACTIVE", "ACTIVATED" -> Brand.Green
        "PENDING", "ON_LEAVE", "UPCOMING" -> Brand.Amber
        "REJECTED", "CANCELLED", "TERMINATED", "RESIGNED", "EXPIRED" -> Brand.Red
        else -> Brand.Accent
    }
    StatusPill(statusLabel(status), color)
}

/** The same pill with its own [label] and [color] (probation and CCP, whose label comes from the server). */
@Composable
fun StatusPill(label: String, color: Color) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(color.copy(alpha = 0.10f))
            .border(1.dp, color.copy(alpha = 0.35f), CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(label, color = color, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** The pill colour of a probation / CCP tone. */
fun toneColor(tone: com.tertiaryinfotech.hrportal.data.ProbationTone): Color = when (tone) {
    com.tertiaryinfotech.hrportal.data.ProbationTone.AMBER -> Brand.Amber
    com.tertiaryinfotech.hrportal.data.ProbationTone.RED -> Brand.Red
    com.tertiaryinfotech.hrportal.data.ProbationTone.GREEN -> Brand.Green
    com.tertiaryinfotech.hrportal.data.ProbationTone.BLUE -> Brand.Accent
}

/** "PENDING" to "Pending", "ON_LEAVE" to "On Leave". */
private fun statusLabel(status: String): String =
    status.split('_', ' ').filter { it.isNotEmpty() }.joinToString(" ") { word ->
        word.lowercase().replaceFirstChar { it.uppercase() }
    }

@Composable
fun EmptyHint(icon: ImageVector, text: String) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(icon, contentDescription = null, tint = Brand.TextSecondary, modifier = Modifier.size(34.dp))
        Text(text, color = Brand.TextSecondary, fontSize = 14.sp, textAlign = TextAlign.Center)
    }
}

/** Async UI state machine: idle / loading / loaded / failed. Mirrors iOS LoadState. */
sealed interface LoadState<out T> {
    data object Idle : LoadState<Nothing>
    data object Loading : LoadState<Nothing>
    data class Loaded<T>(val value: T) : LoadState<T>
    data class Failed(val message: String) : LoadState<Nothing>
}

/**
 * A generic async-content container: shows a spinner, an error with retry, or content.
 * Kicks off [load] on first appearance when the state is Idle. Mirrors iOS AsyncContent.
 */
@Composable
fun <T> AsyncContent(
    state: LoadState<T>,
    load: suspend () -> Unit,
    content: @Composable (T) -> Unit,
) {
    LaunchedEffect(Unit) {
        if (state is LoadState.Idle) load()
    }
    when (state) {
        is LoadState.Idle, is LoadState.Loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Brand.TextPrimary)
            }
        }
        is LoadState.Failed -> {
            Column(
                modifier = Modifier.fillMaxSize().padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(Icons.Filled.WifiOff, contentDescription = null, tint = Brand.TextSecondary, modifier = Modifier.size(40.dp))
                Text(
                    state.message, color = Brand.TextSecondary, fontSize = 14.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(vertical = 14.dp),
                )
                val scope = rememberCoroutineScope()
                Button(
                    onClick = { scope.launch { load() } },
                    colors = ButtonDefaults.buttonColors(containerColor = Brand.Primary, contentColor = Color.White),
                ) { Text("Retry") }
            }
        }
        is LoadState.Loaded -> content(state.value)
    }
}

/** One figure in a [KpiStrip]. */
data class Kpi(
    val value: String,
    val label: String,
    val tint: Color = Brand.Accent,
    /** The figure that is the active filter: a tinted cell with an accent underline. */
    val selected: Boolean = false,
    val onClick: (() -> Unit)? = null,
)

/** A single compact card of 3–4 headline figures side by side (KPI-first, without four big tiles). */
@Composable
fun KpiStrip(items: List<Kpi>, modifier: Modifier = Modifier) {
    Card(modifier = modifier, padding = 0) {
        Row(modifier = Modifier.fillMaxWidth().height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
            items.forEachIndexed { i, k ->
                if (i > 0) Box(Modifier.padding(vertical = 14.dp).fillMaxHeight().width(1.dp).background(Brand.Border))
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .background(if (k.selected) Brand.SurfaceStrong else Color.Transparent)
                        .let { m -> k.onClick?.let { m.selectable(selected = k.selected, role = Role.Tab, onClick = it) } ?: m }
                        .padding(vertical = 14.dp, horizontal = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(k.value, color = if (k.selected) Brand.Accent else k.tint, fontWeight = FontWeight.Bold, fontSize = 20.sp, maxLines = 1)
                    Text(k.label, color = if (k.selected) Brand.TextPrimary else Brand.TextSecondary,
                        fontWeight = if (k.selected) FontWeight.SemiBold else FontWeight.Normal, fontSize = 11.sp, lineHeight = 14.sp, maxLines = 2, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
