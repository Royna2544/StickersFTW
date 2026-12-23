package com.royna.stickersftw.ui.components

import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.AudioAttributes
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import com.royna.stickersftw.R
import com.royna.stickersftw.model.StickerSound
import com.royna.stickersftw.model.StickerSoundSource
import java.io.File

/** The sound a sticker plays in WhatsApp: none, its own clip's, or a file's.
 *
 * The clip option only appears for a video that has audio. Stickers from
 * Telegram never do, and an option that can only fail is worse than none. */
@Composable
fun StickerSoundSection(
    rowId: Long,
    sound: StickerSound?,
    enabled: Boolean,
    clipHasSound: suspend () -> Boolean,
    whatsappPlaysSounds: Boolean,
    onPickFile: () -> Unit,
    onUseClip: () -> Unit,
    onClear: () -> Unit,
) {
    // The sticker's own clip sound is proof enough while the file is checked,
    // so an existing choice does not blink into place.
    val offerClip by produceState(sound?.source == StickerSoundSource.Clip, rowId) {
        value = clipHasSound() || sound?.source == StickerSoundSource.Clip
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.sticker_sound_title),
                style = MaterialTheme.typography.titleMedium,
            )
            if (sound != null) SoundPreviewButton(sound.path)
        }
        Column(modifier = Modifier.selectableGroup()) {
            SoundOption(
                label = stringResource(R.string.sticker_sound_none),
                selected = sound == null,
                enabled = enabled,
                onClick = { if (sound != null) onClear() },
            )
            if (offerClip) {
                val selected = sound?.source == StickerSoundSource.Clip
                SoundOption(
                    label = stringResource(R.string.sticker_sound_clip),
                    selected = selected,
                    enabled = enabled,
                    onClick = { if (!selected) onUseClip() },
                )
            }
            SoundOption(
                label = stringResource(R.string.sticker_sound_file),
                detail = sound?.takeIf { it.source == StickerSoundSource.File }?.label,
                selected = sound?.source == StickerSoundSource.File,
                enabled = enabled,
                // Works when already selected too: that is how one file is
                // swapped for another.
                onClick = onPickFile,
            )
        }
        Text(
            stringResource(
                if (whatsappPlaysSounds) R.string.sticker_sound_body else R.string.sticker_sound_unsupported,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SoundOption(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    detail: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = null, enabled = enabled)
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis,
                )
            }
        }
    }
}

/** Plays the encoded sound itself, so what is heard here is what WhatsApp
 * gets. */
@OptIn(UnstableApi::class)
@Composable
private fun SoundPreviewButton(path: String) {
    val context = LocalContext.current
    var isPlaying by remember(path) { mutableStateOf(false) }
    val player = remember(path) {
        ExoPlayer.Builder(context).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setMediaItem(MediaItem.fromUri(Uri.fromFile(File(path))))
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(playing: Boolean) {
                isPlaying = playing
            }
        }
        player.addListener(listener)
        onDispose(player::release)
    }
    LifecycleStartEffect(player) {
        onStopOrDispose { player.pause() }
    }
    IconButton(
        onClick = {
            if (isPlaying) {
                player.pause()
            } else {
                player.seekTo(0L)
                player.prepare()
                player.play()
            }
        },
    ) {
        Icon(
            if (isPlaying) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
            contentDescription = stringResource(
                if (isPlaying) R.string.sticker_sound_stop else R.string.sticker_sound_play,
            ),
        )
    }
}
