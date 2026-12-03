package com.zyntra.mesh.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.zyntra.mesh.ble.DeliveryMetrics
import com.zyntra.mesh.ble.MeshEngine
import com.zyntra.mesh.crypto.IdentityManager
import com.zyntra.mesh.crypto.LocalIdentity
import com.zyntra.mesh.crypto.NoiseProtocol
import com.zyntra.mesh.data.ChannelType
import com.zyntra.mesh.data.DeliveryStatus
import com.zyntra.mesh.data.MediaType
import com.zyntra.mesh.data.MedicalCard
import com.zyntra.mesh.data.MessageEntity
import com.zyntra.mesh.data.PeerEntity
import com.zyntra.mesh.data.PowerMode
import com.zyntra.mesh.data.RoomEntity
import com.zyntra.mesh.data.UserSettings
import com.zyntra.mesh.hardware.EmergencySignalController
import com.zyntra.mesh.hardware.MediaCodecHelper
import com.zyntra.mesh.hardware.OfflineApkSharer
import com.zyntra.mesh.hardware.OfflineFix
import com.zyntra.mesh.hardware.OfflineGpsProvider
import com.zyntra.mesh.hardware.TacticalCompassManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

enum class ZyntraTab(val label: String) {
    MESH("#mesh"),
    DIRECT("Direct"),
    ROOMS("Rooms"),
    NETWORK("Network")
}

@OptIn(ExperimentalCoroutinesApi::class)
class ZyntraViewModel(application: Application) : AndroidViewModel(application) {

    init {
        MeshEngine.ensureInitialized(application)
    }

    private val dao = MeshEngine.database.meshDao()
    private val preferences = MeshEngine.preferences
    private val router = MeshEngine.router
    private val janitor = MeshEngine.janitor

    val gpsProvider = OfflineGpsProvider(application)
    val compassManager = TacticalCompassManager(application)
    val signalController = EmergencySignalController(application, viewModelScope)
    val mediaHelper = MediaCodecHelper(application)

    private val _selectedTab = MutableStateFlow(ZyntraTab.MESH)
    val selectedTab: StateFlow<ZyntraTab> = _selectedTab.asStateFlow()

    private val _activeDirectPeerId = MutableStateFlow<String?>(null)
    val activeDirectPeerId: StateFlow<String?> = _activeDirectPeerId.asStateFlow()

    private val _activeRoomName = MutableStateFlow<String?>(null)
    val activeRoomName: StateFlow<String?> = _activeRoomName.asStateFlow()

    private val _replyTarget = MutableStateFlow<MessageEntity?>(null)
    val replyTarget: StateFlow<MessageEntity?> = _replyTarget.asStateFlow()

    private val _statusBanner = MutableStateFlow<String?>(null)
    val statusBanner: StateFlow<String?> = _statusBanner.asStateFlow()

    private val _selectedCompassPeerId = MutableStateFlow<String?>(null)
    val selectedCompassPeerId: StateFlow<String?> = _selectedCompassPeerId.asStateFlow()

    val identity: StateFlow<LocalIdentity> = MeshEngine.identityManager.identity

    val settings: StateFlow<UserSettings> = preferences.settingsFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        UserSettings()
    )

    val metrics: StateFlow<DeliveryMetrics> = router.metrics
    val mediaBytesUsed: StateFlow<Long> = janitor.mediaBytesUsed

    val allPeers: StateFlow<List<PeerEntity>> = dao.observeAllPeers().stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        emptyList()
    )

    val onlinePeers: StateFlow<List<PeerEntity>> = dao.observeOnlinePeers().stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        emptyList()
    )

    val meshMessages: StateFlow<List<MessageEntity>> = dao.observeMessages(ChannelType.MESH, "#mesh")
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val recentSosMessages: StateFlow<List<MessageEntity>> = dao.observeRecentSosMessages()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val allDirectMessages: StateFlow<List<MessageEntity>> = dao.observeAllDirectMessages()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeDirectMessages: StateFlow<List<MessageEntity>> = _activeDirectPeerId
        .flatMapLatest { peerId ->
            if (peerId == null) flowOf(emptyList())
            else dao.observeMessages(ChannelType.DIRECT, peerId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val rooms: StateFlow<List<RoomEntity>> = dao.observeRooms()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activeRoomMessages: StateFlow<List<MessageEntity>> = _activeRoomName
        .flatMapLatest { roomName ->
            if (roomName == null) flowOf(emptyList())
            else dao.observeMessages(ChannelType.ROOM, roomName)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val outboxCount: StateFlow<Int> = dao.observeOutboxCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val courierCount: StateFlow<Int> = dao.observeCourierCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val gossipCount: StateFlow<Int> = dao.observeGossipCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val lastGpsFix: StateFlow<OfflineFix?> = gpsProvider.lastFix
    val compassAzimuth: StateFlow<Float> = compassManager.azimuthDegrees
    val isFlashlightSos: StateFlow<Boolean> = signalController.isFlashlightSosActive
    val isSirenActive: StateFlow<Boolean> = signalController.isSirenActive
    val isRecordingVoice: StateFlow<Boolean> = mediaHelper.isRecording
    val playingVoicePath: StateFlow<String?> = mediaHelper.playingPath

    init {
        ensureDefaultRoomsExist()
    }

    private fun ensureDefaultRoomsExist() {
        viewModelScope.launch {
            val defaults = listOf("#rescue-ops", "#medical", "#supplies")
            for (name in defaults) {
                if (dao.getRoom(name) == null) {
                    dao.upsertRoom(
                        RoomEntity(
                            roomName = name,
                            isPasswordProtected = false,
                            lastMessagePreview = "Channel ready on local BLE mesh",
                            lastMessageAt = System.currentTimeMillis()
                        )
                    )
                }
            }
        }
    }

    fun startHardwareSensors(hasLocationPermission: Boolean) {
        compassManager.start()
        if (hasLocationPermission) {
            gpsProvider.startGpsUpdates()
        }
    }

    fun stopHardwareSensors() {
        compassManager.stop()
        gpsProvider.stopGpsUpdates()
    }

    fun startBleMesh() {
        MeshEngine.startMeshService(getApplication())
    }

    fun selectTab(tab: ZyntraTab) {
        _selectedTab.value = tab
        _replyTarget.value = null
    }

    fun openDirectChat(peerId: String) {
        _activeDirectPeerId.value = peerId
        _selectedTab.value = ZyntraTab.DIRECT
        _replyTarget.value = null
        // Send signed READ_ACK for incoming unread messages from this peer
        viewModelScope.launch {
            val peer = dao.getPeerById(peerId) ?: return@launch
            val incomingIds = allDirectMessages.value
                .filter { it.channelKey == peerId && !it.isOutgoing }
                .map { it.id }
            if (incomingIds.isNotEmpty()) {
                router.sendReadAckForMessages(peer, incomingIds)
            }
        }
    }

    fun closeDirectChat() {
        _activeDirectPeerId.value = null
        _replyTarget.value = null
    }

    fun openRoom(roomName: String) {
        _activeRoomName.value = roomName
        _selectedTab.value = ZyntraTab.ROOMS
        _replyTarget.value = null
    }

    fun closeRoom() {
        _activeRoomName.value = null
        _replyTarget.value = null
    }

    fun setReplyTarget(message: MessageEntity?) {
        _replyTarget.value = message
    }

    fun selectCompassTarget(peerId: String?) {
        _selectedCompassPeerId.value = peerId
    }

    fun dismissBanner() {
        _statusBanner.value = null
    }

    private fun showBanner(message: String) {
        _statusBanner.value = message
    }

    // --- Mode & Settings Toggles (never drop BLE mesh links) ---

    fun setRescueMode(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setRescueMode(enabled)
            showBanner(if (enabled) "Rescue Mode active - BLE mesh unchanged" else "Normal Mode active")
        }
    }

    fun setDarkTheme(dark: Boolean) {
        viewModelScope.launch { preferences.setDarkTheme(dark) }
    }

    fun setStealthMode(enabled: Boolean) {
        viewModelScope.launch {
            preferences.setStealthMode(enabled)
            showBanner(if (enabled) "Stealth Mode enabled - passive BLE listen only" else "Stealth Mode disabled")
        }
    }

    fun setSosStealthFavoritesOnly(stealthOnly: Boolean) {
        viewModelScope.launch { preferences.setSosStealthFavoritesOnly(stealthOnly) }
    }

    fun setPowerMode(mode: PowerMode) {
        viewModelScope.launch {
            preferences.setPowerMode(mode)
            showBanner("Power mode set to ${mode.label}")
        }
    }

    fun setCallsign(name: String) {
        viewModelScope.launch {
            preferences.setCallsign(name)
            showBanner("Callsign updated")
        }
    }

    fun saveMedicalCard(card: MedicalCard) {
        viewModelScope.launch {
            preferences.saveMedicalCard(card)
            showBanner("Medical card saved offline")
        }
    }

    // --- Public #mesh Chat + IRC Commands ---

    fun sendPublicText(rawInput: String) {
        val text = rawInput.trim()
        if (text.isEmpty()) return
        if (text.startsWith("/")) {
            handleIrcCommand(text)
            return
        }
        router.sendPublicMessage(text = text, replyTo = _replyTarget.value)
        _replyTarget.value = null
    }

    private fun handleIrcCommand(commandLine: String) {
        val parts = commandLine.split(" ").filter { it.isNotBlank() }
        val cmd = parts.firstOrNull()?.lowercase() ?: return
        when (cmd) {
            "/who" -> {
                val peers = onlinePeers.value
                val summary = if (peers.isEmpty()) {
                    "[SYSTEM /who] No active BLE peers in range yet."
                } else {
                    val list = peers.joinToString(", ") {
                        "${it.displayName} (${it.peerId.take(6).uppercase()}, ${it.rssi} dBm, ${it.hopDistance}H)"
                    }
                    "[SYSTEM /who] ${peers.size} active peer(s): $list"
                }
                insertLocalSystemNotice(ChannelType.MESH, "#mesh", summary)
            }
            "/clear" -> {
                clearCurrentChat(ChannelType.MESH, "#mesh")
            }
            "/slap" -> {
                val target = parts.drop(1).joinToString(" ").ifBlank { "everyone" }
                router.sendPublicMessage("* ${settings.value.callsign} pings $target with a high-power BLE beacon")
            }
            "/join" -> {
                val rawRoom = parts.getOrNull(1)?.trim() ?: ""
                if (rawRoom.isBlank()) {
                    insertLocalSystemNotice(ChannelType.MESH, "#mesh", "[SYSTEM] Usage: /join #roomname [password]")
                    return
                }
                val normalized = if (rawRoom.startsWith("#")) rawRoom.lowercase() else "#${rawRoom.lowercase()}"
                val password = parts.drop(2).joinToString(" ").ifBlank { null }
                joinOrCreateRoom(normalized, password)
                openRoom(normalized)
            }
            "/msg" -> {
                val targetToken = parts.getOrNull(1)
                val body = parts.drop(2).joinToString(" ")
                if (targetToken.isNullOrBlank() || body.isBlank()) {
                    insertLocalSystemNotice(ChannelType.MESH, "#mesh", "[SYSTEM] Usage: /msg <name_or_peerId> <message>")
                    return
                }
                val match = allPeers.value.firstOrNull {
                    it.displayName.equals(targetToken, ignoreCase = true) ||
                        it.peerId.startsWith(targetToken.lowercase())
                }
                if (match == null) {
                    insertLocalSystemNotice(ChannelType.MESH, "#mesh", "[SYSTEM] Peer '$targetToken' not found in peer cache.")
                } else {
                    router.sendDirectMessage(match, body)
                    showBanner("Encrypted DM queued to ${match.displayName}")
                }
            }
            else -> {
                insertLocalSystemNotice(
                    ChannelType.MESH,
                    "#mesh",
                    "[SYSTEM] Supported commands: /who, /msg <peer> <text>, /slap <name>, /join #room [pass], /clear"
                )
            }
        }
    }

    private fun insertLocalSystemNotice(channelType: String, channelKey: String, text: String) {
        viewModelScope.launch {
            dao.upsertMessage(
                MessageEntity(
                    id = "sys_${UUID.randomUUID().toString().take(8)}",
                    channelType = channelType,
                    channelKey = channelKey,
                    senderPeerId = identity.value.peerIdHex,
                    senderName = "Mesh System",
                    isOutgoing = false,
                    content = text,
                    deliveryStatus = DeliveryStatus.READ
                )
            )
        }
    }

    // --- Direct Messages ---

    fun sendDirectText(peerId: String, rawInput: String) {
        val text = rawInput.trim()
        if (text.isEmpty()) return
        if (text.equals("/clear", ignoreCase = true)) {
            clearCurrentChat(ChannelType.DIRECT, peerId)
            return
        }
        viewModelScope.launch {
            val peer = dao.getPeerById(peerId)
            if (peer == null) {
                showBanner("Peer key not cached yet")
                return@launch
            }
            router.sendDirectMessage(peer = peer, text = text, replyTo = _replyTarget.value)
            _replyTarget.value = null
        }
    }

    // --- Hashtag Rooms (Optional AES-256 Password) ---

    fun joinOrCreateRoom(roomNameRaw: String, password: String?) {
        val cleanName = roomNameRaw.trim().lowercase().let {
            if (it.startsWith("#")) it else "#$it"
        }
        if (cleanName.length < 2) return
        viewModelScope.launch {
            val pwd = password?.trim()?.takeIf { it.isNotEmpty() }
            val hash = pwd?.let { NoiseProtocol.RoomAesCipher.passwordVerifierHash(cleanName, it) }
            dao.upsertRoom(
                RoomEntity(
                    roomName = cleanName,
                    isPasswordProtected = pwd != null,
                    passwordHashHex = hash,
                    localPassword = pwd,
                    lastMessagePreview = if (pwd != null) "AES-256 encrypted room active" else "Public mesh room active",
                    lastMessageAt = System.currentTimeMillis()
                )
            )
            showBanner("Joined $cleanName")
        }
    }

    fun sendRoomText(roomName: String, rawInput: String) {
        val text = rawInput.trim()
        if (text.isEmpty()) return
        if (text.equals("/clear", ignoreCase = true)) {
            clearCurrentChat(ChannelType.ROOM, roomName)
            return
        }
        viewModelScope.launch {
            val room = dao.getRoom(roomName) ?: return@launch
            router.sendRoomMessage(room = room, text = text, replyTo = _replyTarget.value)
            _replyTarget.value = null
        }
    }

    // --- GPS + Battery, Opus Voice, WebP Images ---

    fun shareLocationAndBattery(channelType: String, channelKey: String) {
        val fix = gpsProvider.currentFixOrLastKnown()
        val bat = gpsProvider.batteryPercentage()
        val locText = if (fix != null) {
            "Offline GPS Fix: %.5f, %.5f (Acc %.0fm) | Battery: %d%%".format(
                fix.latitude, fix.longitude, fix.accuracyMeters, bat
            )
        } else {
            "Offline Telemetry | Battery: $bat% (Acquiring satellite GPS lock...)"
        }
        when (channelType) {
            ChannelType.MESH -> router.sendPublicMessage(
                text = locText,
                replyTo = _replyTarget.value,
                mediaType = MediaType.LOCATION,
                lat = fix?.latitude,
                lon = fix?.longitude,
                batteryPct = bat
            )
            ChannelType.DIRECT -> viewModelScope.launch {
                val peer = dao.getPeerById(channelKey) ?: return@launch
                router.sendDirectMessage(
                    peer = peer,
                    text = locText,
                    replyTo = _replyTarget.value,
                    mediaType = MediaType.LOCATION,
                    lat = fix?.latitude,
                    lon = fix?.longitude,
                    batteryPct = bat
                )
            }
            ChannelType.ROOM -> viewModelScope.launch {
                val room = dao.getRoom(channelKey) ?: return@launch
                router.sendRoomMessage(
                    room = room,
                    text = locText,
                    replyTo = _replyTarget.value,
                    mediaType = MediaType.LOCATION,
                    lat = fix?.latitude,
                    lon = fix?.longitude,
                    batteryPct = bat
                )
            }
        }
        _replyTarget.value = null
        showBanner("Shared offline GPS and battery telemetry")
    }

    fun startVoiceNoteRecording(): Boolean {
        return mediaHelper.startVoiceRecording(janitor.mediaDir)
    }

    fun finishAndSendVoiceNote(channelType: String, channelKey: String) {
        val recorded = mediaHelper.stopVoiceRecording() ?: return
        janitor.enforceMediaCap()
        val kb = String.format("%.1f KB", recorded.sizeBytes / 1024.0)
        val secs = (recorded.durationMs / 1000L).coerceAtLeast(1L)
        val label = "Opus Voice Note (${secs}s, $kb)"

        when (channelType) {
            ChannelType.MESH -> router.sendPublicMessage(
                text = label,
                replyTo = _replyTarget.value,
                mediaType = MediaType.OPUS,
                mediaFile = recorded.file,
                durationMs = recorded.durationMs
            )
            ChannelType.DIRECT -> viewModelScope.launch {
                val peer = dao.getPeerById(channelKey) ?: return@launch
                router.sendDirectMessage(
                    peer = peer,
                    text = label,
                    replyTo = _replyTarget.value,
                    mediaType = MediaType.OPUS,
                    mediaFile = recorded.file,
                    durationMs = recorded.durationMs
                )
            }
            ChannelType.ROOM -> viewModelScope.launch {
                val room = dao.getRoom(channelKey) ?: return@launch
                router.sendRoomMessage(
                    room = room,
                    text = label,
                    replyTo = _replyTarget.value,
                    mediaType = MediaType.OPUS,
                    mediaFile = recorded.file,
                    durationMs = recorded.durationMs
                )
            }
        }
        _replyTarget.value = null
    }

    fun sendPickedWebpImage(uri: Uri, channelType: String, channelKey: String) {
        viewModelScope.launch {
            val webpFile = withContext(Dispatchers.IO) {
                mediaHelper.compressImageToWebP(uri, janitor.mediaDir)
            }
            if (webpFile == null) {
                showBanner("Unable to compress selected image")
                return@launch
            }
            janitor.enforceMediaCap()
            val kb = String.format("%.1f KB", webpFile.length() / 1024.0)
            val label = "WebP Image ($kb)"
            when (channelType) {
                ChannelType.MESH -> router.sendPublicMessage(
                    text = label,
                    replyTo = _replyTarget.value,
                    mediaType = MediaType.WEBP,
                    mediaFile = webpFile
                )
                ChannelType.DIRECT -> {
                    val peer = dao.getPeerById(channelKey) ?: return@launch
                    router.sendDirectMessage(
                        peer = peer,
                        text = label,
                        replyTo = _replyTarget.value,
                        mediaType = MediaType.WEBP,
                        mediaFile = webpFile
                    )
                }
                ChannelType.ROOM -> {
                    val room = dao.getRoom(channelKey) ?: return@launch
                    router.sendRoomMessage(
                        room = room,
                        text = label,
                        replyTo = _replyTarget.value,
                        mediaType = MediaType.WEBP,
                        mediaFile = webpFile
                    )
                }
            }
            _replyTarget.value = null
        }
    }

    // --- Emergency Rescue Actions ---

    fun broadcastSos(statusLabel: String, details: String = "") {
        val fix = gpsProvider.currentFixOrLastKnown()
        val bat = gpsProvider.batteryPercentage()
        val s = settings.value
        val medSummary = if (s.medicalCard.includeInSos) s.medicalCard.toCompactSummary() else null
        router.sendSosBeacon(
            statusLabel = statusLabel,
            details = details,
            stealthFavoritesOnly = s.sosStealthFavoritesOnly,
            lat = fix?.latitude,
            lon = fix?.longitude,
            batteryPct = bat,
            medicalSummary = medSummary
        )
        val scopeLabel = if (s.sosStealthFavoritesOnly) "Stealth Favorites (Noise X)" else "Public #mesh (5x Burst)"
        showBanner("SOS dispatched via $scopeLabel")
    }

    fun toggleFlashlightSos() {
        val active = signalController.toggleFlashlightSos()
        showBanner(if (active) "Flashlight SOS Morse active" else "Flashlight SOS stopped")
    }

    fun toggleRescueSiren() {
        val active = signalController.toggleSiren()
        showBanner(if (active) "Rescue Siren active" else "Rescue Siren stopped")
    }

    fun toggleSurvivalMode() {
        val next = if (settings.value.powerMode == PowerMode.SURVIVAL) PowerMode.BALANCED else PowerMode.SURVIVAL
        setPowerMode(next)
    }

    // --- Peer Management, QR Verification & Offline APK Share ---

    fun togglePeerFavorite(peer: PeerEntity) {
        viewModelScope.launch {
            dao.setPeerFavorite(peer.peerId, !peer.isFavorite)
        }
    }

    fun togglePeerVerified(peer: PeerEntity) {
        viewModelScope.launch {
            dao.setPeerVerifiedQr(peer.peerId, !peer.isVerifiedQr)
            showBanner(if (!peer.isVerifiedQr) "${peer.displayName} marked QR verified" else "Verification cleared")
        }
    }

    fun importAndVerifyPeerQrPayload(rawPayload: String): Boolean {
        val parsed = IdentityManager.parseQrPayload(rawPayload) ?: run {
            showBanner("Invalid Zyntra QR payload or cryptographic Peer ID mismatch")
            return false
        }
        viewModelScope.launch {
            val existing = dao.getPeerById(parsed.peerIdHex)
            dao.upsertPeer(
                PeerEntity(
                    peerId = parsed.peerIdHex,
                    displayName = parsed.callsign,
                    pubKeyHex = parsed.publicKeyHex,
                    rssi = existing?.rssi ?: -70,
                    hopDistance = existing?.hopDistance ?: 1,
                    isFavorite = true,
                    isVerifiedQr = true,
                    batteryPct = existing?.batteryPct ?: -1,
                    latitude = existing?.latitude,
                    longitude = existing?.longitude,
                    lastSeenMs = existing?.lastSeenMs ?: System.currentTimeMillis(),
                    isOnline = existing?.isOnline ?: false,
                    isDirectLink = existing?.isDirectLink ?: false
                )
            )
            showBanner("Verified and cached ${parsed.callsign} (${parsed.peerIdHex.take(8).uppercase()})")
        }
        return true
    }

    fun shareOfflineApk() {
        val ok = OfflineApkSharer.shareInstalledApk(getApplication())
        if (!ok) showBanner("Unable to export APK on this device")
    }

    /**
     * Clear Chat: STRICTLY clears ONLY messages in the given chat without touching keys, peers, or mesh links.
     */
    fun clearCurrentChat(channelType: String, channelKey: String) {
        viewModelScope.launch {
            dao.clearMessagesForChannel(channelType, channelKey)
            _replyTarget.value = null
            showBanner("Chat messages cleared - keys and mesh links untouched")
        }
    }

    /**
     * Panic Wipe: permanently destroys cryptographic keys, all chats, peers, rooms, outbox, media, and settings.
     */
    fun executePanicWipe() {
        viewModelScope.launch {
            signalController.stopAll()
            mediaHelper.stopPlayback()
            mediaHelper.cancelVoiceRecording()
            MeshEngine.performPanicWipe()
            _activeDirectPeerId.value = null
            _activeRoomName.value = null
            _replyTarget.value = null
            ensureDefaultRoomsExist()
            showBanner("Panic Wipe complete - fresh Curve25519 identity generated")
        }
    }

    override fun onCleared() {
        signalController.stopAll()
        mediaHelper.stopPlayback()
        mediaHelper.cancelVoiceRecording()
        stopHardwareSensors()
        super.onCleared()
    }
}
