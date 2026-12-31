package com.example.godseye

import androidx.compose.runtime.Immutable
import java.text.Normalizer
import java.util.Locale

@Immutable
enum class GodsEyeLayer(
    val label: String,
    val shortLabel: String,
    val sourceLabel: String
) {
    QUAKES("Sismos", "SIS", "USGS"),
    FLIGHTS("Vuelos", "VUE", "adsb.lol / OpenSky"),
    SATELLITES("Órbita", "SAT", "CelesTrak"),
    FIRES("Incendios", "INC", "NASA FIRMS"),
    HAZARDS("Amenazas", "AME", "NASA EONET"),
    LAUNCHES("Lanzamientos", "LAN", "Launch Library 2")
}

@Immutable
enum class GodsEyeShaderMode(val label: String) {
    NORMAL("Táctico"),
    FLIR("FLIR"),
    NVG("NVG"),
    CRT("CRT"),
    NOIR("Noir")
}

/**
 * Controlled camera altitude bands that keep satellite imagery crisp and centered
 * without ever diving into blurry/pixelated ground tiles.
 */
@Immutable
enum class GodsEyeZoomLevel(
    val label: String,
    val pitchDeg: Int,
    val altitudeFactor: Double
) {
    GLOBAL("Órbita", -84, 1.0),
    WIDE("Amplia", -68, 1.85),
    CONTEXT("Contexto", -58, 1.0),
    DETAIL("Detalle", -48, 0.58)
}

@Immutable
data class GeoRegion(
    val code: String,
    val name: String,
    val aliases: List<String>,
    val lat: Double,
    val lon: Double,
    val zoom: Float,
    /** [minLon, minLat, maxLon, maxLat] */
    val bbox: List<Double>,
    /** Simplified polygon ring in (lon, lat) degrees */
    val outline: List<Pair<Double, Double>>
)

@Immutable
data class GodsEyeEntity(
    val id: String,
    val layer: GodsEyeLayer,
    val label: String,
    val detail: String,
    val lat: Double,
    val lon: Double,
    val altitudeKm: Double = 0.0,
    val sourceName: String,
    val sourceUrl: String = "",
    val magnitudeOrSpeed: String = "",
    val timestampMs: Long = 0L
)

@Immutable
data class LayerStatus(
    val layer: GodsEyeLayer,
    val count: Int = 0,
    val ok: Boolean = true,
    val latencyMs: Long = 0L,
    val fromCache: Boolean = false,
    val note: String = ""
)

@Immutable
data class GodsEyeState(
    val active: Boolean = false,
    val region: GeoRegion = GeoCatalog.GLOBAL,
    val activeLayers: Set<GodsEyeLayer> = setOf(
        GodsEyeLayer.QUAKES,
        GodsEyeLayer.FLIGHTS,
        GodsEyeLayer.HAZARDS
    ),
    val shaderMode: GodsEyeShaderMode = GodsEyeShaderMode.NORMAL,
    val entities: List<GodsEyeEntity> = emptyList(),
    val layerStatuses: Map<GodsEyeLayer, LayerStatus> = emptyMap(),
    val selectedEntity: GodsEyeEntity? = null,
    val isLoading: Boolean = false,
    val isExpanded: Boolean = false,
    val use3DGlobe: Boolean = true,
    val lastUpdatedMs: Long = 0L,
    val statusBanner: String = "",
    val styleUrlName: String = "normal",
    val activeTargetLabel: String = "",
    val targetRevision: Int = 0,
    val zoomLevel: GodsEyeZoomLevel = GodsEyeZoomLevel.CONTEXT,
    val overrideAltitudeMeters: Long? = null,
    val showExternalHud: Boolean = false
) {
    val visibleEntities: List<GodsEyeEntity>
        get() = entities.filter { it.layer in activeLayers }

    /**
     * Target altitude in meters for the current region + zoom band.
     * Supports descending down to 500 m when explicitly requested on the CesiumJS 3D globe.
     */
    val safeAltitudeMeters: Long
        get() {
            overrideAltitudeMeters?.let {
                return it.coerceIn(MIN_SAFE_ALTITUDE_METERS, MAX_SAFE_ALTITUDE_METERS)
            }
            if (zoomLevel == GodsEyeZoomLevel.GLOBAL || region.code == "WORLD") {
                return if (zoomLevel == GodsEyeZoomLevel.DETAIL) 11_500_000L else 16_500_000L
            }
            val baseMeters = when {
                region.zoom >= 10.0f -> 18_000.0
                region.zoom >= 8.5f -> 85_000.0
                region.zoom >= 6.4f -> 980_000.0
                region.zoom >= 5.2f -> 1_650_000.0
                region.zoom >= 4.2f -> 2_600_000.0
                region.zoom >= 3.2f -> 4_400_000.0
                else -> 6_200_000.0
            }
            val scaled = (baseMeters * zoomLevel.altitudeFactor).toLong()
            return scaled.coerceIn(MIN_SAFE_ALTITUDE_METERS, MAX_SAFE_ALTITUDE_METERS)
        }

    /** Returns closed (lon, lat) polygon ring for highlighting the active news country. */
    val highlightPolygon: List<Pair<Double, Double>>
        get() {
            if (region.code == "WORLD") return emptyList()
            if (region.outline.size >= 3) return region.outline
            if (region.bbox.size == 4) {
                val (minLon, minLat, maxLon, maxLat) = region.bbox
                return listOf(
                    minLon to minLat,
                    maxLon to minLat,
                    maxLon to maxLat,
                    minLon to maxLat,
                    minLon to minLat
                )
            }
            return emptyList()
        }

    /**
     * Exact official God's Eye View share-link format verified from
     * bilawalsidhu/gods-eye-view (src/sharelink.js / src/share/viewCodec.js).
     * Uses hv=0 by default so external bottom toolbars do not clutter the view.
     */
    val officialHashFragment: String
        get() {
            val safeStyle = styleUrlName.takeIf {
                it in setOf("normal", "crt", "nvg", "flir", "anime", "noir")
            } ?: "normal"
            val hvFlag = if (showExternalHud) 1 else 0
            val hudMode = if (showExternalHud) "tactical" else "clean"
            return "#lat=${"%.4f".format(java.util.Locale.US, region.lat)}" +
                "&lon=${"%.4f".format(java.util.Locale.US, region.lon)}" +
                "&alt=$safeAltitudeMeters&heading=0&pitch=${zoomLevel.pitchDeg}" +
                "&style=$safeStyle&hud=$hudMode&hv=$hvFlag&map=esri-imagery"
        }

    val officialUrl: String
        get() = "https://app.godseyeview.ai/$officialHashFragment"

    companion object {
        const val MIN_SAFE_ALTITUDE_METERS = 500L
        const val MAX_SAFE_ALTITUDE_METERS = 18_000_000L
    }
}

object GeoCatalog {
    val GLOBAL = GeoRegion(
        code = "WORLD",
        name = "Panorama Global",
        aliases = listOf("mundo", "global", "planeta", "tierra", "world", "gods eye", "god's eye", "god eye"),
        lat = 20.0,
        lon = -15.0,
        zoom = 1.0f,
        bbox = listOf(-170.0, -55.0, 175.0, 72.0),
        outline = emptyList()
    )

    val REGIONS: List<GeoRegion> = listOf(
        GeoRegion(
            code = "USA",
            name = "Estados Unidos",
            aliases = listOf("estados unidos", "eeuu", "ee.uu", "usa", "us", "united states", "norteamerica", "norte america"),
            lat = 39.5,
            lon = -98.35,
            zoom = 3.2f,
            bbox = listOf(-125.0, 24.4, -66.9, 49.4),
            outline = listOf(
                -124.7 to 48.4, -117.0 to 49.0, -95.0 to 49.0, -83.0 to 45.8,
                -75.0 to 45.0, -67.0 to 47.0, -70.0 to 41.5, -75.5 to 36.0,
                -80.2 to 25.1, -82.7 to 27.5, -89.2 to 29.0, -97.1 to 26.0,
                -106.5 to 31.8, -117.1 to 32.5, -122.4 to 37.8, -124.5 to 43.0,
                -124.7 to 48.4
            )
        ),
        GeoRegion(
            code = "MEX",
            name = "México",
            aliases = listOf("mexico", "méxico", "cdmx", "ciudad de mexico"),
            lat = 23.6,
            lon = -102.5,
            zoom = 3.8f,
            bbox = listOf(-118.4, 14.5, -86.7, 32.7),
            outline = listOf(
                -117.1 to 32.5, -106.5 to 31.8, -97.1 to 26.0, -96.0 to 19.2,
                -90.5 to 21.0, -86.8 to 21.1, -88.5 to 18.0, -92.2 to 14.5,
                -105.0 to 19.5, -110.5 to 24.5, -114.8 to 31.5, -117.1 to 32.5
            )
        ),
        GeoRegion(
            code = "HTI",
            name = "Haití",
            aliases = listOf("haiti", "haití", "puerto principe", "port au prince"),
            lat = 18.97,
            lon = -72.28,
            zoom = 7.0f,
            bbox = listOf(-74.5, 18.0, -71.6, 20.1),
            outline = listOf(
                -74.4 to 18.4, -73.4 to 19.9, -71.7 to 19.9, -71.7 to 18.0,
                -72.6 to 18.2, -74.4 to 18.4
            )
        ),
        GeoRegion(
            code = "SDQ",
            name = "Santo Domingo",
            aliases = listOf("santo domingo", "distrito nacional", "zona colonial", "sdq"),
            lat = 18.4861,
            lon = -69.9312,
            zoom = 11.5f,
            bbox = listOf(-70.05, 18.40, -69.80, 18.56),
            outline = listOf(
                -70.03 to 18.43, -69.84 to 18.44, -69.82 to 18.53,
                -70.02 to 18.54, -70.03 to 18.43
            )
        ),
        GeoRegion(
            code = "DOM",
            name = "República Dominicana",
            aliases = listOf("republica dominicana", "república dominicana", "dominicana", "rd"),
            lat = 18.74,
            lon = -70.16,
            zoom = 6.8f,
            bbox = listOf(-72.0, 17.5, -68.3, 19.95),
            outline = listOf(
                -71.7 to 19.9, -68.3 to 18.7, -68.6 to 18.2, -71.7 to 17.6, -71.7 to 19.9
            )
        ),
        GeoRegion(
            code = "CUB",
            name = "Cuba",
            aliases = listOf("cuba", "la habana", "habana"),
            lat = 21.52,
            lon = -77.78,
            zoom = 5.4f,
            bbox = listOf(-85.0, 19.8, -74.1, 23.3),
            outline = listOf(
                -84.9 to 21.9, -82.3 to 23.1, -77.0 to 21.8, -74.2 to 20.2,
                -77.6 to 19.8, -81.8 to 22.0, -84.9 to 21.9
            )
        ),
        GeoRegion(
            code = "COL",
            name = "Colombia",
            aliases = listOf("colombia", "bogota", "bogotá", "medellin"),
            lat = 4.57,
            lon = -74.29,
            zoom = 4.6f,
            bbox = listOf(-79.0, -4.2, -66.8, 12.5),
            outline = listOf(
                -77.8 to 8.4, -71.1 to 12.4, -67.0 to 2.0, -69.9 to -4.2,
                -75.0 to -0.1, -79.0 to 1.4, -77.8 to 8.4
            )
        ),
        GeoRegion(
            code = "VEN",
            name = "Venezuela",
            aliases = listOf("venezuela", "caracas"),
            lat = 6.42,
            lon = -66.59,
            zoom = 4.7f,
            bbox = listOf(-73.4, 0.6, -59.8, 12.2),
            outline = listOf(
                -72.8 to 11.8, -62.0 to 10.6, -60.0 to 7.8, -61.5 to 4.5,
                -66.9 to 1.2, -73.0 to 7.0, -72.8 to 11.8
            )
        ),
        GeoRegion(
            code = "PER",
            name = "Perú",
            aliases = listOf("peru", "perú", "lima"),
            lat = -9.19,
            lon = -75.01,
            zoom = 4.3f,
            bbox = listOf(-81.4, -18.4, -68.6, 0.0),
            outline = listOf(
                -81.3 to -4.5, -75.0 to -0.1, -69.9 to -4.2, -68.7 to -14.0,
                -70.5 to -18.3, -76.5 to -14.0, -81.3 to -4.5
            )
        ),
        GeoRegion(
            code = "CHL",
            name = "Chile",
            aliases = listOf("chile", "santiago"),
            lat = -35.67,
            lon = -71.54,
            zoom = 3.6f,
            bbox = listOf(-75.7, -55.9, -66.4, -17.5),
            outline = listOf(
                -70.4 to -18.3, -67.0 to -23.0, -70.0 to -33.5, -72.0 to -45.0,
                -68.0 to -55.0, -74.5 to -52.0, -73.0 to -36.0, -70.4 to -18.3
            )
        ),
        GeoRegion(
            code = "ARG",
            name = "Argentina",
            aliases = listOf("argentina", "buenos aires"),
            lat = -38.42,
            lon = -63.62,
            zoom = 3.4f,
            bbox = listOf(-73.6, -55.1, -53.6, -21.8),
            outline = listOf(
                -66.5 to -22.0, -54.0 to -26.0, -57.5 to -35.0, -64.0 to -42.0,
                -67.5 to -55.0, -72.0 to -50.0, -70.0 to -33.5, -66.5 to -22.0
            )
        ),
        GeoRegion(
            code = "BRA",
            name = "Brasil",
            aliases = listOf("brasil", "brazil", "rio", "sao paulo", "brasilia"),
            lat = -14.23,
            lon = -51.92,
            zoom = 3.1f,
            bbox = listOf(-73.9, -33.7, -34.8, 5.2),
            outline = listOf(
                -60.0 to 5.0, -50.0 to 1.5, -35.0 to -6.0, -38.5 to -13.0,
                -41.0 to -22.9, -53.5 to -33.5, -58.0 to -25.0, -69.9 to -10.5,
                -73.0 to -4.0, -60.0 to 5.0
            )
        ),
        GeoRegion(
            code = "CAN",
            name = "Canadá",
            aliases = listOf("canada", "canadá", "toronto", "ottawa"),
            lat = 56.13,
            lon = -106.35,
            zoom = 2.6f,
            bbox = listOf(-141.0, 41.7, -52.6, 75.0),
            outline = listOf(
                -141.0 to 69.5, -95.0 to 70.0, -64.0 to 60.0, -53.0 to 47.0,
                -67.0 to 45.0, -83.0 to 42.5, -95.0 to 49.0, -124.7 to 49.0,
                -141.0 to 60.0, -141.0 to 69.5
            )
        ),
        GeoRegion(
            code = "ESP",
            name = "España",
            aliases = listOf("espana", "españa", "spain", "madrid", "barcelona"),
            lat = 40.46,
            lon = -3.75,
            zoom = 5.0f,
            bbox = listOf(-9.3, 35.9, 4.3, 43.8),
            outline = listOf(
                -9.2 to 43.0, -1.8 to 43.4, 3.2 to 42.4, -0.4 to 38.0,
                -5.6 to 36.0, -7.4 to 37.2, -9.2 to 43.0
            )
        ),
        GeoRegion(
            code = "FRA",
            name = "Francia",
            aliases = listOf("francia", "france", "paris", "parís"),
            lat = 46.23,
            lon = 2.21,
            zoom = 4.9f,
            bbox = listOf(-5.1, 41.3, 9.6, 51.1),
            outline = listOf(
                -4.5 to 48.5, 2.5 to 51.0, 8.2 to 49.0, 7.2 to 43.8,
                3.0 to 42.5, -1.8 to 43.4, -4.5 to 48.5
            )
        ),
        GeoRegion(
            code = "GBR",
            name = "Reino Unido",
            aliases = listOf("reino unido", "uk", "inglaterra", "londres", "united kingdom"),
            lat = 54.0,
            lon = -2.5,
            zoom = 5.1f,
            bbox = listOf(-8.6, 49.9, 1.8, 59.0),
            outline = listOf(
                -5.8 to 58.6, -1.8 to 57.5, 1.7 to 52.5, -0.2 to 50.8,
                -5.5 to 50.1, -4.8 to 54.0, -5.8 to 58.6
            )
        ),
        GeoRegion(
            code = "DEU",
            name = "Alemania",
            aliases = listOf("alemania", "germany", "berlin", "berlín"),
            lat = 51.16,
            lon = 10.45,
            zoom = 5.0f,
            bbox = listOf(5.8, 47.2, 15.1, 55.1),
            outline = listOf(
                8.5 to 54.8, 14.2 to 53.9, 15.0 to 51.0, 12.9 to 47.5,
                7.6 to 47.6, 6.0 to 50.8, 8.5 to 54.8
            )
        ),
        GeoRegion(
            code = "UKR",
            name = "Ucrania",
            aliases = listOf("ucrania", "ukraine", "kiev", "kyiv"),
            lat = 48.38,
            lon = 31.17,
            zoom = 4.6f,
            bbox = listOf(22.1, 44.3, 40.2, 52.4),
            outline = listOf(
                23.5 to 51.6, 33.5 to 52.2, 40.1 to 49.5, 36.5 to 45.0,
                29.5 to 45.3, 22.2 to 48.2, 23.5 to 51.6
            )
        ),
        GeoRegion(
            code = "RUS",
            name = "Rusia",
            aliases = listOf("rusia", "russia", "moscu", "moscú"),
            lat = 61.52,
            lon = 90.0,
            zoom = 2.0f,
            bbox = listOf(27.0, 41.2, 175.0, 76.0),
            outline = listOf(
                30.0 to 69.0, 70.0 to 73.0, 140.0 to 72.0, 172.0 to 66.0,
                140.0 to 46.0, 95.0 to 50.0, 45.0 to 44.0, 30.0 to 60.0, 30.0 to 69.0
            )
        ),
        GeoRegion(
            code = "CHN",
            name = "China",
            aliases = listOf("china", "beijing", "pekin", "pekín", "shanghai"),
            lat = 35.86,
            lon = 104.19,
            zoom = 3.2f,
            bbox = listOf(73.5, 18.2, 134.8, 53.6),
            outline = listOf(
                87.0 to 49.0, 121.0 to 53.2, 134.5 to 48.0, 121.5 to 31.2,
                114.0 to 22.3, 100.0 to 21.5, 79.0 to 34.0, 73.6 to 39.5, 87.0 to 49.0
            )
        ),
        GeoRegion(
            code = "JPN",
            name = "Japón",
            aliases = listOf("japon", "japón", "japan", "tokio", "tokyo"),
            lat = 36.20,
            lon = 138.25,
            zoom = 4.6f,
            bbox = listOf(129.0, 30.5, 146.0, 45.6),
            outline = listOf(
                141.5 to 45.4, 145.5 to 43.3, 141.0 to 38.0, 139.8 to 35.5,
                130.0 to 31.2, 130.5 to 33.8, 139.8 to 40.5, 141.5 to 45.4
            )
        ),
        GeoRegion(
            code = "IND",
            name = "India",
            aliases = listOf("india", "nueva delhi", "delhi", "mumbai"),
            lat = 20.59,
            lon = 78.96,
            zoom = 3.8f,
            bbox = listOf(68.1, 6.7, 97.4, 35.5),
            outline = listOf(
                74.5 to 34.5, 89.0 to 27.5, 97.0 to 28.0, 88.0 to 21.5,
                77.5 to 8.1, 72.5 to 21.5, 68.5 to 23.8, 74.5 to 34.5
            )
        ),
        GeoRegion(
            code = "ISR",
            name = "Oriente Medio",
            aliases = listOf("oriente medio", "medio oriente", "israel", "gaza", "iran", "irán", "palestina", "middle east", "jerusalen", "jerusalén", "tel aviv", "libano", "líbano", "siria"),
            lat = 31.5,
            lon = 36.0,
            zoom = 5.0f,
            bbox = listOf(29.0, 24.0, 62.0, 38.5),
            outline = listOf(
                34.2 to 31.2, 35.6 to 33.3, 35.9 to 32.7, 35.3 to 29.5, 34.2 to 31.2
            )
        ),
        GeoRegion("PRI", "Puerto Rico", listOf("puerto rico", "san juan"), 18.22, -66.59, 7.2f, listOf(-67.3, 17.9, -65.2, 18.6), emptyList()),
        GeoRegion("PAN", "Panamá", listOf("panama", "panamá", "canal de panama"), 8.54, -80.78, 6.2f, listOf(-83.0, 7.2, -77.1, 9.7), emptyList()),
        GeoRegion("CRI", "Costa Rica", listOf("costa rica", "san jose"), 9.75, -83.75, 6.4f, listOf(-86.0, 8.0, -82.5, 11.2), emptyList()),
        GeoRegion("SLV", "El Salvador", listOf("el salvador", "san salvador"), 13.79, -88.90, 6.8f, listOf(-90.2, 13.1, -87.7, 14.5), emptyList()),
        GeoRegion("GTM", "Guatemala", listOf("guatemala"), 15.78, -90.23, 6.0f, listOf(-92.3, 13.7, -88.2, 17.8), emptyList()),
        GeoRegion("HND", "Honduras", listOf("honduras", "tegucigalpa"), 15.20, -86.24, 6.0f, listOf(-89.4, 12.9, -83.1, 16.5), emptyList()),
        GeoRegion("NIC", "Nicaragua", listOf("nicaragua", "managua"), 12.87, -85.21, 6.0f, listOf(-87.7, 10.7, -82.7, 15.0), emptyList()),
        GeoRegion("ECU", "Ecuador", listOf("ecuador", "quito", "guayaquil"), -1.83, -78.18, 5.6f, listOf(-81.1, -5.0, -75.2, 1.5), emptyList()),
        GeoRegion("BOL", "Bolivia", listOf("bolivia", "la paz", "santa cruz"), -16.29, -63.59, 4.8f, listOf(-69.7, -22.9, -57.5, -9.7), emptyList()),
        GeoRegion("URY", "Uruguay", listOf("uruguay", "montevideo"), -32.52, -55.77, 5.8f, listOf(-58.5, -35.0, -53.1, -30.1), emptyList()),
        GeoRegion("PRY", "Paraguay", listOf("paraguay", "asuncion", "asunción"), -23.44, -58.44, 5.2f, listOf(-62.7, -27.6, -54.2, -19.3), emptyList()),
        GeoRegion("ITA", "Italia", listOf("italia", "italy", "roma", "rome", "milan", "milán", "napoles", "nápoles"), 41.87, 12.57, 4.8f, listOf(6.6, 36.6, 18.5, 47.1), emptyList()),
        GeoRegion("PRT", "Portugal", listOf("portugal", "lisboa", "oporto"), 39.40, -8.22, 5.4f, listOf(-9.6, 36.9, -6.2, 42.2), emptyList()),
        GeoRegion("NLD", "Países Bajos", listOf("paises bajos", "holanda", "netherlands", "amsterdam", "ámsterdam"), 52.13, 5.29, 6.0f, listOf(3.3, 50.7, 7.3, 53.6), emptyList()),
        GeoRegion("BEL", "Bélgica", listOf("belgica", "bélgica", "belgium", "bruselas", "brussels"), 50.50, 4.47, 6.2f, listOf(2.5, 49.5, 6.4, 51.5), emptyList()),
        GeoRegion("CHE", "Suiza", listOf("suiza", "switzerland", "ginebra", "zurich", "zúrich"), 46.82, 8.23, 6.0f, listOf(5.9, 45.8, 10.5, 47.8), emptyList()),
        GeoRegion("POL", "Polonia", listOf("polonia", "poland", "varsovia", "warsaw"), 51.92, 19.15, 5.0f, listOf(14.1, 49.0, 24.2, 54.9), emptyList()),
        GeoRegion("GRC", "Grecia", listOf("grecia", "greece", "atenas", "athens"), 39.07, 21.82, 5.2f, listOf(19.3, 34.8, 28.3, 41.8), emptyList()),
        GeoRegion("TUR", "Turquía", listOf("turquia", "turquía", "turkey", "estambul", "istanbul", "ankara"), 38.96, 35.24, 4.6f, listOf(25.6, 35.8, 44.8, 42.1), emptyList()),
        GeoRegion("EGY", "Egipto", listOf("egipto", "egypt", "el cairo", "cairo", "suez"), 26.82, 30.80, 4.8f, listOf(24.7, 22.0, 36.9, 31.7), emptyList()),
        GeoRegion("MAR", "Marruecos", listOf("marruecos", "morocco", "rabat", "casablanca"), 31.79, -7.09, 5.0f, listOf(-13.2, 27.6, -1.0, 35.9), emptyList()),
        GeoRegion("NGA", "Nigeria", listOf("nigeria", "lagos", "abuja"), 9.08, 8.68, 4.8f, listOf(2.6, 4.2, 14.7, 13.9), emptyList()),
        GeoRegion("ZAF", "Sudáfrica", listOf("sudafrica", "sudáfrica", "south africa", "johannesburgo", "ciudad del cabo"), -30.56, 22.94, 4.4f, listOf(16.4, -34.9, 32.9, -22.1), emptyList()),
        GeoRegion("SAU", "Arabia Saudita", listOf("arabia saudita", "saudi arabia", "riad", "riyadh", "yeda"), 23.89, 45.08, 4.2f, listOf(34.5, 16.3, 55.7, 32.2), emptyList()),
        GeoRegion("ARE", "Emiratos Árabes", listOf("emiratos arabes", "emiratos", "dubai", "dubái", "abu dabi", "uae"), 23.42, 53.85, 5.8f, listOf(51.5, 22.6, 56.4, 26.1), emptyList()),
        GeoRegion("PAK", "Pakistán", listOf("pakistan", "pakistán", "islamabad", "karachi"), 30.38, 69.35, 4.6f, listOf(60.8, 23.6, 77.8, 37.1), emptyList()),
        GeoRegion("KOR", "Corea del Sur", listOf("corea del sur", "south korea", "seul", "seúl", "seoul"), 35.91, 127.77, 5.8f, listOf(125.8, 33.1, 130.9, 38.6), emptyList()),
        GeoRegion("PRK", "Corea del Norte", listOf("corea del norte", "north korea", "pyongyang"), 40.34, 127.51, 5.8f, listOf(124.2, 37.6, 130.7, 43.0), emptyList()),
        GeoRegion("TWN", "Taiwán", listOf("taiwan", "taiwán", "taipei", "taipéi"), 23.70, 120.96, 6.4f, listOf(119.3, 21.8, 122.1, 25.4), emptyList()),
        GeoRegion("PHL", "Filipinas", listOf("filipinas", "philippines", "manila"), 12.88, 121.77, 4.8f, listOf(116.9, 4.6, 126.6, 21.1), emptyList()),
        GeoRegion("IDN", "Indonesia", listOf("indonesia", "yakarta", "jakarta", "bali"), -0.79, 113.92, 3.6f, listOf(95.0, -11.0, 141.0, 6.1), emptyList()),
        GeoRegion("AUS", "Australia", listOf("australia", "sidney", "sídney", "sydney", "melbourne", "canberra"), -25.27, 133.78, 3.0f, listOf(113.0, -43.7, 153.7, -10.6), emptyList()),
        GeoRegion("NZL", "Nueva Zelanda", listOf("nueva zelanda", "new zealand", "auckland", "wellington"), -40.90, 174.89, 4.8f, listOf(166.4, -47.3, 178.6, -34.4), emptyList()),
        GeoRegion("EUR", "Europa", listOf("europa", "europe", "union europea", "ue"), 50.11, 10.52, 3.0f, listOf(-10.0, 35.0, 32.0, 65.0), emptyList()),
        GeoRegion("LAT", "Latinoamérica", listOf("latinoamerica", "america latina", "sudamerica", "centroamerica", "caribe"), -8.0, -64.0, 2.4f, listOf(-118.0, -56.0, -34.0, 32.0), emptyList())
    )

    private val GEO_TRIGGER_TERMS = listOf(
        "sismo", "sismos", "terremoto", "terremotos", "earthquake",
        "vuelo", "vuelos", "avion", "aviones", "tráfico aéreo", "trafico aereo", "radar",
        "satelite", "satélite", "satelites", "satélites", "iss", "orbita", "órbita",
        "lanzamiento", "cohete", "spacex",
        "huracan", "huracán", "tormenta", "incendio", "volcan", "volcán", "desastre", "alerta",
        "mapa", "globo", "geopolit", "frontera", "region", "región", "pais", "país",
        "coordenada", "ciudad", "capital", "continente", "territorio", "donde queda", "dónde está",
        "god's eye", "gods eye", "god eye", "godseye", "vista de dios", "ojo de dios"
    )

    private val NEWS_OR_REPORT_TERMS = listOf(
        "informe", "reporte", "briefing", "brief", "noticia", "noticias",
        "resumen", "panorama", "actualidad", "titulares", "ultima hora", "última hora",
        "ultimas noticias", "últimas noticias", "que paso en", "qué pasó en",
        "que esta pasando", "qué está pasando", "deep research", "boletin", "boletín"
    )

    private val PERSONAL_SCOPE_TERMS = listOf(
        "mis notas", "mi nota", "mis tareas", "mi tarea", "mis correos", "mi correo",
        "mi email", "mis emails", "mi whatsapp", "mis mensajes", "mi mensaje", "mis sms",
        "mi cuenta", "mi banco", "mi saldo", "mi tarjeta", "mi galeria", "mis fotos",
        "mis archivos", "mi almacenamiento", "mi bateria", "mi telefono", "mi dispositivo",
        "mi calendario", "mis alarmas", "mi memoria", "mis recordatorios", "mi entorno",
        "del sistema", "del dispositivo", "de la app"
    )

    fun normalize(input: String): String {
        val decomposed = Normalizer.normalize(input.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return decomposed.replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "").trim()
    }

    fun findRegionInText(raw: String): GeoRegion? = findAllRegionsInText(raw).firstOrNull()

    /**
     * Returns all distinct catalog regions mentioned in [raw], ordered by their
     * first appearance so narration can smoothly re-target God's Eye across
     * multiple countries or cities inside the same report.
     */
    fun findAllRegionsInText(raw: String): List<GeoRegion> {
        val norm = normalize(raw)
        if (norm.isBlank()) return emptyList()

        val sorted = REGIONS.flatMap { region ->
            region.aliases.map { alias -> normalize(alias) to region }
        }.sortedByDescending { it.first.length }

        val matches = mutableListOf<Pair<Int, GeoRegion>>()
        val claimedRanges = mutableListOf<IntRange>()

        for ((alias, region) in sorted) {
            if (alias.isBlank()) continue
            val regex = Regex("\\b${Regex.escape(alias)}\\b")
            regex.findAll(norm).forEach { m ->
                val range = m.range
                val overlaps = claimedRanges.any { existing ->
                    range.first <= existing.last && range.last >= existing.first
                }
                if (!overlaps) {
                    claimedRanges += range
                    matches += range.first to region
                }
            }
        }

        return matches
            .sortedBy { it.first }
            .map { it.second }
            .distinctBy { it.code }
    }

    fun inferLayersFromText(raw: String): Set<GodsEyeLayer> {
        val norm = normalize(raw)
        val layers = mutableSetOf<GodsEyeLayer>()
        if (norm.contains("sismo") || norm.contains("terremoto") || norm.contains("quake")) {
            layers += GodsEyeLayer.QUAKES
        }
        if (norm.contains("vuelo") || norm.contains("avion") || norm.contains("aereo") || norm.contains("radar")) {
            layers += GodsEyeLayer.FLIGHTS
        }
        if (norm.contains("satelit") || norm.contains("iss") || norm.contains("orbita")) {
            layers += GodsEyeLayer.SATELLITES
        }
        if (norm.contains("incendio") || norm.contains("fuego") || norm.contains("firms") ||
            norm.contains("anomalia termica") || norm.contains("foco de calor") || norm.contains("wildfire")
        ) {
            layers += GodsEyeLayer.FIRES
        }
        if (norm.contains("huracan") || norm.contains("incendio") || norm.contains("volcan") ||
            norm.contains("tormenta") || norm.contains("amenaza") || norm.contains("desastre")
        ) {
            layers += GodsEyeLayer.HAZARDS
        }
        if (norm.contains("lanzamiento") || norm.contains("cohete") || norm.contains("spacex")) {
            layers += GodsEyeLayer.LAUNCHES
        }
        if (layers.isEmpty()) {
            return setOf(
                GodsEyeLayer.QUAKES,
                GodsEyeLayer.FLIGHTS,
                GodsEyeLayer.HAZARDS,
                GodsEyeLayer.SATELLITES
            )
        }
        return layers
    }

    fun isExplicitGodsEyeRequest(raw: String): Boolean {
        val norm = normalize(raw)
        return norm.contains("god's eye") ||
            norm.contains("gods eye") ||
            norm.contains("god eye") ||
            norm.contains("god eyes") ||
            norm.contains("god's eyes") ||
            norm.contains("godseye") ||
            norm.contains("ojo de dios") ||
            norm.contains("vista de dios") ||
            norm.contains("protocolo de informe")
    }

    fun inferStyleUrlName(raw: String): String {
        val norm = normalize(raw)
        return when {
            norm.contains("flir") || norm.contains("termic") -> "flir"
            norm.contains("nvg") || norm.contains("nocturn") || norm.contains("vision nocturna") -> "nvg"
            norm.contains("crt") || norm.contains("retro") -> "crt"
            norm.contains("noir") -> "noir"
            norm.contains("anime") -> "anime"
            else -> "normal"
        }
    }

    /**
     * Infers desired safe camera zoom band from narration or explicit user command.
     * Returns null when the text contains no zoom intent.
     */
    fun inferZoomLevelFromText(raw: String): GodsEyeZoomLevel? {
        val norm = normalize(raw)
        if (norm.isBlank()) return null
        return when {
            norm.contains("vista global") || norm.contains("desde el espacio") ||
                norm.contains("planeta entero") || norm.contains("todo el mundo") ||
                norm.contains("todo el planeta") || norm.contains("aleja al maximo") ||
                norm.contains("orbita completa") || norm.contains("panoramica global") -> GodsEyeZoomLevel.GLOBAL
            norm.contains("aleja") || norm.contains("alejate") || norm.contains("aléjate") ||
                norm.contains("mas lejos") || norm.contains("vista amplia") ||
                norm.contains("panorama regional") || norm.contains("toda la region") ||
                norm.contains("zoom out") -> GodsEyeZoomLevel.WIDE
            norm.contains("acerca") || norm.contains("acercate") || norm.contains("acércate") ||
                norm.contains("mas cerca") || norm.contains("hacer zoom") ||
                norm.contains("haz zoom") || norm.contains("en detalle") ||
                norm.contains("de cerca") || norm.contains("zoom in") ||
                norm.contains("enfoca de cerca") -> GodsEyeZoomLevel.DETAIL
            norm.contains("vista normal") || norm.contains("zoom normal") ||
                norm.contains("contexto") -> GodsEyeZoomLevel.CONTEXT
            else -> null
        }
    }

    fun isPersonalOrDeviceScopeQuery(raw: String): Boolean {
        val norm = normalize(raw)
        return PERSONAL_SCOPE_TERMS.any { norm.contains(normalize(it)) }
    }

    fun isNewsOrReportQuery(raw: String): Boolean {
        val norm = normalize(raw)
        if (isPersonalOrDeviceScopeQuery(norm)) return false
        return NEWS_OR_REPORT_TERMS.any { norm.contains(normalize(it)) }
    }

    fun isGeographicQuery(raw: String): Boolean {
        if (isExplicitGodsEyeRequest(raw)) return true
        if (isPersonalOrDeviceScopeQuery(raw)) return false
        if (findRegionInText(raw) != null) return true
        val norm = normalize(raw)
        return GEO_TRIGGER_TERMS.any { norm.contains(normalize(it)) }
    }
}
