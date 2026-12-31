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
    userLocation: Pair<Double, Double>? = null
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
        // 1. Live full-bleed centered God's Eye globe with external bottom HUD hidden.
        GodsEyeStage16x9(
            state = godsEye,
            onToggleExpanded = {},
            onRefresh = onRefresh,
            fullBleed = true,
            cesiumIonToken = cesiumIonToken,
            userLocation = userLocation,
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
                            1.0f to ObsidianVoid.copy(alpha = 0.56f)
                        )
                    )
                )
        )

        // 3. Subtle centered targeting reticle (non-interactive, responds smoothly to zoom).
        CenteredTargetingReticle(
            accentColor = accentColor,
            radiusFraction = reticleRadiusFraction,
            pulsing = zoneLockPulse,
            modifier = Modifier
                .fillMaxSize()
                .testTag("godseye_target_reticle")
        )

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
