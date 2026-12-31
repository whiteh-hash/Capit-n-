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
        assertTrue(html.contains("GeoJsonDataSource"))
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
    }
}
