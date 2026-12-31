package com.example.ui.theater

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Flight
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.RocketLaunch
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.godseye.GodsEyeEntity
import com.example.godseye.GodsEyeLayer
import com.example.ui.state.ReportPanel
import com.example.ui.state.ReportPanelKind
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.TitaniumPrimary
import java.util.Locale
import kotlin.math.roundToInt

private val AMBER_GLOW = Color(0xFFFFB84D)
private val HUD_GREEN = Color(0xFF64F0C8)
private val ORBIT_CYAN = Color(0xFF5CE1FF)

/**
 * Compact dark news headlines list placed top-left (matching the Ukraine news scene in the video).
 * Shows ONLY real fetched SOURCE panels; hides cleanly when none exist (zero template items).
 */
@Composable
fun RealNewsHeadlinesTicker(
    panels: List<ReportPanel>,
    activeIndex: Int,
    onSelectIndex: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val realItems = panels.mapIndexedNotNull { idx, panel ->
        if (panel.kind == ReportPanelKind.SOURCE && panel.headline.isNotBlank()) idx to panel else null
    }.take(5)
    if (realItems.isEmpty()) return

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xCC060B14),
        border = BorderStroke(0.75.dp, AMBER_GLOW.copy(alpha = 0.42f)),
        modifier = modifier
            .widthIn(max = 228.dp)
            .testTag("godseye_news_ticker")
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = "TITULARES EN VIVO",
                color = AMBER_GLOW,
                fontFamily = FontFamily.Monospace,
                fontSize = 8.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.7.sp
            )
            realItems.forEach { (panelIndex, panel) ->
                val isSelected = panelIndex == activeIndex
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isSelected) AMBER_GLOW.copy(alpha = 0.16f) else Color.Transparent)
                        .clickable { onSelectIndex(panelIndex) }
                        .padding(horizontal = 5.dp, vertical = 3.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(top = 4.dp)
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(if (isSelected) AMBER_GLOW else Color.White.copy(alpha = 0.35f))
                    )
                    Text(
                        text = panel.headline,
                        color = if (isSelected) TitaniumPrimary else TitaniumPrimary.copy(alpha = 0.74f),
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

/**
 * Compact live entity action card when the user taps a real plane or satellite on the globe.
 */
@Composable
fun SelectedSpatialEntityCard(
    entity: GodsEyeEntity,
    onEnterCockpit: (GodsEyeEntity) -> Unit,
    onFollowSatellite: (GodsEyeEntity) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = Color(0xDE060D18),
        border = BorderStroke(
            0.9.dp,
            when (entity.layer) {
                GodsEyeLayer.FLIGHTS -> HUD_GREEN.copy(alpha = 0.65f)
                GodsEyeLayer.SATELLITES -> ORBIT_CYAN.copy(alpha = 0.65f)
                else -> AMBER_GLOW.copy(alpha = 0.6f)
            }
        ),
        modifier = modifier
            .widthIn(max = 290.dp)
            .testTag("godseye_selected_entity_card")
    ) {
        Column(modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = when (entity.layer) {
                            GodsEyeLayer.FLIGHTS -> Icons.Rounded.Flight
                            GodsEyeLayer.SATELLITES -> Icons.Rounded.RocketLaunch
                            else -> Icons.Rounded.Public
                        },
                        contentDescription = entity.layer.label,
                        tint = when (entity.layer) {
                            GodsEyeLayer.FLIGHTS -> HUD_GREEN
                            GodsEyeLayer.SATELLITES -> ORBIT_CYAN
                            else -> AMBER_GLOW
                        },
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = entity.label,
                        color = TitaniumPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("godseye_entity_dismiss")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Cerrar detalle",
                        tint = TitaniumPrimary.copy(alpha = 0.72f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Text(
                text = entity.detail,
                color = TitaniumPrimary.copy(alpha = 0.82f),
                fontSize = 10.5.sp,
                lineHeight = 14.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "${entity.sourceName} · ${entity.magnitudeOrSpeed}",
                    color = Color(0xFF94A3B8),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (entity.layer == GodsEyeLayer.FLIGHTS) {
                    TextButton(
                        onClick = { onEnterCockpit(entity) },
                        colors = ButtonDefaults.textButtonColors(contentColor = HUD_GREEN),
                        modifier = Modifier.testTag("godseye_enter_cockpit_button")
                    ) {
                        Text("Cabina", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                } else if (entity.layer == GodsEyeLayer.SATELLITES) {
                    TextButton(
                        onClick = { onFollowSatellite(entity) },
                        colors = ButtonDefaults.textButtonColors(contentColor = ORBIT_CYAN),
                        modifier = Modifier.testTag("godseye_follow_satellite_button")
                    ) {
                        Text("Seguir órbita", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

/**
 * Real-time Cockpit HUD overlay driven strictly by the selected live aircraft's
 * ADS-B / OpenSky heading, altitude, and ground speed (zero fabricated telemetry).
 */
@Composable
fun CockpitHudOverlay(
    aircraft: GodsEyeEntity,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val heading = aircraft.headingDeg?.roundToInt()?.let { ((it % 360) + 360) % 360 }
    val altM = (aircraft.altitudeKm * 1000.0).coerceAtLeast(0.0).roundToInt()
    val altFt = (altM * 3.28084).roundToInt()
    val speedKt = aircraft.speedKts?.roundToInt()

    Box(
        modifier = modifier
            .fillMaxSize()
            .testTag("godseye_cockpit_hud")
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width / 2f
            val cy = size.height / 2f
            val hudColor = Color(0xCC9AF8DC)
            val dimColor = Color(0x669AF8DC)

            // Artificial horizon line
            val horizonGap = 54.dp.toPx()
            val horizonLen = 84.dp.toPx()
            drawLine(hudColor, Offset(cx - horizonGap - horizonLen, cy), Offset(cx - horizonGap, cy), 1.6.dp.toPx(), StrokeCap.Round)
            drawLine(hudColor, Offset(cx + horizonGap, cy), Offset(cx + horizonGap + horizonLen, cy), 1.6.dp.toPx(), StrokeCap.Round)

            // Pitch ladder rungs (-10°, -5°, +5°, +10°)
            val stepPx = 38.dp.toPx()
            listOf(-2, -1, 1, 2).forEach { rung ->
                val y = cy + rung * stepPx
                val half = if (rung % 2 == 0) 42.dp.toPx() else 28.dp.toPx()
                drawLine(dimColor, Offset(cx - half - 22.dp.toPx(), y), Offset(cx - 22.dp.toPx(), y), 1.2.dp.toPx())
                drawLine(dimColor, Offset(cx + 22.dp.toPx(), y), Offset(cx + half + 22.dp.toPx(), y), 1.2.dp.toPx())
            }

            // Center flight boresight reticle
            drawCircle(hudColor, radius = 9.dp.toPx(), center = Offset(cx, cy), style = Stroke(width = 1.6.dp.toPx()))
            drawLine(hudColor, Offset(cx - 22.dp.toPx(), cy), Offset(cx - 9.dp.toPx(), cy), 1.6.dp.toPx())
            drawLine(hudColor, Offset(cx + 9.dp.toPx(), cy), Offset(cx + 22.dp.toPx(), cy), 1.6.dp.toPx())
            drawLine(hudColor, Offset(cx, cy - 16.dp.toPx()), Offset(cx, cy - 9.dp.toPx()), 1.6.dp.toPx())

            // Subtle lower windshield glare divider
            drawLine(Color(0x4464F0C8), Offset(0f, size.height * 0.78f), Offset(size.width, size.height * 0.78f), 1.dp.toPx())
        }

        // Top center heading tape badge (live heading only)
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = Color(0xAA041016),
            border = BorderStroke(0.8.dp, HUD_GREEN.copy(alpha = 0.6f)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .displayCutoutPadding()
                .padding(top = 14.dp)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = heading?.let { "HDG %03d°".format(Locale.US, it) } ?: "HDG —",
                    color = HUD_GREEN,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
                Text(
                    text = "·",
                    color = HUD_GREEN.copy(alpha = 0.5f)
                )
                Text(
                    text = aircraft.label,
                    color = TitaniumPrimary,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp
                )
            }
        }

        // Left altitude / Right speed readouts (real ADS-B/OpenSky telemetry)
        Row(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0x99030D12),
                border = BorderStroke(0.8.dp, HUD_GREEN.copy(alpha = 0.48f))
            ) {
                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                    Text("ALT", color = HUD_GREEN.copy(alpha = 0.8f), fontFamily = FontFamily.Monospace, fontSize = 8.5.sp)
                    Text("${altM} m", color = TitaniumPrimary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text("${altFt} ft", color = HUD_GREEN.copy(alpha = 0.9f), fontFamily = FontFamily.Monospace, fontSize = 9.5.sp)
                }
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = Color(0x99030D12),
                border = BorderStroke(0.8.dp, HUD_GREEN.copy(alpha = 0.48f))
            ) {
                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp), horizontalAlignment = Alignment.End) {
                    Text("GS", color = HUD_GREEN.copy(alpha = 0.8f), fontFamily = FontFamily.Monospace, fontSize = 8.5.sp)
                    Text(speedKt?.let { "$it kt" } ?: "—", color = TitaniumPrimary, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    Text(aircraft.sourceName, color = HUD_GREEN.copy(alpha = 0.8f), fontFamily = FontFamily.Monospace, fontSize = 9.sp)
                }
            }
        }

        // Bottom exit control
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = ObsidianVoid.copy(alpha = 0.78f),
            border = BorderStroke(0.9.dp, HUD_GREEN.copy(alpha = 0.65f)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .displayCutoutPadding()
                .padding(bottom = 112.dp)
                .testTag("godseye_exit_cockpit_button")
        ) {
            TextButton(
                onClick = onExit,
                colors = ButtonDefaults.textButtonColors(contentColor = HUD_GREEN)
            ) {
                Text("Salir cabina · ${aircraft.label}", fontFamily = FontFamily.Monospace, fontSize = 11.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/**
 * Real-time orbital telemetry strip for ISS / CelesTrak satellites propagated with SGP4.
 */
@Composable
fun OrbitalTelemetryBar(
    satellite: GodsEyeEntity,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xD8050C17),
        border = BorderStroke(0.9.dp, ORBIT_CYAN.copy(alpha = 0.55f)),
        modifier = modifier
            .widthIn(max = 520.dp)
            .fillMaxWidth()
            .testTag("godseye_orbital_telemetry_bar")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.RocketLaunch,
                        contentDescription = satellite.label,
                        tint = ORBIT_CYAN,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "${satellite.label} · SGP4",
                        color = TitaniumPrimary,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                val velText = satellite.velocityKmPerSec?.let { String.format(Locale.US, "%.2f km/s", it) } ?: "—"
                Text(
                    text = String.format(
                        Locale.US,
                        "LAT %.2f° · LON %.2f° · ALT %.0f km · %s",
                        satellite.lat,
                        satellite.lon,
                        satellite.altitudeKm,
                        velText
                    ),
                    color = ORBIT_CYAN.copy(alpha = 0.92f),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(
                onClick = onExit,
                colors = ButtonDefaults.textButtonColors(contentColor = TitaniumPrimary),
                modifier = Modifier.testTag("godseye_exit_orbit_button")
            ) {
                Text("Volver", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}
