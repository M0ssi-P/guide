package org.theguide.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import org.theguide.audio.AudioChoice
import org.theguide.audio.DeviceAudio

/**
 * "Download or stream?" for a sermon that isn't on the device, and the downloads under way (with Cancel). Drawn once at
 * the app's root, on the phone and on the TV. The first time, it also asks to look through the phone's own recordings
 * (The Table app's), so those play straight away next time.
 */
@Composable
fun BoxScope.AudioChoiceSheet(tv: Boolean) {
    val ask = AudioChoice.asking
    val media = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    if (ask != null) {
        var remember by remember(ask) { mutableStateOf(false) }
        val first = remember { FocusRequester() }
        LaunchedEffect(ask) { if (tv) runCatching { first.requestFocus() } }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .55f)).press({ AudioChoice.answer(null, false) }, role = null), contentAlignment = Alignment.Center) {
            Column(
                Modifier.padding(24.dp).widthIn(max = 420.dp).fillMaxWidth().clip(RoundedCornerShape(26.dp)).background(C.Sheet).press({}, role = null).padding(22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                S("Listen to ${ask.title}", 22f, C.Ink)
                T("It isn’t on this ${if (tv) "TV" else "phone"} yet. Save it to listen offline, or stream it now.", 14f, C.Sub, lineHeight = 20f)
                val shape = RoundedCornerShape(24.dp)
                Box(
                    Modifier.fillMaxWidth().height(48.dp).focusRequester(first).choiceOrFocus(tv, shape, { AudioChoice.answer(AudioChoice.Pick.DOWNLOAD, remember) }).clip(shape).background(C.Gold),
                    contentAlignment = Alignment.Center,
                ) { T("Download for offline", 15f, C.OnGold, weight = 700) }
                Box(
                    Modifier.fillMaxWidth().height(48.dp).choiceOrFocus(tv, shape, { AudioChoice.answer(AudioChoice.Pick.STREAM, remember) }).clip(shape).background(white(.08f)),
                    contentAlignment = Alignment.Center,
                ) { T("Stream", 15f, C.Ink, weight = 600) }
                Row(
                    Modifier.fillMaxWidth().choiceOrFocus(tv, RoundedCornerShape(12.dp), { remember = !remember }, Role.Checkbox).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(Modifier.size(20.dp).clip(RoundedCornerShape(6.dp)).background(if (remember) C.Gold else white(.12f)), contentAlignment = Alignment.Center) {
                        if (remember) Ico(Icons.Tick, 12f, C.OnGold)
                    }
                    T("Remember my choice (change it in Settings)", 13f, C.Soft)
                }
                if (!DeviceAudio.granted) T(
                    "Have recordings from The Table app? Let me look for them",
                    13f, C.Gold, Modifier.choiceOrFocus(tv, RoundedCornerShape(12.dp), { media.launch(DeviceAudio.permission) }).padding(vertical = 4.dp),
                )
            }
        }
    }
    // downloads under way
    val downloads = AudioChoice.progress.entries.toList()
    if (downloads.isNotEmpty()) Column(Modifier.align(Alignment.TopCenter).padding(top = 40.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        downloads.forEach { (key, p) ->
            Row(
                Modifier.clip(RoundedCornerShape(20.dp)).background(C.Sheet).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(C.Gold))
                T("Saving ${AudioChoice.titles[key] ?: "the sermon"} · ${(p * 100).toInt()}%", 13f, C.Ink, maxLines = 1)
                val shape = RoundedCornerShape(16.dp)
                Box(Modifier.height(32.dp).choiceOrFocus(tv, shape, { AudioChoice.cancel(key) }).clip(shape).background(white(.08f)).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                    T("Cancel", 12.5f, C.Coral, weight = 600)
                }
            }
        }
    }
}
