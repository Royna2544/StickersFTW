package com.royna.stickersftw.ui.screens

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Update
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.royna.stickersftw.R
import com.royna.stickersftw.model.ConversionUiState
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.model.StickerPack
import com.royna.stickersftw.ui.components.AdaptivePopup
import com.royna.stickersftw.ui.components.NeutralBadge
import com.royna.stickersftw.ui.components.PackListCard
import com.royna.stickersftw.ui.components.PackListThumbnail
import com.royna.stickersftw.ui.components.PackListTitle
import com.royna.stickersftw.ui.components.PageHeader
import com.royna.stickersftw.ui.components.TelegramSourceBadge
import com.royna.stickersftw.ui.components.WhatsappPartsBadge
import com.royna.stickersftw.ui.components.markedOpen
import com.royna.stickersftw.ui.components.packCardColors
import com.royna.stickersftw.ui.theme.appButtonColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MyPacksScreen(
    packs: List<StickerPack>,
    onOpenPack: (String) -> Unit,
    onTogglePinned: (String) -> Unit,
    onDeletePack: (String) -> Unit,
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    onRequestUpdate: (String) -> Unit,
    onDisableUpdates: (String) -> Unit,
    contentPadding: PaddingValues,
    activeConversion: ConversionUiState = ConversionUiState(),
    onResumeConversion: (String) -> Unit = {},
    /** A pack sync is fetching. It has no screen of its own to resume. */
    activeDownload: ConversionUiState = ConversionUiState(),
    /** Imports a part of the set that [StickerPack] came from: its index, and
     * how many there are. */
    onImportPart: (StickerPack, Int, Int) -> Unit = { _, _, _ -> },
    /** The pack shown beside the list, when there is room for one. */
    openPackId: String? = null,
    endPadding: Dp = 22.dp,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var activeFilters by rememberSaveable(stateSaver = PackFilterSetSaver) {
        mutableStateOf(emptySet<PackFilter>())
    }

    // Chips are offered for the properties this library actually has, so an
    // account with no created packs isn't shown a "Created" chip that can
    // only ever empty the list. An active filter keeps its chip regardless,
    // otherwise filtering the last matching pack away would hide the control
    // still doing the filtering.
    val availableFilters = PackFilter.entries.filter { filter ->
        filter in activeFilters || packs.any(filter.matches)
    }
    val you = stringResource(R.string.pack_publisher_you)
    val rows = remember(packs, activeFilters, query, you) {
        val visible = packs.filter { pack ->
            val matchesSearch = query.isBlank() ||
                pack.title.contains(query, ignoreCase = true) ||
                pack.displayAuthor(you).contains(query, ignoreCase = true)
            matchesSearch && pack.matchesFilters(activeFilters)
        }
        myPacksRows(visible, library = packs.takeIf { activeFilters.isEmpty() })
    }
    // Keep just the key so the sheet follows pin, delete, and progress changes.
    var selectedKey by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = selectedKey?.let { key -> rows.find { it.key == key } as? MyPacksRow.Group }
    if (selectedKey != null && selected == null) {
        LaunchedEffect(selectedKey) { selectedKey = null }
    }

    val packCard: @Composable (StickerPack, Int?) -> Unit = { pack, partNumber ->
        val isActive = activeConversion.isRunning && activeConversion.packId == pack.id
        PackListCard(
            pack = pack,
            partNumber = partNumber,
            onClick = {
                selectedKey = null
                if (isActive) onResumeConversion(pack.id) else onOpenPack(pack.id)
            },
            onTogglePinned = { onTogglePinned(pack.id) },
            onDelete = { onDeletePack(pack.id) },
            onRequestUpdate = {
                selectedKey = null
                onRequestUpdate(pack.id)
            },
            onDisableUpdates = { onDisableUpdates(pack.id) },
            activeProgress = when {
                isActive -> activeConversion.progress
                activeDownload.isRunning && activeDownload.packId == pack.id -> activeDownload.progress
                else -> null
            },
            isOpen = pack.id == openPackId,
        )
    }

    if (selected != null) {
        AdaptivePopup(
            onDismissRequest = { selectedKey = null },
            skipPartiallyExpanded = true,
        ) {
            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Column(
                        modifier = Modifier.padding(horizontal = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.pack_choose_part),
                            style = MaterialTheme.typography.headlineMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(selected.title, style = MaterialTheme.typography.titleMedium)
                            TelegramSourceBadge()
                        }
                    }
                }
                selected.byNumber.forEach { part ->
                    items(part.packs, key = { it.id }) { pack -> packCard(pack, part.index + 1) }
                    val missing = selected.missing.firstOrNull { it.index == part.index } ?: return@forEach
                    item(key = "missing:${part.index}") {
                        MissingPartCard(missing) {
                            selectedKey = null
                            onImportPart(selected.latest, missing.index, selected.byNumber.size)
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(contentPadding)
            .padding(start = 22.dp, end = endPadding),
    ) {
        Row(
            modifier = Modifier.padding(top = 18.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PageHeader(
                title = stringResource(R.string.my_packs_title),
                modifier = Modifier.weight(1f),
            )
            // Same action as pulling the list down, whose own indicator is
            // what shows that the refresh is running.
            IconButton(
                onClick = onRefresh,
                enabled = !isRefreshing,
                // The touch target is wider than the icon. Shifting by the
                // difference lines the icon up with the search field below.
                modifier = Modifier.offset(x = 12.dp),
            ) {
                Icon(Icons.Rounded.Refresh, contentDescription = stringResource(R.string.cd_refresh_packs))
            }
        }
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = { Text(stringResource(R.string.search_packs_placeholder)) },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            colors = OutlinedTextFieldDefaults.colors(
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                unfocusedBorderColor = Color.Transparent,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
            ),
        )
        if (availableFilters.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            LazyRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(availableFilters, key = { it.name }) { filter ->
                    val selected = filter in activeFilters
                    FilterChip(
                        selected = selected,
                        onClick = {
                            activeFilters = if (selected) {
                                activeFilters - filter
                            } else {
                                activeFilters + filter
                            }
                        },
                        label = { Text(stringResource(filter.labelRes)) },
                        leadingIcon = if (selected) {
                            {
                                Icon(
                                    Icons.Rounded.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(FilterChipDefaults.IconSize),
                                )
                            }
                        } else {
                            null
                        },
                        // Material3 pairs a selected chip with secondaryContainer,
                        // which is Telegram blue's container here. The rest of
                        // the app's selected states are the primaryContainer
                        // lavender, so match that.
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
                if (activeFilters.isNotEmpty()) {
                    item(key = "clear") {
                        AssistChip(
                            onClick = { activeFilters = emptySet() },
                            label = { Text(stringResource(R.string.pack_filters_clear)) },
                            leadingIcon = {
                                Icon(
                                    Icons.Rounded.Close,
                                    contentDescription = stringResource(R.string.cd_clear_filters),
                                    modifier = Modifier.size(AssistChipDefaults.IconSize),
                                )
                            },
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = onRefresh,
            // weight(1f), not fillMaxSize(): this Column isn't scrollable
            // itself, so an unweighted fillMaxSize() child would claim the
            // *entire* column height on top of the header/search already
            // stacked above it, overflowing past the screen and clipping
            // the last few packs instead of letting you scroll to them.
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    // The Scaffold's FAB floats over this list and its inset
                    // is not part of the content padding handed down, so the
                    // bottom pad has to clear it by hand: 56dp button + 16dp
                    // Scaffold margin, plus room to breathe. Without it the
                    // last card's overflow menu sits under the FAB and cannot
                    // be tapped at all.
                    contentPadding = PaddingValues(top = 14.dp, bottom = 88.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(rows, key = { it.key }) { row ->
                        when (row) {
                            is MyPacksRow.Single -> packCard(row.pack, null)
                            is MyPacksRow.Group -> PackGroupCard(
                                group = row,
                                active = listOf(activeConversion, activeDownload).firstOrNull { state ->
                                    state.isRunning && row.parts.any { it.id == state.packId }
                                },
                                openPackId = openPackId,
                            ) {
                                selectedKey = row.key
                            }
                        }
                    }
                }
                if (rows.isEmpty()) {
                    Text(
                        text = stringResource(
                            if (query.isBlank() && activeFilters.isEmpty()) {
                                R.string.my_packs_empty
                            } else {
                                R.string.my_packs_search_no_results
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }
    }
}

@Composable
private fun PackGroupCard(
    group: MyPacksRow.Group,
    active: ConversionUiState?,
    openPackId: String?,
    onClick: () -> Unit,
) {
    val parts = group.parts
    val isOpen = parts.any { it.id == openPackId }
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().markedOpen(isOpen),
        shape = RoundedCornerShape(25.dp),
        colors = packCardColors(isOpen),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                PackListThumbnail(parts.firstOrNull { it.trayIconPath != null } ?: parts.first())
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    PackListTitle(group.title, pinned = parts.any { it.isPinned })
                    val stickers = pluralStringResource(R.plurals.stickers_count, group.stickerCount, group.stickerCount)
                    Text(
                        text = if (group.missing.isEmpty()) {
                            stringResource(
                                R.string.pack_parts_summary,
                                pluralStringResource(R.plurals.parts_count, parts.size, parts.size),
                                stickers,
                            )
                        } else {
                            stringResource(
                                R.string.pack_parts_imported_summary,
                                group.byNumber.count { it.isImported },
                                group.byNumber.size,
                                stickers,
                            )
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Icon(
                    Icons.Rounded.ExpandMore,
                    contentDescription = stringResource(R.string.pack_choose_part),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            if (group.missing.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    group.byNumber.forEach { PartPill(it) }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TelegramSourceBadge()
                WhatsappPartsBadge(parts)
                if (parts.any { it.updateAvailable }) {
                    NeutralBadge(stringResource(R.string.pack_filter_update_available), Icons.Rounded.Update)
                }
                if (parts.any { it.status == PackStatus.Failed }) {
                    NeutralBadge(stringResource(R.string.pack_part_failed), Icons.Rounded.WarningAmber)
                }
            }
            if (active != null) {
                LinearProgressIndicator(
                    progress = { active.progress },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** One part of a set on its card: filled in once it is here, an outline until
 * then. Not a control, since the whole card opens the list of parts. */
@Composable
private fun PartPill(part: NumberedPart) {
    val number = part.index + 1
    val description = stringResource(
        if (part.isImported) R.string.cd_part_imported else R.string.cd_part_not_imported,
        number,
    )
    val icon = when {
        part.isImported -> Icons.Rounded.Check
        part.packs.any { it.status == PackStatus.Failed } -> Icons.Rounded.WarningAmber
        part.packs.isNotEmpty() -> Icons.Rounded.HourglassTop
        else -> null
    }
    Surface(
        modifier = Modifier.clearAndSetSemantics { contentDescription = description },
        shape = RoundedCornerShape(100.dp),
        color = if (part.isImported) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
        contentColor = if (part.isImported) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        border = if (part.isImported) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            icon?.let { Icon(it, contentDescription = null, modifier = Modifier.size(14.dp)) }
            Text(stringResource(R.string.pack_part_number, number), style = MaterialTheme.typography.labelMedium)
        }
    }
}

/** A part in the sheet that there is no pack to open for yet. */
@Composable
private fun MissingPartCard(part: MissingPart, onImport: () -> Unit) {
    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(25.dp),
        colors = CardDefaults.outlinedCardColors(containerColor = Color.Transparent),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    stringResource(R.string.pack_part_number, part.index + 1),
                    style = MaterialTheme.typography.titleLarge,
                )
                Text(
                    text = stringResource(
                        R.string.pack_part_not_imported,
                        pluralStringResource(R.plurals.stickers_count, part.stickerCount, part.stickerCount),
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val description = stringResource(R.string.cd_import_part, part.index + 1)
            Button(
                onClick = onImport,
                colors = appButtonColors(),
                modifier = Modifier.semantics { contentDescription = description },
            ) {
                Text(stringResource(R.string.action_import_missing_part))
            }
        }
    }
}

/** A single filter chip above the pack list.
 *
 * Chips sharing a [group] are alternatives and OR together; separate groups
 * AND. So Animated + Imported narrows to imported animated packs, while
 * Animated + Static widens back to everything -- which is what picking
 * "either type" should mean. Filters that stand alone (Pinned, Updates) each
 * get their own group, so a one-member OR leaves them as plain AND toggles
 * and the rule stays uniform. */
private enum class PackFilter(
    val group: Group,
    @StringRes val labelRes: Int,
    val matches: (StickerPack) -> Boolean,
) {
    Pinned(Group.Pinned, R.string.pack_filter_pinned, { it.isPinned }),
    UpdateAvailable(Group.Updates, R.string.pack_filter_update_available, { it.updateAvailable }),
    Animated(Group.Type, R.string.pack_filter_animated, { it.isAnimated }),
    Static(Group.Type, R.string.pack_filter_static, { !it.isAnimated }),
    Imported(Group.Origin, R.string.pack_filter_imported, { it.origin == PackOrigin.Imported }),
    Created(Group.Origin, R.string.pack_filter_created, { it.origin == PackOrigin.Created }),
    ;

    enum class Group { Pinned, Updates, Type, Origin }
}

private fun StickerPack.matchesFilters(active: Set<PackFilter>): Boolean =
    active.groupBy { it.group }.values.all { group -> group.any { it.matches(this) } }

/** Enums aren't bundle-storable, so the selection round-trips through
 * process death as its member names. Unknown names are dropped rather than
 * throwing, which keeps a saved state from an older build harmless. */
private val PackFilterSetSaver = listSaver<Set<PackFilter>, String>(
    save = { filters -> filters.map { it.name } },
    restore = { names ->
        names.mapNotNullTo(mutableSetOf()) { name ->
            PackFilter.entries.firstOrNull { it.name == name }
        }
    },
)
