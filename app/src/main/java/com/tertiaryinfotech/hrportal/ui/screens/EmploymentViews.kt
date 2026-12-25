package com.tertiaryinfotech.hrportal.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tertiaryinfotech.hrportal.data.MyEmployment
import com.tertiaryinfotech.hrportal.ui.components.Card
import com.tertiaryinfotech.hrportal.ui.theme.Brand

/** Home (staff, interns, accountants): the person's own employment details (Alfred, 26 Dec 2026). */
@Composable
internal fun MyEmploymentCard(e: MyEmployment) {
    val rows = e.rows()
    Card {
        Text(
            "My Employment", color = Brand.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 17.sp,
            modifier = Modifier.padding(bottom = 4.dp).testTag("employment.card"),
        )
        rows.forEachIndexed { i, (label, value) -> Detail(label, value, last = i == rows.lastIndex) }
    }
}

/** Job responsibilities as bullet points, read only (an admin edits them on the web). */
@Composable
internal fun JobResponsibilitiesCard(title: String?, items: List<String>) {
    Card {
        Column(
            modifier = Modifier.fillMaxWidth().testTag("employment.responsibilities"),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Job Responsibilities", color = Brand.TextPrimary, fontWeight = FontWeight.SemiBold, fontSize = 17.sp)
            if (!title.isNullOrBlank()) Text(title, color = Brand.TextSecondary, fontSize = 15.sp)
            if (items.isEmpty()) Text("None listed yet.", color = Brand.TextSecondary, fontSize = 15.sp)
            items.forEach { item ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("\u2022", color = Brand.TextPrimary, fontSize = 15.sp)
                    Text(item, color = Brand.TextPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}
