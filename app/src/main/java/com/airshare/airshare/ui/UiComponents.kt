package com.airshare.airshare.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Image
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.res.painterResource
import com.airshare.airshare.R
import kotlinx.coroutines.delay
import com.airshare.airshare.SettingsStore
import com.airshare.airshare.TransferProgress
import com.airshare.airshare.server.AuthChallenge
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.draw.drawWithContent
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.RuntimeShader
import android.os.Build
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

@Composable
fun AppleTactileButton(
    onClick: () -> Unit,
    containerColor: Color,
    contentColor: Color = Color.White,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val currentOnClick by rememberUpdatedState(onClick)
    var pressed by remember { mutableStateOf(false) }
    var btnSize by remember { mutableStateOf(IntSize.Zero) }
    var touchPos by remember { mutableStateOf(Offset.Zero) }
    var dragDelta by remember { mutableStateOf(Offset.Zero) }

    val pressSpring by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "appleBtnPress",
    )
    val txSpring by animateFloatAsState(
        targetValue = if (pressed) dragDelta.x else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "appleBtnTx",
    )
    val tySpring by animateFloatAsState(
        targetValue = if (pressed) dragDelta.y else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "appleBtnTy",
    )

    val grow = 1f + 0.085f * pressSpring
    val stretchFactor = 1f + (abs(txSpring) - abs(tySpring)) * 0.0022f
    val clampedStretch = stretchFactor.coerceIn(0.94f, 1.07f)

    Box(
        modifier = modifier
            .onSizeChanged { btnSize = it }
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick {
                    currentOnClick()
                    true
                }
            }
            .graphicsLayer {
                translationX = txSpring
                translationY = tySpring
                scaleX = grow * clampedStretch
                scaleY = grow / clampedStretch
            }
            .clip(RoundedCornerShape(25.dp))
            .background(containerColor)
            .background(
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.22f),
                        Color.Transparent,
                        Color.Black.copy(alpha = 0.16f),
                    ),
                ),
            )
            .drawWithContent {
                drawContent()
                // 0.5dp top specular highlight rim (Apple tactile detail)
                val rimStroke = 0.8.dp.toPx()
                drawLine(
                    brush = Brush.horizontalGradient(
                        listOf(
                            Color.White.copy(alpha = 0.08f),
                            Color.White.copy(alpha = 0.58f),
                            Color.White.copy(alpha = 0.08f),
                        ),
                    ),
                    start = Offset(size.height * 0.4f, rimStroke * 0.5f),
                    end = Offset(size.width - size.height * 0.4f, rimStroke * 0.5f),
                    strokeWidth = rimStroke,
                )
                // Moving radial light spot under the finger
                if (pressSpring > 0.01f && size.width > 0f && size.height > 0f) {
                    val radius = maxOf(size.width, size.height) * 0.85f
                    drawRect(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = 0.28f * pressSpring),
                                Color.Transparent,
                            ),
                            center = touchPos,
                            radius = radius,
                        ),
                    )
                }
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val start = down.position
                    touchPos = start
                    dragDelta = Offset.Zero
                    pressed = true
                    var cancelled = false
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) {
                            val p = change.position
                            val pad = 42f
                            val inside = p.x in -pad..(btnSize.width + pad) && p.y in -pad..(btnSize.height + pad)
                            pressed = false
                            dragDelta = Offset.Zero
                            if (!cancelled && inside) {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                currentOnClick()
                            }
                            break
                        }
                        if (change.isConsumed) {
                            cancelled = true
                        }
                        val pos = change.position
                        touchPos = pos
                        val dx = pos.x - start.x
                        val dy = pos.y - start.y
                        val maxTx = 18f
                        val maxTy = 12f
                        dragDelta = Offset(
                            x = (maxTx * tanh((dx / 90f).toDouble())).toFloat(),
                            y = (maxTy * tanh((dy / 90f).toDouble())).toFloat(),
                        )
                    }
                    pressed = false
                    dragDelta = Offset.Zero
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.runtime.CompositionLocalProvider(
            androidx.compose.material3.LocalContentColor provides contentColor,
        ) {
            content()
        }
    }
}

@Composable
fun OriginalHeader(
    deviceName: String,
    serverRunning: Boolean,
    wifiOnline: Boolean,
    wifiLabel: String,
    palette: AirSharePalette,
    onWifiClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(13.dp)
                    .clip(CircleShape)
                    .background(if (serverRunning) palette.green else palette.red),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                text = deviceName,
                color = palette.text,
                fontSize = if (deviceName.length <= 14) 20.sp else 17.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(8.dp))
        Surface(
            modifier = Modifier
                .height(33.dp)
                .clip(RoundedCornerShape(17.dp))
                .clickable { onWifiClick() },
            shape = RoundedCornerShape(17.dp),
            color = palette.pillBg,
            border = BorderStroke(1.dp, palette.cardBorder),
            shadowElevation = 6.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = if (wifiOnline) Icons.Default.Wifi else Icons.Default.WifiOff,
                    contentDescription = null,
                    tint = if (wifiOnline) palette.green else palette.red,
                    modifier = Modifier.size(15.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = wifiLabel,
                    color = palette.text,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun RadarHeroCard(
    modifier: Modifier = Modifier,
    palette: AirSharePalette,
    serverRunning: Boolean,
    buttonLabel: String,
    addressText: String,
    httpWarnText: String,
    onToggleServer: () -> Unit,
    onCopyAddress: () -> Unit,
) {
    val wavePhaseState: androidx.compose.runtime.State<Float>? = if (serverRunning) {
        rememberInfiniteTransition(label = "radar").animateFloat(
        initialValue = 0f,
        targetValue = (2.0 * PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "wavePhase",
    )
    } else null
    val ringPath = remember { Path() }
    var cardPressed by remember { mutableStateOf(false) }
    val cardScale by animateFloatAsState(
        targetValue = if (cardPressed) 1.018f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "radarCardScale",
    )

    val isLight = remember(palette.bg) { palette.bg.luminance() > 0.5f }
    val radarBorderBrush = remember(palette, isLight, cardPressed) {
        val top = Color.White.copy(
            alpha = when {
                isLight && cardPressed -> 0.95f
                isLight -> 0.80f
                cardPressed -> 0.34f
                else -> 0.24f
            },
        )
        Brush.verticalGradient(
            listOf(
                top,
                palette.highlightBorder.copy(alpha = 0.75f),
                palette.cardBorder.copy(alpha = 0.65f),
            ),
        )
    }
    val radarSheen = remember(isLight, cardPressed) {
        if (isLight) {
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (cardPressed) 0.62f else 0.45f),
                    Color.White.copy(alpha = 0.10f),
                    Color(0xFF94A3B8).copy(alpha = 0.08f),
                ),
            )
        } else {
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (cardPressed) 0.09f else 0.06f),
                    Color.Transparent,
                    Color.Black.copy(alpha = 0.14f),
                ),
            )
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = cardScale
                scaleY = cardScale
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    cardPressed = true
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.none { it.pressed }) break
                        }
                    } finally {
                        cardPressed = false
                    }
                }
            }
            .clip(RoundedCornerShape(24.dp)),
        shape = RoundedCornerShape(24.dp),
        color = palette.radarBg.copy(alpha = if (isLight) 0.84f else 0.76f),
        border = BorderStroke(1.25.dp, radarBorderBrush),
        shadowElevation = 20.dp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(radarSheen)
                .clipToBounds(),
        ) {
Canvas(modifier = Modifier.fillMaxSize()) {
    val wavePhase = wavePhaseState?.value ?: 0f
    val centerY = size.height * 0.25f
val center = Offset(size.width / 2f, centerY)
val maxR = minOf(centerY - 8.dp.toPx(), size.width * 0.26f, 66.dp.toPx()).coerceAtLeast(38.dp.toPx())

drawCircle(
    color = palette.radarGlow,
    radius = maxR * 0.78f,
    center = center,
)
val radii = listOf(maxR * 0.62f, maxR * 0.81f, maxR * 1.00f)
val amps = if (serverRunning) listOf(1.6.dp.toPx(), 2.1.dp.toPx(), 2.6.dp.toPx()) else listOf(0f, 0f, 0f)
val steps = 72
val ringColor = if (serverRunning) palette.green.copy(alpha = 0.48f) else palette.radarRing

radii.forEachIndexed { idx, baseR ->
val amp = amps[idx]
val phase = if (serverRunning) wavePhase + idx * 1.15f else 0f
val path = ringPath
path.rewind()    
for (s in 0 until steps) {
val ang = ((2.0 * PI * s) / steps).toFloat()
val wave = if (amp > 0f) {
amp * sin(6f * ang + phase) + (amp * 0.35f) * cos(3f * ang - phase)
} else 0f
val r = baseR + wave
val px = center.x + cos(ang) * r
val py = center.y + sin(ang) * r
if (s == 0) path.moveTo(px, py) else path.lineTo(px, py)
}
path.close()
drawPath(
path = path,
color = ringColor,
style = Stroke(width = if (serverRunning) 1.5.dp.toPx() else 1.15.dp.toPx()),
)
}
}

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(
                    modifier = Modifier
                        .weight(0.42f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.Computer,
                        contentDescription = "PC",
                        tint = if (serverRunning) palette.green else palette.text,
                        modifier = Modifier.size(50.dp),
                    )
                }

                Box(
                    modifier = Modifier
                        .weight(0.26f)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.Center,
                ) {
                    AppleTactileButton(
                        onClick = onToggleServer,
                        containerColor = if (serverRunning) palette.red else palette.green,
                        contentColor = Color.White,
                        modifier = Modifier
                            .width(210.dp)
                            .height(48.dp),
                    ) {
                        Text(
                            text = buttonLabel,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.02).sp,
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .weight(0.22f)
                        .fillMaxWidth(0.96f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(37.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .clickable { onCopyAddress() },
                        shape = RoundedCornerShape(16.dp),
                        color = palette.pillBg,
                        border = BorderStroke(1.dp, palette.cardBorder),
                        shadowElevation = 4.dp,
                    ) {
                        Box(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = addressText,
                                color = if (serverRunning) palette.blue else palette.subtext,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier
                            .size(37.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .clickable { onCopyAddress() },
                        shape = RoundedCornerShape(14.dp),
                        color = palette.pillBg,
                        border = BorderStroke(1.dp, palette.cardBorder),
                        shadowElevation = 4.dp,
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.ContentCopy,
                                contentDescription = "Copy",
                                tint = palette.text,
                                modifier = Modifier.size(17.dp),
                            )
                        }
                    }
                }

                Text(
                    text = httpWarnText,
                    color = palette.subtext,
                    fontSize = 10.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
fun RecentTransfersCard(
    modifier: Modifier = Modifier,
    palette: AirSharePalette,
    progress: TransferProgress,
    history: List<String>,
    noActiveText: String,
    onClick: () -> Unit,
) {
    var cardPressed by remember { mutableStateOf(false) }
    val cardScale by animateFloatAsState(
        targetValue = if (cardPressed) 1.018f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "recentCardScale",
    )
    val isLight = remember(palette.bg) { palette.bg.luminance() > 0.5f }
    val glassBorderBrush = remember(palette, isLight, cardPressed) {
        val top = Color.White.copy(
            alpha = when {
                isLight && cardPressed -> 0.95f
                isLight -> 0.80f
                cardPressed -> 0.34f
                else -> 0.24f
            },
        )
        Brush.verticalGradient(
            listOf(
                top,
                palette.highlightBorder.copy(alpha = 0.75f),
                palette.cardBorder.copy(alpha = 0.65f),
            ),
        )
    }
    val glassSheen = remember(isLight, cardPressed) {
        if (isLight) {
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (cardPressed) 0.62f else 0.45f),
                    Color.White.copy(alpha = 0.10f),
                    Color(0xFF94A3B8).copy(alpha = 0.08f),
                ),
            )
        } else {
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (cardPressed) 0.09f else 0.06f),
                    Color.Transparent,
                    Color.Black.copy(alpha = 0.14f),
                ),
            )
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer {
                scaleX = cardScale
                scaleY = cardScale
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    cardPressed = true
                    try {
                        while (true) {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            if (event.changes.none { it.pressed }) break
                        }
                    } finally {
                        cardPressed = false
                    }
                }
            }
            .clip(RoundedCornerShape(22.dp))
            .clickable { onClick() },
        shape = RoundedCornerShape(22.dp),
        color = palette.cardBg.copy(alpha = if (isLight) 0.84f else 0.74f),
        border = BorderStroke(1.25.dp, glassBorderBrush),
        shadowElevation = 16.dp,
    ) {
        if (!progress.active && history.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(glassSheen)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = noActiveText,
                    color = palette.subtext.copy(alpha = 0.48f),
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(glassSheen)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Top),
            ) {
                fun parseEntry(entry: String): Triple<String, String, String> {
                    val parts = entry.split("•", limit = 2)
                    val title = parts[0].trim()
                    val meta = if (parts.size > 1) parts[1].trim() else ""
                    val lower = title.lowercase()
                    val badge = when {
                        lower.endsWith(".zip") || lower.endsWith(".rar") || lower.endsWith(".7z") || lower.endsWith(".tar") || lower.endsWith(".gz") -> "ZIP"
                        lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".png") || lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".heic") -> "IMG"
                        entry.contains("↑") || lower.startsWith("up:") || meta.contains("upload", ignoreCase = true) -> "UP"
                        entry.contains("↓") || lower.startsWith("dl:") || meta.contains("download", ignoreCase = true) -> "DL"
                        else -> "FILE"
                    }
                    return Triple(badge, title, meta)
                }

                val firstParsed = if (history.isNotEmpty()) parseEntry(history[0]) else null
                val row1Badge = when {
                    progress.active && progress.direction == "upload" -> "UP"
                    progress.active -> "DL"
                    firstParsed != null -> firstParsed.first
                    else -> "FILE"
                }
                val row1Title = when {
                    progress.active -> progress.filename
                    firstParsed != null -> firstParsed.second
                    else -> noActiveText
                }
                val row1Ratio = when {
                    progress.active && progress.totalBytes > 0L ->
                        (progress.transferredBytes.toFloat() / progress.totalBytes.toFloat()).coerceIn(0f, 1f)
                    history.isNotEmpty() -> 1f
                    else -> 0f
                }
                val row1Pct = when {
                    progress.active -> "${(row1Ratio * 100).toInt()}%"
                    history.isNotEmpty() -> "100%"
                    else -> "—"
                }
                val row1Sub = when {
                    progress.active -> "${SettingsStore.formatSize(progress.transferredBytes)} / ${SettingsStore.formatSize(progress.totalBytes)}"
                    firstParsed != null -> firstParsed.third
                    else -> ""
                }

                TransferBadgeRow(
                    badgeText = row1Badge,
                    badgeColor = palette.amber,
                    title = row1Title,
                    pctText = row1Pct,
                    subText = row1Sub,
                    ratio = row1Ratio,
                    palette = palette,
                )

                if (history.size > 1) {
                    val (badge2, title2, meta2) = parseEntry(history[1])
                    TransferBadgeRow(
                        badgeText = badge2,
                        badgeColor = palette.blue,
                        title = title2,
                        pctText = "100%",
                        subText = meta2,
                        ratio = 1f,
                        palette = palette,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransferBadgeRow(
    badgeText: String,
    badgeColor: Color,
    title: String,
    pctText: String,
    subText: String,
    ratio: Float,
    palette: AirSharePalette,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            modifier = Modifier.size(38.dp),
            shape = RoundedCornerShape(11.dp),
            color = badgeColor.copy(alpha = 0.18f),
            border = BorderStroke(1.dp, badgeColor.copy(alpha = 0.45f)),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = badgeText,
                    color = badgeColor,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.ExtraBold,
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = title,
                    color = palette.text,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = pctText,
                    color = palette.subtext,
                    fontSize = 12.sp,
                )
            }
            Spacer(Modifier.height(5.dp))
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(RoundedCornerShape(99.dp))
                    .background(palette.track),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(ratio.coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(99.dp))
                        .background(badgeColor),
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = subText,
                color = palette.subtext,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun OriginalBottomNav(
    palette: AirSharePalette,
    selectedIndex: Int = 0,
    transferLabel: String,
    filesLabel: String,
    devicesLabel: String,
    settingsLabel: String,
    onTransfer: () -> Unit,
    onFiles: () -> Unit,
    onDevices: () -> Unit,
    onSettings: () -> Unit,
) {
    val tabs = listOf(
        Triple(Icons.Rounded.SwapVert, transferLabel, onTransfer),
        Triple(Icons.Rounded.Folder, filesLabel, onFiles),
        Triple(Icons.Rounded.Devices, devicesLabel, onDevices),
        Triple(Icons.Rounded.Settings, settingsLabel, onSettings),
    )
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    var isDragging by remember { mutableStateOf(false) }
    var dragX by remember { mutableFloatStateOf(0f) }
    var dragVelocity by remember { mutableFloatStateOf(0f) }
    var hoveredIndex by remember(selectedIndex) { mutableIntStateOf(selectedIndex.coerceIn(0, 3)) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(66.dp),
        shape = RoundedCornerShape(33.dp),
        color = palette.cardBg.copy(alpha = 0.84f),
        border = BorderStroke(
            1.2.dp,
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.24f),
                    palette.highlightBorder.copy(alpha = 0.78f),
                    palette.cardBorder.copy(alpha = 0.65f),
                ),
            ),
        ),
        shadowElevation = 18.dp,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 6.dp, vertical = 5.dp),
        ) {
            val totalWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val tabWidthPx = totalWidthPx / tabs.size
            val tabWidthDp = maxWidth / tabs.size

            val targetX = (selectedIndex.coerceIn(0, 3)) * tabWidthPx
            val springX by animateFloatAsState(
                targetValue = if (isDragging) dragX else targetX,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "navGlassX",
            )
            val dragScale by animateFloatAsState(
                targetValue = if (isDragging) 1.08f else 1f,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMedium,
                ),
                label = "navGlassScale",
            )

            val currentX = if (isDragging) dragX else springX
            val stretch = if (isDragging) (1f + abs(dragVelocity).coerceAtMost(40f) * 0.003f) else 1f
            val glassShader = remember {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    try {
                        RuntimeShader(
                            """
                            uniform shader content;
                            uniform float2 size;
                            uniform float intensity;
                            half4 main(float2 coord) {
                                float2 uv = coord / max(size, float2(1.0, 1.0));
                                float2 p = (uv - 0.5) * 2.0;
                                float edge = smoothstep(0.55, 1.0, max(abs(p.x), abs(p.y)));
                                float2 bend = p * edge * (4.5 * intensity);
                                half r = content.eval(coord - bend * 1.15).r;
                                half g = content.eval(coord - bend).g;
                                half b = content.eval(coord - bend * 0.85).b;
                                half a = content.eval(coord - bend).a;
                                return half4(r, g, b, a);
                            }
                            """.trimIndent()
                        )
                    } catch (_: Throwable) {
                        null
                    }
                } else null
            }

            var pillSize by remember { mutableStateOf(IntSize.Zero) }
            val cachedGlassEffect = remember(glassShader, pillSize, isDragging) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && glassShader != null && pillSize.width > 1 && pillSize.height > 1) {
                    try {
                        glassShader.setFloatUniform("size", pillSize.width.toFloat(), pillSize.height.toFloat())
                        glassShader.setFloatUniform("intensity", if (isDragging) 1.35f else 0.75f)
                        AndroidRenderEffect.createRuntimeShaderEffect(glassShader, "content").asComposeRenderEffect()
                    } catch (_: Throwable) {
                        null
                    }
                } else null
            }

            Box(
                modifier = Modifier
                    .offset { IntOffset(currentX.roundToInt(), 0) }
                    .width(tabWidthDp)
                    .fillMaxHeight()
                    .onSizeChanged { pillSize = it }
                    .graphicsLayer {
                        scaleX = dragScale * stretch
                        scaleY = dragScale / stretch
                        if (cachedGlassEffect != null) {
                            renderEffect = cachedGlassEffect
                        }
                    }
                    .clip(RoundedCornerShape(27.dp))
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                palette.pillActive.copy(alpha = 0.96f),
                                palette.pillActive.copy(alpha = 0.78f),
                            ),
                        ),
                    )
                    .drawWithContent {
                        drawContent()
                        drawLine(
                            brush = Brush.horizontalGradient(
                                listOf(
                                    Color.White.copy(alpha = 0.08f),
                                    Color.White.copy(alpha = if (isDragging) 0.72f else 0.42f),
                                    Color.White.copy(alpha = 0.08f),
                                ),
                            ),
                            start = Offset(size.height * 0.35f, 1.dp.toPx()),
                            end = Offset(size.width - size.height * 0.35f, 1.dp.toPx()),
                            strokeWidth = 1.dp.toPx(),
                        )
                        if (isDragging) {
                            drawRect(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.24f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.5f, size.height * 0.45f),
                                    radius = size.width * 0.75f,
                                ),
                            )
                        }
                    },
            )

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(tabs.size, totalWidthPx, selectedIndex) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val maxLeft = (tabs.size - 1) * tabWidthPx
                            fun indexForX(px: Float): Int =
                                ((px / tabWidthPx).toInt()).coerceIn(0, tabs.lastIndex)
                            fun dampedLeft(px: Float): Float {
                                val raw = px - tabWidthPx * 0.5f
                                return when {
                                    raw < 0f -> (18f * tanh((raw / 60f).toDouble())).toFloat()
                                    raw > maxLeft -> maxLeft + (18f * tanh(((raw - maxLeft) / 60f).toDouble())).toFloat()
                                    else -> raw
                                }
                            }

                            var lastX = down.position.x
                            var currentIdx = indexForX(down.position.x)
                            hoveredIndex = currentIdx
                            dragX = dampedLeft(down.position.x)
                            dragVelocity = 0f
                            isDragging = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)

                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) {
                                    isDragging = false
                                    dragVelocity = 0f
                                    val finalIdx = indexForX(change.position.x)
                                    hoveredIndex = finalIdx
                                    tabs[finalIdx].third.invoke()
                                    break
                                }
                                change.consume()
                                val px = change.position.x
                                dragVelocity = px - lastX
                                lastX = px
                                dragX = dampedLeft(px)
                                val nextIdx = indexForX(px)
                                if (nextIdx != currentIdx) {
                                    currentIdx = nextIdx
                                    hoveredIndex = nextIdx
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            isDragging = false
                            dragVelocity = 0f
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val activeTabIdx = selectedIndex.coerceIn(0, tabs.lastIndex)
                val displayActive = if (isDragging) hoveredIndex else activeTabIdx
                tabs.forEachIndexed { idx, (icon, label, onSelectTab) ->
                    val active = idx == displayActive
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics(mergeDescendants = true) {
                                role = Role.Tab
                                selected = idx == activeTabIdx
                                onClick(label = label) {
                                    onSelectTab()
                                    true
                                }
                            },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (active) palette.blue else palette.text.copy(alpha = 0.80f),
                            modifier = Modifier.size(
                                when {
                                    active && isDragging -> 26.dp
                                    active -> 25.dp
                                    else -> 23.dp
                                },
                            ),
                        )
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = label,
                            color = if (active) palette.blue else palette.text.copy(alpha = 0.74f),
                            fontSize = 10.5.sp,
                            fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DrawerMenuRowItem(
    icon: ImageVector,
    label: String,
    palette: AirSharePalette,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(42.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable { onClick() }
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = palette.subtext,
            modifier = Modifier.size(19.dp),
        )
        Spacer(Modifier.width(13.dp))
        Text(
            text = label,
            color = palette.text,
            fontSize = 13.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun TactileGlassPill(
    onClick: () -> Unit,
    palette: AirSharePalette,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    selected: Boolean = false,
    cornerRadiusDp: Int = 18,
    content: @Composable () -> Unit,
) {
    val haptic = LocalHapticFeedback.current
    val currentOnClick by rememberUpdatedState(onClick)
    var pressed by remember { mutableStateOf(false) }
    var touchPos by remember { mutableStateOf(Offset.Zero) }
    val pressSpring by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "glassPillPress",
    )
    val isLight = remember(palette.bg) { palette.bg.luminance() > 0.5f }
    val shape = remember(cornerRadiusDp) { RoundedCornerShape(cornerRadiusDp.dp) }
    val fillColor = remember(palette, accentColor, selected, isLight) {
        when {
            accentColor != null && selected -> accentColor.copy(alpha = if (isLight) 0.20f else 0.26f)
            accentColor != null -> accentColor.copy(alpha = if (isLight) 0.12f else 0.16f)
            else -> palette.drawerCard.copy(alpha = if (isLight) 0.82f else 0.72f)
        }
    }
    val borderBrush = remember(palette, accentColor, selected, isLight, pressed) {
        val topAlpha = when {
            accentColor != null && (selected || pressed) -> 0.92f
            accentColor != null -> 0.55f
            isLight -> 0.78f
            pressed -> 0.40f
            else -> 0.24f
        }
        val topColor = if (accentColor != null && (selected || pressed)) {
            accentColor.copy(alpha = topAlpha)
        } else {
            Color.White.copy(alpha = topAlpha)
        }
        val bottomColor = if (accentColor != null && selected) {
            accentColor.copy(alpha = 0.55f)
        } else {
            palette.cardBorder.copy(alpha = 0.70f)
        }
        Brush.verticalGradient(listOf(topColor, bottomColor))
    }
    val sheenBrush = remember(isLight, pressed) {
        if (isLight) {
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (pressed) 0.65f else 0.45f),
                    Color.Transparent,
                    Color(0xFF94A3B8).copy(alpha = 0.08f),
                ),
            )
        } else {
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (pressed) 0.14f else 0.08f),
                    Color.Transparent,
                    Color.Black.copy(alpha = 0.14f),
                ),
            )
        }
    }
    val scale = 1f + 0.038f * pressSpring

    Surface(
        modifier = modifier
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick {
                    currentOnClick()
                    true
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slopPx = 18.dp.toPx()
                    touchPos = down.position
                    pressed = true
                    var cancelled = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id }
                            if (change == null) {
                                cancelled = true
                                break
                            }
                            if (!change.pressed) {
                                val pos = change.position
                                if (change.isConsumed || pos.x < -slopPx || pos.y < -slopPx || pos.x > size.width + slopPx || pos.y > size.height + slopPx) {
                                    cancelled = true
                                }
                                break
                            }
                            if (change.isConsumed) {
                                cancelled = true
                                break
                            }
                            touchPos = change.position
                        }
                    } finally {
                        pressed = false
                    }
                    if (!cancelled) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        currentOnClick()
                    }
                }
            },
        shape = shape,
        color = fillColor,
        border = BorderStroke(if (selected) 1.4.dp else 1.1.dp, borderBrush),
        shadowElevation = 0.dp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(sheenBrush)
                .drawWithContent {
                    drawContent()
                    if (pressSpring > 0.01f && size.width > 0f && size.height > 0f) {
                        drawRect(
                            brush = Brush.radialGradient(
                                colors = listOf(
                                    Color.White.copy(alpha = 0.22f * pressSpring),
                                    Color.Transparent,
                                ),
                                center = touchPos,
                                radius = maxOf(size.width, size.height) * 0.85f,
                            ),
                        )
                    }
                }
                .padding(horizontal = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}

@Composable
fun OriginalModalDialog(
    palette: AirSharePalette,
    title: String,
    compact: Boolean = false,
    onDismiss: () -> Unit,
    buttons: @Composable RowScope.() -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val enterScale = remember { Animatable(0.93f) }
    LaunchedEffect(Unit) {
        enterScale.animateTo(
            targetValue = 1f,
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow,
            ),
        )
    }
    val isLight = remember(palette.bg) { palette.bg.luminance() > 0.5f }
    val modalBorder = remember(palette, isLight) {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = if (isLight) 0.85f else 0.26f),
                palette.highlightBorder.copy(alpha = 0.78f),
                palette.cardBorder.copy(alpha = 0.68f),
            ),
        )
    }
    val modalSheen = remember(isLight) {
        if (isLight) {
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.52f),
                    Color.White.copy(alpha = 0.08f),
                    Color(0xFF94A3B8).copy(alpha = 0.08f),
                ),
            )
        } else {
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = 0.08f),
                    Color.Transparent,
                    Color.Black.copy(alpha = 0.16f),
                ),
            )
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .imePadding()
                .navigationBarsPadding()
                .padding(vertical = 12.dp)
                .fillMaxWidth(if (compact) 0.85f else 0.91f)
                .widthIn(max = if (compact) 334.dp else 408.dp)
                .graphicsLayer {
                    scaleX = enterScale.value
                    scaleY = enterScale.value
                },
            shape = RoundedCornerShape(28.dp),
            color = palette.modalBg.copy(alpha = if (isLight) 0.97f else 0.96f),
            contentColor = palette.text,
            border = BorderStroke(1.25.dp, modalBorder),
            shadowElevation = 28.dp,
        ) {
            Column(
                modifier = Modifier
                    .background(modalSheen)
                    .padding(horizontal = 20.dp, vertical = 18.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = title,
                    color = palette.text,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    letterSpacing = (-0.02).sp,
                )
                content()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    buttons()
                }
            }
        }
    }
}

@Composable
private fun LiquidGlassPairsSelector(
    pairs: List<String>,
    palette: AirSharePalette,
    onSelect: (String) -> Unit,
) {
    if (pairs.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val currentOnSelect by rememberUpdatedState(onSelect)
    val isLight = remember(palette.bg) { palette.bg.luminance() > 0.5f }

    var isDragging by remember(pairs) { mutableStateOf(false) }
    var dragX by remember(pairs) { mutableFloatStateOf(0f) }
    var dragVelocity by remember(pairs) { mutableFloatStateOf(0f) }
    var hoveredIndex by remember(pairs) { mutableIntStateOf(-1) }
    var pillSize by remember { mutableStateOf(IntSize.Zero) }

    val glassShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                RuntimeShader(
                    """
                    uniform shader content;
                    uniform float2 size;
                    uniform float intensity;
                    half4 main(float2 coord) {
                        float2 uv = coord / max(size, float2(1.0, 1.0));
                        float2 p = (uv - 0.5) * 2.0;
                        float edge = smoothstep(0.52, 1.0, max(abs(p.x), abs(p.y)));
                        float2 bend = p * edge * (4.8 * intensity);
                        half r = content.eval(coord - bend * 1.15).r;
                        half g = content.eval(coord - bend).g;
                        half b = content.eval(coord - bend * 0.85).b;
                        half a = content.eval(coord - bend).a;
                        return half4(r, g, b, a);
                    }
                    """.trimIndent()
                )
            } catch (_: Throwable) {
                null
            }
        } else null
    }
    val cachedGlassEffect = remember(glassShader, pillSize, isDragging) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && glassShader != null && pillSize.width > 1 && pillSize.height > 1) {
            try {
                glassShader.setFloatUniform("size", pillSize.width.toFloat(), pillSize.height.toFloat())
                glassShader.setFloatUniform("intensity", if (isDragging) 1.4f else 0.7f)
                AndroidRenderEffect.createRuntimeShaderEffect(glassShader, "content").asComposeRenderEffect()
            } catch (_: Throwable) {
                null
            }
        } else null
    }

    val pressSpring by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "pairsGlassPress",
    )

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(68.dp),
        shape = RoundedCornerShape(22.dp),
        color = palette.drawerCard.copy(alpha = if (isLight) 0.76f else 0.58f),
        border = BorderStroke(
            1.2.dp,
            Brush.verticalGradient(
                listOf(
                    Color.White.copy(alpha = if (isLight) 0.80f else 0.22f),
                    palette.cardBorder.copy(alpha = 0.65f),
                ),
            ),
        ),
        shadowElevation = 0.dp,
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .padding(5.dp),
        ) {
            val totalWidthPx = with(density) { maxWidth.toPx() }.coerceAtLeast(1f)
            val slotWidthPx = totalWidthPx / pairs.size
            val slotWidthDp = maxWidth / pairs.size
            val cancelMarginPx = with(density) { 48.dp.toPx() }

            val targetX = (hoveredIndex.coerceIn(0, pairs.lastIndex)) * slotWidthPx
            val springX by animateFloatAsState(
                targetValue = if (isDragging) dragX else targetX,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "pairsGlassX",
            )
            val currentX = if (isDragging) dragX else springX
            val stretch = if (isDragging) (1f + abs(dragVelocity).coerceAtMost(44f) * 0.0036f) else 1f
            val dragScale = 1f + 0.09f * pressSpring

            // Resting volumetric glass tiles for each pair
            Row(
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                pairs.forEachIndexed { idx, _ ->
                    val hovered = isDragging && idx == hoveredIndex
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight(),
                        shape = RoundedCornerShape(17.dp),
                        color = palette.blue.copy(
                            alpha = when {
                                hovered -> 0.10f
                                isLight -> 0.16f
                                else -> 0.22f
                            },
                        ),
                        border = BorderStroke(
                            1.dp,
                            Brush.verticalGradient(
                                listOf(
                                    Color.White.copy(alpha = if (isLight) 0.75f else 0.28f),
                                    palette.blue.copy(alpha = 0.40f),
                                ),
                            ),
                        ),
                        shadowElevation = 0.dp,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color.White.copy(alpha = if (isLight) 0.45f else 0.12f),
                                            Color.Transparent,
                                            Color.Black.copy(alpha = if (isLight) 0.04f else 0.16f),
                                        ),
                                    ),
                                ),
                        )
                    }
                }
            }

            // Sliding Liquid Glass lens pill under the finger
            if (pressSpring > 0.01f && hoveredIndex >= 0) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(currentX.roundToInt(), 0) }
                        .width(slotWidthDp)
                        .fillMaxHeight()
                        .onSizeChanged { pillSize = it }
                        .graphicsLayer {
                            alpha = pressSpring.coerceIn(0f, 1f)
                            scaleX = dragScale * stretch
                            scaleY = dragScale / stretch
                            if (cachedGlassEffect != null) {
                                renderEffect = cachedGlassEffect
                            }
                        }
                        .clip(RoundedCornerShape(18.dp))
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    palette.blue.copy(alpha = 0.94f),
                                    palette.blue.copy(alpha = 0.78f),
                                ),
                            ),
                        )
                        .drawWithContent {
                            drawContent()
                            drawLine(
                                brush = Brush.horizontalGradient(
                                    listOf(
                                        Color.White.copy(alpha = 0.12f),
                                        Color.White.copy(alpha = 0.82f),
                                        Color.White.copy(alpha = 0.12f),
                                    ),
                                ),
                                start = Offset(size.height * 0.28f, 1.dp.toPx()),
                                end = Offset(size.width - size.height * 0.28f, 1.dp.toPx()),
                                strokeWidth = 1.2.dp.toPx(),
                            )
                            drawRect(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.30f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.5f, size.height * 0.35f),
                                    radius = size.width * 0.75f,
                                ),
                            )
                        },
                )
            }

            // Touch gesture layer + crisp number labels (triggers on release position)
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(pairs, totalWidthPx) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val maxLeft = (pairs.size - 1) * slotWidthPx
                            fun indexForX(px: Float): Int =
                                ((px / slotWidthPx).toInt()).coerceIn(0, pairs.lastIndex)
                            fun dampedLeft(px: Float): Float {
                                val raw = px - slotWidthPx * 0.5f
                                return when {
                                    raw < 0f -> (16f * tanh((raw / 56f).toDouble())).toFloat()
                                    raw > maxLeft -> maxLeft + (16f * tanh(((raw - maxLeft) / 56f).toDouble())).toFloat()
                                    else -> raw
                                }
                            }

                            val startX = down.position.x
                            val slideThresholdPx = 6.dp.toPx()
                            var sliding = false
                            var lastX = startX
                            var currentIdx = indexForX(startX)
                            hoveredIndex = currentIdx
                            dragX = currentIdx * slotWidthPx
                            dragVelocity = 0f
                            isDragging = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        val py = change.position.y
                                        val cancelled = change.isConsumed || py < -cancelMarginPx || py > size.height + cancelMarginPx
                                        val finalIdx = indexForX(change.position.x)
                                        isDragging = false
                                        dragVelocity = 0f
                                        if (!cancelled) {
                                            hoveredIndex = finalIdx
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            currentOnSelect(pairs[finalIdx])
                                        }
                                        break
                                    }
                                    change.consume()
                                    val px = change.position.x
                                    if (!sliding && abs(px - startX) > slideThresholdPx) {
                                        sliding = true
                                    }
                                    if (sliding) {
                                        dragVelocity = px - lastX
                                        dragX = dampedLeft(px)
                                    } else {
                                        dragVelocity = 0f
                                        dragX = currentIdx * slotWidthPx
                                    }
                                    lastX = px
                                    val nextIdx = indexForX(px)
                                    if (nextIdx != currentIdx) {
                                        currentIdx = nextIdx
                                        hoveredIndex = nextIdx
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            } finally {
                                isDragging = false
                                dragVelocity = 0f
                            }
                        }
                    },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                pairs.forEachIndexed { idx, code ->
                    val hovered = isDragging && idx == hoveredIndex
                    val textScale by animateFloatAsState(
                        targetValue = if (hovered) 1.18f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "pairNumScale",
                    )
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .semantics(mergeDescendants = true) {
                                role = Role.Button
                                onClick(label = code) {
                                    currentOnSelect(code)
                                    true
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = code,
                            color = if (hovered) Color.White else palette.text,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.ExtraBold,
                            letterSpacing = 0.5.sp,
                            modifier = Modifier.graphicsLayer {
                                scaleX = textScale
                                scaleY = textScale
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun LiquidGlassFolderSelector(
    folders: List<Triple<String, String, String>>,
    selectedKey: String,
    palette: AirSharePalette,
    onSelect: (String) -> Unit,
) {
    if (folders.isEmpty()) return
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val currentOnSelect by rememberUpdatedState(onSelect)
    val isLight = remember(palette.bg) { palette.bg.luminance() > 0.5f }

    val itemHeightDp = 58.dp
    val gapDp = 8.dp
    val innerPadDp = 5.dp
    val totalInnerHeightDp = itemHeightDp * folders.size + gapDp * (folders.size - 1)
    val totalOuterHeightDp = totalInnerHeightDp + innerPadDp * 2

    var isDragging by remember(folders) { mutableStateOf(false) }
    var dragY by remember(folders) { mutableFloatStateOf(0f) }
    var dragVelocity by remember(folders) { mutableFloatStateOf(0f) }
    var hoveredIndex by remember(folders) { mutableIntStateOf(-1) }
    var pillSize by remember { mutableStateOf(IntSize.Zero) }

    val glassShader = remember {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                RuntimeShader(
                    """
                    uniform shader content;
                    uniform float2 size;
                    uniform float intensity;
                    half4 main(float2 coord) {
                        float2 uv = coord / max(size, float2(1.0, 1.0));
                        float2 p = (uv - 0.5) * 2.0;
                        float edge = smoothstep(0.52, 1.0, max(abs(p.x), abs(p.y)));
                        float2 bend = p * edge * (4.8 * intensity);
                        half r = content.eval(coord - bend * 1.15).r;
                        half g = content.eval(coord - bend).g;
                        half b = content.eval(coord - bend * 0.85).b;
                        half a = content.eval(coord - bend).a;
                        return half4(r, g, b, a);
                    }
                    """.trimIndent()
                )
            } catch (_: Throwable) {
                null
            }
        } else null
    }
    val cachedGlassEffect = remember(glassShader, pillSize, isDragging) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && glassShader != null && pillSize.width > 1 && pillSize.height > 1) {
            try {
                glassShader.setFloatUniform("size", pillSize.width.toFloat(), pillSize.height.toFloat())
                glassShader.setFloatUniform("intensity", if (isDragging) 1.4f else 0.7f)
                AndroidRenderEffect.createRuntimeShaderEffect(glassShader, "content").asComposeRenderEffect()
            } catch (_: Throwable) {
                null
            }
        } else null
    }

    val pressSpring by animateFloatAsState(
        targetValue = if (isDragging) 1f else 0f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMediumLow,
        ),
        label = "folderGlassPress",
    )

    val containerBorder = remember(palette, isLight) {
        Brush.verticalGradient(
            listOf(
                Color.White.copy(alpha = if (isLight) 0.80f else 0.22f),
                palette.cardBorder.copy(alpha = 0.65f),
            ),
        )
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(totalOuterHeightDp),
        shape = RoundedCornerShape(20.dp),
        color = palette.drawerCard.copy(alpha = if (isLight) 0.72f else 0.54f),
        border = BorderStroke(1.2.dp, containerBorder),
        shadowElevation = 0.dp,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadDp),
        ) {
            val itemHeightPx = with(density) { itemHeightDp.toPx() }
            val gapPx = with(density) { gapDp.toPx() }
            val slotStepPx = (itemHeightPx + gapPx).coerceAtLeast(1f)
            val cancelMarginPx = with(density) { 48.dp.toPx() }

            val targetY = (hoveredIndex.coerceIn(0, folders.lastIndex)) * slotStepPx
            val springY by animateFloatAsState(
                targetValue = if (isDragging) dragY else targetY,
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
                label = "folderGlassY",
            )
            val currentY = if (isDragging) dragY else springY
            val stretch = if (isDragging) (1f + abs(dragVelocity).coerceAtMost(44f) * 0.0036f) else 1f
            val dragScale = 1f + 0.035f * pressSpring

            // Resting translucent glass rows
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(gapDp),
            ) {
                folders.forEachIndexed { idx, (key, _, _) ->
                    val isSelected = selectedKey == key
                    val hovered = isDragging && idx == hoveredIndex
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(itemHeightDp),
                        shape = RoundedCornerShape(15.dp),
                        color = when {
                            hovered -> palette.green.copy(alpha = 0.12f)
                            isSelected -> palette.green.copy(alpha = if (isLight) 0.18f else 0.24f)
                            else -> palette.drawerCard.copy(alpha = if (isLight) 0.65f else 0.45f)
                        },
                        border = BorderStroke(
                            if (isSelected) 1.25.dp else 1.dp,
                            if (isSelected) {
                                palette.green.copy(alpha = if (isLight) 0.85f else 0.72f)
                            } else {
                                palette.cardBorder.copy(alpha = 0.65f)
                            },
                        ),
                        shadowElevation = 0.dp,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        listOf(
                                            Color.White.copy(alpha = if (isLight) 0.42f else 0.10f),
                                            Color.Transparent,
                                            Color.Black.copy(alpha = if (isLight) 0.03f else 0.14f),
                                        ),
                                    ),
                                ),
                        )
                    }
                }
            }

            // Sliding volumetric green Liquid Glass lens under the finger
            if (pressSpring > 0.01f && hoveredIndex >= 0) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(0, currentY.roundToInt()) }
                        .fillMaxWidth()
                        .height(itemHeightDp)
                        .onSizeChanged { pillSize = it }
                        .graphicsLayer {
                            alpha = pressSpring.coerceIn(0f, 1f)
                            scaleX = dragScale / stretch
                            scaleY = dragScale * stretch
                            if (cachedGlassEffect != null) {
                                renderEffect = cachedGlassEffect
                            }
                        }
                        .clip(RoundedCornerShape(16.dp))
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    palette.green.copy(alpha = 0.94f),
                                    palette.green.copy(alpha = 0.78f),
                                ),
                            ),
                        )
                        .drawWithContent {
                            drawContent()
                            drawLine(
                                brush = Brush.horizontalGradient(
                                    listOf(
                                        Color.White.copy(alpha = 0.12f),
                                        Color.White.copy(alpha = 0.82f),
                                        Color.White.copy(alpha = 0.12f),
                                    ),
                                ),
                                start = Offset(size.height * 0.28f, 1.dp.toPx()),
                                end = Offset(size.width - size.height * 0.28f, 1.dp.toPx()),
                                strokeWidth = 1.2.dp.toPx(),
                            )
                            drawRect(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        Color.White.copy(alpha = 0.26f),
                                        Color.Transparent,
                                    ),
                                    center = Offset(size.width * 0.5f, size.height * 0.35f),
                                    radius = size.width * 0.65f,
                                ),
                            )
                        },
                )
            }

            // Vertical swipe / tap gesture overlay + folder labels (triggers strictly on release)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(folders, itemHeightPx, gapPx) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            val maxTop = (folders.size - 1) * slotStepPx
                            fun indexForY(py: Float): Int =
                                ((py / slotStepPx).toInt()).coerceIn(0, folders.lastIndex)
                            fun dampedTop(py: Float): Float {
                                val raw = py - itemHeightPx * 0.5f
                                return when {
                                    raw < 0f -> (16f * tanh((raw / 56f).toDouble())).toFloat()
                                    raw > maxTop -> maxTop + (16f * tanh(((raw - maxTop) / 56f).toDouble())).toFloat()
                                    else -> raw
                                }
                            }

                            val startX = down.position.x
                            val startY = down.position.y
                            val slideThresholdPx = 6.dp.toPx()
                            var sliding = false
                            var lastY = startY
                            var currentIdx = indexForY(startY)
                            hoveredIndex = currentIdx
                            dragY = currentIdx * slotStepPx
                            dragVelocity = 0f
                            isDragging = true
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)

                            try {
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                    if (!change.pressed) {
                                        val px = change.position.x
                                        val cancelled = change.isConsumed ||
                                            abs(px - startX) > cancelMarginPx ||
                                            px < -cancelMarginPx ||
                                            px > size.width + cancelMarginPx
                                        val finalIdx = indexForY(change.position.y)
                                        isDragging = false
                                        dragVelocity = 0f
                                        if (!cancelled) {
                                            hoveredIndex = finalIdx
                                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                            currentOnSelect(folders[finalIdx].first)
                                        }
                                        break
                                    }
                                    change.consume()
                                    val py = change.position.y
                                    if (!sliding && abs(py - startY) > slideThresholdPx) {
                                        sliding = true
                                    }
                                    if (sliding) {
                                        dragVelocity = py - lastY
                                        dragY = dampedTop(py)
                                    } else {
                                        dragVelocity = 0f
                                        dragY = currentIdx * slotStepPx
                                    }
                                    lastY = py
                                    val nextIdx = indexForY(py)
                                    if (nextIdx != currentIdx) {
                                        currentIdx = nextIdx
                                        hoveredIndex = nextIdx
                                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                    }
                                }
                            } finally {
                                isDragging = false
                                dragVelocity = 0f
                            }
                        }
                    },
                verticalArrangement = Arrangement.spacedBy(gapDp),
            ) {
                folders.forEachIndexed { idx, (key, title, desc) ->
                    val isSelected = selectedKey == key
                    val hovered = isDragging && idx == hoveredIndex
                    val contentScale by animateFloatAsState(
                        targetValue = if (hovered) 1.025f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "folderItemScale",
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(itemHeightDp)
                            .semantics(mergeDescendants = true) {
                                role = Role.RadioButton
                                selected = isSelected
                                onClick(label = title) {
                                    currentOnSelect(key)
                                    true
                                }
                            }
                            .graphicsLayer {
                                scaleX = contentScale
                                scaleY = contentScale
                            }
                            .padding(horizontal = 13.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Folder,
                            contentDescription = null,
                            tint = when {
                                hovered -> Color.White
                                isSelected -> palette.green
                                else -> palette.subtext
                            },
                            modifier = Modifier.size(21.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = title,
                                color = if (hovered) Color.White else palette.text,
                                fontWeight = if (isSelected || hovered) FontWeight.Bold else FontWeight.SemiBold,
                                fontSize = 13.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = desc,
                                color = if (hovered) Color.White.copy(alpha = 0.88f) else palette.subtext,
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AuthChallengeModal(
    challenge: AuthChallenge,
    palette: AirSharePalette,
    tr: (String, Array<out Pair<String, Any>>) -> String,
    folderName: String,
    canUseBiometrics: Boolean,
    onRoleSelect: (trusted: Boolean) -> Unit,
    onBiometricClick: (trusted: Boolean) -> Unit,
    onPairClick: (pair: String, trusted: Boolean) -> Unit,
    onDeny: () -> Unit,
    onCancel: () -> Unit,
) {
    var trustedChoice by remember(challenge.id) { mutableStateOf(challenge.knownTrusted) }
    val isAccessChange = challenge.action == "access_change"
    val isRoleSelect = challenge.action == "role_select"
    val isLight = remember(palette.bg) { palette.bg.luminance() > 0.5f }

    OriginalModalDialog(
        palette = palette,
        title = when {
            isAccessChange -> tr("auth_access_title", emptyArray())
            isRoleSelect -> tr("role_select_title", emptyArray())
            else -> tr("auth_req_title", emptyArray())
        },
        onDismiss = onCancel,
        buttons = {
            TactileGlassPill(
                onClick = onCancel,
                palette = palette,
                cornerRadiusDp = 16,
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp),
            ) {
                Text(
                    text = tr("cancel", emptyArray()),
                    color = palette.text.copy(alpha = 0.80f),
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            TactileGlassPill(
                onClick = onDeny,
                palette = palette,
                accentColor = palette.red,
                selected = true,
                cornerRadiusDp = 16,
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp),
            ) {
                Text(
                    text = tr("auth_deny", emptyArray()),
                    color = palette.red,
                    fontSize = 13.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(18.dp),
            color = palette.drawerCard.copy(alpha = if (isLight) 0.72f else 0.56f),
            border = BorderStroke(
                1.dp,
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = if (isLight) 0.72f else 0.18f),
                        palette.cardBorder.copy(alpha = 0.55f),
                    ),
                ),
            ),
            shadowElevation = 0.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    modifier = Modifier.size(44.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = palette.blue.copy(alpha = if (isLight) 0.16f else 0.22f),
                    border = BorderStroke(1.dp, palette.blue.copy(alpha = 0.45f)),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isAccessChange) Icons.Default.Folder else Icons.Default.Lock,
                            contentDescription = null,
                            tint = palette.blue,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    if (!isAccessChange) {
                        Text(
                            text = "${challenge.device} • ${challenge.ip}",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = palette.text,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        text = when {
                            isAccessChange -> tr("auth_access_sub", arrayOf("ip" to challenge.ip, "folder" to folderName))
                            isRoleSelect -> tr("role_select_sub", arrayOf("ip" to challenge.ip))
                            else -> tr("auth_req_sub", arrayOf("ip" to challenge.ip))
                        },
                        fontSize = 12.5.sp,
                        color = palette.subtext,
                    )
                }
            }
        }

        if (isRoleSelect) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TactileGlassPill(
                    onClick = { onRoleSelect(true) },
                    palette = palette,
                    accentColor = palette.green,
                    selected = true,
                    cornerRadiusDp = 18,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    Text(
                        text = tr("auth_trust_full", emptyArray()),
                        color = palette.text,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                    )
                }
                TactileGlassPill(
                    onClick = { onRoleSelect(false) },
                    palette = palette,
                    accentColor = palette.blue,
                    selected = true,
                    cornerRadiusDp = 18,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                ) {
                    Text(
                        text = tr("auth_trust_guest", emptyArray()),
                        color = palette.text,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        } else {
        if (!isAccessChange && !challenge.knownTrusted) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TactileGlassPill(
                    onClick = { trustedChoice = true },
                    palette = palette,
                    accentColor = palette.green,
                    selected = trustedChoice,
                    cornerRadiusDp = 18,
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp),
                ) {
                    Text(
                        text = tr("auth_trust_full", emptyArray()),
                        color = if (trustedChoice) palette.text else palette.text.copy(alpha = 0.78f),
                        fontSize = 12.sp,
                        fontWeight = if (trustedChoice) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                    )
                }
                TactileGlassPill(
                    onClick = { trustedChoice = false },
                    palette = palette,
                    accentColor = palette.blue,
                    selected = !trustedChoice,
                    cornerRadiusDp = 18,
                    modifier = Modifier
                        .weight(1f)
                        .height(56.dp),
                ) {
                    Text(
                        text = tr("auth_trust_guest", emptyArray()),
                        color = if (!trustedChoice) palette.text else palette.text.copy(alpha = 0.78f),
                        fontSize = 12.sp,
                        fontWeight = if (!trustedChoice) FontWeight.Bold else FontWeight.Medium,
                        maxLines = 2,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }

        if (challenge.mode == "pairs") {
            LiquidGlassPairsSelector(
                pairs = challenge.pairs,
                palette = palette,
                onSelect = { code -> onPairClick(code, trustedChoice) },
            )
        } else {
            if (canUseBiometrics) {
                AppleTactileButton(
                    onClick = { onBiometricClick(trustedChoice) },
                    containerColor = palette.green,
                    contentColor = Color.White,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.Fingerprint,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = tr("auth_btn_bio", emptyArray()),
                            fontSize = 15.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.02).sp,
                        )
                    }
                }
            } else {
                Text(tr("bio_unavailable", emptyArray()), fontSize = 12.sp, color = palette.amber)
                LiquidGlassPairsSelector(
                    pairs = challenge.pairs,
                    palette = palette,
                    onSelect = { code -> onPairClick(code, trustedChoice) },
                )
            }
        }
        }
    }
}
@Composable
fun AppSplashOverlay(
    visible: Boolean,
    palette: AirSharePalette,
    onDismiss: () -> Unit,
) {
    val scale = remember { Animatable(0.82f) }
    val contentAlpha = remember { Animatable(0f) }

    LaunchedEffect(visible) {
        if (visible) {
            contentAlpha.animateTo(1f, animationSpec = tween(320))
            scale.animateTo(1f, animationSpec = tween(420))
            delay(650)
            onDismiss()
        }
    }

    AnimatedVisibility(
        visible = visible,
        exit = fadeOut(animationSpec = tween(280)),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.bg)
                .clickable { onDismiss() },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .scale(scale.value)
                    .alpha(contentAlpha.value),
            ) {
                Surface(
                    modifier = Modifier.size(104.dp),
                    shape = RoundedCornerShape(28.dp),
                    color = palette.cardBg,
                    border = BorderStroke(1.dp, palette.highlightBorder),
                    shadowElevation = 18.dp,
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.app_logo),
                        contentDescription = "AirShare PC",
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(RoundedCornerShape(28.dp)),
                    )
                }
                Spacer(Modifier.height(18.dp))
                Text(
                    text = "AirShare PC",
                    color = palette.text,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "v2.2 • Fast Wi-Fi Transfer",
                    color = palette.subtext,
                    fontSize = 12.5.sp,
                )
            }
        }
    }
}
