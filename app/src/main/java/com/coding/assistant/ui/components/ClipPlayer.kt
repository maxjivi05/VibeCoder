package com.coding.assistant.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.view.Surface
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.coding.assistant.R
import com.coding.assistant.ui.theme.Accent
import com.coding.assistant.ui.theme.ControlShape
import com.coding.assistant.ui.theme.TextPrimary
import com.coding.assistant.ui.theme.TextTertiary
import com.coding.assistant.voice.Transcriber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

object ClipTypes {
    private val SOUND = setOf("wav", "mp3", "m4a", "aac", "ogg", "oga", "opus", "flac", "amr")
    private val VIDEO = setOf("mp4", "m4v", "webm", "mkv", "3gp", "mov")

    private fun typeOf(path: String) = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()

    fun isVideo(path: String): Boolean = typeOf(path) in VIDEO

    fun isClip(path: String): Boolean = isVideo(path) || typeOf(path) in SOUND
}

private class ClipInfo(val durationMs: Long, val ratio: Float, val poster: Bitmap?)

private class ClipPlayer(context: Context, private val file: File) {
    var playing by mutableStateOf(false)
        private set
    var started by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var position by mutableLongStateOf(0L)
        private set

    private val sound = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { if (it < 0) pause() }.build()
    private var player: MediaPlayer? = null
    private var ready = false
    private var wanted = false
    private var surface: Surface? = null

    fun toggle() = if (playing || wanted) pause() else play()

    private fun play() {
        current?.takeIf { it !== this }?.pause()
        current = this
        wanted = true
        failed = false
        if (player == null) open() else if (ready) begin()
    }

    private fun open() {
        ready = false
        val made = MediaPlayer()
        player = made
        try {
            made.setAudioAttributes(attributes)
            made.setDataSource(file.path)
            made.setSurface(surface)
            made.setOnPreparedListener {
                ready = true
                if (position > 0) it.seekTo(position, MediaPlayer.SEEK_CLOSEST)
                if (wanted) begin()
            }
            made.setOnCompletionListener {
                stopped()
                position = 0
                it.seekTo(0, MediaPlayer.SEEK_CLOSEST)
            }
            made.setOnErrorListener { _, _, _ ->
                fail()
                true
            }
            made.prepareAsync()
        } catch (_: Exception) {
            fail()
        }
    }

    private fun begin() {
        if (sound.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return stopped()
        player?.start()
        started = true
        playing = true
    }

    fun pause() {
        if (playing) player?.pause()
        stopped()
    }

    private fun stopped() {
        wanted = false
        playing = false
        sound.abandonAudioFocusRequest(focus)
    }

    private fun fail() {
        release()
        failed = true
    }

    fun seek(ms: Long) {
        position = ms
        if (ready) player?.seekTo(ms, MediaPlayer.SEEK_CLOSEST)
    }

    fun follow() {
        if (playing) position = player?.currentPosition?.toLong() ?: position
    }

    fun show(on: Surface?) {
        surface?.takeIf { it !== on }?.release()
        surface = on
        player?.setSurface(on)
    }

    fun release() {
        stopped()
        ready = false
        started = false
        player?.release()
        player = null
        if (current === this) current = null
    }

    private companion object {
        var current: ClipPlayer? = null
    }
}

private fun describe(file: File): ClipInfo {
    val reader = MediaMetadataRetriever()
    return try {
        reader.setDataSource(file.path)
        fun number(key: Int) = reader.extractMetadata(key)?.toLongOrNull() ?: 0
        val turned = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
        val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        val ratio = if (width <= 0 || height <= 0) 0f else if (turned) height.toFloat() / width else width.toFloat() / height
        ClipInfo(number(MediaMetadataRetriever.METADATA_KEY_DURATION), ratio, if (ratio > 0) reader.getFrameAtTime(0) else null)
    } catch (_: Exception) {
        ClipInfo(0, 0f, null)
    } finally {
        reader.release()
    }
}

@Composable
fun ClipCard(file: File, modifier: Modifier = Modifier, onOpen: (() -> Unit)? = null) {
    val context = LocalContext.current.applicationContext
    val stamp = remember(file) { file.lastModified() }
    val player = remember(file, stamp) { ClipPlayer(context, file) }
    val info by produceState<ClipInfo?>(null, file, stamp) { value = withContext(Dispatchers.IO) { describe(file) } }
    DisposableEffect(player) { onDispose { player.release() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.pause() }
    LaunchedEffect(player, player.playing) {
        while (player.playing) {
            player.follow()
            delay(FOLLOW_MS)
        }
    }
    AppCard(modifier) {
        val ratio = info?.ratio ?: 0f
        if (ClipTypes.isVideo(file.name) && ratio > 0) ClipPicture(player, info?.poster, ratio)
        Row(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(player::toggle) {
                Icon(
                    if (player.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    stringResource(if (player.playing) R.string.pause else R.string.play), tint = Accent, modifier = Modifier.size(28.dp),
                )
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(file.name, style = MaterialTheme.typography.titleSmall, color = TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val length = info?.durationMs ?: 0
                if (length > 0) {
                    Slider(
                        player.position.toFloat().coerceIn(0f, length.toFloat()), { player.seek(it.toLong()) },
                        Modifier.fillMaxWidth().height(28.dp), valueRange = 0f..length.toFloat(),
                    )
                }
                Text(
                    if (player.failed) stringResource(R.string.play_failed) else "${Transcriber.clock(player.position)} / ${Transcriber.clock(length)}",
                    style = MaterialTheme.typography.labelSmall, color = TextTertiary,
                )
            }
            if (onOpen != null) {
                IconButton(onOpen) { Icon(Icons.AutoMirrored.Filled.OpenInNew, stringResource(R.string.open), tint = TextTertiary, modifier = Modifier.size(18.dp)) }
            }
        }
    }
}

@Composable
private fun ClipPicture(player: ClipPlayer, poster: Bitmap?, ratio: Float) {
    Box(Modifier.fillMaxWidth().heightIn(max = 360.dp).background(Color.Black).clickable(onClick = player::toggle), contentAlignment = Alignment.Center) {
        Box(Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = ratio < 1f).clip(ControlShape), contentAlignment = Alignment.Center) {
            AndroidView(
                { context ->
                    TextureView(context).apply {
                        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) = player.show(Surface(texture))
                            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
                            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
                            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                                player.show(null)
                                return true
                            }
                        }
                    }
                },
                Modifier.fillMaxSize(),
            )
            if (!player.started && poster != null) Image(remember(poster) { poster.asImageBitmap() }, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            if (!player.playing) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(32.dp))
                }
            }
        }
    }
}

private const val FOLLOW_MS = 100L
