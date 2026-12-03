package com.zyntra.mesh.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Campaign
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Dangerous
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FlashlightOn
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.MedicalInformation
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material.icons.rounded.Sos
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.theme.ZyntraAmber
import com.example.ui.theme.ZyntraCrimson
import com.example.ui.theme.ZyntraCyan
import com.example.ui.theme.ZyntraEmerald
import com.zyntra.mesh.data.MedicalCard
import com.zyntra.mesh.data.MessageEntity
import com.zyntra.mesh.data.PeerEntity
import com.zyntra.mesh.data.PowerMode
import com.zyntra.mesh.hardware.FirstAidHandbook
import com.zyntra.mesh.hardware.FirstAidTopic
import com.zyntra.mesh.hardware.OfflineFix
import com.zyntra.mesh.hardware.OfflineGpsProvider
import java.util.Locale
import kotlin.math.roundToInt

private data class QuickStatusSpec(
    val code: String,
    val label: String,
    val icon: ImageVector,
    val accent: Color
)

private val QUICK_RESCUE_STATUSES = listOf(
    QuickStatusSpec("TRAPPED", "TRAPPED / NEED RESCUE", Icons.Rounded.Warning, ZyntraCrimson),
    QuickStatusSpec("MEDICAL", "MEDICAL EMERGENCY", Icons.Rounded.LocalHospital, ZyntraCrimson),
    QuickStatusSpec("SAFE", "I AM SAFE", Icons.Rounded.CheckCircle, ZyntraEmerald),
    QuickStatusSpec("SUPPLIES", "NEED WATER / SUPPLIES", Icons.Rounded.WaterDrop, ZyntraCyan),
    QuickStatusSpec("DANGER", "DANGER ZONE", Icons.Rounded.Dangerous, ZyntraAmber)
)

/**
 * Expanded Emergency Rescue Hub rendered in Rescue Mode while all 4 tabs stay active below.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RescueHubPanel(
    lastFix: OfflineFix?,
    batteryPct: Int,
    medicalCard: MedicalCard,
    sosStealthFavoritesOnly: Boolean,
    azimuthDegrees: Float,
    peers: List<PeerEntity>,
    recentSos: List<MessageEntity>,
    selectedCompassPeerId: String?,
    isFlashlightSos: Boolean,
    isSirenActive: Boolean,
    isSurvivalMode: Boolean,
    isStealthMode: Boolean,
    onToggleSosStealth: (Boolean) -> Unit,
    onSendSos: (statusLabel: String, details: String) -> Unit,
    onSelectCompassTarget: (String?) -> Unit,
    onToggleFlashlight: () -> Unit,
    onToggleSiren: () -> Unit,
    onToggleSurvival: () -> Unit,
    onToggleStealth: () -> Unit
) {
    var expanded by remember { mutableStateOf(true) }
    var showHandbook by remember { mutableStateOf(false) }

    // Resolve target for Tactical Compass & RSSI Finder (selected peer, or latest SOS with GPS, or strongest online peer)
    val compassPeer = peers.firstOrNull { it.peerId == selectedCompassPeerId }
        ?: peers.firstOrNull { it.isOnline }
    val latestSosWithGps = recentSos.firstOrNull { it.latitude != null && it.longitude != null }
    val targetLat = compassPeer?.latitude ?: latestSosWithGps?.latitude
    val targetLon = compassPeer?.longitude ?: latestSosWithGps?.longitude
    val targetName = compassPeer?.displayName ?: latestSosWithGps?.senderName ?: "No Target Locked"
    val targetRssi = compassPeer?.rssi ?: -100

    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, ZyntraCrimson.copy(alpha = 0.45f))
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            // Rescue Hub Title Bar (collapsible so chat tabs remain effortless to scroll)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(ZyntraCrimson.copy(alpha = 0.14f))
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Sos,
                        contentDescription = "Emergency Rescue Hub",
                        tint = ZyntraCrimson,
                        modifier = Modifier.size(20.dp)
                    )
                    Column {
                        Text(
                            text = "EMERGENCY RESCUE HUB",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = ZyntraCrimson
                        )
                        Text(
                            text = if (lastFix != null) {
                                String.format(Locale.US, "GPS %.4f, %.4f  |  BAT %d%%", lastFix.latitude, lastFix.longitude, batteryPct)
                            } else {
                                "Offline GPS Acquiring  |  BAT $batteryPct%"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Icon(
                    imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    contentDescription = if (expanded) "Collapse Rescue Hub" else "Expand Rescue Hub",
                    tint = ZyntraCrimson
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 1. One-Tap SOS Beacon + Public #mesh vs Stealth Favorites Noise X Toggle
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { onSendSos("EMERGENCY SOS BEACON", "Immediate rescue assistance requested") },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ZyntraCrimson,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .weight(1.3f)
                                .height(54.dp)
                                .testTag("one_tap_sos_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Sos,
                                contentDescription = "Send SOS Beacon",
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "SEND SOS BEACON",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = if (sosStealthFavoritesOnly) "Stealth Favorites (Noise X)" else "Public #mesh (5x Burst)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = Color.White.copy(alpha = 0.88f)
                                )
                            }
                        }

                        // Toggle Public vs Stealth Favorites SOS
                        Column(
                            modifier = Modifier
                                .weight(0.75f)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                                .clickable { onToggleSosStealth(!sosStealthFavoritesOnly) }
                                .padding(horizontal = 8.dp, vertical = 8.dp)
                                .testTag("sos_scope_toggle"),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = if (sosStealthFavoritesOnly) "STEALTH X" else "PUBLIC",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (sosStealthFavoritesOnly) ZyntraAmber else MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                text = if (medicalCard.includeInSos && medicalCard.toCompactSummary().isNotBlank()) {
                                    "+Med Card"
                                } else {
                                    "GPS + Bat"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1
                            )
                        }
                    }

                    // 2. Five Quick Rescue Status Cards
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QUICK_RESCUE_STATUSES.forEach { spec ->
                            Surface(
                                color = spec.accent.copy(alpha = 0.14f),
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier
                                    .border(1.dp, spec.accent.copy(alpha = 0.5f), RoundedCornerShape(10.dp))
                                    .clickable { onSendSos(spec.label, "") }
                                    .testTag("quick_status_${spec.code.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = spec.icon,
                                        contentDescription = spec.label,
                                        tint = spec.accent,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = spec.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                }
                            }
                        }
                    }

                    // 3. Tactical Rescue Compass & BLE RSSI Proximity Finder
                    TacticalCompassRssiCard(
                        azimuthDegrees = azimuthDegrees,
                        localFix = lastFix,
                        targetName = targetName,
                        targetLat = targetLat,
                        targetLon = targetLon,
                        targetRssi = targetRssi,
                        peers = peers,
                        selectedPeerId = compassPeer?.peerId,
                        onSelectPeer = onSelectCompassTarget
                    )

                    // 4. Hardware Tools Strip: Flashlight SOS Morse, Siren, Survival 60s, Stealth, First-Aid Handbook
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RescueToolChip(
                            label = if (isFlashlightSos) "Morse ON" else "Flash SOS",
                            icon = Icons.Rounded.FlashlightOn,
                            active = isFlashlightSos,
                            activeColor = ZyntraAmber,
                            tag = "tool_flashlight_sos",
                            onClick = onToggleFlashlight
                        )
                        RescueToolChip(
                            label = if (isSirenActive) "Siren ON" else "Siren",
                            icon = Icons.Rounded.Campaign,
                            active = isSirenActive,
                            activeColor = ZyntraCrimson,
                            tag = "tool_rescue_siren",
                            onClick = onToggleSiren
                        )
                        RescueToolChip(
                            label = if (isSurvivalMode) "Survival 60s" else "Survival",
                            icon = Icons.Rounded.BatterySaver,
                            active = isSurvivalMode,
                            activeColor = ZyntraEmerald,
                            tag = "tool_survival_mode",
                            onClick = onToggleSurvival
                        )
                        RescueToolChip(
                            label = if (isStealthMode) "Stealth ON" else "Stealth",
                            icon = Icons.Rounded.VisibilityOff,
                            active = isStealthMode,
                            activeColor = ZyntraCyan,
                            tag = "tool_stealth_mode",
                            onClick = onToggleStealth
                        )
                        RescueToolChip(
                            label = "First Aid",
                            icon = Icons.Rounded.MenuBook,
                            active = false,
                            activeColor = ZyntraCyan,
                            tag = "tool_first_aid",
                            onClick = { showHandbook = true }
                        )
                    }
                }
            }
        }
    }

    if (showHandbook) {
        ModalBottomSheet(
            onDismissRequest = { showHandbook = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            FirstAidHandbookSheet(onClose = { showHandbook = false })
        }
    }
}

@Composable
private fun TacticalCompassRssiCard(
    azimuthDegrees: Float,
    localFix: OfflineFix?,
    targetName: String,
    targetLat: Double?,
    targetLon: Double?,
    targetRssi: Int,
    peers: List<PeerEntity>,
    selectedPeerId: String?,
    onSelectPeer: (String?) -> Unit
) {
    val distanceMeters: Double? = if (localFix != null && targetLat != null && targetLon != null) {
        OfflineGpsProvider.haversineMeters(localFix.latitude, localFix.longitude, targetLat, targetLon)
    } else null

    val bearingToTarget: Float? = if (localFix != null && targetLat != null && targetLon != null) {
        OfflineGpsProvider.bearingDegrees(localFix.latitude, localFix.longitude, targetLat, targetLon)
    } else null

    val relativeArrowAngle = if (bearingToTarget != null) {
        (bearingToTarget - azimuthDegrees + 360f) % 360f
    } else {
        (360f - azimuthDegrees) % 360f
    }

    val rssiProgress = ((targetRssi + 100f) / 60f).coerceIn(0f, 1f)
    val rssiColor = when {
        targetRssi >= -62 -> ZyntraEmerald
        targetRssi >= -78 -> ZyntraCyan
        targetRssi >= -88 -> ZyntraAmber
        else -> ZyntraCrimson
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Tactical Azimuth Compass Dial
                Box(
                    modifier = Modifier.size(64.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Canvas(modifier = Modifier.size(64.dp)) {
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val radius = size.minDimension / 2f - 4f
                        drawCircle(
                            color = ZyntraCyan.copy(alpha = 0.28f),
                            radius = radius,
                            center = center,
                            style = Stroke(width = 2.5f)
                        )
                        drawCircle(
                            color = ZyntraCyan.copy(alpha = 0.14f),
                            radius = radius * 0.55f,
                            center = center,
                            style = Stroke(width = 1.5f)
                        )
                        // Rotating pointer arrow
                        rotate(degrees = relativeArrowAngle, pivot = center) {
                            val arrowPath = Path().apply {
                                moveTo(center.x, center.y - radius + 6f)
                                lineTo(center.x - 8f, center.y + 8f)
                                lineTo(center.x, center.y + 2f)
                                lineTo(center.x + 8f, center.y + 8f)
                                close()
                            }
                            drawPath(
                                path = arrowPath,
                                color = if (bearingToTarget != null) ZyntraCrimson else ZyntraCyan
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "COMPASS & RSSI FINDER",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "HDG ${azimuthDegrees.roundToInt()} deg",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = buildString {
                            append("Target: $targetName")
                            if (distanceMeters != null) {
                                append(String.format(Locale.US, "  |  %.0f m", distanceMeters))
                            }
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    // BLE -dBm Signal Proximity Bar
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        LinearProgressIndicator(
                            progress = { rssiProgress },
                            color = rssiColor,
                            trackColor = MaterialTheme.colorScheme.background,
                            modifier = Modifier
                                .weight(1f)
                                .height(7.dp)
                                .clip(RoundedCornerShape(4.dp))
                        )
                        Text(
                            text = if (targetRssi > -100) "$targetRssi dBm" else "No Signal",
                            style = MaterialTheme.typography.labelSmall,
                            color = rssiColor
                        )
                    }
                }
            }

            // Target selector pills if peers are present
            val online = peers.filter { it.isOnline }
            if (online.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    online.take(6).forEach { peer ->
                        FilterChip(
                            selected = peer.peerId == selectedPeerId,
                            onClick = { onSelectPeer(peer.peerId) },
                            label = {
                                Text(
                                    text = "${peer.displayName} (${peer.rssi} dBm)",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.primary
                            )
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RescueToolChip(
    label: String,
    icon: ImageVector,
    active: Boolean,
    activeColor: Color,
    tag: String,
    onClick: () -> Unit
) {
    Surface(
        color = if (active) activeColor else MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(10.dp),
        modifier = Modifier
            .border(
                1.dp,
                if (active) activeColor else MaterialTheme.colorScheme.outline,
                RoundedCornerShape(10.dp)
            )
            .clickable(onClick = onClick)
            .testTag(tag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (active) Color.White else MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = if (active) Color.White else MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}

@Composable
private fun FirstAidHandbookSheet(onClose: () -> Unit) {
    var selectedTopic by remember { mutableStateOf<FirstAidTopic?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 560.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(
                    imageVector = Icons.Rounded.MedicalInformation,
                    contentDescription = "First Aid Handbook",
                    tint = ZyntraCrimson
                )
                Column {
                    Text(
                        text = "Offline First-Aid Handbook",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "Zero-internet field medical protocols",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Rounded.Close, contentDescription = "Close Handbook")
            }
        }

        Spacer(Modifier.height(10.dp))

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            items(FirstAidHandbook.topics, key = { it.id }) { topic ->
                val isOpen = selectedTopic?.id == topic.id
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                        .clickable { selectedTopic = if (isOpen) null else topic }
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${topic.category}  |  ${topic.urgency}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (topic.urgency == "CRITICAL") ZyntraCrimson else MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = topic.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Icon(
                                imageVector = if (isOpen) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = "Expand Topic",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        AnimatedVisibility(visible = isOpen) {
                            Column(
                                modifier = Modifier.padding(top = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                topic.steps.forEachIndexed { idx, step ->
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .background(MaterialTheme.colorScheme.primaryContainer),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = "${idx + 1}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        Text(
                                            text = step,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "WARNING: ${topic.warning}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ZyntraCrimson,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(ZyntraCrimson.copy(alpha = 0.14f))
                                        .padding(8.dp)
                                )
                            }
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
