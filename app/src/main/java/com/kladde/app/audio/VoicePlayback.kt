package com.kladde.app.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.kladde.app.R
import com.kladde.app.design.DesignGlyph
import com.kladde.app.design.DesignIcon
import com.kladde.app.design.KladdeSpacing
import com.kladde.app.design.KladdeTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

private class VoicePlayer(
    context: Context,
) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val attributes =
        AudioAttributes
            .Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
    private val focus =
        AudioFocusRequest
            .Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(attributes)
            .setOnAudioFocusChangeListener { if (it < 0) pause() }
            .build()
    private var player: MediaPlayer? = null
    private var data: MemoryVoiceSource? = null
    private var disposed = false
    private var focused = false
    var preparing by mutableStateOf(false)
        private set
    var playing by mutableStateOf(false)
        private set
    var error by mutableStateOf(false)
        private set
    var duration by mutableStateOf(0L)
        private set
    var position by mutableStateOf(0L)
        private set

    fun beginLoad() {
        error = false
        preparing = true
    }

    fun load(source: MemoryVoiceSource) {
        if (disposed) {
            source.close()
            return
        }
        data = source
        val device = MediaPlayer()
        player = device
        device.setAudioAttributes(attributes)
        device.setDataSource(source)
        device.setOnPreparedListener {
            if (player !== device) return@setOnPreparedListener
            duration = device.duration.coerceAtLeast(0).toLong()
            preparing = false
            play()
        }
        device.setOnCompletionListener {
            if (player === device) {
                playing = false
                position = 0
                device.seekTo(0L, MediaPlayer.SEEK_CLOSEST)
                abandonFocus()
            }
        }
        device.setOnErrorListener { _, _, _ ->
            if (player === device) fail()
            true
        }
        device.prepareAsync()
    }

    fun hasPlayer() = player != null

    fun play() {
        val device = player ?: return
        if (preparing || disposed) return
        try {
            if (!focused) {
                focused = manager?.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                if (!focused) {
                    fail()
                    return
                }
            }
            device.start()
            playing = true
        } catch (_: IllegalStateException) {
            fail()
        }
    }

    fun pause() {
        if (playing) {
            tick()
            runCatching { player?.pause() }
            playing = false
        }
        abandonFocus()
    }

    fun tick() {
        if (playing) runCatching { player?.currentPosition?.toLong() }.getOrNull()?.let { position = it }
    }

    fun seek(ms: Long) {
        val device = player ?: return
        if (preparing || duration <= 0) return
        try {
            position = ms.coerceIn(0, duration)
            device.seekTo(position, MediaPlayer.SEEK_CLOSEST)
        } catch (_: IllegalStateException) {
            fail()
        }
    }

    fun fail() {
        reset()
        error = true
    }

    fun close() {
        disposed = true
        reset()
    }

    private fun reset() {
        abandonFocus()
        val device = player
        player = null
        runCatching { device?.release() }
        data?.close()
        data = null
        preparing = false
        playing = false
        duration = 0
        position = 0
    }

    private fun abandonFocus() {
        if (focused) manager?.abandonAudioFocusRequest(focus)
        focused = false
    }
}

internal fun voiceTime(durationMs: Long) = (durationMs / 60_000).toString() + ":" + (durationMs / 1_000 % 60).toString().padStart(2, '0')

@Composable
internal fun VoicePlayback(
    key: Any,
    durationMs: Long,
    open: suspend () -> MemoryVoiceSource,
    remove: (() -> Unit)? = null,
    presentation: VaultVoiceNotes,
    compact: Boolean = false,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val player = remember(context, key) { VoicePlayer(context.applicationContext) }
    var drag by remember(player) { mutableStateOf<Float?>(null) }
    DisposableEffect(player, presentation) {
        val registration = presentation.registerPlayback(player::close)
        val noisy =
            object : BroadcastReceiver() {
                override fun onReceive(
                    context: Context,
                    intent: Intent,
                ) {
                    if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) player.pause()
                }
            }
        ContextCompat.registerReceiver(
            context,
            noisy,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        onDispose {
            registration.close()
            context.unregisterReceiver(noisy)
            player.close()
        }
    }
    LaunchedEffect(player.playing) {
        while (player.playing) {
            player.tick()
            delay(175)
        }
    }
    val playableDuration = player.duration.takeIf { it > 0 } ?: durationMs
    val seekLabel = stringResource(R.string.voice_seek)
    val playLabel =
        stringResource(
            when {
                player.preparing -> R.string.voice_loading
                player.playing -> R.string.voice_pause
                player.error -> R.string.voice_retry_play
                else -> R.string.voice_play
            },
        )
    val time =
        stringResource(
            R.string.voice_playback_time,
            voiceTime(player.position),
            if (playableDuration > 0) voiceTime(playableDuration) else "–",
        )
    val toggle: () -> Unit = {
        when {
            player.playing -> {
                player.pause()
            }

            player.hasPlayer() -> {
                player.play()
            }

            else -> {
                player.beginLoad()
                scope.launch {
                    try {
                        val source = open()
                        try {
                            ensureActive()
                            player.load(source)
                        } catch (error: Throwable) {
                            source.close()
                            throw error
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        player.fail()
                    } catch (_: OutOfMemoryError) {
                        player.fail()
                    }
                }
            }
        }
    }
    val seek: @Composable (Modifier) -> Unit = { modifier ->
        Slider(
            value = drag ?: player.position.toFloat().coerceIn(0f, playableDuration.coerceAtLeast(1).toFloat()),
            onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let { player.seek(it.toLong()) }
                drag = null
            },
            valueRange = 0f..playableDuration.coerceAtLeast(1).toFloat(),
            enabled = player.hasPlayer() && !player.preparing,
            modifier = modifier.semantics { contentDescription = seekLabel },
        )
    }
    Column(Modifier.fillMaxWidth()) {
        if (compact) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.Top,
            ) {
                IconButton(
                    enabled = !player.preparing,
                    onClick = toggle,
                    modifier =
                        Modifier
                            .size(KladdeSpacing.minTouchTarget)
                            .semantics { contentDescription = playLabel },
                ) {
                    Box(
                        Modifier.size(40.dp).background(KladdeTheme.colors.wash, CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (player.preparing) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        } else {
                            DesignGlyph(if (player.playing) DesignIcon.Pause else DesignIcon.Play, size = 20.dp)
                        }
                    }
                }
                Column(Modifier.weight(1f)) {
                    seek(Modifier.fillMaxWidth())
                    Text(time, style = KladdeTheme.typography.monoMeta, color = KladdeTheme.colors.secondaryText)
                }
            }
            if (player.preparing) Text(playLabel, color = KladdeTheme.colors.secondaryText, style = KladdeTheme.typography.secondary)
            if (player.error) Text(stringResource(R.string.voice_unavailable), color = KladdeTheme.colors.secondaryText)
            if (remove != null) TextButton(onClick = remove) { Text(stringResource(R.string.voice_remove)) }
        } else {
            Text(time)
            if (player.error) Text(stringResource(R.string.voice_unavailable))
            seek(Modifier)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(enabled = !player.preparing, onClick = toggle) { Text(playLabel) }
                if (remove != null) TextButton(onClick = remove) { Text(stringResource(R.string.voice_remove)) }
            }
        }
    }
}
