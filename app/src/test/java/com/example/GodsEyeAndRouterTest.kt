package com.example

import com.example.brain.DeterministicMatch
import com.example.brain.DeterministicRouter
import com.example.godseye.GeoCatalog
import com.example.godseye.GodsEyeCameraPipeline
import com.example.godseye.GodsEyeState
import com.example.godseye.GodsEyeZoomLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GodsEyeAndRouterTest {

    @Test
    fun findAllRegionsInText_preservesNarrationOrderAndDeduplicates() {
        val text = "Última hora: actividad sísmica en Japón, seguimiento aéreo en México, cumbre en Italia y nuevo reporte desde Japón."
        val regions = GeoCatalog.findAllRegionsInText(text)
        assertEquals(listOf("JPN", "MEX", "ITA"), regions.map { it.code })
    }

    @Test
    fun findAllRegionsInText_handlesAccentsAndExtendedCatalog() {
        val text = "Noticias de Panama, Turquia, Corea del Sur y Sudafrica hoy."
        val regions = GeoCatalog.findAllRegionsInText(text)
        assertEquals(listOf("PAN", "TUR", "KOR", "ZAF"), regions.map { it.code })
    }

    @Test
    fun officialHashFragment_hidesExternalHudAndClampsSafeAltitude() {
        val japan = GeoCatalog.REGIONS.first { it.code == "JPN" }
        val wide = GodsEyeState(active = true, region = japan, styleUrlName = "flir", zoomLevel = GodsEyeZoomLevel.WIDE)
        val context = wide.copy(zoomLevel = GodsEyeZoomLevel.CONTEXT)
        val detail = wide.copy(zoomLevel = GodsEyeZoomLevel.DETAIL)

        assertTrue(detail.officialHashFragment.startsWith("#lat=36.2000&lon=138.2500"))
        assertTrue(detail.officialHashFragment.contains("style=flir"))
        assertTrue(detail.officialHashFragment.contains("hv=0"))
        assertTrue(detail.officialHashFragment.contains("hud=clean"))
        assertTrue(wide.safeAltitudeMeters > context.safeAltitudeMeters)
        assertTrue(context.safeAltitudeMeters > detail.safeAltitudeMeters)
        assertTrue(detail.safeAltitudeMeters >= GodsEyeState.MIN_SAFE_ALTITUDE_METERS)
        assertEquals("https://app.godseyeview.ai/${detail.officialHashFragment}", detail.officialUrl)
    }

    @Test
    fun cameraPipeline_choreographsAllFourLevelsSafely() {
        val world = GeoCatalog.GLOBAL
        val japan = GeoCatalog.REGIONS.first { it.code == "JPN" }

        val worldIntro = GodsEyeCameraPipeline.buildPlan(world, "Panorama global de hoy", isCoverIntro = true)
        assertEquals(listOf(GodsEyeZoomLevel.GLOBAL, GodsEyeZoomLevel.WIDE), worldIntro.map { it.level })

        val detailArrival = GodsEyeCameraPipeline.buildPlan(
            region = japan,
            text = "Sismo fuerte con epicentro cerca de la ciudad de Tokio hoy.",
            previousRegionCode = "WORLD",
            isCoverIntro = false
        )
        assertEquals(
            listOf(GodsEyeZoomLevel.WIDE, GodsEyeZoomLevel.CONTEXT, GodsEyeZoomLevel.DETAIL),
            detailArrival.map { it.level }
        )

        val countryCoverEvent = GodsEyeCameraPipeline.buildPlan(
            region = japan,
            text = "Reporte sobre el volcán y zonas afectadas en Japón.",
            previousRegionCode = "WORLD",
            isCoverIntro = true
        )
        assertEquals(
            listOf(
                GodsEyeZoomLevel.GLOBAL,
                GodsEyeZoomLevel.WIDE,
                GodsEyeZoomLevel.CONTEXT,
                GodsEyeZoomLevel.DETAIL
            ),
            countryCoverEvent.map { it.level }
        )

        val explicitSameRegion = GodsEyeCameraPipeline.buildPlan(
            region = japan,
            text = "acércate un poco más",
            previousRegionCode = "JPN"
        )
        assertEquals(listOf(GodsEyeZoomLevel.DETAIL), explicitSameRegion.map { it.level })
    }

    @Test
    fun router_autoLaunchesNewsReportsAndGeoQuestions() {
        val newsMatch = DeterministicRouter.tryMatch("dame las noticias de hoy")
        assertTrue(newsMatch is DeterministicMatch.GodsEyeReportRequest)
        assertEquals("WORLD", (newsMatch as DeterministicMatch.GodsEyeReportRequest).regionCode)

        val reportMatch = DeterministicRouter.tryMatch("hazme un informe sobre México y Japón")
        assertTrue(reportMatch is DeterministicMatch.GodsEyeReportRequest)
        assertEquals("MEX", (reportMatch as DeterministicMatch.GodsEyeReportRequest).regionCode)

        val geoQuestion = DeterministicRouter.tryMatch("qué pasa en Oriente Medio ahora")
        assertTrue(geoQuestion is DeterministicMatch.GodsEyeReportRequest)
        assertEquals("ISR", (geoQuestion as DeterministicMatch.GodsEyeReportRequest).regionCode)
    }

    @Test
    fun router_handlesVoiceZoomAndDoesNotHijackUnsupportedOrPersonalRequests() {
        val zoomIn = DeterministicRouter.tryMatch("acércate un poco más")
        assertTrue(zoomIn is DeterministicMatch.GodsEyeZoomCommand)
        assertEquals(GodsEyeZoomLevel.DETAIL, (zoomIn as DeterministicMatch.GodsEyeZoomCommand).level)

        val zoomOut = DeterministicRouter.tryMatch("aléjate para vista amplia")
        assertTrue(zoomOut is DeterministicMatch.GodsEyeZoomCommand)
        assertEquals(GodsEyeZoomLevel.WIDE, (zoomOut as DeterministicMatch.GodsEyeZoomCommand).level)

        val bank = DeterministicRouter.tryMatch("dame un resumen de mi cuenta bancaria")
        assertTrue(bank is DeterministicMatch.LocalAnswer)

        val tv = DeterministicRouter.tryMatch("enciende el televisor")
        assertTrue(tv is DeterministicMatch.LocalAnswer)

        val email = DeterministicRouter.tryMatch("hazme un informe de mis correos")
        assertTrue(email is DeterministicMatch.LocalAnswer)

        val notes = DeterministicRouter.tryMatch("dame un resumen de mis notas")
        assertFalse(notes is DeterministicMatch.GodsEyeReportRequest)
    }

    @Test
    fun router_preservesCloseReportCommand() {
        val closeMatch = DeterministicRouter.tryMatch("cierra el informe")
        assertTrue(closeMatch is DeterministicMatch.ClearAllOverlaysRequest)
    }

    @Test
    fun router_handlesYouTubeAndConversationalPrefixesWithoutReportHijack() {
        val cases = listOf(
            "abre YouTube",
            "por favor abre YouTube",
            "puedes abrir YouTube",
            "podrías abrir youtube",
            "quiero abrir youtube",
            "necesito que abras youtube",
            "me abres youtube"
        )
        for (phrase in cases) {
            val match = DeterministicRouter.tryMatch(phrase)
            assertTrue("Expected InAppWindowRequest for '$phrase', got $match", match is DeterministicMatch.InAppWindowRequest)
            assertEquals("youtube", (match as DeterministicMatch.InAppWindowRequest).kind)
        }

        val searchNewsInYt = DeterministicRouter.tryMatch("abre youtube y busca noticias de santo domingo")
        assertTrue("Expected YouTube search window, got $searchNewsInYt", searchNewsInYt is DeterministicMatch.InAppWindowRequest)
        assertEquals("youtube", (searchNewsInYt as DeterministicMatch.InAppWindowRequest).kind)

        val upperYtQuery = DeterministicRouter.tryMatch("abre YOUTUBE Bad Bunny")
        assertTrue(upperYtQuery is DeterministicMatch.InAppWindowRequest)
        val yt = upperYtQuery as DeterministicMatch.InAppWindowRequest
        assertEquals("youtube", yt.kind)
        assertEquals("Bad Bunny", yt.urlOrQuery)
        assertTrue(yt.autoPlay)
    }

    @Test
    fun toolSchemas_exposesLaunchAppWithoutShizuku() {
        val active = com.example.tools.ToolSchemas.getActiveToolNames(emptySet(), shizukuConnected = false)
        assertTrue(active.contains("open_in_app_window"))
        assertTrue(active.contains("launch_app"))
    }
}
