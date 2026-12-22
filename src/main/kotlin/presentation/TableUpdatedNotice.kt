package presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import components.global.PingDot
import components.global.rise
import ui.screens.thisweek.hand
import ui.theme.LocalTheme

/** After the background check brought a Table language up to date: a pill like [BackToPresentation]'s, closed on click. */
@Composable
fun TableUpdatedNotice(modifier: Modifier = Modifier) {
    val langs = live.TableUpdates.updated
    if (langs.isEmpty()) return
    val theme = LocalTheme.current
    Row(
        modifier.rise().height(40.dp).clip(CircleShape).background(theme.colors.popupLayer).border(1.dp, theme.colors.primary.copy(alpha = 0.5f), CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Close") { langs.clear() }.hand()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PingDot(theme.colors.primary, active = true)
        Text("The Table has been updated · ${langs.joinToString(", ")}", color = theme.colors.primaryText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
        Text("✕", color = theme.colors.primaryText.copy(alpha = 0.6f), fontSize = 12.sp)
    }
}
