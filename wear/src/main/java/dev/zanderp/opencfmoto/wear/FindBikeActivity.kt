// SPDX-License-Identifier: AGPL-3.0-or-later
// Part of RideScreen AA (fork of OpenCfMoto). Free software under the GNU AGPL v3 or later.
package dev.zanderp.opencfmoto.wear

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import java.util.Locale

/**
 * "Where's my bike?" on the watch: an arrow pointing at the parked bike plus the distance, from the
 * watch's own GPS and compass (works with the phone in a bag). Tap the pill for walking directions.
 */
class FindBikeActivity : ComponentActivity(), SensorEventListener {

    // What the screen shows (Compose reads these).
    private var distText by mutableStateOf("--")
    private var subText by mutableStateOf("")
    private var arrowAlpha by mutableFloatStateOf(0.3f)
    private var arrowRotation by mutableFloatStateOf(0f)
    private var arrowVisible by mutableStateOf(true)
    private var hasSpot by mutableStateOf(false)

    private var target: Location? = null
    private var savedAt = 0L
    private var here: Location? = null
    private var azimuth = Float.NaN
    private var smoothed = Float.NaN
    private var declination = 0f

    private val sensors by lazy { getSystemService(SensorManager::class.java) }
    private val lm by lazy { getSystemService(LocationManager::class.java) }
    private val rot = FloatArray(9)
    private val ori = FloatArray(3)

    private val gps = LocationListener { l ->
        here = l
        declination = GeomagneticField(l.latitude.toFloat(), l.longitude.toFloat(), l.altitude.toFloat(), l.time).declination
        render()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // Your bike, dimmed, behind the arrow.
        val photo = PhoneLink.bikePhotoFile(this).takeIf { it.exists() }
            ?.let { android.graphics.BitmapFactory.decodeFile(it.absolutePath) }?.asImageBitmap()
        subText = getString(R.string.find_waiting_gps)
        val spot = PhoneLink.parked(this)
        hasSpot = spot != null
        setContent {
            WatchTheme {
                FindBikeScreen(
                    photo = photo, dist = distText, sub = subText, arrowAlpha = arrowAlpha,
                    arrowRotation = arrowRotation, arrowVisible = arrowVisible, showMaps = hasSpot,
                    onMaps = { openMaps() },
                )
            }
        }
        if (spot == null) {
            distText = "—"
            subText = getString(R.string.find_none)
            arrowVisible = false
            return
        }
        target = Location("parked").apply { latitude = spot.first; longitude = spot.second }
        savedAt = spot.third
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 1)
        }
    }

    private fun openMaps() {
        val spot = PhoneLink.parked(this) ?: return
        val uri = Uri.parse("google.navigation:q=${spot.first},${spot.second}&mode=w")
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${spot.first},${spot.second}?q=${spot.first},${spot.second}")))
            } catch (_: Exception) {
                android.widget.Toast.makeText(this, R.string.parked_no_maps, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        startGps()
    }

    override fun onResume() {
        super.onResume()
        if (target == null) return
        sensors?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensors?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        startGps()
        render()
    }

    override fun onPause() {
        super.onPause()
        sensors?.unregisterListener(this)
        try { lm?.removeUpdates(gps) } catch (_: Exception) {}
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        // Approximate-only is allowed too: rougher distance, but the arrow still works.
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED &&
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) return
        val m = lm ?: return
        // Fused first (the phone's fix when it's near), the watch's own GPS as well.
        for (p in listOf("fused", LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)) {
            try {
                if (m.allProviders.contains(p)) m.requestLocationUpdates(p, 2_000L, 1f, gps, Looper.getMainLooper())
            } catch (_: Exception) {
            }
        }
        for (p in listOf("fused", LocationManager.GPS_PROVIDER)) {
            try {
                m.getLastKnownLocation(p)?.takeIf { System.currentTimeMillis() - it.time < 120_000 }?.let { gps.onLocationChanged(it) }
            } catch (_: Exception) {
            }
        }
    }

    override fun onSensorChanged(e: SensorEvent) {
        if (e.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        SensorManager.getRotationMatrixFromVector(rot, e.values)
        SensorManager.getOrientation(rot, ori)
        azimuth = ((Math.toDegrees(ori[0].toDouble()).toFloat() + declination) + 360f) % 360f
        render()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun render() {
        val t = target ?: return
        val h = here
        val ago = android.text.format.DateUtils.getRelativeTimeSpanString(
            savedAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
        )
        if (h == null) {
            distText = "--"
            subText = getString(R.string.find_waiting_gps) + "\n" + getString(R.string.find_parked_ago, ago)
            arrowAlpha = 0.3f
            return
        }
        val meters = h.distanceTo(t)
        distText = when {
            meters < 1000 -> "${(meters / 5).toInt() * 5} m"
            else -> String.format(Locale.getDefault(), "%.1f km", meters / 1000f)
        }
        val acc = if (h.hasAccuracy()) h.accuracy.toInt() else 0
        subText = when {
            meters <= maxOf(15f, acc.toFloat()) -> getString(R.string.find_here)
            else -> getString(R.string.find_parked_ago, ago) + if (acc > 0) " · ±$acc m" else ""
        }
        if (azimuth.isNaN()) {
            arrowAlpha = 0.3f
            return
        }
        arrowAlpha = 1f
        val target = (h.bearingTo(t) - azimuth + 360f) % 360f
        // Smooth the needle and take the short way round (no 359° → 1° spins).
        smoothed = if (smoothed.isNaN()) target else {
            var d = target - smoothed
            if (d > 180) d -= 360f
            if (d < -180) d += 360f
            (smoothed + d * 0.25f + 360f) % 360f
        }
        arrowRotation = smoothed
    }
}

@androidx.compose.runtime.Composable
private fun FindBikeScreen(
    photo: androidx.compose.ui.graphics.ImageBitmap?,
    dist: String,
    sub: String,
    arrowAlpha: Float,
    arrowRotation: Float,
    arrowVisible: Boolean,
    showMaps: Boolean,
    onMaps: () -> Unit,
) {
    AppScaffold {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (photo != null) {
                Image(photo, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.68f)))
            }
            ScreenScaffold(timeText = { TimeText() }) { _ ->
                Box(Modifier.fillMaxSize()) {
                Column(
                    Modifier.fillMaxSize().padding(horizontal = 40.dp).padding(top = 30.dp, bottom = 20.dp), // round screen: narrower lines low down
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(R.string.find_title), color = WatchColors.Gold, fontSize = 11.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1,
                    )
                    if (arrowVisible) Image(
                        painter = painterResource(R.drawable.ic_compass_arrow),
                        contentDescription = stringResource(R.string.find_title),
                        modifier = Modifier.padding(top = 2.dp).size(60.dp)
                            .alpha(if (arrowVisible) arrowAlpha else 0f).rotate(arrowRotation),
                    )
                    // No spot yet: no empty arrow and dash, only the sentence (design review 21 Dec: it was clipped).
                    if (arrowVisible || dist != "--") Num(dist, 30, WatchColors.PillText)
                    Text(sub, color = WatchColors.Secondary, fontSize = 12.sp, textAlign = TextAlign.Center, maxLines = 3, lineHeight = 14.sp)
                }
                if (showMaps) {
                    EdgeButton(onClick = onMaps, modifier = Modifier.align(Alignment.BottomCenter), buttonSize = EdgeButtonSize.Small) {
                        Text(stringResource(R.string.find_maps), maxLines = 1)
                    }
                }
                }
            }
        }
    }
}
