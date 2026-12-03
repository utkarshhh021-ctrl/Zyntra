package com.zyntra.mesh.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sos
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.ZyntraCrimson
import com.example.ui.theme.ZyntraCyan
import com.example.ui.theme.ZyntraCyanSoft
import com.example.ui.theme.ZyntraEmerald
import com.example.ui.theme.ZyntraJet

/**
 * Custom Vector Logo for Zyntra:
 * Stylized interlocking 'Z' ribbon in electric cyan-blue (#00AEEF) and jet-black (#0B0F17).
 * Supports 3 rapid taps to trigger Panic Wipe.
 */
@Composable
fun ZyntraLogo(
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
    onTripleTapPanicWipe: (() -> Unit)? = null
) {
    var tapCount by remember { mutableIntStateOf(0) }
    var lastTapMs by remember { mutableLongStateOf(0L) }

    val clickModifier = if (onTripleTapPanicWipe != null) {
        modifier
            .minimumInteractiveComponentSize()
            .testTag("zyntra_logo_panic_trigger")
            .semantics { contentDescription = "Zyntra Logo. Triple tap rapidly for Panic Wipe." }
            .clip(RoundedCornerShape(10.dp))
            .clickable {
                val now = System.currentTimeMillis()
                if (now - lastTapMs <= 700L) {
                    tapCount++
                } else {
                    tapCount = 1
                }
                lastTapMs = now
                if (tapCount >= 3) {
                    tapCount = 0
                    onTripleTapPanicWipe()
                }
            }
    } else {
        modifier
    }

    Box(
        modifier = clickModifier,
        contentAlignment = Alignment.Center
    ) {
        Canvas(
            modifier = Modifier
                .size(size)
                .clip(RoundedCornerShape(10.dp))
        ) {
            val w = this.size.width
            val h = this.size.height

            // Jet-black obsidian base tile
            drawRect(color = ZyntraJet)

            // Outer subtle electric cyan frame
            drawRect(
                color = ZyntraCyan.copy(alpha = 0.35f),
                style = Stroke(width = w * 0.05f)
            )

            // Interlocking dark metallic inner Z shadow ribbon
            val innerShadowPath = Path().apply {
                moveTo(w * 0.20f, h * 0.72f)
                lineTo(w * 0.48f, h * 0.34f)
                lineTo(w * 0.78f, h * 0.34f)
            }
            drawPath(
                path = innerShadowPath,
                color = Color(0xFF1D293D),
                style = Stroke(
                    width = w * 0.16f,
                    cap = StrokeCap.Square,
                    join = StrokeJoin.Miter
                )
            )

            // Upper cyan interlocking Z ribbon
            val upperRibbon = Path().apply {
                moveTo(w * 0.22f, h * 0.24f)
                lineTo(w * 0.78f, h * 0.24f)
                lineTo(w * 0.44f, h * 0.64f)
            }
            drawPath(
                path = upperRibbon,
                brush = Brush.linearGradient(
                    colors = listOf(ZyntraCyanSoft, ZyntraCyan),
                    start = Offset(w * 0.2f, h * 0.2f),
                    end = Offset(w * 0.8f, h * 0.65f)
                ),
                style = Stroke(
                    width = w * 0.15f,
                    cap = StrokeCap.Butt,
                    join = StrokeJoin.Miter
                )
            )

            // Lower cyan interlocking Z ribbon (interlocks through center)
            val lowerRibbon = Path().apply {
                moveTo(w * 0.56f, h * 0.36f)
                lineTo(w * 0.22f, h * 0.76f)
                lineTo(w * 0.78f, h * 0.76f)
            }
            drawPath(
                path = lowerRibbon,
                brush = Brush.linearGradient(
                    colors = listOf(ZyntraCyan, ZyntraCyanSoft),
                    start = Offset(w * 0.2f, h * 0.76f),
                    end = Offset(w * 0.8f, h * 0.36f)
                ),
                style = Stroke(
                    width = w * 0.15f,
                    cap = StrokeCap.Butt,
                    join = StrokeJoin.Miter
                )
            )

            // Center jet-black weave notch for crisp interlocking look
            drawLine(
                color = ZyntraJet,
                start = Offset(w * 0.42f, h * 0.44f),
                end = Offset(w * 0.58f, h * 0.56f),
                strokeWidth = w * 0.055f
            )
        }
    }
}

@Composable
fun ZyntraTopBar(
    peerCount: Int,
    meshRunning: Boolean,
    isRescueMode: Boolean,
    isStealthMode: Boolean,
    onToggleRescueMode: (Boolean) -> Unit,
    onTriggerPanicWipe: () -> Unit
) {
    val pulseTransition = rememberInfiniteTransition(label = "meshPulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.4f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulseAlpha"
    )

    val topBorderColor by animateColorAsState(
        targetValue = if (isRescueMode) ZyntraCrimson.copy(alpha = 0.65f) else MaterialTheme.colorScheme.outline,
        label = "topBarBorder"
    )

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Left: ZyntraLogo (3 rapid taps = Panic Wipe) + Live Mesh Status Pill
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    ZyntraLogo(
                        size = 38.dp,
                        onTripleTapPanicWipe = onTriggerPanicWipe
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "ZYNTRA",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1
                            )
                            if (isStealthMode) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "STEALTH",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f))
                                        .padding(horizontal = 5.dp, vertical = 1.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(2.dp))
                        // Live Mesh Status Pill
                        val dotColor = when {
                            isRescueMode -> ZyntraCrimson
                            meshRunning -> ZyntraEmerald
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(
                                    if (isRescueMode) ZyntraCrimson.copy(alpha = 0.14f)
                                    else MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                                )
                                .border(
                                    width = 1.dp,
                                    color = if (isRescueMode) ZyntraCrimson.copy(alpha = 0.5f)
                                    else MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                                    shape = RoundedCornerShape(50)
                                )
                                .padding(horizontal = 8.dp, vertical = 2.dp)
                                .testTag("mesh_status_pill")
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor.copy(alpha = pulseAlpha))
                            )
                            Spacer(Modifier.width(5.dp))
                            Text(
                                text = if (meshRunning) {
                                    "Mesh Active - $peerCount ${if (peerCount == 1) "Peer" else "Peers"}"
                                } else {
                                    "Mesh Standby - $peerCount Peers"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isRescueMode) ZyntraCrimson else MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Right: Normal / Rescue Mode Switch + Quick Panic Wipe Icon
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    ModeSegmentedSwitch(
                        isRescueMode = isRescueMode,
                        onToggle = onToggleRescueMode
                    )
                    IconButton(
                        onClick = onTriggerPanicWipe,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("top_bar_panic_wipe_button")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteForever,
                            contentDescription = "Panic Wipe",
                            tint = ZyntraCrimson
                        )
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(topBorderColor)
            )
        }
    }
}

@Composable
private fun ModeSegmentedSwitch(
    isRescueMode: Boolean,
    onToggle: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(10.dp))
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ModeSegmentButton(
            label = "Normal",
            selected = !isRescueMode,
            activeColor = MaterialTheme.colorScheme.primary,
            onClick = { onToggle(false) },
            icon = Icons.Rounded.Shield,
            tag = "mode_normal_button"
        )
        ModeSegmentButton(
            label = "Rescue",
            selected = isRescueMode,
            activeColor = ZyntraCrimson,
            onClick = { onToggle(true) },
            icon = Icons.Rounded.Sos,
            tag = "mode_rescue_button"
        )
    }
}

@Composable
private fun ModeSegmentButton(
    label: String,
    selected: Boolean,
    activeColor: Color,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tag: String
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) activeColor else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 7.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            modifier = Modifier.size(14.dp),
            tint = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = if (selected) Color.White else MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}
