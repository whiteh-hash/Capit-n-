package com.example.godseye

import android.annotation.SuppressLint
import android.graphics.Color as AndroidColor
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.util.Log
import java.io.IOException
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONArray
import org.json.JSONObject

private val OBSIDIAN_BG = Color(0xFF04060A)
private val CYAN_ACCENT = Color(0xFF5CE1FF)
private val AMBER_WARN = Color(0xFFE2C799)
private const val VIRTUAL_ASSET_HOST = "appassets.androidplatform.net"
private const val VIRTUAL_ASSET_PREFIX = "/assets/"
private const val LOCAL_CESIUM_GLOBE_URL = "https://$VIRTUAL_ASSET_HOST/assets/globe/index.html"

private fun entityToJson(e: GodsEyeEntity): JSONObject = JSONObject()
    .put("id", e.id)
    .put("layer", e.layer.name)
    .put("label", e.label)
    .put("detail", e.detail)
    .put("lat", e.lat)
    .put("lon", e.lon)
    .put("altKm", e.altitudeKm)
    .apply {
        e.headingDeg?.let { put("headingDeg", it) }
        e.speedKts?.let { put("speedKts", it) }
        e.velocityKmPerSec?.let { put("velocityKmPerSec", it) }
        if (e.orbitTrack.isNotEmpty()) {
            val trackArr = JSONArray()
            e.orbitTrack.forEach { pt ->
                trackArr.put(
                    JSONObject()
                        .put("lat", pt.lat)
                        .put("lon", pt.lon)
                        .put("altKm", pt.altitudeKm)
                )
            }
            put("orbitTrack", trackArr)
        }
    }

private fun mimeTypeForAssetPath(path: String): String {
    val lower = path.lowercase()
    return when {
        lower.endsWith(".html") -> "text/html"
        lower.endsWith(".js") || lower.endsWith(".cjs") || lower.endsWith(".mjs") -> "application/javascript"
        lower.endsWith(".css") -> "text/css"
        lower.endsWith(".json") || lower.endsWith(".geojson") -> "application/json"
        lower.endsWith(".wasm") -> "application/wasm"
        lower.endsWith(".png") -> "image/png"
        lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
        lower.endsWith(".svg") -> "image/svg+xml"
        lower.endsWith(".gif") -> "image/gif"
        lower.endsWith(".webp") -> "image/webp"
        lower.endsWith(".woff2") -> "font/woff2"
        lower.endsWith(".woff") -> "font/woff"
        lower.endsWith(".ttf") -> "font/ttf"
        lower.endsWith(".xml") -> "application/xml"
        else -> "application/octet-stream"
    }
}

private fun interceptLocalGlobeAsset(
    context: android.content.Context,
    request: WebResourceRequest?
): WebResourceResponse? {
    val uri = request?.url ?: return null
    if (!uri.scheme.equals("https", ignoreCase = true) ||
        !uri.host.equals(VIRTUAL_ASSET_HOST, ignoreCase = true)
    ) {
        return null
    }
    val rawPath = uri.path ?: return null
    if (!rawPath.startsWith(VIRTUAL_ASSET_PREFIX)) return null
    val relative = rawPath.removePrefix(VIRTUAL_ASSET_PREFIX).trimStart('/')
    // Strictly confine intercepted reads to assets/globe/ and reject traversal attempts.
    if (!relative.startsWith("globe/") || relative.contains("..") || relative.contains('\\')) {
        return WebResourceResponse("text/plain", "UTF-8", 403, "Forbidden", emptyMap(), null)
    }
    return try {
        val stream = context.assets.open(relative)
        val mime = mimeTypeForAssetPath(relative)
        val encoding = if (mime.startsWith("text/") || mime == "application/javascript" || mime == "application/json" || mime == "image/svg+xml") {
            "UTF-8"
        } else {
            null
        }
        val headers = mapOf(
            "Access-Control-Allow-Origin" to "https://$VIRTUAL_ASSET_HOST",
            "Cache-Control" to "max-age=86400"
        )
        WebResourceResponse(mime, encoding, 200, "OK", headers, stream)
    } catch (_: IOException) {
        WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), null)
    }
}

private class CapitainGlobeJsBridge(
    private val onReady: (String) -> Unit,
    private val onEntityTap: (String) -> Unit,
    private val onTerrainUpdate: (active: Boolean, imagery: Boolean, buildings: Boolean, reason: String, message: String) -> Unit,
    private val onImageryUpdate: (label: String, reason: String, detail: String) -> Unit,
    private val onGlErrorEvent: (level: String, message: String) -> Unit,
    private val onDiagUpdate: (step: Int, label: String, glInfo: String, offItems: String) -> Unit
) {
    @JavascriptInterface
    fun onGlobeReady(payloadJson: String) {
        val engine = runCatching { JSONObject(payloadJson).optString("engine", "cesiumjs") }.getOrDefault("cesiumjs")
        Log.i("CapitainGlobe", "Globe ready: engine=$engine")
        onReady(engine)
    }

    @JavascriptInterface
    fun onEntitySelected(payloadJson: String) {
        val id = runCatching { JSONObject(payloadJson).optString("id") }.getOrDefault("")
        if (id.isNotBlank()) onEntityTap(id)
    }

    @JavascriptInterface
    fun onTerrainStatus(payloadJson: String) {
        runCatching {
            val obj = JSONObject(payloadJson)
            val active = obj.optBoolean("active", false)
            val imagery = obj.optBoolean("imagery", false)
            val buildings = obj.optBoolean("buildings", false)
            val reason = obj.optString("reason", "")
            val message = obj.optString("message", "")
            Log.i("CapitainGlobe", "Terrain status: active=$active imagery=$imagery buildings=$buildings reason=$reason $message")
            onTerrainUpdate(active, imagery, buildings, reason, message)
        }
    }

    @JavascriptInterface
    fun onImageryStatus(payloadJson: String) {
        runCatching {
            val obj = JSONObject(payloadJson)
            val label = obj.optString("label", "")
            val reason = obj.optString("reason", "")
            val detail = obj.optString("detail", "")
            Log.i("CapitainGlobe", "Imagery status: label=$label reason=$reason $detail")
            onImageryUpdate(label, reason, detail)
        }
    }

    @JavascriptInterface
    fun onGlError(payloadJson: String) {
        runCatching {
            val obj = JSONObject(payloadJson)
            val level = obj.optString("level", "ERROR")
            val message = obj.optString("message", "Error WebGL/JS")
            Log.e("CapitainGlobeGL", "[$level] $message")
            onGlErrorEvent(level, message)
        }
    }

    @JavascriptInterface
    fun onDiagnosticStatus(payloadJson: String) {
        runCatching {
            val obj = JSONObject(payloadJson)
            val step = obj.optInt("step", 0)
            val label = obj.optString("label", "")
            val glInfo = obj.optString("glInfo", "")
            val offItems = obj.optString("offItems", "")
            Log.i("CapitainGlobeDiag", "step=$step label=$label gl=$glInfo off=$offItems")
            onDiagUpdate(step, label, glInfo, offItems)
        }
    }
}

/**
 * Hardware-accelerated CesiumJS 3D globe host controlled via `@JavascriptInterface`
 * (`CapitainGlobeBridge`):
 * - Accepts an optional Cesium ion token from Ajustes to unlock real 3D World Terrain.
 * - Highlights the active country polygon for each narrated news item.
 * - Smoothly flies the camera right when narration starts (down to 500 m minimum).
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun GodsEyeStage16x9(
    state: GodsEyeState,
    onToggleExpanded: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    fullBleed: Boolean = false,
    reloadSignal: Int = 0,
    cesiumIonToken: String = "",
    userLocation: Pair<Double, Double>? = null,
    headline: String = "",
    isSpeaking: Boolean = false,
    onEntitySelected: (String) -> Unit = {}
) {
    if (state.isExpanded && !fullBleed) {
        BackHandler { onToggleExpanded() }
    }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var globeReady by remember { mutableStateOf(false) }
    var hasLoadedInitial by remember { mutableStateOf(false) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var terrainError by remember { mutableStateOf<String?>(null) }
    var imageryStatusLabel by remember { mutableStateOf("") }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var showDiagPanel by remember { mutableStateOf(false) }
    var diagStep by remember { mutableIntStateOf(0) }
    var diagStepLabel by remember { mutableStateOf("0/7 Base (WebGL1)") }
    var diagGlInfo by remember { mutableStateOf("WebGL iniciando…") }
    val diagLogs = remember { mutableStateListOf<String>() }

    fun pushDiagLog(entry: String) {
        val clean = entry.trim().take(260)
        if (clean.isEmpty()) return
        if (diagLogs.firstOrNull() == clean) return
        diagLogs.add(0, clean)
        while (diagLogs.size > 30) {
            diagLogs.removeAt(diagLogs.lastIndex)
        }
    }

    val entitiesPayload = remember(state.entities, state.activeLayers) {
        val arr = JSONArray()
        state.visibleEntities.take(140).forEach { e ->
            arr.put(
                entityToJson(e)
            )
        }
        arr.toString()
    }

    val trackedPayload = remember(state.cameraMode, state.trackedEntity) {
        val t = state.trackedEntity
        if (t == null) "null" else entityToJson(t).toString()
    }

    val highlightPayload = remember(state.region.code, state.region.name, state.highlightPolygon) {
        if (state.region.code == "WORLD") {
            "null"
        } else {
            val polyArr = JSONArray()
            val ring = state.highlightPolygon
            if (ring.size >= 3) {
                ring.forEach { (lon, lat) ->
                    polyArr.put(JSONObject().put("lon", lon).put("lat", lat))
                }
            }
            JSONObject()
                .put("code", state.region.code)
                .put("name", state.region.name)
                .put("color", "#ffb84d")
                .put("polygon", polyArr)
                .toString()
        }
    }

    val calloutPayload = remember(state.region.code, state.region.name, state.region.lat, state.region.lon, state.activeTargetLabel, headline) {
        val isCountry = state.region.code !in setOf("WORLD", "EUR", "LAT")
        if (!isCountry) {
            "null"
        } else {
            JSONObject()
                .put("active", true)
                .put("lat", state.region.lat)
                .put("lon", state.region.lon)
                .put("label", state.activeTargetLabel.ifBlank { state.region.name })
                .put("headline", headline.ifBlank { state.activeTargetLabel.ifBlank { state.region.name } })
                .toString()
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.let { wv ->
                runCatching { wv.removeJavascriptInterface("CapitainGlobeBridge") }
                wv.stopLoading()
                wv.clearHistory()
                wv.destroy()
            }
            webViewRef = null
        }
    }

    LaunchedEffect(reloadNonce, reloadSignal) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (reloadNonce == 0 && reloadSignal == 0 && hasLoadedInitial) return@LaunchedEffect
        loadError = null
        globeReady = false
        hasLoadedInitial = true
        wv.loadUrl(LOCAL_CESIUM_GLOBE_URL)
    }

    // Apply Cesium ion token from Ajustes for 3D World Terrain.
    LaunchedEffect(cesiumIonToken, globeReady, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady) return@LaunchedEffect
        val quoted = JSONObject.quote(cesiumIonToken.trim())
        wv.evaluateJavascript("window.CapitainGlobe&&window.CapitainGlobe.setIonToken($quoted);", null)
    }

    // Highlight active news country only when the region itself changes (avoid re-parsing GeoJSON on zoom/telemetry updates).
    LaunchedEffect(highlightPayload, globeReady, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady) return@LaunchedEffect
        wv.evaluateJavascript(
            "window.CapitainGlobe&&window.CapitainGlobe.highlightRegion($highlightPayload);",
            null
        )
    }

    // Sync pulsing marker pin + floating headline callout card anchored on the active country.
    LaunchedEffect(calloutPayload, globeReady, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady) return@LaunchedEffect
        wv.evaluateJavascript(
            "window.CapitainGlobe&&window.CapitainGlobe.setCallout($calloutPayload);",
            null
        )
    }

    // Drive slow orbital pan around the highlighted country while speaking.
    LaunchedEffect(isSpeaking, globeReady, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady) return@LaunchedEffect
        wv.evaluateJavascript(
            "window.CapitainGlobe&&window.CapitainGlobe.setSpeaking($isSpeaking);",
            null
        )
    }

    // Sync live camera mode (COUNTRY_ORBIT / FLIGHTS_TRAFFIC / COCKPIT / FOLLOW_SATELLITE).
    LaunchedEffect(state.cameraMode, trackedPayload, globeReady, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady) return@LaunchedEffect
        val quotedMode = JSONObject.quote(state.cameraMode.name)
        wv.evaluateJavascript(
            "window.CapitainGlobe&&window.CapitainGlobe.setCameraMode($quotedMode,$trackedPayload);",
            null
        )
    }

    // Fly smoothly from space down to the country with tilted oblique pitch (only in COUNTRY_ORBIT mode).
    LaunchedEffect(
        state.region.code,
        state.region.lat,
        state.region.lon,
        state.safeAltitudeMeters,
        state.zoomLevel,
        state.styleUrlName,
        state.targetRevision,
        state.cameraMode,
        globeReady,
        webViewRef
    ) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady || state.cameraMode != GodsEyeCameraMode.COUNTRY_ORBIT) return@LaunchedEffect
        val safeStyle = state.styleUrlName.takeIf {
            it in setOf("normal", "crt", "nvg", "flir", "noir")
        } ?: "normal"
        val isCountry = state.region.code !in setOf("WORLD", "EUR", "LAT")
        if (isCountry) {
            val quotedKey = JSONObject.quote(state.region.code)
            wv.evaluateJavascript(
                "window.CapitainGlobe&&window.CapitainGlobe.flyFromSpaceToCountry(" +
                    "${state.region.lat},${state.region.lon},${state.safeAltitudeMeters}," +
                    "${state.zoomLevel.pitchDeg},'$safeStyle',$quotedKey);",
                null
            )
        } else {
            wv.evaluateJavascript(
                "window.CapitainGlobe&&window.CapitainGlobe.focusCamera(" +
                    "${state.region.lat},${state.region.lon},${state.safeAltitudeMeters}," +
                    "${state.zoomLevel.pitchDeg},'$safeStyle',0.95);",
                null
            )
        }
    }

    // Sync live spatial entities (flights, satellites, quakes, fires, hazards, launches).
    LaunchedEffect(entitiesPayload, globeReady, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady) return@LaunchedEffect
        wv.evaluateJavascript(
            "window.CapitainGlobe&&window.CapitainGlobe.setEntities($entitiesPayload);",
            null
        )
    }

    // Sync authorized GPS marker.
    LaunchedEffect(userLocation, globeReady, webViewRef) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!globeReady) return@LaunchedEffect
        if (userLocation != null) {
            wv.evaluateJavascript(
                "window.CapitainGlobe&&window.CapitainGlobe.setUserLocation(${userLocation.first},${userLocation.second});",
                null
            )
        } else {
            wv.evaluateJavascript(
                "window.CapitainGlobe&&window.CapitainGlobe.setUserLocation(null,null);",
                null
            )
        }
    }

    val webContent: @Composable (Modifier) -> Unit = { boxModifier ->
        Box(
            modifier = boxModifier
                .background(OBSIDIAN_BG)
                .testTag("godseye_stage_root")
        ) {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        setBackgroundColor(AndroidColor.parseColor("#04060A"))
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        settings.databaseEnabled = false
                        settings.mediaPlaybackRequiresUserGesture = false
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        settings.setSupportZoom(true)
                        settings.builtInZoomControls = false
                        settings.allowFileAccess = true
                        settings.allowContentAccess = false
                        @Suppress("DEPRECATION")
                        settings.allowFileAccessFromFileURLs = false
                        @Suppress("DEPRECATION")
                        settings.allowUniversalAccessFromFileURLs = false
                        settings.cacheMode = WebSettings.LOAD_DEFAULT
                        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW

                        addJavascriptInterface(
                            CapitainGlobeJsBridge(
                                onReady = { post { globeReady = true } },
                                onEntityTap = { id -> post { onEntitySelected(id) } },
                                onTerrainUpdate = { active, _, _, reason, message ->
                                    post {
                                        terrainError = if (!active && reason == "token_error") {
                                            message.ifBlank { "Token Cesium ion no válido para World Terrain" }
                                        } else {
                                            null
                                        }
                                    }
                                },
                                onImageryUpdate = { label, _, _ ->
                                    post {
                                        if (label.isNotBlank()) imageryStatusLabel = label
                                    }
                                },
                                onGlErrorEvent = { level, message ->
                                    post {
                                        pushDiagLog("[$level] $message")
                                    }
                                },
                                onDiagUpdate = { step, label, glInfo, _ ->
                                    post {
                                        diagStep = step
                                        if (label.isNotBlank()) diagStepLabel = label
                                        if (glInfo.isNotBlank()) diagGlInfo = glInfo
                                    }
                                }
                            ),
                            "CapitainGlobeBridge"
                        )

                        webChromeClient = object : WebChromeClient() {
                            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                loadProgress = newProgress
                            }

                            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                                if (consoleMessage != null) {
                                    val src = consoleMessage.sourceId().substringAfterLast('/')
                                    val msg = "${consoleMessage.message()} ($src:${consoleMessage.lineNumber()})"
                                    when (consoleMessage.messageLevel()) {
                                        ConsoleMessage.MessageLevel.ERROR -> {
                                            Log.e("CapitainGlobeJS", msg)
                                            post { pushDiagLog("[JS ERR] $msg") }
                                        }
                                        ConsoleMessage.MessageLevel.WARNING -> {
                                            Log.w("CapitainGlobeJS", msg)
                                            post { pushDiagLog("[JS WARN] $msg") }
                                        }
                                        else -> Log.d("CapitainGlobeJS", msg)
                                    }
                                }
                                return true
                            }
                        }
                        webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): WebResourceResponse? {
                                return interceptLocalGlobeAsset(ctx, request)
                                    ?: super.shouldInterceptRequest(view, request)
                            }

                            override fun shouldOverrideUrlLoading(
                                view: WebView?,
                                request: WebResourceRequest?
                            ): Boolean {
                                val u = request?.url?.toString().orEmpty()
                                return !(u.startsWith("https://$VIRTUAL_ASSET_HOST/assets/globe/") ||
                                    u.startsWith("https://cesium.com/") ||
                                    u.startsWith("https://www.esri.com/"))
                            }

                            override fun onReceivedHttpError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                errorResponse: WebResourceResponse?
                            ) {
                                val url = request?.url?.toString().orEmpty()
                                val status = errorResponse?.statusCode ?: -1
                                Log.w("CapitainGlobeHTTP", "HTTP $status for $url")
                                if (status >= 400) {
                                    post { pushDiagLog("[HTTP $status] ${url.take(90)}") }
                                }
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: WebResourceError?
                            ) {
                                val url = request?.url?.toString().orEmpty()
                                val desc = error?.description?.toString().orEmpty()
                                if (request?.isForMainFrame == true) {
                                    loadError = desc.ifBlank { "No se pudo cargar el globo 3D CesiumJS" }
                                    post { pushDiagLog("[FRAME ERR] $desc") }
                                } else {
                                    Log.w("CapitainGlobeNet", "Subresource error ($desc) for $url")
                                    post { pushDiagLog("[NET] $desc · ${url.take(70)}") }
                                }
                            }
                        }
                        hasLoadedInitial = true
                        loadUrl(LOCAL_CESIUM_GLOBE_URL)
                        webViewRef = this
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            if (loadProgress in 1..99 && loadError == null) {
                LinearProgressIndicator(
                    progress = { loadProgress / 100f },
                    color = CYAN_ACCENT,
                    trackColor = Color.White.copy(alpha = 0.08f),
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .height(2.5.dp)
                )
            }

            val badgeTop = if (fullBleed) 48.dp else 44.dp
            if (terrainError != null && loadError == null) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xCC1A1308),
                    border = androidx.compose.foundation.BorderStroke(0.8.dp, AMBER_WARN.copy(alpha = 0.7f)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 10.dp, top = badgeTop, end = 10.dp)
                        .testTag("godseye_terrain_error_badge")
                ) {
                    Text(
                        text = "Ion 3D no disponible: $terrainError",
                        color = AMBER_WARN,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            } else if (imageryStatusLabel.isNotBlank() && loadError == null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0x99020814),
                    border = androidx.compose.foundation.BorderStroke(0.6.dp, CYAN_ACCENT.copy(alpha = 0.35f)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 10.dp, top = badgeTop)
                        .testTag("godseye_layer_status_badge")
                ) {
                    Text(
                        text = imageryStatusLabel,
                        color = CYAN_ACCENT.copy(alpha = 0.9f),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 8.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
            }

            // Diagnostic button (toggles panel & steps off atmosphere/layers one by one).
            val diagTop = badgeTop + 26.dp
            Surface(
                onClick = {
                    showDiagPanel = true
                    webViewRef?.evaluateJavascript(
                        "window.CapitainGlobe&&window.CapitainGlobe.nextDiagnosticStep();",
                        null
                    )
                },
                shape = RoundedCornerShape(10.dp),
                color = if (diagLogs.isNotEmpty()) Color(0xCC2A1111) else Color(0xAA020814),
                border = androidx.compose.foundation.BorderStroke(
                    0.8.dp,
                    if (diagLogs.isNotEmpty()) Color(0xFFFF6B6B).copy(alpha = 0.75f) else CYAN_ACCENT.copy(alpha = 0.45f)
                ),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(start = 10.dp, top = diagTop)
                    .minimumInteractiveComponentSize()
                    .testTag("godseye_diag_button")
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BugReport,
                        contentDescription = "Diagnóstico WebGL y capas",
                        tint = if (diagLogs.isNotEmpty()) Color(0xFFFF8A8A) else CYAN_ACCENT,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = if (diagLogs.isNotEmpty()) "Diag $diagStep/7 · ${diagLogs.size} err" else "Diag $diagStep/7",
                        color = if (diagLogs.isNotEmpty()) Color(0xFFFFB3B3) else CYAN_ACCENT,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                }
            }

            // On-screen JS / WebGL diagnostic panel.
            if (showDiagPanel || diagLogs.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = Color(0xE0040810),
                    border = androidx.compose.foundation.BorderStroke(0.8.dp, CYAN_ACCENT.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(start = 10.dp, top = diagTop + 44.dp, end = 10.dp)
                        .fillMaxWidth()
                        .testTag("godseye_diag_panel")
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "DIAG: $diagStepLabel",
                            color = CYAN_ACCENT,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = diagGlInfo,
                            color = Color(0xFF94A3B8),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 8.5.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = {
                                    webViewRef?.evaluateJavascript(
                                        "window.CapitainGlobe&&window.CapitainGlobe.nextDiagnosticStep();",
                                        null
                                    )
                                },
                                modifier = Modifier.testTag("godseye_diag_next")
                            ) {
                                Text("Apagar sig.", fontSize = 10.sp, color = CYAN_ACCENT)
                            }
                            TextButton(
                                onClick = {
                                    webViewRef?.evaluateJavascript(
                                        "window.CapitainGlobe&&window.CapitainGlobe.setDiagnosticStep(0);",
                                        null
                                    )
                                },
                                modifier = Modifier.testTag("godseye_diag_reset")
                            ) {
                                Text("Reset", fontSize = 10.sp, color = AMBER_WARN)
                            }
                            TextButton(
                                onClick = {
                                    diagLogs.clear()
                                    showDiagPanel = false
                                },
                                modifier = Modifier.testTag("godseye_diag_close")
                            ) {
                                Text("Cerrar", fontSize = 10.sp, color = Color(0xFFCBD5E1))
                            }
                        }
                        if (diagLogs.isEmpty()) {
                            Text(
                                text = "Sin errores de JS/WebGL registrados.",
                                color = Color(0xFF6EE7B7),
                                fontFamily = FontFamily.Monospace,
                                fontSize = 8.5.sp
                            )
                        } else {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(if (diagLogs.size > 3) 96.dp else 56.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                diagLogs.forEach { line ->
                                    Text(
                                        text = line,
                                        color = if (line.contains("WARN")) AMBER_WARN else Color(0xFFFF8A8A),
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 8.5.sp,
                                        lineHeight = 11.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (loadError != null) {
                Surface(
                    color = Color(0xD804060A),
                    modifier = Modifier.fillMaxSize()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 28.dp, vertical = 20.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WarningAmber,
                            contentDescription = "Error de carga",
                            tint = AMBER_WARN,
                            modifier = Modifier.size(30.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "Globo 3D sin conexión temporal",
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            textAlign = TextAlign.Center
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "La narración y los subtítulos siguen activos. ${loadError.orEmpty()}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF94A3B8),
                            textAlign = TextAlign.Center,
                            maxLines = 3
                        )
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = {
                                loadError = null
                                reloadNonce++
                                onRefresh()
                            },
                            modifier = Modifier.testTag("godseye_retry_button")
                        ) {
                            Text("Reintentar conexión")
                        }
                    }
                }
            }
        }
    }

    if (fullBleed) {
        webContent(modifier.fillMaxSize())
        return
    }

    val containerModifier = if (state.isExpanded) {
        modifier
            .fillMaxSize()
            .background(Color(0xF504070B))
            .padding(6.dp)
    } else {
        modifier.fillMaxWidth()
    }

    Column(
        modifier = containerModifier
            .clip(RoundedCornerShape(if (state.isExpanded) 18.dp else 16.dp))
            .background(OBSIDIAN_BG)
            .border(
                1.dp,
                CYAN_ACCENT.copy(alpha = 0.42f),
                RoundedCornerShape(if (state.isExpanded) 18.dp else 16.dp)
            )
            .padding(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                loadError != null -> AMBER_WARN
                                loadProgress in 1..99 -> AMBER_WARN
                                else -> CYAN_ACCENT
                            }
                        )
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = "GLOBO 3D · CESIUMJS",
                        color = CYAN_ACCENT,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = state.activeTargetLabel.ifBlank { state.region.name },
                        color = Color(0xFF94A3B8),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 9.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(
                    onClick = {
                        loadError = null
                        reloadNonce++
                        onRefresh()
                    },
                    modifier = Modifier.testTag("godseye_refresh")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Recargar globo 3D",
                        tint = CYAN_ACCENT,
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onToggleExpanded,
                    modifier = Modifier.testTag("godseye_expand")
                ) {
                    Icon(
                        imageVector = if (state.isExpanded) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                        contentDescription = if (state.isExpanded) "Reducir a 16:9" else "Expandir globo",
                        tint = CYAN_ACCENT,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        val viewportModifier = if (state.isExpanded) {
            Modifier
                .fillMaxWidth()
                .weight(1f)
        } else {
            Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
        }

        webContent(
            viewportModifier
                .clip(RoundedCornerShape(12.dp))
                .border(1.dp, CYAN_ACCENT.copy(alpha = 0.22f), RoundedCornerShape(12.dp))
        )
    }
}
