package com.example.godseye

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.delay

/**
 * Single step in the automatic 4-level God's Eye camera choreography pipeline:
 * GLOBAL (Órbita) -> WIDE (Amplia) -> CONTEXT (Contexto) -> DETAIL (Detalle, safely clamped).
 */
@Immutable
data class CameraPipelineStep(
    val level: GodsEyeZoomLevel,
    val holdMs: Long,
    val reason: String
)

/**
 * Builds deterministic, smooth multi-step camera plans so God's Eye automatically
 * establishes context, glides closer for specific details (never pixelated), and
 * pulls back for global or regional overviews according to what Capitán is showing.
 */
object GodsEyeCameraPipeline {

    private val DETAIL_EVENT_TERMS = listOf(
        "sismo", "terremoto", "epicentro", "volcan", "eruccion", "incendio",
        "explosion", "ataque", "bombardeo", "puerto", "aeropuerto", "capital",
        "ciudad", "coordenada", "centro", "edificio", "hospital", "frontera",
        "canal", "isla", "detalle", "estadio", "plaza", "zona afectada", "accidente"
    )

    private val WIDE_REGIONAL_TERMS = listOf(
        "huracan", "tormenta", "ciclon", "vuelos", "trafico aereo", "radar",
        "ruta", "rutas", "economia", "comercio", "acuerdo", "cumbre", "elecciones",
        "tendencia", "regiones", "varios paises", "union", "europa", "caribe",
        "latinoamerica", "panorama", "resumen", "fuentes", "cobertura", "estadistica"
    )

    private val GLOBAL_ORBIT_TERMS = listOf(
        "mundo", "mundial", "global", "planeta", "satelite", "satelites",
        "iss", "estacion espacial", "orbita", "espacio", "lanzamiento", "cohete"
    )

    /**
     * Produces the ordered sequence of safe zoom levels for [region] given [text]
     * being explained and the [previousRegionCode] the camera was already centered on.
     */
    fun buildPlan(
        region: GeoRegion,
        text: String,
        previousRegionCode: String? = null,
        isCoverIntro: Boolean = false
    ): List<CameraPipelineStep> {
        val norm = GeoCatalog.normalize(text)
        val explicitZoom = GeoCatalog.inferZoomLevelFromText(text)
        val hasGlobalCue = GLOBAL_ORBIT_TERMS.any { norm.contains(it) }
        val hasWideCue = WIDE_REGIONAL_TERMS.any { norm.contains(it) }
        val hasDetailCue = DETAIL_EVENT_TERMS.any { norm.contains(it) }
        val isSameRegion = previousRegionCode != null && previousRegionCode == region.code
        val isLongNarration = text.trim().length >= 165

        // Explicit zoom phrase in narration takes top priority (still safely clamped).
        if (explicitZoom != null) {
            return when (explicitZoom) {
                GodsEyeZoomLevel.GLOBAL -> listOf(
                    CameraPipelineStep(GodsEyeZoomLevel.GLOBAL, 0L, "Encuadre orbital explícito")
                )
                GodsEyeZoomLevel.WIDE -> listOf(
                    CameraPipelineStep(GodsEyeZoomLevel.WIDE, 0L, "Vista amplia explícita")
                )
                GodsEyeZoomLevel.CONTEXT -> listOf(
                    CameraPipelineStep(GodsEyeZoomLevel.CONTEXT, 0L, "Encuadre de contexto")
                )
                GodsEyeZoomLevel.DETAIL -> if (isSameRegion) {
                    listOf(CameraPipelineStep(GodsEyeZoomLevel.DETAIL, 0L, "Detalle nítido seguro"))
                } else {
                    listOf(
                        CameraPipelineStep(GodsEyeZoomLevel.CONTEXT, 0L, "Aproximación segura"),
                        CameraPipelineStep(GodsEyeZoomLevel.DETAIL, 1400L, "Detalle nítido seguro")
                    )
                }
            }
        }

        // World / orbital coverage stays in GLOBAL -> WIDE so the whole globe breathes cleanly.
        if (region.code == "WORLD" || (hasGlobalCue && !hasDetailCue)) {
            return if (isCoverIntro) {
                listOf(
                    CameraPipelineStep(GodsEyeZoomLevel.GLOBAL, 0L, "Establecer órbita global"),
                    CameraPipelineStep(GodsEyeZoomLevel.WIDE, 2900L, "Aproximación suave regional")
                )
            } else {
                listOf(
                    CameraPipelineStep(GodsEyeZoomLevel.GLOBAL, 0L, "Panorama global / orbital")
                )
            }
        }

        // Cover intro for a specific country/region: establish wide geography then lock context.
        if (isCoverIntro) {
            return buildList {
                add(CameraPipelineStep(GodsEyeZoomLevel.GLOBAL, 0L, "Apertura orbital"))
                add(CameraPipelineStep(GodsEyeZoomLevel.WIDE, 1700L, "Llegada regional"))
                add(CameraPipelineStep(GodsEyeZoomLevel.CONTEXT, 2000L, "Foco en ${region.name}"))
                if (hasDetailCue) {
                    add(CameraPipelineStep(GodsEyeZoomLevel.DETAIL, 2600L, "Acercamiento de evento"))
                }
            }
        }

        // Specific point-event / epicenter / city inside a region: smooth 3-step glide in.
        if (hasDetailCue) {
            return buildList {
                if (!isSameRegion) {
                    add(CameraPipelineStep(GodsEyeZoomLevel.WIDE, 0L, "Aproximación regional"))
                    add(CameraPipelineStep(GodsEyeZoomLevel.CONTEXT, 1600L, "Contexto de ${region.name}"))
                    add(CameraPipelineStep(GodsEyeZoomLevel.DETAIL, 2200L, "Detalle seguro del evento"))
                } else {
                    add(CameraPipelineStep(GodsEyeZoomLevel.CONTEXT, 0L, "Contexto de ${region.name}"))
                    add(CameraPipelineStep(GodsEyeZoomLevel.DETAIL, 1800L, "Detalle seguro del evento"))
                }
                if (isLongNarration) {
                    add(CameraPipelineStep(GodsEyeZoomLevel.CONTEXT, 3400L, "Respiro visual al contexto"))
                }
            }
        }

        // Broad regional / aerial / weather / multi-country summary: stay WIDE <-> CONTEXT.
        if (hasWideCue) {
            return buildList {
                add(CameraPipelineStep(GodsEyeZoomLevel.WIDE, 0L, "Cobertura regional amplia"))
                if (isLongNarration) {
                    add(CameraPipelineStep(GodsEyeZoomLevel.CONTEXT, 2800L, "Enfoque en ${region.name}"))
                    add(CameraPipelineStep(GodsEyeZoomLevel.WIDE, 3600L, "Cierre panorámico"))
                } else {
                    add(CameraPipelineStep(GodsEyeZoomLevel.CONTEXT, 2400L, "Enfoque en ${region.name}"))
                }
            }
        }

        // Default calm progression for a named region.
        return if (isSameRegion) {
            buildList {
                add(CameraPipelineStep(GodsEyeZoomLevel.CONTEXT, 0L, "Contexto estable"))
                if (isLongNarration) {
                    add(CameraPipelineStep(GodsEyeZoomLevel.WIDE, 3200L, "Vista de apoyo regional"))
                }
            }
        } else {
            listOf(
                CameraPipelineStep(GodsEyeZoomLevel.WIDE, 0L, "Llegada a ${region.name}"),
                CameraPipelineStep(GodsEyeZoomLevel.CONTEXT, 1900L, "Encuadre de contexto")
            )
        }
    }

    /**
     * Executes [plan] sequentially using [onApply] for each step.
     * Respects coroutine cancellation cleanly when panels change, reports close,
     * or the user overrides zoom by voice.
     */
    suspend fun execute(
        plan: List<CameraPipelineStep>,
        onApply: (CameraPipelineStep) -> Unit
    ) {
        for (step in plan) {
            if (step.holdMs > 0L) {
                delay(step.holdMs)
            }
            onApply(step)
        }
    }
}
