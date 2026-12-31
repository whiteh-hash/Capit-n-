package com.example.system

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.location.Location
import android.location.LocationManager
import androidx.core.content.ContextCompat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

data class SensorSnapshot(
    val azimuthDeg: Float = 0f,
    val cardinal: String = "N",
    val pitchDeg: Float = 0f,
    val rollDeg: Float = 0f,
    val accelX: Float = 0f,
    val accelY: Float = 0f,
    val accelZ: Float = 0f,
    val gyroX: Float = 0f,
    val gyroY: Float = 0f,
    val gyroZ: Float = 0f,
    val steps: Int = 0,
    val torchOn: Boolean = false,
    val hasCompass: Boolean = false,
    val hasGyroscope: Boolean = false,
    val hasStepCounter: Boolean = false,
    val active: Boolean = false,
    val locationPermissionGranted: Boolean = false,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val accuracyMeters: Float? = null,
    val altitudeMeters: Double? = null,
    val locationProvider: String = "",
    val locationTimestampMs: Long = 0L
) {
    fun toJson(includeMotion: Boolean = true): JSONObject = JSONObject().apply {
        put("location_permission_granted", locationPermissionGranted)
        if (latitude != null && longitude != null) {
            put("latitude", latitude)
            put("longitude", longitude)
            put("accuracy_m", accuracyMeters?.toDouble() ?: JSONObject.NULL)
            put("altitude_m", altitudeMeters ?: JSONObject.NULL)
            put("provider", locationProvider)
            put("location_timestamp_ms", locationTimestampMs)
        } else {
            put("latitude", JSONObject.NULL)
            put("longitude", JSONObject.NULL)
            put("status", if (locationPermissionGranted) "sin_fijacion_gps" else "permiso_ubicacion_requerido")
        }
        if (includeMotion) {
            put("azimuth_deg", azimuthDeg.toDouble())
            put("cardinal", cardinal)
            put("pitch_deg", pitchDeg.toDouble())
            put("roll_deg", rollDeg.toDouble())
            put("has_compass", hasCompass)
            put("has_gyroscope", hasGyroscope)
            put("accel_ms2", JSONObject().put("x", accelX.toDouble()).put("y", accelY.toDouble()).put("z", accelZ.toDouble()))
            put("gyro_rads", JSONObject().put("x", gyroX.toDouble()).put("y", gyroY.toDouble()).put("z", gyroZ.toDouble()))
            put("steps", steps)
            put("sensors_active", active)
        }
    }
}

class DeviceSensorsEngine(private val context: Context) : SensorEventListener {
    private val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val cameraManager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val fusedLocationClient: FusedLocationProviderClient =
        LocationServices.getFusedLocationProviderClient(context)

    private val accelValues = FloatArray(3)
    private val magnetValues = FloatArray(3)
    private var hasAccel = false
    private var hasMagnet = false
    private var lastShakeAt = 0L
    private var shakeListenerActive = false
    private var uiSensorsActive = false
    private var onShakeCallback: (() -> Unit)? = null
    private var lastLocationFetchAtMs = 0L

    private val _state = MutableStateFlow(
        SensorSnapshot(
            hasCompass = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD) != null &&
                sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null,
            hasGyroscope = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE) != null,
            hasStepCounter = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) != null,
            locationPermissionGranted = hasLocationPermission()
        )
    )
    val state: StateFlow<SensorSnapshot> = _state.asStateFlow()

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasFineLocationPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * Reads cached GPS location via FusedLocationProviderClient (with LocationManager fallback),
     * or fetches a fresh balanced fix when older than [maxAgeMs] or [force] is true.
     * Strictly honors Android runtime permissions and never invents coordinates.
     */
    @SuppressLint("MissingPermission")
    suspend fun refreshLocation(
        force: Boolean = false,
        maxAgeMs: Long = 60_000L
    ): SensorSnapshot = withContext(Dispatchers.IO) {
        val permitted = hasLocationPermission()
        if (!permitted) {
            val updated = _state.value.copy(
                locationPermissionGranted = false,
                locationProvider = ""
            )
            _state.value = updated
            return@withContext updated
        }

        val now = System.currentTimeMillis()
        val cached = _state.value
        if (!force && cached.latitude != null && cached.longitude != null && now - lastLocationFetchAtMs < maxAgeMs) {
            return@withContext cached.copy(locationPermissionGranted = true)
        }

        val priority = if (hasFineLocationPermission()) {
            Priority.PRIORITY_BALANCED_POWER_ACCURACY
        } else {
            Priority.PRIORITY_LOW_POWER
        }

        var location: Location? = runCatching {
            withTimeoutOrNull(1_200L) {
                suspendCancellableCoroutine<Location?> { cont ->
                    fusedLocationClient.lastLocation
                        .addOnSuccessListener { loc -> if (cont.isActive) cont.resume(loc) }
                        .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                }
            }
        }.getOrNull()

        if (location == null || force || now - location.time > maxAgeMs) {
            val cts = CancellationTokenSource()
            val fresh = runCatching {
                withTimeoutOrNull(3_000L) {
                    suspendCancellableCoroutine<Location?> { cont ->
                        cont.invokeOnCancellation { cts.cancel() }
                        fusedLocationClient.getCurrentLocation(priority, cts.token)
                            .addOnSuccessListener { loc -> if (cont.isActive) cont.resume(loc) }
                            .addOnFailureListener { if (cont.isActive) cont.resume(null) }
                    }
                }
            }.getOrNull()
            if (fresh != null) location = fresh
        }

        if (location == null) {
            location = fallbackLastKnownLocation()
        }

        lastLocationFetchAtMs = now
        val updated = if (location != null) {
            _state.value.copy(
                locationPermissionGranted = true,
                latitude = location.latitude,
                longitude = location.longitude,
                accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
                altitudeMeters = if (location.hasAltitude()) location.altitude else null,
                locationProvider = location.provider ?: "fused",
                locationTimestampMs = if (location.time > 0L) location.time else now
            )
        } else {
            _state.value.copy(locationPermissionGranted = true)
        }
        _state.value = updated
        updated
    }

    @SuppressLint("MissingPermission")
    private fun fallbackLastKnownLocation(): Location? {
        if (!hasLocationPermission()) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = buildList {
            if (hasFineLocationPermission()) add(LocationManager.GPS_PROVIDER)
            add(LocationManager.NETWORK_PROVIDER)
            add(LocationManager.PASSIVE_PROVIDER)
        }
        return providers.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time }
    }

    fun setTorch(enabled: Boolean): Result<String> {
        return runCatching {
            val cameraId = cameraManager.cameraIdList.firstOrNull { id ->
                val chars = cameraManager.getCameraCharacteristics(id)
                chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                    chars.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
            } ?: return Result.failure(IllegalStateException("Linterna no disponible en este equipo."))
            cameraManager.setTorchMode(cameraId, enabled)
            _state.value = _state.value.copy(torchOn = enabled)
            if (enabled) "Linterna encendida, jefe." else "Linterna apagada, jefe."
        }
    }

    fun toggleTorch(): Result<String> = setTorch(!_state.value.torchOn)

    fun startUiSensors() {
        if (uiSensorsActive) return
        uiSensorsActive = true
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        _state.value = _state.value.copy(
            active = true,
            locationPermissionGranted = hasLocationPermission()
        )
    }

    fun stopUiSensors() {
        if (!uiSensorsActive) return
        uiSensorsActive = false
        if (!shakeListenerActive) {
            sensorManager.unregisterListener(this)
        }
        _state.value = _state.value.copy(active = false)
    }

    fun enableShakeDetection(onShake: () -> Unit) {
        onShakeCallback = onShake
        if (shakeListenerActive) return
        shakeListenerActive = true
        sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun disableShakeDetection() {
        shakeListenerActive = false
        onShakeCallback = null
        if (!uiSensorsActive) {
            sensorManager.unregisterListener(this)
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        val e = event ?: return
        when (e.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                System.arraycopy(e.values, 0, accelValues, 0, 3)
                hasAccel = true
                val g = sqrt(e.values[0] * e.values[0] + e.values[1] * e.values[1] + e.values[2] * e.values[2])
                if (shakeListenerActive && g > 21.5f) {
                    val now = System.currentTimeMillis()
                    if (now - lastShakeAt > 1800L) {
                        lastShakeAt = now
                        onShakeCallback?.invoke()
                    }
                }
                if (uiSensorsActive) {
                    val pitch = Math.toDegrees(atan2(-e.values[1].toDouble(), e.values[2].toDouble())).toFloat()
                    val roll = Math.toDegrees(atan2(e.values[0].toDouble(), sqrt((e.values[1] * e.values[1] + e.values[2] * e.values[2]).toDouble()))).toFloat()
                    _state.value = _state.value.copy(
                        pitchDeg = pitch,
                        rollDeg = roll,
                        accelX = e.values[0],
                        accelY = e.values[1],
                        accelZ = e.values[2]
                    )
                    updateOrientationIfReady()
                }
            }
            Sensor.TYPE_MAGNETIC_FIELD -> {
                System.arraycopy(e.values, 0, magnetValues, 0, 3)
                hasMagnet = true
                if (uiSensorsActive) updateOrientationIfReady()
            }
            Sensor.TYPE_GYROSCOPE -> {
                if (uiSensorsActive) {
                    _state.value = _state.value.copy(
                        gyroX = e.values[0],
                        gyroY = e.values[1],
                        gyroZ = e.values[2]
                    )
                }
            }
            Sensor.TYPE_STEP_COUNTER -> {
                _state.value = _state.value.copy(steps = e.values[0].toInt())
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun updateOrientationIfReady() {
        if (!hasAccel || !hasMagnet) return
        val r = FloatArray(9)
        val i = FloatArray(9)
        if (SensorManager.getRotationMatrix(r, i, accelValues, magnetValues)) {
            val orientation = FloatArray(3)
            SensorManager.getOrientation(r, orientation)
            val deg = ((Math.toDegrees(orientation[0].toDouble()) + 360.0) % 360.0).toFloat()
            val prev = _state.value.azimuthDeg
            if (abs(deg - prev) >= 1.2f || prev == 0f) {
                _state.value = _state.value.copy(
                    azimuthDeg = deg,
                    cardinal = degToCardinal(deg)
                )
            }
        }
    }

    private fun degToCardinal(deg: Float): String {
        val dirs = listOf("N", "NE", "E", "SE", "S", "SO", "O", "NO")
        val idx = (((deg + 22.5f) % 360f) / 45f).toInt().coerceIn(0, 7)
        return dirs[idx]
    }
}
