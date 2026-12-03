package com.zyntra.mesh.ui.screens

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Chat
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.Bluetooth
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MedicalInformation
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SignalCellularAlt
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.ZyntraAmber
import com.example.ui.theme.ZyntraCrimson
import com.example.ui.theme.ZyntraCyan
import com.example.ui.theme.ZyntraEmerald
import com.zyntra.mesh.ble.DeliveryMetrics
import com.zyntra.mesh.crypto.LocalIdentity
import com.zyntra.mesh.data.MedicalCard
import com.zyntra.mesh.data.PeerEntity
import com.zyntra.mesh.data.PowerMode
import com.zyntra.mesh.data.StorageJanitor
import com.zyntra.mesh.data.UserSettings
import com.zyntra.mesh.hardware.QrCodeGenerator
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

/**
 * Tab 4: Network - Live BLE Peers Radar, Identity QR Card, Medical Card Editor,
 * Delivery Metrics, Power Mode Selector, Theme Toggle, Offline APK Share, Battery Exemption, Panic Wipe.
 */
@Composable
fun NetworkScreen(
    identity: LocalIdentity,
    settings: UserSettings,
    peers: List<PeerEntity>,
    metrics: DeliveryMetrics,
    outboxCount: Int,
    courierCount: Int,
    gossipCount: Int,
    mediaBytesUsed: Long,
    onToggleFavorite: (PeerEntity) -> Unit,
    onToggleVerifyPeer: (PeerEntity) -> Unit,
    onOpenDirectChat: (String) -> Unit,
    onUpdateCallsign: (String) -> Unit,
    onImportQrPeer: (String) -> Boolean,
    onSaveMedicalCard: (MedicalCard) -> Unit,
    onSelectPowerMode: (PowerMode) -> Unit,
    onToggleDarkTheme: (Boolean) -> Unit,
    onRequestBatteryExemption: () -> Unit,
    onShareOfflineApk: () -> Unit,
    onTriggerPanicWipe: () -> Unit
) {
    var showVerifyQrDialog by remember { mutableStateOf(false) }
    var showMedicalEditor by remember { mutableStateOf(false) }
    var callsignDraft by remember(settings.callsign) { mutableStateOf(settings.callsign) }
    val clipboard = LocalClipboardManager.current

    val qrPayload = remember(identity.peerIdHex, settings.callsign) {
        identity.buildQrPayload(settings.callsign)
    }
    val qrBitmap = remember(qrPayload) { QrCodeGenerator.generateQrBitmap(qrPayload, 420) }

    val onlinePeers = peers.filter { it.isOnline }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Live BLE Peers Radar (Zero Ghost Peers - 30s Heartbeat Expiry)
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.Bluetooth, contentDescription = "BLE Radar", tint = MaterialTheme.colorScheme.primary)
                            Column {
                                Text("Live BLE Peers Radar", style = MaterialTheme.typography.titleMedium)
                                Text(
                                    text = "8-byte Cryptographic Peer ID  |  30s Heartbeat Expiry (0 Ghosts)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text(
                            text = "${onlinePeers.size} LIVE",
                            style = MaterialTheme.typography.labelMedium,
                            color = ZyntraEmerald,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    LiveBleRadarCanvas(onlinePeers = onlinePeers)
                }
            }
        }

        // Live Peer Cards
        if (peers.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Scanning BLE spectrum for Zyntra beacons. Peers expire immediately after 30 seconds without a heartbeat so zero ghost peers remain.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(peers, key = { it.peerId }) { peer ->
                PeerRadarRowCard(
                    peer = peer,
                    onToggleFavorite = { onToggleFavorite(peer) },
                    onToggleVerify = { onToggleVerifyPeer(peer) },
                    onOpenDirect = { onOpenDirectChat(peer.peerId) }
                )
            }
        }

        // 2. My Identity QR Card + Callsign + Verify Peer QR
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.QrCode2, contentDescription = "Identity QR", tint = MaterialTheme.colorScheme.primary)
                            Text("My Identity QR Card", style = MaterialTheme.typography.titleMedium)
                        }
                        OutlinedButton(
                            onClick = { showVerifyQrDialog = true },
                            modifier = Modifier.testTag("verify_peer_qr_button")
                        ) {
                            Icon(Icons.Rounded.QrCodeScanner, contentDescription = "Verify Peer QR", modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Verify Peer")
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (qrBitmap != null) {
                            Box(
                                modifier = Modifier
                                    .size(112.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(Color.White)
                                    .padding(6.dp)
                            ) {
                                Image(
                                    bitmap = qrBitmap,
                                    contentDescription = "My Zyntra Cryptographic Identity QR Code",
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "PEER ID (8-BYTE SHA-256)",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = identity.peerIdHex.uppercase(),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = "FINGERPRINT",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = identity.fingerprint,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            TextButton(
                                onClick = { clipboard.setText(AnnotatedString(qrPayload)) },
                                contentPadding = PaddingValues(0.dp)
                            ) {
                                Icon(Icons.Rounded.ContentCopy, contentDescription = "Copy QR Payload", modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Copy QR Payload", style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = callsignDraft,
                            onValueChange = { callsignDraft = it.take(24) },
                            label = { Text("Node Callsign") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = { onUpdateCallsign(callsignDraft) },
                            enabled = callsignDraft.trim().isNotEmpty() && callsignDraft.trim() != settings.callsign
                        ) {
                            Text("Save")
                        }
                    }
                }
            }
        }

        // 3. Medical Card Summary & Editor
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Rounded.MedicalInformation, contentDescription = "Medical Card", tint = ZyntraCrimson)
                            Text("Emergency Medical Card", style = MaterialTheme.typography.titleMedium)
                        }
                        OutlinedButton(
                            onClick = { showMedicalEditor = true },
                            modifier = Modifier.testTag("edit_medical_card_button")
                        ) {
                            Text("Edit")
                        }
                    }
                    val med = settings.medicalCard
                    Text(
                        text = "Blood Type: ${med.bloodType}  |  Include in SOS: ${if (med.includeInSos) "Enabled" else "Off"}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (med.allergies.isNotBlank() || med.medications.isNotBlank() || med.emergencyNotes.isNotBlank()) {
                        Text(
                            text = med.toCompactSummary(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            text = "Add blood type, allergies, and critical notes to attach automatically to SOS beacons.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 4. Delivery Metrics & StorageJanitor
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Speed, contentDescription = "Delivery Metrics", tint = MaterialTheme.colorScheme.primary)
                        Text("BLE Mesh Delivery Metrics", style = MaterialTheme.typography.titleMedium)
                    }

                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile("GATT Pool", "${metrics.activeGattLinks}/6", Modifier.weight(1f))
                        MetricTile("Effective TTL", "${metrics.effectiveTtl} Hops", Modifier.weight(1f))
                        MetricTile("BT Adv Mode", if (metrics.extendedAdvSupported) "BT 5.0 AE" else "Legacy 4.2", Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile("Sent / Rx", "${metrics.packetsSent} / ${metrics.packetsReceived}", Modifier.weight(1f))
                        MetricTile("Relayed", "${metrics.packetsRelayed}", Modifier.weight(1f))
                        MetricTile("Signed ACKs", "${metrics.signedDeliveryAcks}D / ${metrics.signedReadAcks}R", Modifier.weight(1f))
                    }
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetricTile("Outbox", "$outboxCount", Modifier.weight(1f))
                        MetricTile("Couriers", "$courierCount/40", Modifier.weight(1f))
                        MetricTile("Gossip", "$gossipCount/1K", Modifier.weight(1f))
                    }

                    val usedMb = mediaBytesUsed / (1024.0 * 1024.0)
                    val capProgress = (mediaBytesUsed.toFloat() / StorageJanitor.MAX_MEDIA_BYTES.toFloat()).coerceIn(0f, 1f)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("Media Cache (StorageJanitor 50 MiB Cap)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(String.format(Locale.US, "%.2f / 50.0 MiB", usedMb), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        LinearProgressIndicator(
                            progress = { capProgress },
                            color = MaterialTheme.colorScheme.primary,
                            trackColor = MaterialTheme.colorScheme.surfaceVariant,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                    }
                }
            }
        }

        // 5. Power Mode, Theme, Battery Exemption, Offline APK Share & Panic Wipe
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(16.dp))
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Radio Power Mode", style = MaterialTheme.typography.titleMedium)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PowerMode.entries.forEach { mode ->
                            val selected = settings.powerMode == mode
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                                    .border(
                                        1.dp,
                                        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                                        RoundedCornerShape(10.dp)
                                    )
                                    .clickable { onSelectPowerMode(mode) }
                                    .padding(horizontal = 8.dp, vertical = 10.dp)
                                    .testTag("power_mode_${mode.name.lowercase()}"),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = mode.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                    Text(
                        text = settings.powerMode.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    // Dark / Light Mode Toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(
                                imageVector = if (settings.isDarkTheme) Icons.Rounded.DarkMode else Icons.Rounded.LightMode,
                                contentDescription = "Theme Mode",
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text("Dark Cyber Theme", style = MaterialTheme.typography.bodyMedium)
                        }
                        Switch(
                            checked = settings.isDarkTheme,
                            onCheckedChange = onToggleDarkTheme,
                            modifier = Modifier.testTag("theme_mode_switch")
                        )
                    }

                    // Battery Optimization Exemption
                    OutlinedButton(
                        onClick = onRequestBatteryExemption,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("battery_exemption_button")
                    ) {
                        Icon(Icons.Rounded.BatteryAlert, contentDescription = "Battery Exemption", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Allow Uninterrupted Background Mesh (Battery)")
                    }

                    // Offline APK Share via FileProvider
                    Button(
                        onClick = onShareOfflineApk,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("offline_apk_share_button")
                    ) {
                        Icon(Icons.Rounded.Share, contentDescription = "Share APK Offline", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Share Zyntra APK Offline")
                    }

                    // Panic Wipe Button
                    Button(
                        onClick = onTriggerPanicWipe,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ZyntraCrimson,
                            contentColor = Color.White
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("network_panic_wipe_button")
                    ) {
                        Icon(Icons.Rounded.DeleteForever, contentDescription = "Panic Wipe", modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Panic Wipe All Keys and Data")
                    }
                }
            }
        }
    }

    if (showVerifyQrDialog) {
        VerifyPeerQrDialog(
            onDismiss = { showVerifyQrDialog = false },
            onVerify = { payload ->
                if (onImportQrPeer(payload)) {
                    showVerifyQrDialog = false
                }
            }
        )
    }

    if (showMedicalEditor) {
        MedicalCardEditorDialog(
            initial = settings.medicalCard,
            onDismiss = { showMedicalEditor = false },
            onSave = { card ->
                onSaveMedicalCard(card)
                showMedicalEditor = false
            }
        )
    }
}

@Composable
private fun LiveBleRadarCanvas(onlinePeers: List<PeerEntity>) {
    val infinite = rememberInfiniteTransition(label = "radarSweep")
    val sweepAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(4200, easing = LinearEasing)),
        label = "sweepDeg"
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(150.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xFF060A11)),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxR = minOf(size.width, size.height) * 0.44f

            // Concentric radar rings
            listOf(0.33f, 0.66f, 1.0f).forEach { frac ->
                drawCircle(
                    color = ZyntraCyan.copy(alpha = 0.22f),
                    radius = maxR * frac,
                    center = center,
                    style = Stroke(width = 1.5f)
                )
            }
            // Crosshairs
            drawLine(ZyntraCyan.copy(alpha = 0.14f), Offset(center.x - maxR, center.y), Offset(center.x + maxR, center.y), 1.5f)
            drawLine(ZyntraCyan.copy(alpha = 0.14f), Offset(center.x, center.y - maxR), Offset(center.x, center.y + maxR), 1.5f)

            // Rotating scan beam
            val rad = Math.toRadians(sweepAngle.toDouble())
            val endX = center.x + (maxR * cos(rad)).toFloat()
            val endY = center.y + (maxR * sin(rad)).toFloat()
            drawLine(
                color = ZyntraCyan.copy(alpha = 0.78f),
                start = center,
                end = Offset(endX, endY),
                strokeWidth = 3f,
                cap = StrokeCap.Round
            )

            // Center self node
            drawCircle(color = ZyntraCyan, radius = 5.5f, center = center)

            // Plot real online BLE peers by RSSI distance and deterministic peerId angle
            onlinePeers.forEach { peer ->
                val distNorm = (1f - ((peer.rssi + 100f) / 60f).coerceIn(0.15f, 0.92f))
                val angleDeg = (peer.peerId.hashCode() and 0x7FFFFFFF) % 360
                val aRad = Math.toRadians(angleDeg.toDouble())
                val px = center.x + (maxR * distNorm * cos(aRad)).toFloat()
                val py = center.y + (maxR * distNorm * sin(aRad)).toFloat()
                val color = if (peer.isVerifiedQr) ZyntraEmerald else ZyntraCyan
                drawCircle(color = color.copy(alpha = 0.28f), radius = 11f, center = Offset(px, py))
                drawCircle(color = color, radius = 4.5f, center = Offset(px, py))
            }
        }
    }
}

@Composable
private fun PeerRadarRowCard(
    peer: PeerEntity,
    onToggleFavorite: () -> Unit,
    onToggleVerify: () -> Unit,
    onOpenDirect: () -> Unit
) {
    val signalColor = when {
        !peer.isOnline -> MaterialTheme.colorScheme.onSurfaceVariant
        peer.rssi >= -65 -> ZyntraEmerald
        peer.rssi >= -80 -> ZyntraCyan
        else -> ZyntraAmber
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(14.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(14.dp))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(if (peer.isOnline) ZyntraEmerald else MaterialTheme.colorScheme.outline)
                    )
                    Text(
                        text = peer.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (peer.isVerifiedQr) {
                        Icon(
                            imageVector = Icons.Rounded.VerifiedUser,
                            contentDescription = "Verified QR",
                            tint = ZyntraEmerald,
                            modifier = Modifier.size(15.dp)
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "ID ${peer.peerId.take(8).uppercase()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Rounded.SignalCellularAlt,
                            contentDescription = "Signal Strength",
                            tint = signalColor,
                            modifier = Modifier.size(13.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = if (peer.isOnline) "${peer.rssi} dBm  |  ${peer.hopDistance}H" else "Offline (Cached Key)",
                            style = MaterialTheme.typography.labelSmall,
                            color = signalColor
                        )
                    }
                }
            }

            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (peer.isFavorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    contentDescription = "Toggle Favorite",
                    tint = if (peer.isFavorite) ZyntraAmber else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onToggleVerify) {
                Icon(
                    imageVector = Icons.Rounded.VerifiedUser,
                    contentDescription = "Verify Peer Identity",
                    tint = if (peer.isVerifiedQr) ZyntraEmerald else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(onClick = onOpenDirect) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Chat,
                    contentDescription = "Direct Encrypted Chat",
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun MetricTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
            .padding(horizontal = 8.dp, vertical = 8.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )
    }
}

@Composable
private fun VerifyPeerQrDialog(
    onDismiss: () -> Unit,
    onVerify: (String) -> Unit
) {
    var payload by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.QrCodeScanner, contentDescription = "Verify Peer QR") },
        title = { Text("Verify Peer Identity QR") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Paste a peer's Zyntra QR identity string (zyntra://v1/...) to verify their Curve25519 public key and 8-byte Peer ID offline.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedTextField(
                    value = payload,
                    onValueChange = { payload = it },
                    label = { Text("zyntra://v1/<peerId>/<pubKey>/<name>") },
                    maxLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(onClick = { onVerify(payload) }, enabled = payload.isNotBlank()) {
                Text("Verify & Cache Key")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun MedicalCardEditorDialog(
    initial: MedicalCard,
    onDismiss: () -> Unit,
    onSave: (MedicalCard) -> Unit
) {
    var fullName by remember { mutableStateOf(initial.fullName) }
    var bloodType by remember { mutableStateOf(initial.bloodType) }
    var allergies by remember { mutableStateOf(initial.allergies) }
    var medications by remember { mutableStateOf(initial.medications) }
    var notes by remember { mutableStateOf(initial.emergencyNotes) }
    var includeInSos by remember { mutableStateOf(initial.includeInSos) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.MedicalInformation, contentDescription = "Edit Medical Card", tint = ZyntraCrimson) },
        title = { Text("Emergency Medical Card") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = fullName,
                    onValueChange = { fullName = it },
                    label = { Text("Full Name (Optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = bloodType,
                    onValueChange = { bloodType = it },
                    label = { Text("Blood Type (e.g. O+, A-, AB+)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = allergies,
                    onValueChange = { allergies = it },
                    label = { Text("Allergies") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = medications,
                    onValueChange = { medications = it },
                    label = { Text("Medications") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Emergency Notes") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Attach Summary to SOS Beacons", style = MaterialTheme.typography.bodySmall)
                    Switch(checked = includeInSos, onCheckedChange = { includeInSos = it })
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onSave(
                        MedicalCard(
                            fullName = fullName,
                            bloodType = bloodType.ifBlank { "Unknown" },
                            allergies = allergies,
                            medications = medications,
                            emergencyNotes = notes,
                            includeInSos = includeInSos
                        )
                    )
                }
            ) {
                Text("Save Offline")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
