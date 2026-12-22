package presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.Icon
import androidx.compose.material.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.composables.projectorIcon
import components.global.PingDot
import components.global.rise
import navigation.LocalTabs
import navigation.Screen
import ui.screens.thisweek.hand
import ui.theme.LocalTheme

/** While the screens are showing something, a way back to the presentation controls from any other page. */
@Composable
fun BackToPresentation(modifier: Modifier = Modifier) {
    val theme = LocalTheme.current
    val windows = LocalWindowController.current
    val nav = LocalTabs.current.current
    val live by live.LiveHost.running
    if (!(windows.presentation || live) || nav.current == Screen.Projection) return
    Row(
        modifier.rise().height(40.dp).clip(CircleShape).background(theme.colors.popupLayer).border(1.dp, theme.colors.primary.copy(alpha = 0.5f), CircleShape)
            .clickable(role = Role.Button, onClickLabel = "Back to the presentation") { nav.navigate(Screen.Projection) }.hand()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        PingDot(theme.colors.primary, active = true)
        Icon(projectorIcon(theme.colors.primaryText), null, tint = Color.Unspecified, modifier = Modifier.size(16.dp))
        Text(
            if (ProjectionDeck.title.isNotBlank()) "Presenting · ${ProjectionDeck.title}" else "Back to the presentation",
            color = theme.colors.primaryText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1
        )
    }
}
