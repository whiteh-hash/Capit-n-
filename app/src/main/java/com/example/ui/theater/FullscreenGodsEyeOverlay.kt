package com.example.ui.theater

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.godseye.GodsEyeShaderMode
import com.example.godseye.GodsEyeStage16x9
import com.example.godseye.GodsEyeState
import com.example.godseye.GodsEyeZoomLevel
import com.example.ui.state.ReportSession
import com.example.ui.theme.ArtisticTypographyEngine
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.TitaniumPrimary
import com.example.ui.theme.VoiceFontPreset
import kotlinx.coroutines.delay

/**
 * Clean, unobstructed full-bleed God's Eye theater.
 * Removes manual toolbars and bottom panels so the user sees only:
 * 1. The centered live orbital map driven dynamically by Capitán's narration & zoom level.
 * 2. A subtle centered tactical reticle that smoothly expands/tightens with camera zoom.
 * 3. A minimal top-right status indicator + close control.
 * 4. Centered floating subtitles showing exactly what Capitán is explaining right now.
 */
@Composable
fun FullscreenGodsEyeOverlay(
    session: ReportSession,
    godsEye: GodsEyeState,
    activeSpokenSegment: String,
    amplitude: Float,
    accentColor: Color,
    voiceFontPreset: VoiceFontPreset,
    activeEmotionTag: String,
    onSelectIndex: (Int) -> Unit,
    onRepeat: () -> Unit,
    onTogglePlainText: () -> Unit,
    onOpenUrlInWindow: (String, String) -> Unit,
    onSave: () -> Unit,
    onClose: () -> Unit,
    onSelectShader: (GodsEyeShaderMode) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    cesiumIonToken: String = "",
    userLocation: Pair<Double, Double>? = null,
    isSpeaking: Boolean = false,
    onSelectEntityById: (String) -> Unit = {},
    onDismissEntity: () -> Unit = {},
    onEnterCockpit: (com.example.godseye.GodsEyeEntity) -> Unit = {},
    onFollowSatellite: (com.example.godseye.GodsEyeEntity) -> Unit = {},
    onShowFlightsTraffic: () -> Unit = {},
    onExitSpecialMode: () -> Unit = {}
) {
    var zoneLockPulse by remember { mutableStateOf(false) }

    LaunchedEffect(godsEye.targetRevision, godsEye.zoomLevel) {
        if (godsEye.targetRevision > 0) {
            zoneLockPulse = true
            delay(950L)
            zoneLockPulse = false
        }
    }

    val activePanel = session.activePanel
    val targetLabel = remember(godsEye.activeTargetLabel, godsEye.region.name) {
        godsEye.activeTargetLabel.ifBlank { godsEye.region.name }.uppercase()
    }
    val headlineText = remember(activePanel?.headline, session.title) {
        activePanel?.headline?.takeIf { it.isNotBlank() } ?: session.title
    }
    val subtitleText = remember(activeSpokenSegment, activePanel?.body, session.isPlaying, headlineText) {
        when {
            session.isPlaying && activeSpokenSegment.isNotBlank() -> activeSpokenSegment
            activePanel != null && activePanel.body.isNotBlank() -> activePanel.body
            else -> ""
        }.takeIf { it != headlineText }.orEmpty()
    }

    val reticleRadiusFraction by animateFloatAsState(
        targetValue = when (godsEye.zoomLevel) {
            GodsEyeZoomLevel.GLOBAL -> 0.40f
            GodsEyeZoomLevel.WIDE -> 0.33f
            GodsEyeZoomLevel.CONTEXT -> 0.27f
            GodsEyeZoomLevel.DETAIL -> 0.21f
        },
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "godseye_reticle_scale"
    )

    val liveDotTransition = rememberInfiniteTransition(label = "godseye_live_dot")
    val dotAlpha by liveDotTransition.animateFloat(
        initialValue = 0.45f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = if (zoneLockPulse) 380 else 1200, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "godseye_live_dot_alpha"
    )

    var dragAccumulator by remember(session.activeIndex) { mutableFloatStateOf(0f) }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianVoid)
            .testTag("fullscreen_godseye_theater")
    ) {
        val inCockpit = godsEye.cameraMode == com.example.godseye.GodsEyeCameraMode.COCKPIT && godsEye.trackedEntity != null
        val inOrbit = godsEye.cameraMode == com.example.godseye.GodsEyeCameraMode.FOLLOW_SATELLITE && godsEye.trackedEntity != null
        val inFlights = godsEye.cameraMode == com.example.godseye.GodsEyeCameraMode.FLIGHTS_TRAFFIC
        val liveFlightsCount = remember(godsEye.entities) {
            godsEye.entities.count { it.layer == com.example.godseye.GodsEyeLayer.FLIGHTS }
        }
        val liveIssOrSat = remember(godsEye.entities) {
            val sats = godsEye.entities.filter { it.layer == com.example.godseye.GodsEyeLayer.SATELLITES }
            sats.firstOrNull { it.id == "cel_25544" || it.label.uppercase().contains("ISS") } ?: sats.firstOrNull()
        }

        // 1. Live full-bleed centered God's Eye globe with external bottom HUD hidden.
        GodsEyeStage16x9(
            state = godsEye,
            onToggleExpanded = {},
            onRefresh = onRefresh,
            fullBleed = true,
            cesiumIonToken = cesiumIonToken,
            userLocation = userLocation,
            headline = headlineText,
            isSpeaking = isSpeaking || session.isPlaying,
            onEntitySelected = onSelectEntityById,
            modifier = Modifier.fillMaxSize()
        )

        // 2. Soft edge vignette for high contrast and centered focus without dark panels.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.radialGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.68f to Color.Transparent,
                            1.0f to ObsidianVoid.copy(alpha = if (inCockpit) 0.34f else 0.56f)
                        )
                    )
                )
        )

        // 3. Subtle centered targeting reticle (only in country/flights views; Cockpit has its own real HUD).
        if (!inCockpit && !inOrbit) {
            CenteredTargetingReticle(
                accentColor = accentColor,
                radiusFraction = reticleRadiusFraction,
                pulsing = zoneLockPulse,
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("godseye_target_reticle")
            )
        }

        // 3b. Real Cockpit HUD driven by live ADS-B / OpenSky telemetry.
        if (inCockpit) {
            CockpitHudOverlay(
                aircraft = godsEye.trackedEntity!!,
                onExit = onExitSpecialMode,
                modifier = Modifier.fillMaxSize()
            )
        }

        // 3c. Top-left real news headlines ticker (only real SOURCE panels; zero fake headlines).
        if (godsEye.cameraMode == com.example.godseye.GodsEyeCameraMode.COUNTRY_ORBIT) {
            RealNewsHeadlinesTicker(
                panels = session.panels,
                activeIndex = session.activeIndex,
                onSelectIndex = onSelectIndex,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .displayCutoutPadding()
                    .padding(start = 10.dp, top = 122.dp)
            )
        }

        // 3d. Compact live mode switcher pills (shown only when real telemetry exists for that layer).
        if (!inCockpit && (liveFlightsCount > 0 || liveIssOrSat != null || inFlights)) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .displayCutoutPadding()
                    .padding(end = 12.dp, top = 62.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (liveFlightsCount > 0) {
                    Surface(
                        onClick = { if (inFlights) onExitSpecialMode() else onShowFlightsTraffic() },
                        shape = RoundedCornerShape(14.dp),
                        color = if (inFlights) Color(0xCC0D2E28) else ObsidianVoid.copy(alpha = 0.66f),
                        border = BorderStroke(0.8.dp, Color(0xFF64F0C8).copy(alpha = if (inFlights) 0.9f else 0.45f)),
                        modifier = Modifier.testTag("godseye_flights_pill")
                    ) {
                        Text(
                            text = if (inFlights) "Salir vuelos" else "$liveFlightsCount vuelos",
                            color = Color(0xFF64F0C8),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                        )
                    }
                }
                if (liveIssOrSat != null && !inOrbit) {
                    Surface(
                        onClick = { onFollowSatellite(liveIssOrSat) },
                        shape = RoundedCornerShape(14.dp),
                        color = ObsidianVoid.copy(alpha = 0.66f),
                        border = BorderStroke(0.8.dp, Color(0xFF5CE1FF).copy(alpha = 0.55f)),
                        modifier = Modifier.testTag("godseye_iss_pill")
                    ) {
                        Text(
                            text = liveIssOrSat.label.take(10),
                            color = Color(0xFF5CE1FF),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp)
                        )
                    }
                }
            }
        }

        // 3e. Tapped real spatial entity card (shows Cabina / Seguir órbita actions).
        val tappedEntity = godsEye.selectedEntity
        if (tappedEntity != null && !inCockpit && !inOrbit) {
            SelectedSpatialEntityCard(
                entity = tappedEntity,
                onEnterCockpit = onEnterCockpit,
                onFollowSatellite = onFollowSatellite,
                onDismiss = onDismissEntity,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .displayCutoutPadding()
                    .padding(bottom = 148.dp, start = 16.dp, end = 16.dp)
            )
        }

        // 3f. Real orbital telemetry strip when following the ISS / CelesTrak satellite.
        if (inOrbit) {
            OrbitalTelemetryBar(
                satellite = godsEye.trackedEntity!!,
                onExit = onExitSpecialMode,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .displayCutoutPadding()
                    .padding(start = 14.dp, end = 14.dp, bottom = 104.dp)
            )
        }

        // 4. Ultra-minimal top-right status badge + single close button.
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .displayCutoutPadding()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = ObsidianVoid.copy(alpha = 0.62f),
                border = BorderStroke(0.8.dp, accentColor.copy(alpha = if (zoneLockPulse) 0.72f else 0.28f)),
                modifier = Modifier.testTag("godseye_zoom_indicator")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(Color(0xFF2EE6A6).copy(alpha = dotAlpha))
                    )
                    Text(
                        text = "$targetLabel · ${godsEye.zoomLevel.label.uppercase()}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        color = TitaniumPrimary.copy(alpha = 0.92f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Surface(
                shape = CircleShape,
                color = ObsidianVoid.copy(alpha = 0.68f),
                border = BorderStroke(0.8.dp, Color.White.copy(alpha = 0.22f))
            ) {
                IconButton(
                    onClick = onClose,
                    modifier = Modifier.testTag("theater_close_button")
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(R.string.theater_close),
                        tint = TitaniumPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        // 5. Cardless bottom headline + live narrated subtitles over a soft vertical scrim.
        val textShadow = remember {
            Shadow(
                color = Color.Black.copy(alpha = 0.88f),
                offset = Offset(0f, 2f),
                blurRadius = 10f
            )
        }
        if (!inCockpit && !inOrbit) {
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.45f to ObsidianVoid.copy(alpha = 0.36f),
                            1.0f to ObsidianVoid.copy(alpha = 0.78f)
                        )
                    )
                )
                .displayCutoutPadding()
                .padding(start = 24.dp, end = 24.dp, top = 44.dp, bottom = 24.dp)
                .pointerInput(session.activeIndex, session.panels.size) {
                    detectHorizontalDragGestures(
                        onDragEnd = {
                            if (dragAccumulator < -80f && session.activeIndex < session.panels.lastIndex) {
                                onSelectIndex(session.activeIndex + 1)
                            } else if (dragAccumulator > 80f && session.activeIndex > 0) {
                                onSelectIndex(session.activeIndex - 1)
                            }
                            dragAccumulator = 0f
                        },
                        onDragCancel = { dragAccumulator = 0f },
                        onHorizontalDrag = { _, delta -> dragAccumulator += delta }
                    )
                },
            contentAlignment = Alignment.BottomCenter
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 600.dp)
                    .fillMaxWidth()
                    .testTag("godseye_floating_subtitle"),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                AnimatedContent(
                    targetState = headlineText,
                    transitionSpec = {
                        (fadeIn(tween(220)) + slideInVertically(tween(240)) { it / 5 })
                            .togetherWith(fadeOut(tween(130)))
                    },
                    label = "godseye_bottom_headline"
                ) { headline ->
                    Text(
                        text = headline,
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                            fontSize = 18.sp,
                            lineHeight = 23.sp,
                            letterSpacing = 0.2.sp,
                            shadow = textShadow
                        ),
                        color = TitaniumPrimary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.testTag("godseye_bottom_headline_text")
                    )
                }

                if (subtitleText.isNotBlank()) {
                    Spacer(modifier = Modifier.height(6.dp))
                    AnimatedContent(
                        targetState = subtitleText,
                        transitionSpec = {
                            (fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 6 })
                                .togetherWith(fadeOut(tween(120)))
                        },
                        label = "godseye_live_caption"
                    ) { line ->
                        val composition = remember(line, voiceFontPreset, accentColor, activeEmotionTag, session.isPlaying) {
                            ArtisticTypographyEngine.composeLiveText(
                                text = line,
                                preset = voiceFontPreset,
                                accentColor = accentColor,
                                baseColor = TitaniumPrimary.copy(alpha = 0.94f),
                                emotionHint = activeEmotionTag,
                                segmentSeed = session.activeIndex,
                                showLiveCursor = false
                            )
                        }
                        Text(
                            text = composition.annotatedText,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                fontFamily = composition.baseFontFamily,
                                fontSize = 14.5.sp,
                                lineHeight = 20.sp,
                                shadow = textShadow
                            ),
                            color = TitaniumPrimary.copy(alpha = 0.94f),
                            textAlign = TextAlign.Center,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        }
    }
}

@Composable
private fun CenteredTargetingReticle(
    accentColor: Color,
    radiusFraction: Float,
    pulsing: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val minDim = minOf(size.width, size.height)
        val radius = minDim * radiusFraction
        val strokeAlpha = if (pulsing) 0.56f else 0.24f
        val ringColor = accentColor.copy(alpha = strokeAlpha)
        val tickColor = accentColor.copy(alpha = if (pulsing) 0.85f else 0.42f)

        // Subtle outer tracking ring.
        drawCircle(
            color = ringColor,
            radius = radius,
            center = center,
            style = Stroke(width = if (pulsing) 1.6.dp.toPx() else 1.dp.toPx())
        )

        // Four thin cardinal calibration ticks.
        val tickLen = 10.dp.toPx()
        val gap = 4.dp.toPx()
        val strokeWidth = 1.3.dp.toPx()
        drawLine(
            color = tickColor,
            start = Offset(center.x, center.y - radius - gap),
            end = Offset(center.x, center.y - radius - gap - tickLen),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tickColor,
            start = Offset(center.x, center.y + radius + gap),
            end = Offset(center.x, center.y + radius + gap + tickLen),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tickColor,
            start = Offset(center.x - radius - gap, center.y),
            end = Offset(center.x - radius - gap - tickLen, center.y),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round
        )
        drawLine(
            color = tickColor,
            start = Offset(center.x + radius + gap, center.y),
            end = Offset(center.x + radius + gap + tickLen, center.y),
            strokeWidth = strokeWidth,
            cap = StrokeCap.Round
        )

        // Tiny centered pinpoint dot.
        drawCircle(
            color = tickColor,
            radius = 2.2.dp.toPx(),
            center = center
        )
    }
}
