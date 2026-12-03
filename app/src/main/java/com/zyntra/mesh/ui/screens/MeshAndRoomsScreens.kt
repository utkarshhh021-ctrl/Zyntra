package com.zyntra.mesh.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.ZyntraEmerald
import com.zyntra.mesh.data.ChannelType
import com.zyntra.mesh.data.MessageEntity
import com.zyntra.mesh.data.PeerEntity
import com.zyntra.mesh.data.RoomEntity
import com.zyntra.mesh.ui.components.ChatComposerBar
import com.zyntra.mesh.ui.components.ChatHeaderStrip
import com.zyntra.mesh.ui.components.SwipeableMessageBubble
import com.zyntra.mesh.ui.components.formatShortTime

/**
 * Tab 1: Public #mesh broadcast chat with IRC commands, Swipe-to-Reply, Clear Chat, GPS/Battery, Opus Voice, WebP Image.
 */
@Composable
fun MeshChatScreen(
    messages: List<MessageEntity>,
    onlinePeerCount: Int,
    effectiveTtl: Int,
    replyTarget: MessageEntity?,
    isRecordingVoice: Boolean,
    playingVoicePath: String?,
    onSetReply: (MessageEntity?) -> Unit,
    onSendText: (String) -> Unit,
    onShareGpsBattery: () -> Unit,
    onPickImage: () -> Unit,
    onStartVoiceRecord: () -> Unit,
    onStopVoiceRecord: () -> Unit,
    onToggleVoicePlay: (String) -> Unit,
    onRequestClearChat: () -> Unit
) {
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) {
            listState.animateScrollToItem(messages.size - 1)
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        ChatHeaderStrip(
            title = "#mesh",
            subtitle = "Public Multi-Hop Broadcast  |  TTL $effectiveTtl  |  $onlinePeerCount Active",
            onClearChat = onRequestClearChat
        )

        // Quick IRC command strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.65f))
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf("/who", "/join #ops", "/slap node", "/clear").forEach { cmd ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                        .clickable {
                            if (cmd == "/who" || cmd == "/clear") {
                                onSendText(cmd)
                            } else {
                                input = "$cmd "
                            }
                        }
                ) {
                    Text(
                        text = cmd,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
        }

        if (messages.isEmpty()) {
            EmptyChatPlaceholder(
                icon = Icons.Rounded.Public,
                title = "#mesh Channel Ready",
                subtitle = "Broadcasts travel up to 7 BLE hops offline. Swipe right on any message to @Reply, hold the mic for Opus voice, or type /who.",
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp)
            ) {
                items(messages, key = { it.id }) { msg ->
                    SwipeableMessageBubble(
                        message = msg,
                        isPlayingVoice = playingVoicePath == msg.mediaPath,
                        onSwipeReply = onSetReply,
                        onToggleVoicePlay = onToggleVoicePlay
                    )
                }
            }
        }

        ChatComposerBar(
            inputValue = input,
            onInputChange = { input = it },
            placeholder = "Message #mesh or /who, /msg, /join...",
            replyTarget = replyTarget,
            onClearReply = { onSetReply(null) },
            isRecordingVoice = isRecordingVoice,
            onSendText = {
                onSendText(input)
                input = ""
            },
            onShareGpsBattery = onShareGpsBattery,
            onPickImage = onPickImage,
            onStartVoiceRecord = onStartVoiceRecord,
            onStopVoiceRecord = onStopVoiceRecord
        )
    }
}

/**
 * Tab 2: Direct 1-on-1 encrypted DM list & active Noise XX / Noise X Mesh thread.
 */
@Composable
fun DirectMessagesScreen(
    peers: List<PeerEntity>,
    allDirectMessages: List<MessageEntity>,
    activePeerId: String?,
    activeMessages: List<MessageEntity>,
    replyTarget: MessageEntity?,
    isRecordingVoice: Boolean,
    playingVoicePath: String?,
    onOpenPeer: (String) -> Unit,
    onClosePeer: () -> Unit,
    onSetReply: (MessageEntity?) -> Unit,
    onSendDirectText: (String, String) -> Unit,
    onShareGpsBattery: (String) -> Unit,
    onPickImage: (String) -> Unit,
    onStartVoiceRecord: () -> Unit,
    onStopVoiceRecord: (String) -> Unit,
    onToggleVoicePlay: (String) -> Unit,
    onRequestClearChat: (String) -> Unit
) {
    val activePeer = peers.firstOrNull { it.peerId == activePeerId }

    if (activePeerId != null) {
        BackHandler { onClosePeer() }
        var input by remember { mutableStateOf("") }
        val listState = rememberLazyListState()
        val isDirectRange = activePeer?.isDirectLink == true
        val cryptoBadge = if (isDirectRange) "Noise XX" else "Noise X Mesh"

        LaunchedEffect(activeMessages.size) {
            if (activeMessages.isNotEmpty()) {
                listState.animateScrollToItem(activeMessages.size - 1)
            }
        }

        Column(modifier = Modifier.fillMaxSize()) {
            ChatHeaderStrip(
                title = activePeer?.displayName ?: "Peer ${activePeerId.take(6).uppercase()}",
                subtitle = if (activePeer?.isOnline == true) {
                    "ID ${activePeerId.take(8).uppercase()}  |  ${activePeer.rssi} dBm  |  ${activePeer.hopDistance}H"
                } else {
                    "ID ${activePeerId.take(8).uppercase()}  |  Store-and-Forward Courier Active"
                },
                cryptoBadge = cryptoBadge,
                showBack = true,
                onBack = onClosePeer,
                onClearChat = { onRequestClearChat(activePeerId) }
            )

            if (activeMessages.isEmpty()) {
                EmptyChatPlaceholder(
                    icon = Icons.Rounded.Lock,
                    title = "End-to-End Encrypted DM",
                    subtitle = "Secured with Curve25519 + ChaCha20-Poly1305 ($cryptoBadge). Delivery and Read icons update only on verified signed ACKs.",
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(activeMessages, key = { it.id }) { msg ->
                        SwipeableMessageBubble(
                            message = msg,
                            isPlayingVoice = playingVoicePath == msg.mediaPath,
                            onSwipeReply = onSetReply,
                            onToggleVoicePlay = onToggleVoicePlay
                        )
                    }
                }
            }

            ChatComposerBar(
                inputValue = input,
                onInputChange = { input = it },
                placeholder = "Encrypted message ($cryptoBadge)...",
                replyTarget = replyTarget,
                onClearReply = { onSetReply(null) },
                isRecordingVoice = isRecordingVoice,
                onSendText = {
                    onSendDirectText(activePeerId, input)
                    input = ""
                },
                onShareGpsBattery = { onShareGpsBattery(activePeerId) },
                onPickImage = { onPickImage(activePeerId) },
                onStartVoiceRecord = onStartVoiceRecord,
                onStopVoiceRecord = { onStopVoiceRecord(activePeerId) }
            )
        }
        return
    }

    // DM Thread & Cached Peer Directory
    Column(modifier = Modifier.fillMaxSize()) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Text(
                    text = "Direct Encrypted Messaging",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "Noise XX (direct 1-hop) and Noise X Sealed Sender (up to 7 BLE hops)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (peers.isEmpty()) {
            EmptyChatPlaceholder(
                icon = Icons.Rounded.Person,
                title = "No Peers Cached Yet",
                subtitle = "Nearby Zyntra nodes appear here automatically over BLE discovery, or verify a peer QR code in the Network tab to start an encrypted DM.",
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(peers, key = { it.peerId }) { peer ->
                    val lastMsg = allDirectMessages.firstOrNull { it.channelKey == peer.peerId }
                    val lockBadge = if (peer.isDirectLink) "Noise XX" else "Noise X Mesh"
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                            .clickable { onOpenPeer(peer.peerId) }
                            .testTag("direct_peer_card_${peer.peerId}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (peer.isOnline) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceVariant
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = peer.displayName.take(2).uppercase(),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (peer.isOnline) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = peer.displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (peer.isVerifiedQr) {
                                        Icon(
                                            imageVector = Icons.Rounded.VerifiedUser,
                                            contentDescription = "QR Verified",
                                            tint = ZyntraEmerald,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                    Spacer(Modifier.weight(1f))
                                    Text(
                                        text = lockBadge,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = ZyntraEmerald,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(ZyntraEmerald.copy(alpha = 0.14f))
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Spacer(Modifier.height(3.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = lastMsg?.content ?: "ID ${peer.peerId.take(8).uppercase()} - Tap to chat",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (lastMsg != null) {
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = formatShortTime(lastMsg.timestamp),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Tab 3: Hashtag Rooms with optional AES-256 password encryption and Clear Chat.
 */
@Composable
fun RoomsScreen(
    rooms: List<RoomEntity>,
    activeRoomName: String?,
    activeMessages: List<MessageEntity>,
    replyTarget: MessageEntity?,
    isRecordingVoice: Boolean,
    playingVoicePath: String?,
    onOpenRoom: (String) -> Unit,
    onCloseRoom: () -> Unit,
    onCreateOrJoinRoom: (name: String, password: String?) -> Unit,
    onSetReply: (MessageEntity?) -> Unit,
    onSendRoomText: (String, String) -> Unit,
    onShareGpsBattery: (String) -> Unit,
    onPickImage: (String) -> Unit,
    onStartVoiceRecord: () -> Unit,
    onStopVoiceRecord: (String) -> Unit,
    onToggleVoicePlay: (String) -> Unit,
    onRequestClearChat: (String) -> Unit
) {
    var showCreateDialog by remember { mutableStateOf(false) }

    if (activeRoomName != null) {
        BackHandler { onCloseRoom() }
        val room = rooms.firstOrNull { it.roomName == activeRoomName }
        var input by remember { mutableStateOf("") }
        val listState = rememberLazyListState()

        LaunchedEffect(activeMessages.size) {
            if (activeMessages.isNotEmpty()) {
                listState.animateScrollToItem(activeMessages.size - 1)
            }
        }

        Column(modifier = Modifier.fillMaxSize()) {
            ChatHeaderStrip(
                title = activeRoomName,
                subtitle = if (room?.isPasswordProtected == true) {
                    "Password-Protected Hashtag Channel"
                } else {
                    "Open Mesh Hashtag Channel"
                },
                cryptoBadge = if (room?.isPasswordProtected == true) "AES-256" else null,
                showBack = true,
                onBack = onCloseRoom,
                onClearChat = { onRequestClearChat(activeRoomName) }
            )

            if (activeMessages.isEmpty()) {
                EmptyChatPlaceholder(
                    icon = Icons.Rounded.Tag,
                    title = "$activeRoomName Ready",
                    subtitle = if (room?.isPasswordProtected == true) {
                        "All messages in this room are encrypted with AES-256-GCM before entering the BLE mesh."
                    } else {
                        "Open room broadcasting across nearby Zyntra nodes."
                    },
                    modifier = Modifier.weight(1f)
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    items(activeMessages, key = { it.id }) { msg ->
                        SwipeableMessageBubble(
                            message = msg,
                            isPlayingVoice = playingVoicePath == msg.mediaPath,
                            onSwipeReply = onSetReply,
                            onToggleVoicePlay = onToggleVoicePlay
                        )
                    }
                }
            }

            ChatComposerBar(
                inputValue = input,
                onInputChange = { input = it },
                placeholder = "Message $activeRoomName...",
                replyTarget = replyTarget,
                onClearReply = { onSetReply(null) },
                isRecordingVoice = isRecordingVoice,
                onSendText = {
                    onSendRoomText(activeRoomName, input)
                    input = ""
                },
                onShareGpsBattery = { onShareGpsBattery(activeRoomName) },
                onPickImage = { onPickImage(activeRoomName) },
                onStartVoiceRecord = onStartVoiceRecord,
                onStopVoiceRecord = { onStopVoiceRecord(activeRoomName) }
            )
        }
        return
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                    Text(
                        text = "Hashtag Mesh Rooms",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Join topic channels or lock private groups with AES-256-GCM passphrases",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 84.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(rooms, key = { it.roomName }) { room ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
                            .clickable { onOpenRoom(room.roomName) }
                            .testTag("room_card_${room.roomName}")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (room.isPasswordProtected) ZyntraEmerald.copy(alpha = 0.16f)
                                        else MaterialTheme.colorScheme.primaryContainer
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = if (room.isPasswordProtected) Icons.Rounded.Lock else Icons.Rounded.Tag,
                                    contentDescription = room.roomName,
                                    tint = if (room.isPasswordProtected) ZyntraEmerald else MaterialTheme.colorScheme.primary
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        text = room.roomName,
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = if (room.isPasswordProtected) "AES-256" else "OPEN",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (room.isPasswordProtected) ZyntraEmerald else MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(5.dp))
                                            .background(
                                                if (room.isPasswordProtected) ZyntraEmerald.copy(alpha = 0.15f)
                                                else MaterialTheme.colorScheme.primaryContainer
                                            )
                                            .padding(horizontal = 6.dp, vertical = 2.dp)
                                    )
                                }
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    text = room.lastMessagePreview.ifBlank { "Tap to open room" },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        FloatingActionButton(
            onClick = { showCreateDialog = true },
            containerColor = MaterialTheme.colorScheme.primary,
            contentColor = MaterialTheme.colorScheme.onPrimary,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(16.dp)
                .testTag("create_room_fab")
        ) {
            Icon(Icons.Rounded.Add, contentDescription = "Join or Create Hashtag Room")
        }
    }

    if (showCreateDialog) {
        CreateRoomDialog(
            onDismiss = { showCreateDialog = false },
            onConfirm = { name, pass ->
                onCreateOrJoinRoom(name, pass)
                showCreateDialog = false
            }
        )
    }
}

@Composable
private fun CreateRoomDialog(
    onDismiss: () -> Unit,
    onConfirm: (name: String, password: String?) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Forum, contentDescription = "Join Room") },
        title = { Text("Join or Create Hashtag Room") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Room Name (e.g. #sector-4)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("Optional AES-256 Password") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    leadingIcon = {
                        Icon(
                            imageVector = if (password.isNotBlank()) Icons.Rounded.Lock else Icons.Rounded.LockOpen,
                            contentDescription = "Encryption Password"
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(name, password.ifBlank { null }) },
                enabled = name.trim().isNotEmpty()
            ) {
                Text("Join Room")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun EmptyChatPlaceholder(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(28.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(64.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f))
                    .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = title,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(30.dp)
                )
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
