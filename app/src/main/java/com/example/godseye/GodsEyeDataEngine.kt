package com.example.godseye

import com.example.brain.EventSeverity
import com.example.brain.EventSubsystem
import com.example.brain.OpenJarvisEventBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Real keyless telemetry fetcher for C.A.P.I.T.A.I.N.'s Spatial / God's Eye layer.
 * Sources (all public, zero API keys required):
 * - USGS Earthquake Hazards GeoJSON feed
 * - adsb.lol (with OpenSky Network fallback) for live ADS-B traffic
 * - CelesTrak orbital stations JSON (GP/TLE catalog)
 * - NASA FIRMS MODIS C6.1 24h active fire CSV (stream-parsed with bounded cap)
 * - NASA EONET v3 open natural hazards
 * - Launch Library 2 upcoming orbital launches
 *
 * Uses both in-memory TTL caching and optional disk caching for battery efficiency.
 * Strictly honest: never synthesizes fake coordinates or events when a feed is offline.
 */
class GodsEyeDataEngine(cacheDir: File? = null) {
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private val diskCache = SpatialDiskCache(cacheDir)

    private data class CachedFeed(
        val fetchedAtMs: Long,
        val entities: List<GodsEyeEntity>,
        val status: LayerStatus
    )

    private val cache = ConcurrentHashMap<String, CachedFeed>()

    data class FetchBundle(
        val entities: List<GodsEyeEntity>,
        val statuses: Map<GodsEyeLayer, LayerStatus>
    )

    suspend fun fetchLayers(
        region: GeoRegion,
        layers: Set<GodsEyeLayer>,
        forceRefresh: Boolean = false,
        onLayerReady: ((LayerStatus, List<GodsEyeEntity>) -> Unit)? = null
    ): FetchBundle = coroutineScope {
        val jobs = layers.map { layer ->
            async(Dispatchers.IO) {
                fetchSingleLayer(layer, region, forceRefresh).also { feed ->
                    onLayerReady?.invoke(feed.status, feed.entities)
                }
            }
        }
        val results = jobs.awaitAll()
        val allEntities = results.flatMap { it.entities }
        val statusMap = results.associate { it.status.layer to it.status }
        val okCount = statusMap.values.count { it.ok }
        OpenJarvisEventBus.emit(
            subsystem = EventSubsystem.GODSEYE,
            title = "Capas actualizadas (${region.code})",
            detail = "${allEntities.size} entidades · $okCount/${statusMap.size} feeds activos",
            severity = if (okCount > 0) EventSeverity.NOMINAL else EventSeverity.WARNING
        )
        FetchBundle(entities = allEntities, statuses = statusMap)
    }

    /** Direct ToolBus helper: live ADS-B flights near arbitrary coordinates. */
    suspend fun fetchNearbyFlights(
        lat: Double,
        lon: Double,
        radiusKm: Double = 250.0,
        forceRefresh: Boolean = false
    ): Pair<List<GodsEyeEntity>, LayerStatus> = withContext(Dispatchers.IO) {
        val safeRadius = radiusKm.coerceIn(20.0, 500.0)
        val deltaDeg = (safeRadius / 111.0).coerceIn(0.2, 6.0)
        val region = GeoRegion(
            code = "PT_${"%.1f".format(java.util.Locale.US, lat)}_${"%.1f".format(java.util.Locale.US, lon)}",
            name = "Radio ${safeRadius.toInt()} km",
            aliases = emptyList(),
            lat = lat.coerceIn(-89.0, 89.0),
            lon = lon.coerceIn(-180.0, 180.0),
            zoom = 5.2f,
            bbox = listOf(
                (lon - deltaDeg).coerceAtLeast(-180.0),
                (lat - deltaDeg).coerceAtLeast(-89.0),
                (lon + deltaDeg).coerceAtMost(180.0),
                (lat + deltaDeg).coerceAtMost(89.0)
            ),
            outline = emptyList()
        )
        val res = fetchSingleLayer(GodsEyeLayer.FLIGHTS, region, forceRefresh)
        res.entities to res.status
    }

    /** Direct ToolBus helper: real CelesTrak orbital stations / satellites GP catalog. */
    suspend fun fetchSatellitesTle(
        limit: Int = 20,
        forceRefresh: Boolean = false
    ): Pair<List<GodsEyeEntity>, LayerStatus> = withContext(Dispatchers.IO) {
        val res = fetchSingleLayer(GodsEyeLayer.SATELLITES, GeoCatalog.GLOBAL, forceRefresh)
        res.entities.take(limit.coerceIn(1, 30)) to res.status
    }

    /** Direct ToolBus helper: real USGS earthquakes filtered around (lat, lon). */
    suspend fun fetchEarthquakes(
        lat: Double? = null,
        lon: Double? = null,
        radiusKm: Double = 2000.0,
        minMag: Double = 2.0,
        forceRefresh: Boolean = false
    ): Pair<List<GodsEyeEntity>, LayerStatus> = withContext(Dispatchers.IO) {
        val res = fetchSingleLayer(GodsEyeLayer.QUAKES, GeoCatalog.GLOBAL, forceRefresh)
        val filtered = res.entities.filter { entity ->
            val mag = entity.label.removePrefix("M").toDoubleOrNull() ?: 0.0
            val magOk = mag >= minMag
            val distOk = if (lat != null && lon != null) {
                haversineKm(lat, lon, entity.lat, entity.lon) <= radiusKm.coerceIn(50.0, 20_000.0)
            } else true
            magOk && distOk
        }.take(45)
        filtered to res.status.copy(count = filtered.size)
    }

    /** Direct ToolBus helper: real NASA FIRMS MODIS C6.1 24h active fires (keyless CSV). */
    suspend fun fetchActiveFires(
        lat: Double? = null,
        lon: Double? = null,
        radiusKm: Double = 1200.0,
        forceRefresh: Boolean = false
    ): Pair<List<GodsEyeEntity>, LayerStatus> = withContext(Dispatchers.IO) {
        val region = if (lat != null && lon != null) {
            val delta = (radiusKm.coerceIn(50.0, 5000.0) / 111.0)
            GeoRegion(
                code = "FIRE_${"%.1f".format(java.util.Locale.US, lat)}_${"%.1f".format(java.util.Locale.US, lon)}",
                name = "Incendios cerca",
                aliases = emptyList(),
                lat = lat,
                lon = lon,
                zoom = 5.0f,
                bbox = listOf(lon - delta, lat - delta, lon + delta, lat + delta),
                outline = emptyList()
            )
        } else GeoCatalog.GLOBAL
        val res = fetchSingleLayer(GodsEyeLayer.FIRES, region, forceRefresh)
        res.entities to res.status
    }

    /** Returns live JSON metadata describing all spatial layers & cache status. */
    fun describeLayersJson(): String = buildJsonObject {
        put("schema", "spatial://layers")
        put("generated_at_ms", System.currentTimeMillis())
        put(
            "layers",
            buildJsonArray {
                for (layer in GodsEyeLayer.entries) {
                    val ttlMs = ttlFor(layer)
                    val entries = cache.entries.filter { it.key.startsWith("${layer.name}:") }
                    val newest = entries.maxByOrNull { it.value.fetchedAtMs }?.value
                    add(
                        buildJsonObject {
                            put("id", layer.name.lowercase())
                            put("label", layer.label)
                            put("source", layer.sourceLabel)
                            put("ttl_seconds", ttlMs / 1000L)
                            put("cached_count", newest?.entities?.size ?: 0)
                            put("last_ok", newest?.status?.ok ?: false)
                            put("last_updated_ms", newest?.fetchedAtMs ?: 0L)
                            put("note", newest?.status?.note ?: "Sin consultar aún")
                        }
                    )
                }
            }
        )
    }.toString()

    private fun ttlFor(layer: GodsEyeLayer): Long = when (layer) {
        GodsEyeLayer.FLIGHTS -> 90_000L
        GodsEyeLayer.QUAKES -> 3 * 60_000L
        GodsEyeLayer.FIRES, GodsEyeLayer.HAZARDS, GodsEyeLayer.SATELLITES, GodsEyeLayer.LAUNCHES -> 10 * 60_000L
    }

    private fun fetchSingleLayer(
        layer: GodsEyeLayer,
        region: GeoRegion,
        forceRefresh: Boolean
    ): CachedFeed {
        val isRegionScoped = layer == GodsEyeLayer.FLIGHTS || layer == GodsEyeLayer.FIRES
        val cacheKey = "${layer.name}:${if (isRegionScoped) region.code else "GLOBAL"}"
        val ttl = ttlFor(layer)
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val memCached = cache[cacheKey]
            if (memCached != null && now - memCached.fetchedAtMs < ttl) {
                return memCached.copy(status = memCached.status.copy(fromCache = true))
            }
            diskCache.readIfFresh(cacheKey, ttl, now)?.let { jsonStr ->
                val restored = runCatching { decodeCachedFeed(jsonStr, layer, now) }.getOrNull()
                if (restored != null) {
                    cache[cacheKey] = restored
                    return restored.copy(status = restored.status.copy(fromCache = true))
                }
            }
        }

        val start = System.currentTimeMillis()
        val result = runCatching {
            when (layer) {
                GodsEyeLayer.QUAKES -> fetchUsgsQuakes(region)
                GodsEyeLayer.FLIGHTS -> fetchFlights(region)
                GodsEyeLayer.SATELLITES -> fetchCelestrakStations()
                GodsEyeLayer.FIRES -> fetchNasaFirmsFires(region)
                GodsEyeLayer.HAZARDS -> fetchNasaEonetHazards(region)
                GodsEyeLayer.LAUNCHES -> fetchUpcomingLaunches()
            }
        }
        val elapsed = System.currentTimeMillis() - start

        val feed = result.getOrElse { error ->
            val note = error.message?.take(80) ?: "Sin respuesta del proveedor"
            OpenJarvisEventBus.emit(
                subsystem = EventSubsystem.GODSEYE,
                title = "Feed ${layer.label} sin datos",
                detail = note,
                latencyMs = elapsed,
                severity = EventSeverity.WARNING
            )
            return CachedFeed(
                fetchedAtMs = now,
                entities = emptyList(),
                status = LayerStatus(
                    layer = layer,
                    count = 0,
                    ok = false,
                    latencyMs = elapsed,
                    note = note
                )
            )
        }

        val cached = CachedFeed(
            fetchedAtMs = now,
            entities = feed.first,
            status = LayerStatus(
                layer = layer,
                count = feed.first.size,
                ok = true,
                latencyMs = elapsed,
                fromCache = false,
                note = feed.second
            )
        )
        cache[cacheKey] = cached
        diskCache.write(cacheKey, encodeCachedFeed(cached))
        return cached
    }

    private fun fetchUsgsQuakes(region: GeoRegion): Pair<List<GodsEyeEntity>, String> {
        val url = "https://earthquake.usgs.gov/earthquakes/feed/v1.0/summary/all_day.geojson"
        val body = httpGet(url)
        val features = JSONObject(body).optJSONArray("features") ?: JSONArray()
        val regional = mutableListOf<GodsEyeEntity>()
        val globalNotable = mutableListOf<GodsEyeEntity>()

        for (i in 0 until features.length()) {
            val feat = features.optJSONObject(i) ?: continue
            val props = feat.optJSONObject("properties") ?: continue
            val geom = feat.optJSONObject("geometry") ?: continue
            val coords = geom.optJSONArray("coordinates") ?: continue
            if (coords.length() < 2) continue
            val lon = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            val depthKm = coords.optDouble(2, 0.0)
            if (lon.isNaN() || lat.isNaN()) continue
            val mag = props.optDouble("mag", 0.0)
            val place = props.optString("place").ifBlank { "Ubicación sísmica" }
            val id = feat.optString("id").ifBlank { "quake_$i" }
            val link = props.optString("url")
            val timeMs = props.optLong("time", 0L)

            val entity = GodsEyeEntity(
                id = "usgs_$id",
                layer = GodsEyeLayer.QUAKES,
                label = "M${"%.1f".format(java.util.Locale.US, mag)}",
                detail = place,
                lat = lat,
                lon = lon,
                altitudeKm = -depthKm.coerceAtLeast(0.0),
                sourceName = "USGS",
                sourceUrl = link,
                magnitudeOrSpeed = "M${"%.1f".format(java.util.Locale.US, mag)} · ${"%.0f".format(java.util.Locale.US, depthKm)} km prof.",
                timestampMs = timeMs
            )

            if (isInsideBbox(lat, lon, region.bbox, padDeg = 3.0)) {
                regional += entity
            } else if (mag >= 4.2) {
                globalNotable += entity
            }
        }

        val combined = if (region.code == "WORLD") {
            (regional + globalNotable).sortedByDescending { it.label.drop(1).toDoubleOrNull() ?: 0.0 }.take(60)
        } else {
            val sortedLocal = regional.sortedByDescending { it.label.drop(1).toDoubleOrNull() ?: 0.0 }.take(40)
            val extra = if (sortedLocal.size < 8) globalNotable.take(15) else emptyList()
            sortedLocal + extra
        }

        val note = if (region.code == "WORLD") {
            "${combined.size} sismos (24h)"
        } else {
            "${regional.size} en ${region.name} (24h)"
        }
        return combined to note
    }

    private fun fetchFlights(region: GeoRegion): Pair<List<GodsEyeEntity>, String> {
        val lat = region.lat
        val lon = region.lon
        val distNm = 250
        val adsbResult = runCatching {
            val url = "https://api.adsb.lol/v2/lat/$lat/lon/$lon/dist/$distNm"
            val body = httpGet(url)
            parseAdsbLol(body)
        }
        if (adsbResult.isSuccess && adsbResult.getOrNull().orEmpty().isNotEmpty()) {
            val list = adsbResult.getOrThrow().take(45)
            return list to "${list.size} vuelos vía adsb.lol"
        }

        // OpenSky Network fallback using region bbox
        val (lomin, lamin, lomax, lamax) = region.bbox
        val openSkyUrl = if (region.code == "WORLD") {
            "https://opensky-network.org/api/states/all"
        } else {
            "https://opensky-network.org/api/states/all?lamin=$lamin&lomin=$lomin&lamax=$lamax&lomax=$lomax"
        }
        val body = httpGet(openSkyUrl)
        val states = JSONObject(body).optJSONArray("states") ?: JSONArray()
        val list = mutableListOf<GodsEyeEntity>()
        for (i in 0 until states.length()) {
            if (list.size >= 45) break
            val row = states.optJSONArray(i) ?: continue
            val callsign = row.optString(1).trim().ifBlank { row.optString(0).trim() }
            val country = row.optString(2).trim()
            val fLon = row.optDouble(5, Double.NaN)
            val fLat = row.optDouble(6, Double.NaN)
            val baroAltM = row.optDouble(7, 0.0)
            val velMs = row.optDouble(9, Double.NaN)
            val trackDeg = row.optDouble(10, Double.NaN)
            if (fLat.isNaN() || fLon.isNaN()) continue
            val ktsDouble = if (velMs.isFinite()) velMs * 1.94384 else null
            val kts = ktsDouble?.toInt() ?: 0
            list += GodsEyeEntity(
                id = "osky_${row.optString(0)}_$i",
                layer = GodsEyeLayer.FLIGHTS,
                label = callsign.ifBlank { "FLT" },
                detail = if (country.isNotBlank()) "Origen: $country" else "Aeronave en vuelo",
                lat = fLat,
                lon = fLon,
                altitudeKm = baroAltM / 1000.0,
                sourceName = "OpenSky",
                sourceUrl = "https://opensky-network.org",
                magnitudeOrSpeed = "${(baroAltM / 1000.0).let { "%.1f".format(java.util.Locale.US, it) }} km · $kts kt",
                headingDeg = trackDeg.takeIf { it.isFinite() },
                speedKts = ktsDouble
            )
        }
        return list to "${list.size} vuelos vía OpenSky"
    }

    private fun parseAdsbLol(body: String): List<GodsEyeEntity> {
        val ac = JSONObject(body).optJSONArray("ac") ?: return emptyList()
        val out = mutableListOf<GodsEyeEntity>()
        for (i in 0 until ac.length()) {
            if (out.size >= 45) break
            val obj = ac.optJSONObject(i) ?: continue
            val lat = obj.optDouble("lat", Double.NaN)
            val lon = obj.optDouble("lon", Double.NaN)
            if (lat.isNaN() || lon.isNaN()) continue
            val flight = obj.optString("flight").trim().ifBlank { obj.optString("hex").uppercase() }
            val altFt = obj.optDouble("alt_baro", Double.NaN)
            val gsKt = obj.optDouble("gs", Double.NaN)
            val trackDeg = obj.optDouble("track", Double.NaN)
            val desc = obj.optString("desc").trim().ifBlank { obj.optString("t").trim() }
            val altKm = if (altFt.isNaN()) 0.0 else altFt * 0.0003048
            val safeGs = gsKt.takeIf { it.isFinite() }
            out += GodsEyeEntity(
                id = "adsb_${obj.optString("hex")}_$i",
                layer = GodsEyeLayer.FLIGHTS,
                label = flight,
                detail = desc.ifBlank { "Tráfico ADS-B en vivo" },
                lat = lat,
                lon = lon,
                altitudeKm = altKm,
                sourceName = "adsb.lol",
                sourceUrl = "https://adsb.lol",
                magnitudeOrSpeed = if (altFt.isNaN()) "${safeGs?.toInt() ?: 0} kt" else "${altFt.toInt()} ft · ${safeGs?.toInt() ?: 0} kt",
                headingDeg = trackDeg.takeIf { it.isFinite() },
                speedKts = safeGs
            )
        }
        return out
    }

    private fun fetchCelestrakStations(): Pair<List<GodsEyeEntity>, String> {
        val url = "https://celestrak.org/NORAD/elements/gp.php?GROUP=stations&FORMAT=json"
        val body = httpGet(url)
        val arr = JSONArray(body)
        val out = mutableListOf<GodsEyeEntity>()
        val nowMs = System.currentTimeMillis()
        val count = minOf(arr.length(), 24)
        for (i in 0 until count) {
            val obj = arr.optJSONObject(i) ?: continue
            val name = obj.optString("OBJECT_NAME").trim().ifBlank { "STATION" }
            val norad = obj.optString("NORAD_CAT_ID").trim()
            val epoch = obj.optString("EPOCH").trim()
            val meanMotion = obj.optDouble("MEAN_MOTION", Double.NaN)
            val ecc = obj.optDouble("ECCENTRICITY", Double.NaN)
            val incDeg = obj.optDouble("INCLINATION", Double.NaN)
            val raanDeg = obj.optDouble("RA_OF_ASC_NODE", Double.NaN)
            val argPericenterDeg = obj.optDouble("ARG_OF_PERICENTER", Double.NaN)
            val meanAnom = obj.optDouble("MEAN_ANOMALY", Double.NaN)
            val bstar = obj.optDouble("BSTAR", Double.NaN)

            if (epoch.isBlank() ||
                !meanMotion.isFinite() || !ecc.isFinite() || !incDeg.isFinite() ||
                !raanDeg.isFinite() || !argPericenterDeg.isFinite() ||
                !meanAnom.isFinite() || !bstar.isFinite()
            ) {
                continue
            }

            val gp = GpElements(
                epochIso = epoch,
                meanMotionRevPerDay = meanMotion,
                eccentricity = ecc,
                inclinationDeg = incDeg,
                raanDeg = raanDeg,
                argPericenterDeg = argPericenterDeg,
                meanAnomalyDeg = meanAnom,
                bstar = bstar
            )
            val pos = Sgp4Propagator.propagateAt(gp, nowMs) ?: continue
            val posNext = Sgp4Propagator.propagateAt(gp, nowMs + 10_000L)
            val bearing = posNext?.let {
                Sgp4Propagator.computeBearingDeg(pos.latDeg, pos.lonDeg, it.latDeg, it.lonDeg)
            }
            val isIssOrLead = norad == "25544" || name.uppercase().contains("ISS") || out.size < 3
            val trackPoints = if (isIssOrLead) {
                Sgp4Propagator.computeGroundTrack(gp, nowMs, halfSpanMinutes = 47, stepMinutes = 2)
                    .map { OrbitPoint(it.latDeg, it.lonDeg, it.altitudeKm) }
            } else {
                emptyList()
            }

            out += GodsEyeEntity(
                id = "cel_$norad",
                layer = GodsEyeLayer.SATELLITES,
                label = name.take(18),
                detail = "NORAD $norad · SGP4 ${"%.0f".format(java.util.Locale.US, pos.altitudeKm)} km · ${"%.2f".format(java.util.Locale.US, pos.speedKmPerSec)} km/s · Época ${epoch.take(16)}",
                lat = pos.latDeg,
                lon = pos.lonDeg,
                altitudeKm = pos.altitudeKm,
                sourceName = "CelesTrak",
                sourceUrl = "https://celestrak.org/NORAD/elements/gp.php?CATNR=$norad&FORMAT=TLE",
                magnitudeOrSpeed = "${"%.0f".format(java.util.Locale.US, pos.altitudeKm)} km · ${"%.1f".format(java.util.Locale.US, incDeg)}°",
                timestampMs = nowMs,
                headingDeg = bearing,
                velocityKmPerSec = pos.speedKmPerSec,
                orbitTrack = trackPoints
            )
        }
        return if (out.isEmpty()) {
            emptyList<GodsEyeEntity>() to "Capa de satélites oculta (sin propagación SGP4 válida)"
        } else {
            out to "${out.size} estaciones orbitales (CelesTrak · SGP4)"
        }
    }

    /**
     * Streams NASA FIRMS keyless global MODIS C6.1 24h CSV to save RAM and battery,
     * keeping up to 40 thermal anomalies matching the requested region/bbox.
     */
    private fun fetchNasaFirmsFires(region: GeoRegion): Pair<List<GodsEyeEntity>, String> {
        val url = "https://firms.modaps.eosdis.nasa.gov/data/active_fire/modis-c6.1/csv/MODIS_C6_1_Global_24h.csv"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "CAPITAIN-Android/1.0")
            .get()
            .build()
        val regional = mutableListOf<GodsEyeEntity>()
        val highConfidenceGlobal = mutableListOf<GodsEyeEntity>()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val bodyStream = resp.body?.byteStream() ?: return@use
            BufferedReader(InputStreamReader(bodyStream, Charsets.UTF_8)).use { reader ->
                val header = reader.readLine()?.split(',') ?: return@use
                val latIdx = header.indexOf("latitude")
                val lonIdx = header.indexOf("longitude")
                val brightIdx = header.indexOf("brightness")
                val confIdx = header.indexOf("confidence")
                val frpIdx = header.indexOf("frp")
                val dateIdx = header.indexOf("acq_date")
                val timeIdx = header.indexOf("acq_time")
                if (latIdx < 0 || lonIdx < 0) return@use

                var scanned = 0
                val maxScanRows = 4_000
                while (scanned < maxScanRows) {
                    val line = reader.readLine() ?: break
                    scanned++
                    val cols = line.split(',')
                    if (cols.size <= maxOf(latIdx, lonIdx)) continue
                    val lat = cols[latIdx].toDoubleOrNull() ?: continue
                    val lon = cols[lonIdx].toDoubleOrNull() ?: continue
                    val conf = cols.getOrNull(confIdx)?.toIntOrNull() ?: 0
                    val frp = cols.getOrNull(frpIdx)?.toDoubleOrNull() ?: 0.0
                    val bright = cols.getOrNull(brightIdx)?.toDoubleOrNull() ?: 0.0
                    val acqDate = cols.getOrNull(dateIdx).orEmpty()
                    val acqTime = cols.getOrNull(timeIdx).orEmpty()

                    val inRegion = region.code == "WORLD" || isInsideBbox(lat, lon, region.bbox, padDeg = 2.0)
                    if (!inRegion && (conf < 80 || highConfidenceGlobal.size >= 25)) continue

                    val entity = GodsEyeEntity(
                        id = "firms_${scanned}_${"%.2f".format(java.util.Locale.US, lat)}_${"%.2f".format(java.util.Locale.US, lon)}",
                        layer = GodsEyeLayer.FIRES,
                        label = "FRP ${"%.0f".format(java.util.Locale.US, frp)}",
                        detail = "Anomalía térmica · Conf. $conf% · ${"%.0f".format(java.util.Locale.US, bright)}K · $acqDate $acqTime UTC",
                        lat = lat,
                        lon = lon,
                        sourceName = "NASA FIRMS",
                        sourceUrl = "https://firms.modaps.eosdis.nasa.gov/map/",
                        magnitudeOrSpeed = "${"%.0f".format(java.util.Locale.US, frp)} MW · $conf%"
                    )
                    if (inRegion && regional.size < 40) {
                        regional += entity
                    } else if (conf >= 80 && highConfidenceGlobal.size < 25) {
                        highConfidenceGlobal += entity
                    }
                    if (regional.size >= 40 && region.code != "WORLD") break
                }
            }
        }
        val finalList = if (regional.isNotEmpty()) regional else highConfidenceGlobal
        val label = if (regional.isNotEmpty() && region.code != "WORLD") {
            "${finalList.size} focos FIRMS en región"
        } else {
            "${finalList.size} focos FIRMS globales (24h)"
        }
        return finalList to label
    }

    private fun fetchNasaEonetHazards(region: GeoRegion): Pair<List<GodsEyeEntity>, String> {
        val url = "https://eonet.gsfc.nasa.gov/api/v3/events?status=open&limit=30"
        val body = httpGet(url)
        val events = JSONObject(body).optJSONArray("events") ?: JSONArray()
        val out = mutableListOf<GodsEyeEntity>()
        for (i in 0 until events.length()) {
            val ev = events.optJSONObject(i) ?: continue
            val title = ev.optString("title").trim().ifBlank { "Evento natural" }
            val cats = ev.optJSONArray("categories")
            val category = cats?.optJSONObject(0)?.optString("title").orEmpty().ifBlank { "Amenaza" }
            val geomArr = ev.optJSONArray("geometry") ?: continue
            if (geomArr.length() == 0) continue
            val latest = geomArr.optJSONObject(geomArr.length() - 1) ?: continue
            val coords = latest.optJSONArray("coordinates") ?: continue
            if (coords.length() < 2) continue
            val lon = coords.optDouble(0, Double.NaN)
            val lat = coords.optDouble(1, Double.NaN)
            if (lon.isNaN() || lat.isNaN()) continue
            val id = ev.optString("id").ifBlank { "eonet_$i" }
            val link = ev.optString("link")

            out += GodsEyeEntity(
                id = "eonet_$id",
                layer = GodsEyeLayer.HAZARDS,
                label = category.take(18),
                detail = title,
                lat = lat,
                lon = lon,
                sourceName = "NASA EONET",
                sourceUrl = link,
                magnitudeOrSpeed = category
            )
        }
        val regional = out.filter { isInsideBbox(it.lat, it.lon, region.bbox, padDeg = 6.0) }
        val final = if (region.code == "WORLD" || regional.isEmpty()) out.take(28) else (regional + out.filter { it !in regional }.take(10))
        return final to "${final.size} eventos EONET abiertos"
    }

    private fun fetchUpcomingLaunches(): Pair<List<GodsEyeEntity>, String> {
        val url = "https://ll.thespacedevs.com/2.2.0/launch/upcoming/?limit=8"
        val body = httpGet(url)
        val results = JSONObject(body).optJSONArray("results") ?: JSONArray()
        val out = mutableListOf<GodsEyeEntity>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val name = item.optString("name").trim().ifBlank { "Lanzamiento" }
            val net = item.optString("net").take(16).replace("T", " ")
            val pad = item.optJSONObject("pad") ?: continue
            val lat = pad.optString("latitude").toDoubleOrNull() ?: continue
            val lon = pad.optString("longitude").toDoubleOrNull() ?: continue
            val locName = pad.optJSONObject("location")?.optString("name").orEmpty()
            val statusName = item.optJSONObject("status")?.optString("abbrev").orEmpty()
            out += GodsEyeEntity(
                id = "ll2_${item.optString("id")}",
                layer = GodsEyeLayer.LAUNCHES,
                label = name.substringBefore("|").trim().take(20),
                detail = "$name · NET $net UTC · $locName",
                lat = lat,
                lon = lon,
                sourceName = "Launch Library 2",
                sourceUrl = item.optString("url"),
                magnitudeOrSpeed = statusName.ifBlank { net }
            )
        }
        return out to "${out.size} próximos lanzamientos"
    }

    private fun encodeCachedFeed(feed: CachedFeed): String {
        val arr = JSONArray()
        feed.entities.forEach { e ->
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("label", e.label)
                    .put("detail", e.detail)
                    .put("lat", e.lat)
                    .put("lon", e.lon)
                    .put("alt_km", e.altitudeKm)
                    .put("src", e.sourceName)
                    .put("url", e.sourceUrl)
                    .put("mag", e.magnitudeOrSpeed)
                    .put("ts", e.timestampMs)
                    .apply {
                        e.headingDeg?.let { put("hdg", it) }
                        e.speedKts?.let { put("kts", it) }
                        e.velocityKmPerSec?.let { put("vel_kms", it) }
                        if (e.orbitTrack.isNotEmpty()) {
                            val trackArr = JSONArray()
                            e.orbitTrack.forEach { pt ->
                                trackArr.put(JSONArray().put(pt.lat).put(pt.lon).put(pt.altitudeKm))
                            }
                            put("track", trackArr)
                        }
                    }
            )
        }
        return JSONObject()
            .put("note", feed.status.note)
            .put("entities", arr)
            .toString()
    }

    private fun decodeCachedFeed(raw: String, layer: GodsEyeLayer, now: Long): CachedFeed {
        val obj = JSONObject(raw)
        val note = obj.optString("note")
        val arr = obj.optJSONArray("entities") ?: JSONArray()
        val list = ArrayList<GodsEyeEntity>(arr.length())
        for (i in 0 until arr.length()) {
            val e = arr.optJSONObject(i) ?: continue
            val trackArr = e.optJSONArray("track")
            val orbitTrack = if (trackArr != null) {
                buildList {
                    for (t in 0 until trackArr.length()) {
                        val row = trackArr.optJSONArray(t) ?: continue
                        if (row.length() >= 3) {
                            add(OrbitPoint(row.optDouble(0), row.optDouble(1), row.optDouble(2)))
                        }
                    }
                }
            } else {
                emptyList()
            }
            list += GodsEyeEntity(
                id = e.optString("id"),
                layer = layer,
                label = e.optString("label"),
                detail = e.optString("detail"),
                lat = e.optDouble("lat"),
                lon = e.optDouble("lon"),
                altitudeKm = e.optDouble("alt_km", 0.0),
                sourceName = e.optString("src"),
                sourceUrl = e.optString("url"),
                magnitudeOrSpeed = e.optString("mag"),
                timestampMs = e.optLong("ts", 0L),
                headingDeg = if (e.has("hdg")) e.optDouble("hdg").takeIf { it.isFinite() } else null,
                speedKts = if (e.has("kts")) e.optDouble("kts").takeIf { it.isFinite() } else null,
                velocityKmPerSec = if (e.has("vel_kms")) e.optDouble("vel_kms").takeIf { it.isFinite() } else null,
                orbitTrack = orbitTrack
            )
        }
        return CachedFeed(
            fetchedAtMs = now,
            entities = list,
            status = LayerStatus(
                layer = layer,
                count = list.size,
                ok = true,
                latencyMs = 0L,
                fromCache = true,
                note = "$note (caché)"
            )
        )
    }

    private fun httpGet(url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "CAPITAIN-Android/1.0")
            .get()
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) {
                error("HTTP ${resp.code}")
            }
            return resp.body?.string().orEmpty()
        }
    }

    private fun isInsideBbox(lat: Double, lon: Double, bbox: List<Double>, padDeg: Double): Boolean {
        if (bbox.size < 4) return true
        val minLon = bbox[0] - padDeg
        val minLat = bbox[1] - padDeg
        val maxLon = bbox[2] + padDeg
        val maxLat = bbox[3] + padDeg
        if (abs(maxLon - minLon) >= 340.0) return true
        return lat in minLat..maxLat && lon in minLon..maxLon
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return 2 * r * asin(sqrt(a.coerceIn(0.0, 1.0)))
    }
}
