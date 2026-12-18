package com.autobrowser.car

import android.graphics.Rect
import androidx.activity.OnBackPressedCallback
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.car.app.hardware.CarHardwareManager
import androidx.car.app.hardware.common.CarValue
import androidx.car.app.hardware.common.OnCarDataAvailableListener
import androidx.car.app.hardware.info.Speed
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.MessageInfo
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.autobrowser.R
import com.autobrowser.common.BrowserStore

/** Màn hình chính trên xe: trang web chiếm toàn màn hình, các nút điều khiển nổi bên trên. */
class BrowserScreen(carContext: CarContext) : Screen(carContext), SurfaceCallback {

    private val store = BrowserStore(carContext)
    private var status: String? = null

    val browser: CarBrowser = CarBrowser(carContext, store, BrowserEvents())

    /** Nhận sự kiện từ trình duyệt (tách riêng để tránh khai báo vòng). */
    private inner class BrowserEvents : CarBrowser.Listener {
        override fun onStateChanged() = invalidate()
        override fun onMessage(text: String) {
            if (text.isNotBlank()) CarToast.makeText(carContext, text, CarToast.LENGTH_LONG).show()
        }

        // Chạm vào ô tìm kiếm / ô nhập trên trang → mở ngay bàn phím của xe
        override fun onInputFocused(hint: String, value: String) {
            if (screenManager.top !== this@BrowserScreen) return
            screenManager.push(
                SearchScreen(
                    carContext, browser, store,
                    typeIntoPage = !browser.isYouTube,
                    onVoice = { listen() },
                    initialQuery = value,
                ),
            )
        }
    }

    val voice = VoiceSearch(carContext)

    private val speedListener = OnCarDataAvailableListener<Speed> { speed ->
        val kmh = readKmh(speed.displaySpeedMetersPerSecond) ?: readKmh(speed.rawSpeedMetersPerSecond)
        browser.moving = kmh != null && kmh > 3
    }

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(this@BrowserScreen)
                try {
                    carContext.getCarService(CarHardwareManager::class.java).carInfo
                        .addSpeedListener(ContextCompat.getMainExecutor(carContext), speedListener)
                } catch (e: Throwable) {
                    // Xe không gửi tốc độ: không che hình
                }
            }

            override fun onDestroy(owner: LifecycleOwner) {
                voice.stop()
                try {
                    carContext.getCarService(CarHardwareManager::class.java).carInfo.removeSpeedListener(speedListener)
                } catch (e: Throwable) {
                }
                carContext.getCarService(AppManager::class.java).setSurfaceCallback(null)
                browser.release()
            }
        })

        // Nút "quay lại" của xe: thoát toàn màn hình → lùi trang trước → thoát ứng dụng.
        carContext.onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!browser.goBack()) carContext.finishCarApp()
            }
        })
    }

    override fun onGetTemplate(): Template {
        return if (browser.isFullscreen) fullscreenTemplate() else normalTemplate()
    }

    /** Toàn màn hình (video YouTube): chỉ vài nút gọn. Chạm vào video = phát/dừng. */
    private fun fullscreenTemplate(): Template {
        val actions = ActionStrip.Builder()
            .addAction(titled("Thoát", R.drawable.ic_fullscreen_exit) { browser.exitFullscreen() })
            .addAction(titled("Phát/Dừng", R.drawable.ic_play_pause) { browser.playPause() })
            .addAction(titled("Nói", R.drawable.ic_mic) { browser.exitFullscreen(); listen() })
            .build()
        return NavigationTemplate.Builder()
            .setActionStrip(actions)
            .build()
    }

    private fun normalTemplate(): Template {
        // Nút lớn, có chữ: Tìm (bàn phím) · Nói (giọng nói) · Toàn màn hình · Menu
        val actions = ActionStrip.Builder()
            .addAction(titled("Tìm", R.drawable.ic_search) { openKeyboardSearch() })
            .addAction(titled("Nói", R.drawable.ic_mic) { listen() })
            .addAction(titled("Toàn màn hình", R.drawable.ic_fullscreen) { browser.enterVideoFullscreen() })
            .addAction(iconAction(R.drawable.ic_menu) {
                screenManager.push(MenuScreen(carContext, browser, store))
            })
            .build()

        // Thanh bên phải: PAN (kéo để cuộn), quay lại, tải lại/dừng.
        val mapActions = ActionStrip.Builder()
            .addAction(Action.PAN)
            .addAction(iconAction(R.drawable.ic_back) {
                if (!browser.goBack()) toast("Không còn trang trước")
            })
            .addAction(iconAction(if (browser.isLoading) R.drawable.ic_close else R.drawable.ic_refresh) {
                browser.reloadOrStop()
            })
            .build()

        val builder = NavigationTemplate.Builder()
            .setActionStrip(actions)
            .setMapActionStrip(mapActions)
            .setPanModeListener { }

        val msg = status
        if (msg != null) {
            builder.setNavigationInfo(MessageInfo.Builder(msg).build())
        } else if (browser.isLoading) {
            builder.setNavigationInfo(
                MessageInfo.Builder(carContext.getString(R.string.loading))
                    .setText(browser.title.ifBlank { browser.currentUrl }.ifBlank { " " })
                    .build(),
            )
        }
        return builder.build()
    }

    fun openKeyboardSearch() {
        screenManager.push(SearchScreen(carContext, browser, store, typeIntoPage = false, onVoice = { listen() }))
    }

    /** Tìm bằng giọng nói: đang ở YouTube thì tìm trên YouTube, còn lại tìm Google. */
    fun listen() {
        val onYouTube = browser.isYouTube
        status = "Đang mở micro…"
        invalidate()
        voice.start(
            onListening = {
                status = if (onYouTube) "Đang nghe… nói tên bài hát, video" else "Đang nghe… nói điều cần tìm"
                invalidate()
            },
            onResult = { text ->
                status = null
                browser.search(text, onYouTube)
                toast("Tìm: $text")
                invalidate()
            },
            onError = { message ->
                status = null
                CarToast.makeText(carContext, message, CarToast.LENGTH_LONG).show()
                invalidate()
            },
        )
    }

    private fun icon(res: Int) = CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()

    private fun iconAction(res: Int, onClick: () -> Unit): Action =
        Action.Builder().setIcon(icon(res)).setOnClickListener { onClick() }.build()

    private fun titled(title: String, res: Int, onClick: () -> Unit): Action =
        Action.Builder().setTitle(title).setIcon(icon(res)).setOnClickListener { onClick() }.build()

    private fun toast(text: String) = CarToast.makeText(carContext, text, CarToast.LENGTH_SHORT).show()

    private fun readKmh(value: CarValue<Float>): Int? {
        val v = value.value
        return if (value.status == CarValue.STATUS_SUCCESS && v != null) (v * 3.6f).toInt() else null
    }

    // ------------------------------------------------------ SurfaceCallback

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        val surface = surfaceContainer.surface ?: return
        browser.onSurfaceAvailable(surface, surfaceContainer.width, surfaceContainer.height, surfaceContainer.dpi)
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) = browser.onSurfaceDestroyed()

    override fun onVisibleAreaChanged(visibleArea: Rect) = browser.onVisibleAreaChanged(visibleArea)

    override fun onStableAreaChanged(stableArea: Rect) {}

    override fun onScroll(distanceX: Float, distanceY: Float) = browser.scroll(distanceX, distanceY)

    override fun onFling(velocityX: Float, velocityY: Float) = browser.fling(velocityX, velocityY)

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) = browser.scale(scaleFactor)

    override fun onClick(x: Float, y: Float) = browser.click(x, y)
}
