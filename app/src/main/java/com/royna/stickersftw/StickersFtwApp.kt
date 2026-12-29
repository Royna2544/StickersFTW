package com.royna.stickersftw

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.withResumed
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.royna.stickersftw.conversion.SizeBudget
import com.royna.stickersftw.data.StickerPackRepository
import com.royna.stickersftw.data.ForkPackResult
import com.royna.stickersftw.data.model.PackUpdateDiffResult
import com.royna.stickersftw.model.InstalledAppsState
import com.royna.stickersftw.model.PackOrigin
import com.royna.stickersftw.model.PackStatus
import com.royna.stickersftw.model.StickerPack
import com.royna.stickersftw.ui.AppViewModel
import com.royna.stickersftw.ui.CreatePackSubmissionResult
import com.royna.stickersftw.ui.ImportPreviewUiState
import com.royna.stickersftw.ui.MediaPreparationPurpose
import com.royna.stickersftw.ui.components.DeleteSyncedPackDialog
import com.royna.stickersftw.ui.components.DuplicatePackOverwriteDialog
import com.royna.stickersftw.ui.components.SyncSection
import com.royna.stickersftw.ui.components.ListDetailPanes
import com.royna.stickersftw.ui.components.WhatsappBlockedDialog
import com.royna.stickersftw.ui.components.ExpandableActionFab
import com.royna.stickersftw.ui.components.MixedPackChoiceDialog
import com.royna.stickersftw.ui.components.ReimportUpdatedPackDialog
import com.royna.stickersftw.ui.components.RemixPackDialog
import com.royna.stickersftw.ui.components.isTwoPaneLayout
import com.royna.stickersftw.ui.screens.ConversionScreen
import com.royna.stickersftw.ui.screens.ConvertScreen
import com.royna.stickersftw.ui.screens.CropMediaScreen
import com.royna.stickersftw.ui.screens.CreatePackScreen
import com.royna.stickersftw.ui.screens.CustomStickerPickerScreen
import com.royna.stickersftw.ui.screens.ImportPackScreen
import com.royna.stickersftw.ui.screens.MyPacksScreen
import com.royna.stickersftw.ui.screens.PackDetailScreen
import com.royna.stickersftw.ui.screens.PackUpdateDiffScreen
import com.royna.stickersftw.model.PickedMediaItem
import com.royna.stickersftw.ui.screens.ShareTargetScreen
import com.royna.stickersftw.ui.screens.TrimVideoScreen
import com.royna.stickersftw.ui.screens.SettingsScreen
import com.royna.stickersftw.ui.screens.StickerGridScreen
import com.royna.stickersftw.ui.screens.StickerEditorPendingUndo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.yield

/** A pack the user is being asked about, and where to go once it is gone. */
private class PackDeletion(val packId: String, val title: String, val onDeleted: () -> Unit)

private object Routes {
    const val Convert = "convert"
    const val Packs = "packs"
    const val Settings = "settings"
    const val Import = "import"
    const val ImportCustom = "import/custom"
    const val Create = "create"
    const val Detail = "pack/{packId}"
    const val Conversion = "conversion/{packId}"
    const val Grid = "pack/{packId}/grid"
    const val UpdateDiff = "pack/{packId}/update"
    const val ShareTarget = "share"

    fun detail(packId: String) = "pack/$packId"
    fun conversion(packId: String) = "conversion/$packId"
    fun grid(packId: String) = "pack/$packId/grid"
    fun updateDiff(packId: String) = "pack/$packId/update"
}

private data class MainDestination(
    val route: String,
    @StringRes val labelRes: Int,
    val icon: ImageVector,
)

private data class RemixPromptRequest(
    val packTitle: String,
    val result: CompletableDeferred<String?>,
)

private data class EditablePackTarget(
    val packId: String,
    val rowIdMap: Map<Long, Long>,
    val wasForked: Boolean,
)

private data class MutationReplay(
    val target: EditablePackTarget,
    val succeeded: Boolean,
)

/** Where My Packs keeps the pack open beside its list. On the back stack entry,
 * so it survives folding and is gone once My Packs is left. */
private const val OPEN_PACK_KEY = "openPackId"

private fun NavBackStackEntry.openPackId(): StateFlow<String?> =
    savedStateHandle.getStateFlow(OPEN_PACK_KEY, null)

private fun NavHostController.backStackEntryOrNull(route: String): NavBackStackEntry? =
    try {
        getBackStackEntry(route)
    } catch (_: IllegalArgumentException) {
        null
    }

private val mainDestinations = listOf(
    MainDestination(Routes.Convert, R.string.nav_convert, Icons.Rounded.SwapHoriz),
    MainDestination(Routes.Packs, R.string.nav_my_packs, Icons.Rounded.Inventory2),
    MainDestination(Routes.Settings, R.string.nav_settings, Icons.Rounded.Settings),
)

private fun NavHostController.navigateToMainDestination(route: String) {
    if (currentDestination?.route == route) return

    navigate(route) {
        // Convert is the root destination. Removing everything above it makes
        // returning to the Convert tab deterministic instead of relying on a
        // saved secondary back stack.
        popUpTo(Routes.Convert) {
            inclusive = false
        }
        launchSingleTop = true
    }
}

/** Prefer the regular WhatsApp app; fall back to Business only if that's
 * the one actually installed. */
private fun preferBusinessWhatsapp(installedApps: InstalledAppsState): Boolean =
    !installedApps.whatsappInstalled && installedApps.whatsappBusinessInstalled

@Composable
fun StickersFtwApp(
    viewModel: AppViewModel,
    pendingPackId: String? = null,
    onPendingPackIdConsumed: () -> Unit = {},
    sharedMedia: List<PickedMediaItem> = emptyList(),
    onSharedMediaConsumed: (List<PickedMediaItem>) -> Unit = {},
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* Denied is fine -- the background operation still runs, it just
          won't be able to post progress notifications (PackOperationNotifier
          already checks the permission before every notify() call). */ }
    val requestNotificationPermissionIfNeeded = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    val forceRefreshUpToDateMessage = stringResource(R.string.force_refresh_up_to_date)
    val forceRefreshUpdateFoundMessage = stringResource(R.string.force_refresh_update_found)
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val packs by viewModel.packs.collectAsStateWithLifecycle()
    val currentPackIds = packs.map(StickerPack::id)
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val conversion by viewModel.conversion.collectAsStateWithLifecycle()
    val download by viewModel.download.collectAsStateWithLifecycle()
    val sync by viewModel.sync.collectAsStateWithLifecycle()
    val isSigningIn by viewModel.isSigningIn.collectAsStateWithLifecycle()
    val signInScreen by viewModel.signInScreen.collectAsStateWithLifecycle()
    val importPreview by viewModel.importPreview.collectAsStateWithLifecycle()
    val customSelection by viewModel.customSelection.collectAsStateWithLifecycle()
    val customPickerThumbnails by viewModel.customPickerThumbnails.collectAsStateWithLifecycle()
    val botUsername by viewModel.botUsername.collectAsStateWithLifecycle()
    val pendingNavigation by viewModel.pendingNavigation.collectAsStateWithLifecycle()
    val pendingCreateNavigation by viewModel.pendingCreateNavigation.collectAsStateWithLifecycle()
    val sharedDeliveryInFlight by viewModel.sharedDeliveryInFlight.collectAsStateWithLifecycle()
    val pendingSharedMediaNavigation by viewModel.pendingSharedMediaNavigation.collectAsStateWithLifecycle()
    val mediaPreparationActive by viewModel.mediaPreparationActive.collectAsStateWithLifecycle()
    val preparedMediaCompletion by viewModel.preparedMediaCompletion.collectAsStateWithLifecycle()
    val mediaPreparationDeliveryRevision by
        viewModel.mediaPreparationDeliveryRevision.collectAsStateWithLifecycle()
    val duplicatePrompt by viewModel.duplicatePrompt.collectAsStateWithLifecycle()
    val whatsappBlocked by viewModel.whatsappBlocked.collectAsStateWithLifecycle()
    val reimportUpdatedPackPrompt by viewModel.reimportUpdatedPackPrompt.collectAsStateWithLifecycle()
    val reconversionCheckPackId by viewModel.reconversionCheckPackId.collectAsStateWithLifecycle()
    val trimRequest by viewModel.trimRequest.collectAsStateWithLifecycle()
    val cropRequest by viewModel.cropRequest.collectAsStateWithLifecycle()
    val soundRequest by viewModel.soundRequest.collectAsStateWithLifecycle()
    val mixedPackQuestion by viewModel.mixedPackQuestion.collectAsStateWithLifecycle()
    val busyMessage by viewModel.busyMessage.collectAsStateWithLifecycle()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val isTwoPane = isTwoPaneLayout()
    val packsPaneId by remember(backStackEntry) {
        backStackEntry?.takeIf { it.destination.route == Routes.Packs }?.openPackId() ?: MutableStateFlow(null)
    }.collectAsStateWithLifecycle()
    // Folding leaves an open pack covering the list, as if it had been opened
    // from there.
    val isPackCoveringList = packsPaneId != null && !isTwoPane
    val showMainNavigation = mainDestinations.any { it.route == currentRoute } && !isPackCoveringList
    val showActionFab = (currentRoute == Routes.Convert || currentRoute == Routes.Packs) && !isPackCoveringList
    var fabExpanded by rememberSaveable { mutableStateOf(false) }
    var remixPrompt by remember { mutableStateOf<RemixPromptRequest?>(null) }
    var remixInFlight by remember { mutableStateOf(false) }
    val latestSharedMedia by rememberUpdatedState(sharedMedia)
    var pendingRemixUndoPackId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingRemixUndoKind by rememberSaveable { mutableStateOf<String?>(null) }
    val remixFailedMessage = stringResource(R.string.remix_pack_failed)

    // WhatsApp may have been installed or updated since, and an update can be
    // what makes it able to play sticker sounds.
    LifecycleResumeEffect(viewModel) {
        viewModel.refreshInstalledApps()
        viewModel.onAppVisible()
        onPauseOrDispose { }
    }

    // WhatsApp can remove packs while FTW is in the background. Re-check
    // presence whenever the app resumes; this is passive and never advances
    // the revision acknowledged by an explicit Add-to-WhatsApp result.
    LifecycleResumeEffect(currentPackIds) {
        if (currentPackIds.isNotEmpty()) viewModel.refreshWhatsappAdded(currentPackIds)
        onPauseOrDispose { }
    }

    suspend fun requestRemixName(packTitle: String): String? {
        if (remixPrompt != null) return null
        val result = CompletableDeferred<String?>()
        remixPrompt = RemixPromptRequest(packTitle, result)
        return try {
            result.await()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            if (remixPrompt?.result === result) {
                remixPrompt = null
                remixInFlight = false
            }
            throw cancelled
        }
    }

    fun finishRemixFlow() {
        remixPrompt = null
        remixInFlight = false
    }

    suspend fun editableTarget(
        pack: StickerPack,
        sourceRowIds: Collection<Long> = emptyList(),
    ): EditablePackTarget? {
        if (!pack.requiresLocalRemix) {
            return EditablePackTarget(
                packId = pack.id,
                rowIdMap = sourceRowIds.associateWith { it },
                wasForked = false,
            )
        }
        val title = requestRemixName(pack.displayTitle) ?: return null
        val fork: ForkPackResult = viewModel.forkPackForLocalEdits(pack.id, title)
            ?: run {
                android.widget.Toast.makeText(
                    context,
                    remixFailedMessage,
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
                finishRemixFlow()
                return null
            }
        return EditablePackTarget(
            packId = fork.newPackId,
            rowIdMap = fork.rowIdMap,
            wasForked = true,
        )
    }

    suspend fun replayPackMutation(
        pack: StickerPack,
        sourceRowIds: Collection<Long> = emptyList(),
        mutation: suspend (EditablePackTarget) -> Boolean,
    ): MutationReplay? {
        var target: EditablePackTarget? = null
        var settled = false
        try {
            target = editableTarget(pack, sourceRowIds) ?: return null
            val succeeded = mutation(target)
            if (target.wasForked) {
                if (!succeeded) {
                    viewModel.discardUnmodifiedLocalRemix(target.packId)
                }
                finishRemixFlow()
            }
            settled = true
            return MutationReplay(target, succeeded)
        } finally {
            if (!settled) {
                target?.takeIf(EditablePackTarget::wasForked)?.let {
                    viewModel.discardUnmodifiedLocalRemix(it.packId)
                }
                if (target?.wasForked == true || remixInFlight) finishRemixFlow()
            }
        }
    }

    fun showRemixDestination(packId: String, openGrid: Boolean) {
        val packsEntry = navController.backStackEntryOrNull(Routes.Packs)
        if (packsEntry?.openPackId()?.value != null && navController.backStackEntryOrNull(Routes.Detail) == null) {
            // The original was open beside the list. Its remix takes its place.
            packsEntry.savedStateHandle[OPEN_PACK_KEY] = packId
            if (openGrid) navController.navigate(Routes.grid(packId)) { popUpTo(Routes.Packs) }
            return
        }
        navController.navigate(Routes.detail(packId)) {
            popUpTo(Routes.Detail) { inclusive = true }
            launchSingleTop = true
        }
        if (openGrid) navController.navigate(Routes.grid(packId))
    }

    /** Media range/crop is retained by the ViewModel, while every object that
     * can safely navigate or open a remix dialog belongs to this composition.
     * Claim the data here and release it if this owner is canceled by
     * recreation; a replacement composition will claim the same completion.
     * Once a foreground operation accepts the files, finish makes the action
     * a one-shot and transfers file ownership to that operation. */
    LaunchedEffect(preparedMediaCompletion, mediaPreparationDeliveryRevision) {
        val completion = preparedMediaCompletion ?: return@LaunchedEffect
        if (completion.purpose == MediaPreparationPurpose.Create) {
            // Create owns an internal draft list and claims this completion in
            // its destination composable below.
            return@LaunchedEffect
        }
        if (!viewModel.claimPreparedMedia(completion.generation)) return@LaunchedEffect

        var handedToService = false
        try {
            suspend fun editGridSticker(packId: String, rowId: Long) {
                val prepared = completion.preparedMedia.singleOrNull() ?: return
                val sourcePack = packs.firstOrNull { it.id == packId } ?: return
                if (!viewModel.ensureEditorOperationAvailable()) return
                val replay = replayPackMutation(sourcePack, listOf(rowId)) { target ->
                    val targetRowId = target.rowIdMap[rowId] ?: return@replayPackMutation false
                    viewModel.startStickerEdit(
                        target.packId,
                        targetRowId,
                        prepared,
                    ).also { handedToService = it }
                }
                if (replay?.succeeded == true && replay.target.wasForked) {
                    showRemixDestination(replay.target.packId, openGrid = true)
                }
            }

            when (val purpose = completion.purpose) {
                is MediaPreparationPurpose.ShareTargetAdd -> {
                    if (latestSharedMedia !== purpose.sourceMedia) return@LaunchedEffect
                    val sourcePack = packs.firstOrNull { it.id == purpose.packId }
                        ?: return@LaunchedEffect
                    if (!viewModel.ensureEditorOperationAvailable()) return@LaunchedEffect
                    val replay = replayPackMutation(sourcePack) { target ->
                        if (latestSharedMedia !== purpose.sourceMedia) {
                            false
                        } else {
                            viewModel.addStickersToPack(
                                target.packId,
                                completion.preparedMedia,
                            ).also { handedToService = it }
                        }
                    }
                    if (
                        replay?.succeeded == true &&
                        latestSharedMedia === purpose.sourceMedia
                    ) {
                        onSharedMediaConsumed(purpose.sourceMedia)
                        navController.navigate(Routes.conversion(replay.target.packId)) {
                            popUpTo(Routes.ShareTarget) { inclusive = true }
                        }
                    }
                }

                is MediaPreparationPurpose.PackDetailAdd -> {
                    val sourcePack = packs.firstOrNull { it.id == purpose.packId }
                        ?: return@LaunchedEffect
                    if (!viewModel.ensureEditorOperationAvailable()) return@LaunchedEffect
                    val replay = replayPackMutation(sourcePack) { target ->
                        viewModel.addStickersToPack(
                            target.packId,
                            completion.preparedMedia,
                        ).also { handedToService = it }
                    }
                    if (replay?.succeeded == true) {
                        if (replay.target.wasForked) {
                            showRemixDestination(replay.target.packId, openGrid = false)
                        }
                        navController.navigate(Routes.conversion(replay.target.packId))
                    }
                }

                is MediaPreparationPurpose.GridEdit ->
                    editGridSticker(purpose.packId, purpose.rowId)

                is MediaPreparationPurpose.GridReplace ->
                    editGridSticker(purpose.packId, purpose.rowId)

                MediaPreparationPurpose.Create -> Unit
            }
        } finally {
            when {
                handedToService -> viewModel.finishPreparedMedia(
                    completion.generation,
                    handedOff = true,
                )
                currentCoroutineContext().isActive -> viewModel.finishPreparedMedia(
                    completion.generation,
                    handedOff = false,
                )
                else -> viewModel.releasePreparedMedia(completion.generation)
            }
        }
    }

    val whatsappAvailable = installedApps.whatsappInstalled || installedApps.whatsappBusinessInstalled
    val useBusinessWhatsapp = preferBusinessWhatsapp(installedApps)

    LaunchedEffect(currentRoute) { fabExpanded = false }

    // Delete/reorder on a freshly forked pack resolves its Snackbar on the
    // remix destination. Saveable state makes this navigation resume after a
    // configuration change instead of leaving a target-only pending edit
    // hidden behind the source pack's grid.
    LaunchedEffect(pendingRemixUndoPackId, pendingRemixUndoKind) {
        val targetPackId = pendingRemixUndoPackId ?: return@LaunchedEffect
        if (pendingRemixUndoKind == null) return@LaunchedEffect
        val visibleEntry = navController.currentBackStackEntry
        val visiblePackId = visibleEntry?.arguments?.getString("packId")
        val isTargetGrid = visibleEntry?.destination?.route == Routes.Grid &&
            visiblePackId == targetPackId
        if (!isTargetGrid) {
            yield()
            showRemixDestination(targetPackId, openGrid = true)
        }
    }

    // After process death or another operation, the single live conversion
    // no longer describes the tapped pack. Detail reads its saved state.
    LaunchedEffect(pendingPackId) {
        if (pendingPackId != null) {
            // A notification can replace Create while its retained range/crop
            // request is active. Cancel first so a later completion cannot be
            // left without a destination owner.
            viewModel.cancelTrim()
            val destination = if (viewModel.conversion.value.packId == pendingPackId) {
                Routes.conversion(pendingPackId)
            } else {
                Routes.detail(pendingPackId)
            }
            navController.navigate(destination) {
                launchSingleTop = true
            }
            onPendingPackIdConsumed()
        }
    }

    LaunchedEffect(busyMessage) {
        if (busyMessage != null) {
            android.widget.Toast.makeText(context, busyMessage, android.widget.Toast.LENGTH_SHORT).show()
            viewModel.consumeBusyMessage()
        }
    }

    // The delivery generation is a retained one-shot. Keying navigation on
    // the media list itself would replay it on every Activity recreation and
    // throw the user out of an in-progress Create form.
    LaunchedEffect(pendingSharedMediaNavigation) {
        val generation = pendingSharedMediaNavigation ?: return@LaunchedEffect
        viewModel.cancelTrim()
        navController.navigate(Routes.ShareTarget) { launchSingleTop = true }
        viewModel.consumePendingSharedMediaNavigation(generation)
    }

    LaunchedEffect(pendingNavigation) {
        val packId = pendingNavigation
        if (packId != null) {
            // Asynchronous import/reconversion decisions navigate here after
            // their service request has actually been accepted.
            viewModel.cancelTrim()
            navController.navigate(Routes.conversion(packId)) {
                // Fresh imports replace their form. A retained reconversion
                // preflight can finish while Pack Detail is current, where
                // popping up to an unrelated Import route either does nothing
                // useful or removes too much restored navigation state.
                if (currentRoute == Routes.Import || currentRoute == Routes.ImportCustom) {
                    popUpTo(Routes.Import) { inclusive = true }
                }
                launchSingleTop = true
            }
            viewModel.consumePendingNavigation()
        }
    }

    LaunchedEffect(pendingCreateNavigation, sharedMedia, sharedDeliveryInFlight) {
        val packId = pendingCreateNavigation ?: return@LaunchedEffect
        // While a replacement SEND is copying, sharedMedia still points at
        // the old Create batch. Do not mistake that old list for a settled
        // newer delivery and throw away the only lifecycle-safe navigation.
        if (sharedDeliveryInFlight) return@LaunchedEffect
        // A newer ACTION_SEND wins the foreground. Its batch remains owned
        // and visible; the started Create is still in My Packs/notification.
        if (sharedMedia.isEmpty()) {
            navController.navigate(Routes.conversion(packId)) {
                popUpTo(Routes.Create) { inclusive = true }
            }
        }
        viewModel.consumePendingCreateNavigation()
    }

    val actionFab: @Composable (Modifier) -> Unit = { fabModifier ->
        ExpandableActionFab(
            expanded = fabExpanded,
            onToggle = { fabExpanded = !fabExpanded },
            onImport = { navController.navigate(Routes.Import) },
            onCreate = { navController.navigate(Routes.Create) },
            modifier = fabModifier,
        )
    }
    val signInLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        viewModel.finishSyncSignIn(it.data)
    }
    LaunchedEffect(signInScreen) {
        signInScreen?.let { screen ->
            viewModel.consumeSignInScreen()
            signInLauncher.launch(IntentSenderRequest.Builder(screen).build())
        }
    }

    // Without sync a pack is only ever on this device, and deleting it stays
    // the single tap it has always been. One still waiting to be downloaded
    // is only taken off this device's list.
    var deletion by remember { mutableStateOf<PackDeletion?>(null) }
    fun deletePack(id: String, onDeleted: () -> Unit = {}) {
        val pack = packs.firstOrNull { it.id == id }
        val request = PackDeletion(id, pack?.displayTitle.orEmpty(), onDeleted)
        if (sync.saved.isOn && pack?.status == PackStatus.Ready) {
            deletion = request
        } else {
            viewModel.deletePack(id)
            onDeleted()
        }
    }
    deletion?.let { request ->
        DeleteSyncedPackDialog(
            packTitle = request.title,
            onConfirm = {
                deletion = null
                viewModel.deletePack(request.packId)
                request.onDeleted()
            },
            onCancel = { deletion = null },
        )
    }

    // Shown as a destination of its own, or beside My Packs.
    val packDetail: @Composable (String?, Boolean, () -> Unit) -> Unit = { id, showBack, onClose ->
        val pack = packs.firstOrNull { it.id == id }
        PackDetailScreen(
            pack = pack,
            whatsappAvailable = whatsappAvailable,
            whatsappBusiness = useBusinessWhatsapp,
            onBack = onClose,
            showBack = showBack,
            onTogglePinned = viewModel::togglePinned,
            onDelete = { deletePack(it, onClose) },
            onDownloadNow = viewModel::downloadNow,
            downloadProgress = download.progress.takeIf { download.isRunning && download.packId == id },
            onBuildWhatsappIntent = {
                pack?.let { viewModel.addToWhatsappIntent(it.id, it.title, useBusinessWhatsapp) }
            },
            onWhatsappResult = { confirmed, expectedRevision, launchedBusiness ->
                pack?.let {
                    if (confirmed) {
                        viewModel.acknowledgeWhatsappInstall(
                            it.id,
                            expectedRevision,
                            launchedBusiness,
                        )
                    } else {
                        viewModel.refreshWhatsappAdded(it.id)
                    }
                }
            },
            onRefreshWhatsapp = viewModel::refreshWhatsappAdded,
            onPushToTelegram = { packId ->
                if (viewModel.startPublish(packId, pushToTelegram = true, addToWhatsapp = false)) {
                    navController.navigate(Routes.conversion(packId))
                }
            },
            onDeleteFromTelegram = { packId, onDone ->
                viewModel.deletePackAndTelegramSet(packId) { result ->
                    when (result) {
                        is StickerPackRepository.DeleteTelegramResult.Success -> onDone(true, null)
                        is StickerPackRepository.DeleteTelegramResult.Failed -> onDone(false, result.reason)
                    }
                }
            },
            onForceRefreshFromTelegram = { packId, onDone ->
                viewModel.forceRefreshPack(packId) { result ->
                    onDone(
                        when (result) {
                            is StickerPackRepository.ForceRefreshResult.UpToDate -> forceRefreshUpToDateMessage
                            is StickerPackRepository.ForceRefreshResult.UpdateAvailable -> forceRefreshUpdateFoundMessage
                            is StickerPackRepository.ForceRefreshResult.Failed -> result.reason
                        },
                    )
                }
            },
            onViewAllStickers = { navController.navigate(Routes.grid(it)) },
            onAddStickers = { id, items ->
                if (pack == null) return@PackDetailScreen
                viewModel.prepareMedia(
                    purpose = MediaPreparationPurpose.PackDetailAdd(id),
                    items = items,
                )
            },
            reconversionCheckInProgress = reconversionCheckPackId == pack?.id,
            onReconvert = viewModel::requestPackReconversion,
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        floatingActionButton = {
            // Beside an open pack it belongs to the list, whose pane has it.
            // Here it would cover the pack's buttons.
            if (showActionFab && !(isTwoPane && currentRoute == Routes.Packs)) actionFab(Modifier)
        },
        bottomBar = {
            if (showMainNavigation) {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    mainDestinations.forEach { destination ->
                        val selected = currentRoute == destination.route
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navController.navigateToMainDestination(destination.route)
                            },
                            icon = {
                                Icon(destination.icon, contentDescription = stringResource(destination.labelRes))
                            },
                            label = { Text(stringResource(destination.labelRes)) },
                            // Material3 1.4.0 changed the selected label's
                            // token from onSurface to secondary, which paints
                            // it Telegram blue here -- jarring next to the
                            // lavender indicator, and not a colour this app
                            // ever chose. Pinning both selected colours to the
                            // primary/primaryContainer pair also fixes the
                            // icon, which was still taking its colour from
                            // onSecondaryContainer despite the indicator
                            // behind it having been switched to
                            // primaryContainer.
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                            ),
                        )
                    }
                }
            }
        },
    ) { scaffoldPadding ->
        val layoutDirection = LocalLayoutDirection.current
        NavHost(
            navController = navController,
            startDestination = Routes.Convert,
        ) {
            composable(Routes.Convert) {
                val serverStatus by viewModel.serverStatus.collectAsStateWithLifecycle()
                ConvertScreen(
                    settings = settings,
                    installedApps = installedApps,
                    packs = packs,
                    serverStatus = serverStatus,
                    onCheckServerConnection = viewModel::checkServerConnection,
                    onOpenPack = { navController.navigate(Routes.detail(it)) },
                    onSeeAll = { navController.navigate(Routes.Packs) },
                    contentPadding = scaffoldPadding,
                )
            }
            composable(Routes.Packs) { entry ->
                val isRefreshingPacks by viewModel.isRefreshingPacks.collectAsStateWithLifecycle()
                val openPackId by remember(entry) { entry.openPackId() }.collectAsStateWithLifecycle()
                fun openBeside(packId: String?) {
                    entry.savedStateHandle[OPEN_PACK_KEY] = packId
                }
                ListDetailPanes(
                    isDetailOpen = openPackId != null,
                    onCloseDetail = { openBeside(null) },
                    bottomBarPadding = scaffoldPadding.calculateBottomPadding(),
                    list = {
                        MyPacksScreen(
                            packs = packs,
                            onOpenPack = {
                                if (isTwoPane) openBeside(it) else navController.navigate(Routes.detail(it))
                            },
                            onTogglePinned = viewModel::togglePinned,
                            onDeletePack = { deletePack(it) },
                            isRefreshing = isRefreshingPacks,
                            onRefresh = viewModel::refreshMyPacks,
                            onRequestUpdate = { packId ->
                                navController.navigate(Routes.updateDiff(packId))
                            },
                            onDisableUpdates = viewModel::disableUpdatesForPack,
                            contentPadding = if (isTwoPane) {
                                PaddingValues(
                                    start = scaffoldPadding.calculateStartPadding(layoutDirection),
                                    top = scaffoldPadding.calculateTopPadding(),
                                    bottom = scaffoldPadding.calculateBottomPadding(),
                                )
                            } else {
                                scaffoldPadding
                            },
                            // The open pack has a margin of its own.
                            endPadding = if (isTwoPane) 6.dp else 22.dp,
                            openPackId = openPackId.takeIf { isTwoPane },
                            activeConversion = conversion,
                            activeDownload = download,
                            onImportPart = viewModel::importPart,
                            onResumeConversion = { navController.navigate(Routes.conversion(it)) },
                        )
                        if (isTwoPane) {
                            actionFab(
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 6.dp, bottom = scaffoldPadding.calculateBottomPadding() + 16.dp),
                            )
                        }
                    },
                    detail = {
                        val id = openPackId
                        when {
                            // Deleted from the list while it was open here.
                            id == null || (isTwoPane && packs.none { it.id == id }) ->
                                if (packs.isNotEmpty()) {
                                    Text(
                                        text = stringResource(R.string.my_packs_choose),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.fillMaxSize().wrapContentSize(),
                                    )
                                }
                            // Each pack gets its own scroll position and dialogs.
                            else -> key(id) {
                                packDetail(id, !isTwoPane) {
                                    // Deleting from Telegram takes a while, and
                                    // another pack may be open by the end of it.
                                    if (entry.openPackId().value == id) openBeside(null)
                                }
                            }
                        }
                    },
                )
            }
            composable(Routes.Settings) {
                SettingsScreen(
                    settings = settings,
                    botUsername = botUsername,
                    onFetchBotUsername = viewModel::fetchBotUsername,
                    onSetBackendMode = viewModel::setBackendMode,
                    onCheckAndSaveServerUrl = viewModel::checkAndSaveServerUrl,
                    onForceSaveServerUrl = viewModel::forceSaveServerUrl,
                    onCheckAndSaveBotToken = viewModel::checkAndSaveBotToken,
                    onForceSaveBotToken = viewModel::forceSaveBotToken,
                    onSetThemeMode = viewModel::setThemeMode,
                    onSetConversionBias = viewModel::setConversionBias,
                    onSetTelegramUserId = viewModel::setTelegramUserId,
                    onSetUpdateChecksEnabled = viewModel::setUpdateChecksEnabled,
                    onSetPingTestsEnabled = viewModel::setPingTestsEnabled,
                    contentPadding = scaffoldPadding,
                    syncSection = {
                        SyncSection(
                            state = sync,
                            isSigningIn = isSigningIn,
                            onTurnOn = viewModel::turnOnSync,
                            onSignInAgain = viewModel::renewSyncSignIn,
                            onSyncNow = viewModel::syncNow,
                            onSetUseMobileData = viewModel::setSyncUsesMobileData,
                            onTurnOff = viewModel::turnOffSync,
                            onDeleteCloudCopy = viewModel::deleteCloudCopy,
                        )
                    },
                )
            }
            composable(Routes.Import) {
                ImportPackScreen(
                    previewState = importPreview,
                    onLoadPreview = viewModel::loadPreview,
                    onResetPreview = viewModel::resetPreview,
                    onBack = { navController.popBackStack() },
                    onImport = { input, partIndex -> viewModel.startImport(input, partIndex) },
                    onPickCustom = {
                        viewModel.beginCustomSelection()
                        viewModel.loadCustomPickerThumbnails()
                        navController.navigate(Routes.ImportCustom)
                    },
                    initialInput = viewModel.lastPreviewInput,
                )
            }
            composable(Routes.ImportCustom) {
                val loaded = importPreview as? ImportPreviewUiState.Loaded
                CustomStickerPickerScreen(
                    thumbnailUrls = customPickerThumbnails,
                    stickers = loaded?.stickers.orEmpty(),
                    selectedIds = customSelection.orEmpty(),
                    onToggle = viewModel::toggleCustomSticker,
                    onSetAll = viewModel::setCustomSelectionAll,
                    onBack = { navController.popBackStack() },
                    onDownload = { viewModel.startImportCustom() },
                )
            }
            composable(Routes.ShareTarget) {
                ShareTargetScreen(
                    packs = packs,
                    sharedCount = sharedMedia.size,
                    enabled = !mediaPreparationActive && !sharedDeliveryInFlight,
                    onCreateNew = { navController.navigate(Routes.Create) },
                    onAddToPack = { id ->
                        if (mediaPreparationActive || sharedDeliveryInFlight) {
                            return@ShareTargetScreen
                        }
                        if (packs.none { it.id == id }) return@ShareTargetScreen
                        val mediaSnapshot = sharedMedia
                        viewModel.prepareMedia(
                            purpose = MediaPreparationPurpose.ShareTargetAdd(id, mediaSnapshot),
                            items = mediaSnapshot,
                        )
                    },
                    onBack = {
                        viewModel.cancelTrim()
                        onSharedMediaConsumed(sharedMedia)
                        navController.popBackStack()
                    },
                )
            }
            composable(Routes.Create) { entry ->
                // A later ACTION_SEND may recompose the app while this Create
                // submission is still being persisted. Keep the exact batch
                // that seeded this destination so success never consumes the
                // newer delivery by mistake.
                val initialSharedBatch = remember(entry) { sharedMedia }
                val createCompletion = preparedMediaCompletion?.takeIf {
                    it.purpose == MediaPreparationPurpose.Create
                }
                CreatePackScreen(
                    enabled = !sharedDeliveryInFlight,
                    initialItems = initialSharedBatch,
                    onStartRetainedMediaPreparation = { items ->
                        viewModel.prepareMedia(MediaPreparationPurpose.Create, items)
                    },
                    preparedMediaGeneration = createCompletion?.generation,
                    preparedMediaDeliveryRevision = mediaPreparationDeliveryRevision,
                    preparedMediaItems = createCompletion?.preparedMedia.orEmpty(),
                    onClaimPreparedMedia = viewModel::claimPreparedMedia,
                    onFinishPreparedMedia = viewModel::finishPreparedMedia,
                    onCancelMediaPreparation = viewModel::cancelTrim,
                    onDiscardMedia = viewModel::discardPreparedMedia,
                    onBack = { navController.popBackStack() },
                    botUsername = botUsername,
                    onPublish = { items, title, shortName, pushToTelegram, addToWhatsapp, onResult ->
                        viewModel.createPack(
                            items = items,
                            title = title,
                            shortName = shortName,
                            pushToTelegram = pushToTelegram,
                            addToWhatsapp = addToWhatsapp,
                        ) { result ->
                            // Transfer/discard screen-owned prepared files
                            // before navigation can dispose the destination.
                            onResult(result)
                            if (result is CreatePackSubmissionResult.Started) {
                                onSharedMediaConsumed(initialSharedBatch)
                            }
                        }
                    },
                )
            }
            composable(Routes.Detail) { entry ->
                val id = entry.arguments?.getString("packId")
                packDetail(id, true) { navController.popBackStack() }
                // Opened from the list on a folded device that has since been
                // unfolded: show it beside the list instead. Not before this
                // is resumed, or the result of a photo picker or of WhatsApp's
                // Add dialog still on top would be lost.
                LaunchedEffect(isTwoPane) {
                    if (!isTwoPane) return@LaunchedEffect
                    entry.lifecycle.withResumed {
                        val packsEntry = navController.previousBackStackEntry
                            ?.takeIf { it.destination.route == Routes.Packs }
                        if (packsEntry != null && navController.currentBackStackEntry?.id == entry.id) {
                            packsEntry.savedStateHandle[OPEN_PACK_KEY] = id
                            navController.popBackStack()
                        }
                    }
                }
            }
            composable(Routes.UpdateDiff) { entry ->
                val id = entry.arguments?.getString("packId").orEmpty()
                val pack = packs.firstOrNull { it.id == id }
                // Each visit owns its fetch. A rejected Update stays on this diff,
                // and an older visit cannot overwrite another pack's result.
                val diff by produceState<PackUpdateDiffResult?>(null, id) {
                    value = viewModel.loadUpdateDiff(id)
                }
                PackUpdateDiffScreen(
                    packTitle = pack?.displayTitle.orEmpty(),
                    state = diff,
                    onBack = { navController.popBackStack() },
                    onConfirm = {
                        if (viewModel.requestPackUpdate(id)) {
                            navController.navigate(Routes.conversion(id)) {
                                popUpTo(Routes.UpdateDiff) { inclusive = true }
                            }
                        }
                    },
                )
            }
            composable(Routes.Grid) { entry ->
                val id = entry.arguments?.getString("packId").orEmpty()
                val pack = packs.firstOrNull { it.id == id }
                val stickers by remember(id) { viewModel.observePackStickers(id) }
                    .collectAsStateWithLifecycle(initialValue = emptyList())

                val savingSoundPackId by viewModel.savingSoundPackId.collectAsStateWithLifecycle()
                val isConverting = conversion.isRunning && conversion.packId == id

                fun mappedRows(
                    target: EditablePackTarget,
                    sourceRowIds: List<Long>,
                ): List<Long>? = sourceRowIds.map { target.rowIdMap[it] ?: return null }

                StickerGridScreen(
                    packTitle = pack?.displayTitle.orEmpty(),
                    stickers = stickers,
                    onBack = { navController.popBackStack() },
                    onEdit = { rowId ->
                        viewModel.prepareStickerEdit(id, rowId)
                    },
                    onReplace = { rowId, item ->
                        viewModel.prepareMedia(
                            purpose = MediaPreparationPurpose.GridReplace(id, rowId),
                            items = listOf(item),
                        )
                    },
                    onUpdateEmoji = { rowId, emojis ->
                        val sourcePack = pack
                        if (sourcePack == null) {
                            null
                        } else {
                            val replay = replayPackMutation(sourcePack, listOf(rowId)) { target ->
                                target.rowIdMap[rowId]?.let {
                                    viewModel.updateStickerEmojis(target.packId, it, emojis)
                                } ?: false
                            }
                            if (replay?.succeeded == true && replay.target.wasForked) {
                                showRemixDestination(replay.target.packId, openGrid = true)
                            }
                            replay?.succeeded
                        }
                    },
                    onSetTray = { rowId ->
                        val sourcePack = pack
                        if (sourcePack == null) {
                            null
                        } else {
                            val replay = replayPackMutation(sourcePack, listOf(rowId)) { target ->
                                target.rowIdMap[rowId]?.let {
                                    viewModel.setTraySticker(target.packId, it)
                                } ?: false
                            }
                            if (replay?.succeeded == true && replay.target.wasForked) {
                                showRemixDestination(replay.target.packId, openGrid = true)
                            }
                            replay?.succeeded
                        }
                    },
                    // Sounds go onto the pack as it is, linked or not, so none
                    // of these pass through the remix prompt.
                    clipHasSound = { rowId -> viewModel.clipHasSound(id, rowId) },
                    onPickSound = { rowId, uri -> viewModel.prepareStickerSound(id, rowId, uri) },
                    onUseClipSound = { rowId -> viewModel.useClipSound(id, rowId) },
                    onClearSound = { rowId -> viewModel.clearStickerSound(id, rowId) },
                    whatsappPlaysSounds = !whatsappAvailable || if (useBusinessWhatsapp) {
                        installedApps.whatsappBusinessPlaysSounds
                    } else {
                        installedApps.whatsappPlaysSounds
                    },
                    onDelete = { rowId ->
                        val sourcePack = pack
                        if (sourcePack == null) {
                            null
                        } else {
                            val replay = replayPackMutation(sourcePack, listOf(rowId)) { target ->
                                target.rowIdMap[rowId]?.let {
                                    viewModel.deleteSticker(target.packId, it)
                                } ?: false
                            }
                            if (replay?.succeeded == true && replay.target.wasForked) {
                                pendingRemixUndoPackId = replay.target.packId
                                pendingRemixUndoKind = StickerEditorPendingUndo.Delete.name
                                null
                            } else {
                                replay?.succeeded
                            }
                        }
                    },
                    onReorder = { rowIds ->
                        val sourcePack = pack
                        if (sourcePack == null) {
                            null
                        } else {
                            val replay = replayPackMutation(sourcePack, rowIds) { target ->
                                mappedRows(target, rowIds)?.let {
                                    viewModel.reorderStickers(target.packId, it)
                                } ?: false
                            }
                            if (replay?.succeeded == true && replay.target.wasForked) {
                                pendingRemixUndoPackId = replay.target.packId
                                pendingRemixUndoKind = StickerEditorPendingUndo.Reorder.name
                                null
                            } else {
                                replay?.succeeded
                            }
                        }
                    },
                    onUndo = { viewModel.undoLastPackEdit(id) },
                    onFinalizeUndo = { viewModel.finalizeLastPackEdit(id) },
                    onUndoResolved = {
                        if (pendingRemixUndoPackId == id) {
                            pendingRemixUndoPackId = null
                            pendingRemixUndoKind = null
                        }
                    },
                    pendingUndo = pendingRemixUndoKind
                        ?.let { name -> StickerEditorPendingUndo.entries.firstOrNull { it.name == name } }
                        ?.takeIf { pendingRemixUndoPackId == id },
                    onPendingUndoConsumed = {
                        if (pendingRemixUndoPackId == id) {
                            pendingRemixUndoPackId = null
                            pendingRemixUndoKind = null
                        }
                    },
                    isBusy = isConverting || savingSoundPackId == id,
                    busyStage = if (isConverting) {
                        conversion.stage
                    } else {
                        stringResource(R.string.sticker_sound_saving)
                    },
                    busyProgress = if (isConverting) conversion.progress else 0f,
                )
            }
            composable(Routes.Conversion) { entry ->
                val id = entry.arguments?.getString("packId")
                val pack = packs.firstOrNull { it.id == id }
                val loadedPreview = importPreview as? ImportPreviewUiState.Loaded
                // Only offer to convert other parts for a fetch-side import
                // (not a Create-pack publish, which reuses this same screen)
                // of a pack that was actually split into more than one part.
                // The preview can also be left over from another set, now that
                // parts are imported from My Packs without one.
                val showConvertOtherParts = pack?.origin == PackOrigin.Imported &&
                    loadedPreview != null && loadedPreview.partCount > 1 &&
                    loadedPreview.shortName.equals(pack.telegramSetName, ignoreCase = true)
                val splitPack = conversion.splitPackId?.let { id -> packs.firstOrNull { it.id == id } }
                // Looking at the result is the notification's whole purpose
                // served, so it goes as soon as this screen shows one. Gated on
                // the operation being this pack's: the shared conversion state
                // still describes whatever ran last, and an unrelated pack's
                // notification is not this screen's to clear.
                val finishedPackId = id?.takeIf {
                    conversion.packId == it &&
                        (conversion.isComplete || conversion.errorMessage != null)
                }
                LaunchedEffect(finishedPackId) {
                    if (finishedPackId != null) viewModel.dismissOperationNotification(finishedPackId)
                }
                ConversionScreen(
                    pack = pack,
                    state = conversion,
                    splitPack = splitPack,
                    whatsappBusiness = useBusinessWhatsapp,
                    onBuildSplitWhatsappIntent = {
                        splitPack?.let { viewModel.addToWhatsappIntent(it.id, it.title, useBusinessWhatsapp) }
                    },
                    onSplitWhatsappResult = { confirmed, expectedRevision, launchedBusiness ->
                        splitPack?.let {
                            if (confirmed) {
                                viewModel.acknowledgeWhatsappInstall(
                                    it.id,
                                    expectedRevision,
                                    launchedBusiness,
                                )
                            } else {
                                viewModel.refreshWhatsappAdded(it.id)
                            }
                        }
                    },
                    whatsappAvailable = whatsappAvailable,
                    onBack = { navController.popBackStack() },
                    onOpenPacks = {
                        navController.navigate(Routes.Packs) {
                            popUpTo(Routes.Convert)
                            launchSingleTop = true
                        }
                    },
                    onBuildWhatsappIntent = {
                        pack?.let { viewModel.addToWhatsappIntent(it.id, it.title, useBusinessWhatsapp) }
                    },
                    onWhatsappResult = { confirmed, expectedRevision, launchedBusiness ->
                        pack?.let {
                            if (confirmed) {
                                viewModel.acknowledgeWhatsappInstall(
                                    it.id,
                                    expectedRevision,
                                    launchedBusiness,
                                )
                            } else {
                                viewModel.refreshWhatsappAdded(it.id)
                            }
                        }
                    },
                    showConvertOtherParts = showConvertOtherParts,
                    onConvertOtherParts = { navController.navigate(Routes.Import) },
                    onRunInBackground = {
                        requestNotificationPermissionIfNeeded()
                        pack?.let { viewModel.runInBackground(it.id, it.title) }
                    },
                )
            }
        }
    }

    // This is an overlay rather than a navigation destination. The screen
    // that launched a trim (especially Create, with its local picked-item
    // list) stays composed underneath, so confirming cannot discard that
    // state or restart its initial-media effect.
    trimRequest?.let { request ->
        Dialog(
            onDismissRequest = {
                viewModel.cancelTrim()
            },
            properties = DialogProperties(
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            TrimVideoScreen(
                mediaUri = request.mediaUri,
                durationMs = request.durationMs,
                startMs = request.startMs,
                selectedDurationMs = request.selectedDurationMs,
                position = request.position,
                total = request.total,
                onRangeChanged = viewModel::setTrimRange,
                onConfirm = viewModel::confirmTrim,
                onBack = {
                    viewModel.cancelTrim()
                },
            )
        }
    }

    soundRequest?.let { request ->
        Dialog(
            onDismissRequest = viewModel::cancelStickerSound,
            properties = DialogProperties(
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            TrimVideoScreen(
                mediaUri = Uri.fromFile(request.sound.file).toString(),
                durationMs = request.sound.durationMs,
                startMs = 0L,
                selectedDurationMs = request.sound.durationMs
                    .coerceAtMost(SizeBudget.SOUND_MAX_DURATION_MS),
                audioOnly = true,
                onConfirm = viewModel::confirmStickerSound,
                onBack = viewModel::cancelStickerSound,
            )
        }
    }

    cropRequest?.let { request ->
        Dialog(
            onDismissRequest = {
                viewModel.cancelTrim()
            },
            properties = DialogProperties(
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            CropMediaScreen(
                previewFrame = request.preview,
                position = request.position,
                total = request.total,
                onConfirm = viewModel::confirmCrop,
                onKeepFull = viewModel::keepFullImage,
                onBack = {
                    viewModel.cancelTrim()
                },
            )
        }
    }

    mixedPackQuestion?.let { question ->
        MixedPackChoiceDialog(
            animatedCount = question.animatedCount,
            staticCount = question.staticCount,
            onSplit = { viewModel.answerMixedPack(splitByType = true) },
            onKeepTogether = { viewModel.answerMixedPack(splitByType = false) },
        )
    }

    whatsappBlocked?.let { blocked ->
        WhatsappBlockedDialog(
            packTitle = blocked.packTitle,
            violations = blocked.violations,
            onDismiss = viewModel::dismissWhatsappBlocked,
        )
    }

    duplicatePrompt?.let { prompt ->
        DuplicatePackOverwriteDialog(
            packTitle = prompt.packTitle,
            onOverwrite = prompt.onConfirm,
            onCancel = prompt.onReject,
        )
    }

    reimportUpdatedPackPrompt?.let { prompt ->
        ReimportUpdatedPackDialog(
            packTitle = prompt.packTitle,
            onYes = viewModel::confirmReimportUpdatedPack,
            onNo = viewModel::declineReimportAndReconvertPack,
        )
    }

    remixPrompt?.let { prompt ->
        RemixPackDialog(
            packTitle = prompt.packTitle,
            isCreating = remixInFlight,
            onConfirm = { title ->
                if (!prompt.result.isCompleted) {
                    remixInFlight = true
                    prompt.result.complete(title)
                }
            },
            onCancel = {
                if (!prompt.result.isCompleted) prompt.result.complete(null)
                finishRemixFlow()
            },
        )
    }
}
