package com.autobrowser.car

import android.graphics.Rect
import android.widget.FrameLayout
import android.os.Handler
import android.os.Looper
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
import org.json.JSONArray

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
        override fun onInputFocused(hint: String, value: String) = openInputSearch(value)
    }

    val voice = VoiceSearch(carContext)
    private val media = MediaControl(carContext, browser)
    private val ui = Handler(Looper.getMainLooper())

    // ---- Bàn phím lớn của app (chỉ khi xe đứng yên) ----
    private var speedKnown = false
    private var moving = false
    private var typeIntoPageTarget = false
    private val keyboard = CarKeyboard(
        onSubmit = { q -> submitTyped(q) },
        onClose = { closeKeyboard() },
    )

    /** Mở chỗ gõ chữ: bàn phím lớn của app nếu bật và xe đứng yên, không thì bàn phím Android Auto. */
    private fun openTyping(initial: String, intoPage: Boolean) {
        if (CarKeyboard.isEnabled(carContext) && speedKnown && !moving) {
            val wv = browser.webView
            val root = wv?.parent as? FrameLayout
            if (wv != null && root != null) {
                if (browser.isFullscreen) browser.exitFullscreen()
                typeIntoPageTarget = intoPage
                val hint = if (!intoPage && browser.isYouTube) "Tìm bài hát, video trên YouTube…" else if (intoPage) "Nhập chữ…" else "Tìm trên Google hoặc nhập địa chỉ…"
                keyboard.show(root, Rect(wv.left, wv.top, wv.right, wv.bottom), initial, hint)
                invalidate()
                return
            }
        }
        if (CarKeyboard.isEnabled(carContext) && moving) toast("Xe đang chạy: bàn phím tạm ẩn, hãy dùng Nói")
        else if (CarKeyboard.isEnabled(carContext) && !speedKnown) toast("Xe chưa gửi tốc độ nên dùng bàn phím Android Auto")
        screenManager.push(
            SearchScreen(carContext, browser, store, typeIntoPage = intoPage, onVoice = { listen() }, initialQuery = initial),
        )
    }

    private fun submitTyped(q: String) {
        closeKeyboard()
        if (q.isBlank()) return
        if (typeIntoPageTarget) browser.typeIntoPage(q, submit = true) else browser.search(q)
    }

    private fun closeKeyboard() {
        if (!keyboard.isShown) return
        keyboard.hide()
        invalidate()
    }

    /** Mở bàn phím lớn của xe để nhập vào ô vừa chạm trên trang. */
    private fun openInputSearch(value: String) {
        if (screenManager.top !== this || browser.isFullscreen || keyboard.isShown) return
        openTyping(value, intoPage = !browser.isYouTube)
    }

    /** Sau mỗi lần chạm: nếu vừa chạm vào ô nhập chữ trên trang thì mở bàn phím của xe. */
    private fun checkFocusedInput() {
        if (screenManager.top !== this || browser.isFullscreen || keyboard.isShown) return
        browser.webView?.evaluateJavascript(FOCUS_CHECK_JS) { raw ->
            val s = try { JSONArray("[$raw]").optString(0, "") } catch (e: Exception) { "" }
            if (s.startsWith("1|")) {
                browser.webView?.evaluateJavascript("document.activeElement&&document.activeElement.blur();", null)
                openInputSearch(s.substringAfter("1|"))
            }
        }
    }

    private val speedListener = OnCarDataAvailableListener<Speed> { speed ->
        val kmh = readKmh(speed.displaySpeedMetersPerSecond) ?: readKmh(speed.rawSpeedMetersPerSecond)
        speedKnown = kmh != null
        moving = kmh != null && kmh > 3
        browser.moving = moving
        if (moving && keyboard.isShown) {
            closeKeyboard()
            toast("Xe đang chạy: đã ẩn bàn phím, hãy dùng Nói")
        }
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
                ui.removeCallbacksAndMessages(null)
                keyboard.hide()
                media.release()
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
                if (keyboard.isShown) { closeKeyboard(); return }
                if (!browser.goBack()) carContext.finishCarApp()
            }
        })
    }

    override fun onGetTemplate(): Template {
        if (keyboard.isShown) return keyboardTemplate()
        return if (browser.isFullscreen) fullscreenTemplate() else normalTemplate()
    }

    /** Khi bàn phím lớn đang mở: chỉ nút Đóng và Nói. */
    private fun keyboardTemplate(): Template {
        val actions = ActionStrip.Builder()
            .addAction(titled("Đóng bàn phím", R.drawable.ic_close) { closeKeyboard() })
            .addAction(titled("Nói", R.drawable.ic_mic) { closeKeyboard(); listen() })
            .build()
        return NavigationTemplate.Builder().setActionStrip(actions).build()
    }

    /** Toàn màn hình (video YouTube): chỉ vài nút gọn. Chạm vào video = phát/dừng. */
    private fun fullscreenTemplate(): Template {
        val actions = ActionStrip.Builder()
            .addAction(titled("Thoát", R.drawable.ic_fullscreen_exit) { browser.exitFullscreen() })
            .addAction(titled("Phát/Dừng", R.drawable.ic_play_pause) { browser.playPause() })
            .addAction(titled("Bài sau", R.drawable.ic_skip_next) { media.next() })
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
            .addAction(iconAction(R.drawable.ic_skip_next) { media.next() })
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

    fun openKeyboardSearch() = openTyping("", intoPage = false)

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
                // Không nhận được giọng nói qua điện thoại → mở ô tìm kiếm của Android Auto,
                // nơi có nút micro của chính Android Auto (dùng được cả khi đang lái).
                if (!message.startsWith("Hãy nhìn điện thoại") && screenManager.top === this) {
                    screenManager.push(SearchScreen(carContext, browser, store, typeIntoPage = false, onVoice = null))
                }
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

    override fun onScroll(distanceX: Float, distanceY: Float) {
        if (!keyboard.isShown) browser.scroll(distanceX, distanceY)
    }

    override fun onFling(velocityX: Float, velocityY: Float) = browser.fling(velocityX, velocityY)

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) = browser.scale(scaleFactor)

    override fun onClick(x: Float, y: Float) {
        if (keyboard.dispatchClick(x, y)) return
        browser.click(x, y)
        ui.removeCallbacksAndMessages(FOCUS_TOKEN)
        ui.postAtTime({ checkFocusedInput() }, FOCUS_TOKEN, android.os.SystemClock.uptimeMillis() + 450)
    }

    companion object {
        private val FOCUS_TOKEN = Any()
        private const val FOCUS_CHECK_JS =
            "(function(){var t=document.activeElement;" +
                "var ed=t&&(t.isContentEditable||t.tagName==='TEXTAREA'||(t.tagName==='INPUT'&&!/^(button|submit|checkbox|radio|file|image|reset|hidden|range|color)$/i.test(t.type)));" +
                "return ed?'1|'+(t.value||''):'0';})()"
    }
}
