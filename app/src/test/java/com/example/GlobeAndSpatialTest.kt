package com.example

import com.example.godseye.GeoCatalog
import com.example.godseye.GodsEyeLayer
import com.example.godseye.GodsEyeState
import com.example.godseye.GodsEyeZoomLevel
import com.example.godseye.SpatialDiskCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GlobeAndSpatialTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun spatialDiskCache_confinesPathAndRespectsTtl() {
        val dir = tempFolder.newFolder("spatial_cache")
        val cache = SpatialDiskCache(dir)
        val traversalKey = "../../etc/passwd?layer=quakes"
        cache.write(traversalKey, """{"ok":true}""")

        val saved = cache.readIfFresh(traversalKey, ttlMs = 60_000L)
        assertEquals("""{"ok":true}""", saved)

        val files = dir.listFiles().orEmpty()
        assertEquals(1, files.size)
        assertTrue(files.first().name.endsWith(".json"))
        assertTrue(files.first().canonicalPath.startsWith(dir.canonicalPath))

        val expired = cache.readIfFresh(
            key = traversalKey,
            ttlMs = 1_000L,
            nowMs = System.currentTimeMillis() + 10_000L
        )
        assertNull(expired)
    }

    @Test
    fun geoCatalog_infersFiresLayerForThermalKeywords() {
        val layers = GeoCatalog.inferLayersFromText("Muestra incendios forestales y focos de calor FIRMS en California")
        assertTrue(GodsEyeLayer.FIRES in layers)
    }

    @Test
    fun godsEyeState_allowsDescendingTo500MetersAndClampsBelow() {
        val japan = GeoCatalog.REGIONS.first { it.code == "JPN" }
        assertEquals(500L, GodsEyeState.MIN_SAFE_ALTITUDE_METERS)

        val exact500 = GodsEyeState(
            active = true,
            region = japan,
            zoomLevel = GodsEyeZoomLevel.DETAIL,
            overrideAltitudeMeters = 500L
        )
        assertEquals(500L, exact500.safeAltitudeMeters)

        val tooLow = exact500.copy(overrideAltitudeMeters = 120L)
        assertEquals(500L, tooLow.safeAltitudeMeters)

        val tooHigh = exact500.copy(overrideAltitudeMeters = 50_000_000L)
        assertEquals(GodsEyeState.MAX_SAFE_ALTITUDE_METERS, tooHigh.safeAltitudeMeters)
    }

    @Test
    fun godsEyeState_highlightPolygonBuildsClosedRingsForCountriesOnly() {
        val world = GodsEyeState(active = true, region = GeoCatalog.GLOBAL)
        assertTrue(world.highlightPolygon.isEmpty())

        val japan = GeoCatalog.REGIONS.first { it.code == "JPN" }
        val japanRing = GodsEyeState(active = true, region = japan).highlightPolygon
        assertTrue(japanRing.size >= 4)
        assertEquals(japanRing.first(), japanRing.last())

        val panama = GeoCatalog.REGIONS.first { it.code == "PAN" }
        assertTrue(panama.outline.isEmpty())
        val panamaRing = GodsEyeState(active = true, region = panama).highlightPolygon
        assertEquals(5, panamaRing.size)
        assertEquals(panamaRing.first(), panamaRing.last())
        assertNotNull(panamaRing.find { it.first == panama.bbox[0] && it.second == panama.bbox[1] })
    }

    @Test
    fun geoCatalog_resolvesSantoDomingoToCityCoordinatesAndCloseAltitude() {
        val sdq = GeoCatalog.findRegionInText("Muéstrame Santo Domingo de cerca")
        assertNotNull(sdq)
        assertEquals("SDQ", sdq!!.code)
        assertEquals(18.4861, sdq.lat, 0.01)
        assertEquals(-69.9312, sdq.lon, 0.01)

        val closeState = GodsEyeState(
            active = true,
            region = sdq,
            zoomLevel = GodsEyeZoomLevel.DETAIL
        )
        assertTrue(
            "Expected city close-up altitude < 20 km, got ${closeState.safeAltitudeMeters}",
            closeState.safeAltitudeMeters in GodsEyeState.MIN_SAFE_ALTITUDE_METERS..20_000L
        )

        val dom = GeoCatalog.findRegionInText("Noticias de República Dominicana")
        assertNotNull(dom)
        assertEquals("DOM", dom!!.code)
    }

    @Test
    fun globeHtml_usesBundledCesium_flyToBoundingSphere_andShowsCredits() {
        val candidates = listOf(
            java.io.File("src/main/assets/globe/index.html"),
            java.io.File("app/src/main/assets/globe/index.html")
        )
        val htmlFile = candidates.firstOrNull { it.exists() }
        assertNotNull("index.html must exist in app/src/main/assets/globe/", htmlFile)
        val html = htmlFile!!.readText()

        // 1. Centered camera via flyToBoundingSphere + HeadingPitchRange
        assertTrue(html.contains("flyToBoundingSphere"))
        assertTrue(html.contains("HeadingPitchRange"))

        // 2. Bundled CesiumJS in assets (no external cesium.com CDN script/css)
        assertTrue(html.contains("./cesium/Cesium.js"))
        assertTrue(html.contains("./cesium/Widgets/widgets.css"))
        assertTrue(html.contains("CESIUM_BASE_URL = './cesium/'"))
        assertTrue(!html.contains("https://cesium.com/downloads/cesiumjs/"))
        val cesiumDir = java.io.File(htmlFile.parentFile, "cesium")
        assertTrue(java.io.File(cesiumDir, "Cesium.js").exists())
        assertTrue(java.io.File(cesiumDir, "Widgets/widgets.css").exists())
        assertTrue(java.io.File(cesiumDir, "Workers").isDirectory)
        assertTrue(java.io.File(cesiumDir, "Assets").isDirectory)

        // 3. Credits must remain visible and include Esri attribution
        val creditsIdx = html.indexOf(".cesium-widget-credits")
        assertTrue(creditsIdx >= 0)
        val creditsBlock = html.substring(creditsIdx, (creditsIdx + 600).coerceAtMost(html.length))
        assertTrue("Credits must NOT use display: none", !creditsBlock.contains("display: none"))
        assertTrue("Credits must NOT use visibility: hidden", !creditsBlock.contains("visibility: hidden"))
        assertTrue("Esri attribution must be declared", html.contains("Source: Esri"))

        // 4. Async terrain error handling + optional 3D buildings
        assertTrue(html.contains("createWorldTerrainAsync"))
        assertTrue(html.contains("createOsmBuildingsAsync"))

        // 5. Real Natural Earth GeoJSON borders bundled and wired via GeoJsonDataSource
        val countriesFile = java.io.File(htmlFile.parentFile, "countries.geojson")
        assertTrue("countries.geojson must exist in assets/globe/", countriesFile.exists())
        val geoText = countriesFile.readText()
        assertTrue(geoText.contains("\"FeatureCollection\""))
        assertTrue(geoText.contains("\"DOM\""))
        assertTrue(geoText.contains("\"HTI\""))
        assertTrue(geoText.contains("\"FRA\""))
        assertTrue(geoText.contains("\"JPN\""))
        assertTrue(html.contains("./countries.geojson"))
        assertTrue(html.contains("renderGeoJsonHighlightWithGlow"))
        assertTrue(html.contains("PolylineGlowMaterialProperty"))
        assertTrue("Natural Earth attribution must be included", html.contains("Natural Earth"))

        // 6. Country catalog uses Natural Earth GeoJSON instead of hardcoded simplified polygons
        val dom = GeoCatalog.REGIONS.first { it.code == "DOM" }
        val usa = GeoCatalog.REGIONS.first { it.code == "USA" }
        val jpn = GeoCatalog.REGIONS.first { it.code == "JPN" }
        assertTrue(dom.outline.isEmpty())
        assertTrue(usa.outline.isEmpty())
        assertTrue(jpn.outline.isEmpty())

        // 7. Guaranteed offline NaturalEarthII base map, safe WebView decoding, Ion imagery & no black globe
        val neDir = java.io.File(cesiumDir, "Assets/Textures/NaturalEarthII")
        assertTrue("NaturalEarthII tile directory must exist", neDir.isDirectory)
        assertTrue(java.io.File(neDir, "0/0/0.jpg").exists())
        assertTrue(java.io.File(neDir, "0/1/0.jpg").exists())
        assertTrue(java.io.File(neDir, "1/2/1.jpg").exists())
        assertTrue(html.contains("Assets/Textures/NaturalEarthII/{z}/{x}/{reverseY}.jpg"))
        assertTrue(html.contains("preferImageBitmap: false"))
        assertTrue(html.contains("createWorldImageryAsync"))
        assertTrue(html.contains("globe.baseColor"))
        assertTrue(html.contains("renderError"))

        // 8. Continents never produce giant rectangular bbox trapezoids
        val eur = GeoCatalog.REGIONS.first { it.code == "EUR" }
        val lat = GeoCatalog.REGIONS.first { it.code == "LAT" }
        assertTrue(GodsEyeState(active = true, region = eur).highlightPolygon.isEmpty())
        assertTrue(GodsEyeState(active = true, region = lat).highlightPolygon.isEmpty())

        // 9. Cinematic glow, pulsing marker callout card, space fly-in, and speaking orbit hooks exist
        assertTrue(html.contains("flyFromSpaceToCountry"))
        assertTrue(html.contains("setCallout"))
        assertTrue(html.contains("setSpeaking"))
        assertTrue(html.contains("radarPulse"))
        assertTrue(html.contains("calloutCard"))
        assertTrue(html.contains("#ffb84d"))

        // 10. All 4 real live scenes (oriented aircraft, cockpit, SGP4 orbit track, 3D ISS assembly) exist
        assertTrue(html.contains("setCameraMode"))
        assertTrue(html.contains("PLANE_ICON_CYAN"))
        assertTrue(html.contains("renderOrbitTrack"))
        assertTrue(html.contains("renderProceduralSatellite3D"))
        assertTrue(html.contains("COCKPIT"))
        assertTrue(html.contains("FOLLOW_SATELLITE"))
    }

    @Test
    fun deterministicRouter_routesCockpitAndIssTrackingToRealHandlers() {
        val cockpit = com.example.brain.DeterministicRouter.tryMatch("Llévame a la cabina del vuelo AAL123")
        assertTrue(cockpit is com.example.brain.DeterministicMatch.GodsEyeCockpitRequest)
        assertEquals("AAL123", (cockpit as com.example.brain.DeterministicMatch.GodsEyeCockpitRequest).callsignQuery)

        val iss = com.example.brain.DeterministicRouter.tryMatch("Sigue la Estación Espacial Internacional")
        assertTrue(iss is com.example.brain.DeterministicMatch.GodsEyeFollowSatelliteRequest)
    }

    @Test
    fun sgp4_computesRealGroundTrackAndBearing() {
        // Real Vanguard 1 GP elements (NORAD 00005)
        val gp = com.example.godseye.GpElements(
            epochIso = "2000-06-28T16:12:41.529504",
            meanMotionRevPerDay = 10.84843191,
            eccentricity = 0.1859667,
            inclinationDeg = 34.2682,
            raanDeg = 348.7242,
            argPericenterDeg = 331.7664,
            meanAnomalyDeg = 19.3264,
            bstar = -0.11606e-4
        )
        val tMs = 962208761_529L
        val track = com.example.godseye.Sgp4Propagator.computeGroundTrack(gp, tMs, halfSpanMinutes = 20, stepMinutes = 5)
        assertTrue("Expected real propagated ground-track samples", track.size >= 7)
        assertTrue(track.all { it.altitudeKm > 500.0 && it.latDeg in -90.0..90.0 && it.lonDeg in -180.0..180.0 })

        val brg = com.example.godseye.Sgp4Propagator.computeBearingDeg(0.0, 0.0, 0.0, 1.0)
        assertEquals(90.0, brg, 0.1)
    }

    @Test
    fun godsEyeState_lockedRegionPreventsJumpingToOtherMentionedCountries() {
        val dom = GeoCatalog.REGIONS.first { it.code == "DOM" }
        val usa = GeoCatalog.REGIONS.first { it.code == "USA" }
        val locked = GodsEyeState(
            active = true,
            region = dom,
            lockedRegionCode = dom.code,
            zoomLevel = GodsEyeZoomLevel.CONTEXT
        )
        assertTrue(locked.hasRegionLock)
        assertEquals("DOM", locked.resolveTargetRegion(usa).code)
        assertEquals(-44, locked.zoomLevel.pitchDeg)

        val plan = com.example.godseye.GodsEyeCameraPipeline.buildPlan(
            region = dom,
            text = "Noticias mundiales de satélites en órbita",
            previousRegionCode = dom.code,
            isCoverIntro = false,
            lockedRegion = true
        )
        assertTrue("Locked country must not jump to GLOBAL orbit on news keywords", plan.isEmpty())
    }
}
