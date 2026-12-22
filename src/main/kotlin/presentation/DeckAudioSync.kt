package presentation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.mossip.auraplayer.engine.PlayerState
import parsers.vgr.toTimeline
import player.LocalPlayer
import player.LocalPlayerState
import ui.screens.projection.cumulativeShares

/**
 * Moves the deck with the sermon recording. It sits at the app's root, not on the Projection screen,
 * so the projector windows and live listeners keep following the audio on any page or tab.
 */
@Composable
fun DeckAudioSync() {
    val deck = ProjectionDeck
    val engine = LocalPlayerState.current
    val globalPlayer = LocalPlayer.current
    val nowPlaying by globalPlayer.nowPlaying.collectAsState()
    val playerState by engine.playerState.collectAsState()
    val currentTime by engine.currentTime.collectAsState()
    val duration by engine.duration.collectAsState()

    val playing = deck.source == DeckSource.TABLE && deck.sermon != null &&
        nowPlaying?.id == deck.sermon?.stringId && playerState == PlayerState.PLAYING
    val shares = remember(deck.items) { cumulativeShares(deck.items) }
    // Table segments carry start/end seconds; a few untimed sentences shouldn't throw the whole deck back to the estimate
    val timed = remember(deck.items) { isTimed(deck.items) }

    LaunchedEffect(currentTime, playing, deck.followAudio) {
        if (!playing || !deck.followAudio || duration <= 0) return@LaunchedEffect
        if (timed) {
            // segment timings are on the Table timeline; this recording's map (if any) converts its time onto it
            val map = parsers.vgr.TimeMaps.get(nowPlaying?.url)
            val (i, p) = locateTime(deck.items, map.toTimeline(currentTime), map.toTimeline(duration))
            deck.index = i
            deck.progress = p
            return@LaunchedEffect
        }
        val f = (currentTime / duration).toFloat()
        val i = shares.indexOfFirst { it >= f }
        if (i < 0) return@LaunchedEffect
        val start = shares.getOrNull(i - 1) ?: 0f
        deck.index = i
        deck.progress = ((f - start) / (shares[i] - start).coerceAtLeast(1e-6f)).coerceIn(0f, 1f)
    }
}
