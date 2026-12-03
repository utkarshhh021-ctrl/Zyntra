package com.zyntra.mesh.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BluetoothSearching
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.R
import com.example.ui.theme.ZyntraCrimson
import com.example.ui.theme.ZyntraTheme
import com.zyntra.mesh.data.ChannelType
import com.zyntra.mesh.data.PowerMode
import com.zyntra.mesh.ui.components.ZyntraTopBar
import com.zyntra.mesh.ui.screens.DirectMessagesScreen
import com.zyntra.mesh.ui.screens.MeshChatScreen
import com.zyntra.mesh.ui.screens.NetworkScreen
import com.zyntra.mesh.ui.screens.RescueHubPanel
import com.zyntra.mesh.ui.screens.RoomsScreen

private data class ClearChatPending(val channelType: String, val channelKey: String)
private data class ImagePickerTarget(val channelType: String, val channelKey: String)

@Composable
fun ZyntraApp(
    viewModel: ZyntraViewModel = viewModel()
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val identity by viewModel.identity.collectAsStateWithLifecycle()
    val metrics by viewModel.metrics.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val activeDirectPeerId by viewModel.activeDirectPeerId.collectAsStateWithLifecycle()
    val activeRoomName by viewModel.activeRoomName.collectAsStateWithLifecycle()
    val replyTarget by viewModel.replyTarget.collectAsStateWithLifecycle()
    val statusBanner by viewModel.statusBanner.collectAsStateWithLifecycle()

    val allPeers by viewModel.allPeers.collectAsStateWithLifecycle()
    val onlinePeers by viewModel.onlinePeers.collectAsStateWithLifecycle()
    val meshMessages by viewModel.meshMessages.collectAsStateWithLifecycle()
    val recentSos by viewModel.recentSosMessages.collectAsStateWithLifecycle()
    val allDirectMessages by viewModel.allDirectMessages.collectAsStateWithLifecycle()
    val activeDirectMessages by viewModel.activeDirectMessages.collectAsStateWithLifecycle()
    val rooms by viewModel.rooms.collectAsStateWithLifecycle()
    val activeRoomMessages by viewModel.activeRoomMessages.collectAsStateWithLifecycle()

    val outboxCount by viewModel.outboxCount.collectAsStateWithLifecycle()
    val courierCount by viewModel.courierCount.collectAsStateWithLifecycle()
    val gossipCount by viewModel.gossipCount.collectAsStateWithLifecycle()
    val mediaBytesUsed by viewModel.mediaBytesUsed.collectAsStateWithLifecycle()

    val lastGpsFix by viewModel.lastGpsFix.collectAsStateWithLifecycle()
    val compassAzimuth by viewModel.compassAzimuth.collectAsStateWithLifecycle()
    val selectedCompassPeerId by viewModel.selectedCompassPeerId.collectAsStateWithLifecycle()
    val isFlashlightSos by viewModel.isFlashlightSos.collectAsStateWithLifecycle()
    val isSirenActive by viewModel.isSirenActive.collectAsStateWithLifecycle()
    val isRecordingVoice by viewModel.isRecordingVoice.collectAsStateWithLifecycle()
    val playingVoicePath by viewModel.playingVoicePath.collectAsStateWithLifecycle()

    var showPanicWipeConfirm by remember { mutableStateOf(false) }
    var pendingClearChat by remember { mutableStateOf<ClearChatPending?>(null) }
    var pendingImageTarget by remember { mutableStateOf<ImagePickerTarget?>(null) }
    var missingBlePermissions by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }

    val requiredPermissions = remember { buildAndroidPermissionsList() }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val hasBle = hasCoreBlePermissions(context)
        val hasLocation = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        missingBlePermissions = !hasBle
        if (hasBle) {
            viewModel.startBleMesh()
        }
        viewModel.startHardwareSensors(hasLocationPermission = hasLocation)
    }

    // Android Photo Picker (zero broad storage permissions — Google Play Policy compliant)
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val target = pendingImageTarget
        pendingImageTarget = null
        if (uri != null && target != null) {
            viewModel.sendPickedWebpImage(uri, target.channelType, target.channelKey)
        }
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.startVoiceNoteRecording()
        }
    }

    LaunchedEffect(Unit) {
        val hasBle = hasCoreBlePermissions(context)
        val hasLocation = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        missingBlePermissions = !hasBle
        if (hasBle) {
            viewModel.startBleMesh()
            viewModel.startHardwareSensors(hasLocationPermission = hasLocation)
        } else {
            permissionLauncher.launch(requiredPermissions.toTypedArray())
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            viewModel.stopHardwareSensors()
        }
    }

    LaunchedEffect(statusBanner) {
        statusBanner?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.dismissBanner()
        }
    }

    val startVoiceWithPermission: () -> Unit = {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            viewModel.startVoiceNoteRecording()
        } else {
            audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    ZyntraTheme(darkTheme = settings.isDarkTheme) {
        Scaffold(
            modifier = Modifier
                .fillMaxSize()
                .imePadding(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                ZyntraTopBar(
                    peerCount = onlinePeers.size,
                    meshRunning = metrics.meshRunning,
                    isRescueMode = settings.isRescueMode,
                    isStealthMode = settings.isStealthMode,
                    onToggleRescueMode = { viewModel.setRescueMode(it) },
                    onTriggerPanicWipe = { showPanicWipeConfirm = true }
                )
            },
            bottomBar = {
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    windowInsets = WindowInsets.navigationBars
                ) {
                    val items = listOf(
                        Triple(ZyntraTab.MESH, Icons.Rounded.Public, "tab_mesh"),
                        Triple(ZyntraTab.DIRECT, Icons.Rounded.Lock, "tab_direct"),
                        Triple(ZyntraTab.ROOMS, Icons.Rounded.Forum, "tab_rooms"),
                        Triple(ZyntraTab.NETWORK, Icons.Rounded.Hub, "tab_network")
                    )
                    items.forEach { (tab, icon, tag) ->
                        NavigationBarItem(
                            selected = selectedTab == tab,
                            onClick = { viewModel.selectTab(tab) },
                            icon = { Icon(icon, contentDescription = tab.label) },
                            label = { Text(tab.label, style = MaterialTheme.typography.labelSmall) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer
                            ),
                            modifier = Modifier.testTag(tag)
                        )
                    }
                }
            }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                // Permission prompt banner if BLE permissions were not yet granted
                AnimatedVisibility(visible = missingBlePermissions) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.primaryContainer)
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.BluetoothSearching,
                                contentDescription = "BLE Permissions Needed",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "Grant Bluetooth & GPS permissions to activate offline BLE mesh.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        TextButton(
                            onClick = { permissionLauncher.launch(requiredPermissions.toTypedArray()) },
                            modifier = Modifier.testTag("grant_ble_permissions_button")
                        ) {
                            Text("Enable")
                        }
                    }
                }

                // Expanded Emergency Rescue Hub when Rescue Mode is active (all 4 tabs stay live below)
                AnimatedVisibility(visible = settings.isRescueMode) {
                    RescueHubPanel(
                        lastFix = lastGpsFix,
                        batteryPct = viewModel.gpsProvider.batteryPercentage(),
                        medicalCard = settings.medicalCard,
                        sosStealthFavoritesOnly = settings.sosStealthFavoritesOnly,
                        azimuthDegrees = compassAzimuth,
                        peers = allPeers,
                        recentSos = recentSos,
                        selectedCompassPeerId = selectedCompassPeerId,
                        isFlashlightSos = isFlashlightSos,
                        isSirenActive = isSirenActive,
                        isSurvivalMode = settings.powerMode == PowerMode.SURVIVAL,
                        isStealthMode = settings.isStealthMode,
                        onToggleSosStealth = { viewModel.setSosStealthFavoritesOnly(it) },
                        onSendSos = { label, details -> viewModel.broadcastSos(label, details) },
                        onSelectCompassTarget = { viewModel.selectCompassTarget(it) },
                        onToggleFlashlight = { viewModel.toggleFlashlightSos() },
                        onToggleSiren = { viewModel.toggleRescueSiren() },
                        onToggleSurvival = { viewModel.toggleSurvivalMode() },
                        onToggleStealth = { viewModel.setStealthMode(!settings.isStealthMode) }
                    )
                }

                // 4 Core Tabs Active in Both Normal and Rescue Modes
                Box(modifier = Modifier.weight(1f)) {
                    when (selectedTab) {
                        ZyntraTab.MESH -> MeshChatScreen(
                            messages = meshMessages,
                            onlinePeerCount = onlinePeers.size,
                            effectiveTtl = metrics.effectiveTtl,
                            replyTarget = replyTarget,
                            isRecordingVoice = isRecordingVoice,
                            playingVoicePath = playingVoicePath,
                            onSetReply = { viewModel.setReplyTarget(it) },
                            onSendText = { viewModel.sendPublicText(it) },
                            onShareGpsBattery = { viewModel.shareLocationAndBattery(ChannelType.MESH, "#mesh") },
                            onPickImage = {
                                pendingImageTarget = ImagePickerTarget(ChannelType.MESH, "#mesh")
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onStartVoiceRecord = startVoiceWithPermission,
                            onStopVoiceRecord = { viewModel.finishAndSendVoiceNote(ChannelType.MESH, "#mesh") },
                            onToggleVoicePlay = { viewModel.mediaHelper.toggleVoicePlayback(it) },
                            onRequestClearChat = { pendingClearChat = ClearChatPending(ChannelType.MESH, "#mesh") }
                        )

                        ZyntraTab.DIRECT -> DirectMessagesScreen(
                            peers = allPeers,
                            allDirectMessages = allDirectMessages,
                            activePeerId = activeDirectPeerId,
                            activeMessages = activeDirectMessages,
                            replyTarget = replyTarget,
                            isRecordingVoice = isRecordingVoice,
                            playingVoicePath = playingVoicePath,
                            onOpenPeer = { viewModel.openDirectChat(it) },
                            onClosePeer = { viewModel.closeDirectChat() },
                            onSetReply = { viewModel.setReplyTarget(it) },
                            onSendDirectText = { peerId, txt -> viewModel.sendDirectText(peerId, txt) },
                            onShareGpsBattery = { peerId -> viewModel.shareLocationAndBattery(ChannelType.DIRECT, peerId) },
                            onPickImage = { peerId ->
                                pendingImageTarget = ImagePickerTarget(ChannelType.DIRECT, peerId)
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onStartVoiceRecord = startVoiceWithPermission,
                            onStopVoiceRecord = { peerId -> viewModel.finishAndSendVoiceNote(ChannelType.DIRECT, peerId) },
                            onToggleVoicePlay = { viewModel.mediaHelper.toggleVoicePlayback(it) },
                            onRequestClearChat = { peerId -> pendingClearChat = ClearChatPending(ChannelType.DIRECT, peerId) }
                        )

                        ZyntraTab.ROOMS -> RoomsScreen(
                            rooms = rooms,
                            activeRoomName = activeRoomName,
                            activeMessages = activeRoomMessages,
                            replyTarget = replyTarget,
                            isRecordingVoice = isRecordingVoice,
                            playingVoicePath = playingVoicePath,
                            onOpenRoom = { viewModel.openRoom(it) },
                            onCloseRoom = { viewModel.closeRoom() },
                            onCreateOrJoinRoom = { name, pass -> viewModel.joinOrCreateRoom(name, pass) },
                            onSetReply = { viewModel.setReplyTarget(it) },
                            onSendRoomText = { roomName, txt -> viewModel.sendRoomText(roomName, txt) },
                            onShareGpsBattery = { roomName -> viewModel.shareLocationAndBattery(ChannelType.ROOM, roomName) },
                            onPickImage = { roomName ->
                                pendingImageTarget = ImagePickerTarget(ChannelType.ROOM, roomName)
                                photoPickerLauncher.launch(
                                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                )
                            },
                            onStartVoiceRecord = startVoiceWithPermission,
                            onStopVoiceRecord = { roomName -> viewModel.finishAndSendVoiceNote(ChannelType.ROOM, roomName) },
                            onToggleVoicePlay = { viewModel.mediaHelper.toggleVoicePlayback(it) },
                            onRequestClearChat = { roomName -> pendingClearChat = ClearChatPending(ChannelType.ROOM, roomName) }
                        )

                        ZyntraTab.NETWORK -> NetworkScreen(
                            identity = identity,
                            settings = settings,
                            peers = allPeers,
                            metrics = metrics,
                            outboxCount = outboxCount,
                            courierCount = courierCount,
                            gossipCount = gossipCount,
                            mediaBytesUsed = mediaBytesUsed,
                            onToggleFavorite = { viewModel.togglePeerFavorite(it) },
                            onToggleVerifyPeer = { viewModel.togglePeerVerified(it) },
                            onOpenDirectChat = { viewModel.openDirectChat(it) },
                            onUpdateCallsign = { viewModel.setCallsign(it) },
                            onImportQrPeer = { viewModel.importAndVerifyPeerQrPayload(it) },
                            onSaveMedicalCard = { viewModel.saveMedicalCard(it) },
                            onSelectPowerMode = { viewModel.setPowerMode(it) },
                            onToggleDarkTheme = { viewModel.setDarkTheme(it) },
                            onRequestBatteryExemption = { requestBatteryOptimizationExemption(context) },
                            onShareOfflineApk = { viewModel.shareOfflineApk() },
                            onTriggerPanicWipe = { showPanicWipeConfirm = true }
                        )
                    }
                }
            }
        }

        // Clear Chat Confirmation Dialog (ONLY deletes messages; NEVER touches keys/peers/mesh)
        pendingClearChat?.let { target ->
            AlertDialog(
                onDismissRequest = { pendingClearChat = null },
                icon = { Icon(Icons.Rounded.CleaningServices, contentDescription = "Clear Chat") },
                title = { Text(stringResource(R.string.clear_chat_title)) },
                text = { Text(stringResource(R.string.clear_chat_body)) },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.clearCurrentChat(target.channelType, target.channelKey)
                            pendingClearChat = null
                        },
                        modifier = Modifier.testTag("confirm_clear_chat_button")
                    ) {
                        Text("Clear Messages")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingClearChat = null }) { Text("Cancel") }
                }
            )
        }

        // Panic Wipe Confirmation Dialog (destroys keys, DB, media, and regenerates fresh identity)
        if (showPanicWipeConfirm) {
            AlertDialog(
                onDismissRequest = { showPanicWipeConfirm = false },
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.DeleteForever,
                        contentDescription = "Panic Wipe",
                        tint = ZyntraCrimson
                    )
                },
                title = { Text(stringResource(R.string.panic_wipe_title), color = ZyntraCrimson) },
                text = { Text(stringResource(R.string.panic_wipe_body)) },
                confirmButton = {
                    Button(
                        onClick = {
                            viewModel.executePanicWipe()
                            showPanicWipeConfirm = false
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ZyntraCrimson,
                            contentColor = Color.White
                        ),
                        modifier = Modifier.testTag("confirm_panic_wipe_button")
                    ) {
                        Text("Wipe Everything Now")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showPanicWipeConfirm = false }) { Text("Cancel") }
                }
            )
        }
    }
}

private fun buildAndroidPermissionsList(): List<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_ADVERTISE)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    }
    add(Manifest.permission.ACCESS_FINE_LOCATION)
    add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

private fun hasCoreBlePermissions(context: Context): Boolean {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    } else {
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
    }
}

private fun requestBatteryOptimizationExemption(context: Context) {
    runCatching {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
        if (!pm.isIgnoringBatteryOptimizations(context.packageName)) {
            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        } else {
            val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }
}
