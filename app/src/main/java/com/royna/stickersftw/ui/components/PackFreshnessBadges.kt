package com.royna.stickersftw.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Create
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.royna.stickersftw.R
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.model.StickerPack
import com.royna.stickersftw.model.TelegramFreshnessState
import com.royna.stickersftw.model.WhatsappFreshnessState
import com.royna.stickersftw.ui.theme.PositiveGreen

/** Compact, explicit publish-state badges shared by pack cards and detail. */
@Composable
fun WhatsappFreshnessBadge(
    state: WhatsappFreshnessState,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(
        when (state) {
            WhatsappFreshnessState.NotAdded -> R.string.freshness_whatsapp_not_added
            WhatsappFreshnessState.Current -> R.string.freshness_whatsapp_current
            WhatsappFreshnessState.NeedsRefresh -> R.string.freshness_whatsapp_needs_refresh
        },
    )
    val (statusIcon, color) = when (state) {
        WhatsappFreshnessState.NotAdded -> Icons.Rounded.RemoveCircleOutline to
            MaterialTheme.colorScheme.onSurfaceVariant
        WhatsappFreshnessState.Current -> Icons.Rounded.Check to PositiveGreen
        WhatsappFreshnessState.NeedsRefresh -> Icons.Rounded.Refresh to MaterialTheme.colorScheme.error
    }
    TargetFreshnessBadge(
        label = label,
        statusIcon = statusIcon,
        color = color,
        modifier = modifier,
    )
}

/** Show the source first, then the destinations whose status we track. */
@Composable
internal fun PackPlatformBadges(pack: StickerPack) {
    if (pack.origin == PackOrigin.Created) {
        NeutralBadge(stringResource(R.string.pack_created_here), Icons.Rounded.Create)
    }
    if (pack.isCustomSelection) CustomSelectionTag()
    TelegramPackBadge(pack)
    WhatsappFreshnessBadge(pack.whatsappFreshness)
}

/** Marks a pack made from hand-picked stickers, next to a title that no longer
 * says so. Text only, so it still fits beside a pinned card's thumbnail. */
@Composable
internal fun CustomSelectionTag(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
        contentColor = badgeTextColor(MaterialTheme.colorScheme.primary),
        shape = RoundedCornerShape(100.dp),
    ) {
        Text(
            text = stringResource(R.string.pack_custom_tag),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun TelegramSourceBadge(modifier: Modifier = Modifier) {
    TargetFreshnessBadge(
        label = stringResource(R.string.telegram_imported),
        statusIcon = Icons.AutoMirrored.Rounded.Send,
        color = MaterialTheme.colorScheme.secondary,
        modifier = modifier,
    )
}

@Composable
internal fun WhatsappPartsBadge(parts: List<StickerPack>) {
    val first = parts.first().whatsappFreshness
    if (parts.all { it.whatsappFreshness == first }) {
        WhatsappFreshnessBadge(first)
        return
    }
    val stale = parts.count { it.whatsappFreshness == WhatsappFreshnessState.NeedsRefresh }
    val label = if (stale > 0) {
        stringResource(R.string.pack_parts_whatsapp_needs_refresh, stale, parts.size)
    } else {
        val current = parts.count { it.whatsappFreshness == WhatsappFreshnessState.Current }
        stringResource(R.string.pack_parts_whatsapp_added, current, parts.size)
    }
    TargetFreshnessBadge(
        label = label,
        statusIcon = if (stale > 0) Icons.Rounded.Refresh else Icons.Rounded.Schedule,
        color = if (stale > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier,
    )
}

@Composable
fun TelegramPackBadge(
    pack: StickerPack,
    modifier: Modifier = Modifier,
) {
    // An import has a Telegram source, independent of the user's push history.
    // The row exists even before the first fetch, so wait for a completed import.
    if (pack.origin == PackOrigin.Imported) {
        if (pack.status == PackStatus.Ready) {
            TelegramSourceBadge(modifier)
        }
        return
    }
    val state = pack.telegramFreshness
    val label = stringResource(
        when (state) {
            TelegramFreshnessState.NotPushed -> R.string.freshness_telegram_not_pushed
            TelegramFreshnessState.Partial -> R.string.freshness_telegram_partial
            TelegramFreshnessState.Current -> R.string.freshness_telegram_current
            TelegramFreshnessState.OutOfDate -> R.string.freshness_telegram_out_of_date
        },
    )
    val (statusIcon, color) = when (state) {
        TelegramFreshnessState.NotPushed -> Icons.Rounded.RemoveCircleOutline to
            MaterialTheme.colorScheme.onSurfaceVariant
        TelegramFreshnessState.Partial -> Icons.Rounded.Schedule to MaterialTheme.colorScheme.secondary
        TelegramFreshnessState.Current -> Icons.Rounded.Check to PositiveGreen
        TelegramFreshnessState.OutOfDate -> Icons.Rounded.WarningAmber to MaterialTheme.colorScheme.error
    }
    TargetFreshnessBadge(
        label = label,
        statusIcon = statusIcon,
        color = color,
        modifier = modifier,
    )
}

// Brand accents on their own are too bright for small text on light cards.
@Composable
internal fun badgeTextColor(accent: Color): Color =
    lerp(accent, MaterialTheme.colorScheme.onSurface, 0.43f)

@Composable
private fun TargetFreshnessBadge(
    label: String,
    statusIcon: ImageVector,
    color: Color,
    modifier: Modifier,
) {
    Surface(
        modifier = modifier,
        color = color.copy(alpha = 0.12f),
        contentColor = badgeTextColor(color),
        shape = RoundedCornerShape(100.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(statusIcon, contentDescription = null, modifier = Modifier.size(15.dp))
            Text(
                label,
                modifier = Modifier.weight(1f, fill = false),
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
        }
    }
}
