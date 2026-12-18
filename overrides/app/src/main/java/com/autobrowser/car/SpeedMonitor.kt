package com.autobrowser.car

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.car.app.CarContext
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Speed
import androidx.core.content.ContextCompat

/**
 * Biết xe đang đứng yên hay đang chạy.
 * Nguồn 1: tốc độ do xe gửi qua Android Auto (cần quyền CAR_SPEED).
 * Nguồn 2 (dự phòng): tốc độ GPS của điện thoại (cần quyền vị trí).
 * Không có nguồn nào → "chưa rõ" → app không mở bàn phím riêng (an toàn).
 */
class SpeedMonitor(private val carContext: CarContext, private val onChange: () -> Unit) {

    enum class Source { CAR, GPS, NONE }

    companion object {
        const val PERM_CAR_SPEED = "com.google.android.gms.permission.CAR_SPEED"
        private const val CAR_FRESH_MS = 4000L
        private const val GPS_FRESH_MS = 5000L

        /** Dòng trạng thái gần nhất, để màn Cài đặt hiển thị. */
        @Volatile var lastStatus: String = "Chưa có dữ liệu tốc độ"
            private set
    }

    private val ui = Handler(Looper.getMainLooper())
    private var carKmh: Int? = null
    private var carAt = 0L
    private var gpsKmh: Int? = null
    private var gpsAt = 0L
    private var carListening = false
    private var gpsListening = false
    private var running = false

    var source = Source.NONE
        private set
    var kmh: Int? = null
        private set
    val known: Boolean get() = source != Source.NONE
    var moving = false
        private set

    fun hasCarPermission() = granted(PERM_CAR_SPEED)
    fun hasGpsPermission() = granted(Manifest.permission.ACCESS_FINE_LOCATION)
    fun missingPermissions(): List<String> = buildList {
        if (!hasCarPermission()) add(PERM_CAR_SPEED)
        if (!hasGpsPermission()) add(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private fun granted(p: String) =
        ContextCompat.checkSelfPermission(carContext, p) == PackageManager.PERMISSION_GRANTED

    private val carListener = OnCarDataAvailableListener<Speed> { speed ->
        val v = read(speed.displaySpeedMetersPerSecond) ?: read(speed.rawSpeedMetersPerSecond)
        if (v != null) { carKmh = v; carAt = SystemClock.elapsedRealtime() }
        evaluate()
    }

    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            if (location.hasSpeed()) {
                gpsKmh = (location.speed * 3.6f).toInt()
                gpsAt = SystemClock.elapsedRealtime()
                evaluate()
            }
        }
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) { evaluate() }
        @Deprecated("Deprecated in Java")
        override fun onStatusChanged(provider: String?, status: Int, extras: android.os.Bundle?) {}
    }

    private val tick = object : Runnable {
        override fun run() {
            evaluate()
            if (running) ui.postDelayed(this, 1000)
        }
    }

    fun start() {
        running = true
        startCar()
        startGps()
        ui.removeCallbacks(tick)
        ui.post(tick)
    }

    fun stop() {
        running = false
        ui.removeCallbacks(tick)
        if (carListening) try {
            carContext.getCarService(CarHardwareManager::class.java).carInfo.removeSpeedListener(carListener)
        } catch (e: Throwable) {}
        carListening = false
        if (gpsListening) try {
            carContext.getSystemService(LocationManager::class.java)?.removeUpdates(gpsListener)
        } catch (e: Throwable) {}
        gpsListening = false
    }

    /** Xin các quyền còn thiếu (hiện hộp thoại trên điện thoại), rồi bật lại theo dõi. */
    fun requestPermissions(done: () -> Unit) {
        val missing = missingPermissions()
        if (missing.isEmpty()) { done(); return }
        try {
            carContext.requestPermissions(missing) { _, _ ->
                start()
                // chờ một chút để có số liệu đầu tiên
                ui.postDelayed({ done() }, 1500)
            }
        } catch (e: Throwable) {
            done()
        }
    }

    private fun startCar() {
        if (carListening || !hasCarPermission()) return
        try {
            carContext.getCarService(CarHardwareManager::class.java).carInfo
                .addSpeedListener(ContextCompat.getMainExecutor(carContext), carListener)
            carListening = true
        } catch (e: Throwable) {
            carListening = false
        }
    }

    @SuppressLint("MissingPermission")
    private fun startGps() {
        if (gpsListening || !hasGpsPermission()) return
        val lm = carContext.getSystemService(LocationManager::class.java) ?: return
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, gpsListener, Looper.getMainLooper())
                gpsListening = true
            }
        } catch (e: Throwable) {
            gpsListening = false
        }
    }

    private fun evaluate() {
        val now = SystemClock.elapsedRealtime()
        val car = carKmh?.takeIf { now - carAt < CAR_FRESH_MS }
        val gps = gpsKmh?.takeIf { now - gpsAt < GPS_FRESH_MS }
        val (src, v) = when {
            car != null -> Source.CAR to car
            gps != null -> Source.GPS to gps
            else -> Source.NONE to null
        }
        // GPS hơi dao động khi đứng yên nên ngưỡng cao hơn một chút
        val nowMoving = when (src) {
            Source.CAR -> v!! > 3
            Source.GPS -> v!! > 6
            Source.NONE -> false
        }
        // Quyền có thể vừa được cấp trên điện thoại → tự bật nguồn còn thiếu
        if (running && !carListening) startCar()
        if (running && !gpsListening) startGps()
        lastStatus = statusText(src, v)
        if (src != source || v != kmh || nowMoving != moving) {
            source = src; kmh = v; moving = nowMoving
            onChange()
        }
    }

    private fun statusText(src: Source, v: Int?): String = when (src) {
        Source.CAR -> "Tốc độ: $v km/h (từ xe)"
        Source.GPS -> "Tốc độ: $v km/h (GPS điện thoại)"
        Source.NONE -> when {
            missingPermissions().isNotEmpty() -> "Chưa cấp quyền tốc độ/vị trí – chạm để cấp"
            !gpsEnabled() -> "Xe không gửi tốc độ, GPS điện thoại đang tắt"
            else -> "Đang chờ tốc độ từ xe / GPS…"
        }
    }

    private fun gpsEnabled() = try {
        carContext.getSystemService(LocationManager::class.java)?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
    } catch (e: Throwable) { false }

    private fun read(value: CarValue<Float>): Int? {
        val v = value.value
        return if (value.status == CarValue.STATUS_SUCCESS && v != null) (v * 3.6f).toInt() else null
    }
}
