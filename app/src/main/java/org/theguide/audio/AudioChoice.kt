package org.theguide.audio

import android.Manifest
import android.content.ContentUris
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import org.theguide.App
import parsers.vgr.vgrFileLanguage

/**
 * Recordings already on the phone, from other apps too: The Table app keeps them in Music/MessageAudio/<ISO3>/Sermons
 * as "[<ISO3>]<date code> <title> VGR.opus" (or .m4a). Android's media index finds them by name, without walking the
 * storage; it needs only the audio permission, asked once.
 */
object DeviceAudio {
    private val ctx get() = App.context.applicationContext

    val permission: String get() = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    val granted get() = ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** A content:// link to this sermon's recording in [iso3] elsewhere on the phone, opus first; null when none. */
    suspend fun find(iso3: String, dateCode: String): String? = withContext(Dispatchers.IO) {
        if (!granted) return@withContext null
        val uri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        runCatching {
            ctx.contentResolver.query(
                uri, arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME),
                "${MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?", arrayOf("%$dateCode %VGR.%"), null,
            )?.use { c ->
                val hits = buildList {
                    while (c.moveToNext()) {
                        val name = c.getString(1) ?: continue
                        if (vgrFileLanguage(name, dateCode).equals(iso3, true)) add(name to ContentUris.withAppendedId(uri, c.getLong(0)))
                    }
                }
                hits.sortedBy { !it.first.endsWith(".opus", true) }.firstOrNull()?.second?.toString()
            }
        }.getOrNull()
    }

    /** Lets the time-map reader open content:// recordings. */
    fun install() { parsers.vgr.TimeMaps.opener = { s -> if (s.startsWith("content://")) runCatching { ctx.contentResolver.openInputStream(Uri.parse(s)) }.getOrNull() else null } }
}

/** "Download or stream?", asked by [Audio.play] when a sermon isn't on the phone and no choice is remembered. */
object AudioChoice {
    enum class Pick { DOWNLOAD, STREAM }
    class Ask(val title: String, val answer: CompletableDeferred<Pair<Pick, Boolean>?>)

    /** The question being shown (the app's root draws it); null when none. */
    var asking by mutableStateOf<Ask?>(null); private set

    /** Downloads in progress, by sermon key, 0..1; [cancel] stops one. */
    val progress = mutableStateMapOf<String, Float>()
    val titles = mutableStateMapOf<String, String>()
    internal val jobs = mutableMapOf<String, Job>()
    internal val cancelled = mutableSetOf<String>()

    /** Asks and waits; null when dismissed. A remembered answer becomes the setting. */
    suspend fun ask(title: String): Pick? {
        asking?.answer?.complete(null)
        val a = Ask(title, CompletableDeferred())
        asking = a
        val got = try { a.answer.await() } finally { if (asking === a) asking = null }
        got?.let { (pick, remember) -> if (remember) org.theguide.data.Prefs.updateAudioMode(if (pick == Pick.DOWNLOAD) "download" else "stream") }
        return got?.first
    }

    fun answer(pick: Pick?, remember: Boolean) { asking?.answer?.complete(pick?.let { it to remember }) }

    fun cancel(key: String) { cancelled += key; jobs.remove(key)?.cancel(); progress.remove(key) }
}
