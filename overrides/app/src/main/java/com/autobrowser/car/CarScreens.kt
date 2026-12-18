package com.autobrowser.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.ItemList
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import com.autobrowser.R
import com.autobrowser.common.BrowserStore
import com.autobrowser.common.PageEntry
import com.autobrowser.common.WebSetup

// ---------------------------------------------------------------- helpers

private fun Screen.icon(res: Int): CarIcon =
    CarIcon.Builder(IconCompat.createWithResource(carContext, res)).build()

private fun Screen.row(title: String, text: String? = null, iconRes: Int? = null, onClick: () -> Unit): Row {
    val b = Row.Builder().setTitle(title.ifBlank { " " }.take(120)).setOnClickListener { onClick() }
    if (!text.isNullOrBlank()) b.addText(text.take(160))
    if (iconRes != null) b.setImage(icon(iconRes))
    return b.build()
}

private fun Screen.listLimit(): Int = try {
    carContext.getCarService(ConstraintManager::class.java)
        .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
} catch (e: Exception) {
    6
}

private fun Screen.toast(text: String) =
    CarToast.makeText(carContext, text, CarToast.LENGTH_SHORT).show()

// ------------------------------------------------------------ Search / URL

/**
 * Ô nhập địa chỉ / tìm kiếm (giống thanh địa chỉ của Chrome), dùng bàn phím của xe.
 * typeIntoPage = true: chữ nhập sẽ được điền vào ô đang chọn trên trang web.
 * Lưu ý: hầu hết xe chỉ cho phép dùng bàn phím khi xe đang đỗ.
 */
class SearchScreen(
    carContext: CarContext,
    private val browser: CarBrowser,
    private val store: BrowserStore,
    private val typeIntoPage: Boolean,
    private val onVoice: (() -> Unit)? = null,
    initialQuery: String = "",
) : Screen(carContext) {

    private var query = initialQuery

    override fun onGetTemplate(): Template {
        val callback = object : SearchTemplate.SearchCallback {
            override fun onSearchTextChanged(searchText: String) {
                query = searchText
                if (!typeIntoPage) invalidate()
            }

            override fun onSearchSubmitted(searchText: String) = submit(searchText)
        }

        val builder = SearchTemplate.Builder(callback)
            .setHeaderAction(Action.BACK)
            .setShowKeyboardByDefault(true)
            .setInitialSearchText(query)
            .setSearchHint(
                when {
                    typeIntoPage -> carContext.getString(R.string.type_hint)
                    browser.isYouTube -> "Tìm bài hát, video trên YouTube"
                    else -> carContext.getString(R.string.search_hint)
                },
            )

        val items = ItemList.Builder()
        if (typeIntoPage) {
            if (query.isNotBlank()) {
                items.addItem(row("Điền và gửi: $query") { submit(query) })
                items.addItem(row("Chỉ điền, không gửi") {
                    browser.typeIntoPage(query, submit = false); screenManager.popToRoot()
                })
            } else if (onVoice != null) {
                items.addItem(row("Nói thay vì gõ", "Bàn phím của xe chỉ dùng được khi xe ở số P") {
                    screenManager.popToRoot()
                    onVoice.invoke()
                })
            } else {
                items.setNoItemsMessage("Chạm vào ô trên trang web trước, rồi nhập chữ ở đây")
            }
        } else {
            val limit = listLimit()
            val q = query.trim()
            var used = 0
            val onYouTube = browser.isYouTube
            if (q.isNotEmpty()) {
                if (WebSetup.looksLikeAddress(q)) {
                    items.addItem(row("Mở $q") { open(q) }); used++
                } else if (onYouTube) {
                    items.addItem(row("Tìm trên YouTube: $q") { searchIn(q, youtube = true) })
                    items.addItem(row("Tìm trên Google: $q") { searchIn(q, youtube = false) })
                    used += 2
                } else {
                    items.addItem(row("Tìm trên Google: $q") { searchIn(q, youtube = false) })
                    items.addItem(row("Tìm trên YouTube: $q") { searchIn(q, youtube = true) })
                    used += 2
                }
            } else if (onVoice != null) {
                items.addItem(row("Tìm bằng giọng nói", "Bàn phím của xe chỉ dùng được khi xe ở số P") {
                    screenManager.popToRoot()
                    onVoice.invoke()
                })
                used++
            }
            store.suggestions(q, (limit - used).coerceAtLeast(0)).forEach { e ->
                items.addItem(row(e.label, e.url) { open(e.url) })
            }
            if (q.isEmpty() && onVoice == null && store.suggestions("", 1).isEmpty()) {
                items.setNoItemsMessage("Nhập địa chỉ web hoặc từ khoá cần tìm")
            }
        }
        return builder.setItemList(items.build()).build()
    }

    private fun submit(text: String) {
        if (text.isBlank()) return
        if (typeIntoPage) {
            browser.typeIntoPage(text, submit = true)
            screenManager.popToRoot()
        } else {
            searchIn(text, youtube = browser.isYouTube)
        }
    }

    private fun searchIn(text: String, youtube: Boolean) {
        browser.search(text, onYouTube = youtube)
        screenManager.popToRoot()
    }

    private fun open(input: String) {
        browser.load(input)
        screenManager.popToRoot()
    }
}

// ------------------------------------------------------------------- Menu

class MenuScreen(
    carContext: CarContext,
    private val browser: CarBrowser,
    private val store: BrowserStore,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val url = browser.currentUrl
        val bookmarked = store.isBookmarked(url)
        val items = ItemList.Builder()
            .addItem(row("YouTube", "Mở YouTube, tìm bằng 🔍 hoặc 🎤", R.drawable.ic_play_pause) {
                browser.load("https://m.youtube.com/"); screenManager.pop()
            })
            .addItem(row("Trang chủ", store.homeUrl, R.drawable.ic_home) {
                browser.load(store.homeUrl); screenManager.pop()
            })
            .addItem(row(if (bookmarked) "Bỏ dấu trang này" else "Thêm dấu trang", browser.title, R.drawable.ic_star) {
                if (url.isNotBlank()) {
                    val now = store.toggleBookmark(browser.title, url)
                    toast(if (now) "Đã thêm dấu trang" else "Đã bỏ dấu trang")
                }
                invalidate()
            })
            .addItem(row("Dấu trang & lịch sử", iconRes = R.drawable.ic_history) {
                screenManager.push(PageListScreen(carContext, browser, store))
            })
            .addItem(row("Gõ chữ vào ô trên trang", iconRes = R.drawable.ic_keyboard) {
                screenManager.push(SearchScreen(carContext, browser, store, typeIntoPage = true))
            })
            .addItem(row("Cài đặt", iconRes = R.drawable.ic_settings) {
                screenManager.push(SettingsScreen(carContext, browser, store))
            })
            .build()

        return ListTemplate.Builder()
            .setTitle("Menu")
            .setHeaderAction(Action.BACK)
            .setSingleList(items)
            .build()
    }
}

// ------------------------------------------------ Bookmarks + history

class PageListScreen(
    carContext: CarContext,
    private val browser: CarBrowser,
    private val store: BrowserStore,
) : Screen(carContext) {

    private var showHistory = false

    override fun onGetTemplate(): Template {
        val limit = listLimit()
        val items = ItemList.Builder()
        items.addItem(row(
            if (showHistory) "Xem dấu trang" else "Xem lịch sử",
            iconRes = if (showHistory) R.drawable.ic_star else R.drawable.ic_history,
        ) { showHistory = !showHistory; invalidate() })

        val entries: List<PageEntry> = if (showHistory) store.history() else store.bookmarks()
        entries.take((limit - 1).coerceAtLeast(0)).forEach { e ->
            items.addItem(row(e.label, e.url) {
                browser.load(e.url); screenManager.popToRoot()
            })
        }
        if (entries.isEmpty()) {
            items.addItem(row(if (showHistory) "Chưa có lịch sử" else "Chưa có dấu trang") {})
        }

        return ListTemplate.Builder()
            .setTitle(if (showHistory) "Lịch sử" else "Dấu trang")
            .setHeaderAction(Action.BACK)
            .setSingleList(items.build())
            .build()
    }
}

// ---------------------------------------------------------------- Settings

class SettingsScreen(
    carContext: CarContext,
    private val browser: CarBrowser,
    private val store: BrowserStore,
) : Screen(carContext) {

    override fun onGetTemplate(): Template {
        val steps = BrowserStore.TEXT_ZOOM_STEPS
        val items = ItemList.Builder()
            .addItem(row("Trang tiếp theo") {
                if (browser.goForward()) screenManager.popToRoot() else toast("Không có trang tiếp theo")
            })
            .addItem(row(
                "Bàn phím lớn của app: ${if (CarKeyboard.isEnabled(carContext)) "Bật" else "Tắt"}",
                SpeedMonitor.lastStatus,
            ) {
                val on = !CarKeyboard.isEnabled(carContext)
                CarKeyboard.setEnabled(carContext, on)
                val missing = listOf(SpeedMonitor.PERM_CAR_SPEED, android.Manifest.permission.ACCESS_FINE_LOCATION).filter {
                    androidx.core.content.ContextCompat.checkSelfPermission(carContext, it) != android.content.pm.PackageManager.PERMISSION_GRANTED
                }
                if (on && missing.isNotEmpty()) {
                    toast("Hãy nhìn điện thoại: cho phép Tốc độ xe và Vị trí")
                    try { carContext.requestPermissions(missing) { _, _ -> invalidate() } } catch (e: Throwable) {}
                }
                invalidate()
            })
            .addItem(row("Cỡ chữ: ${store.textZoom}%", "Chạm để đổi") {
                val i = steps.indexOf(store.textZoom)
                browser.setTextZoom(steps[(i + 1) % steps.size]); invalidate()
            })
            .addItem(row("Chế độ máy tính: ${if (store.desktopMode) "Bật" else "Tắt"}", "Hiển thị trang như trên máy tính") {
                browser.setDesktopMode(!store.desktopMode); invalidate()
            })
            .addItem(row("Đặt trang hiện tại làm trang chủ", browser.currentUrl) {
                if (browser.currentUrl.isNotBlank()) {
                    store.homeUrl = browser.currentUrl; toast("Đã đặt làm trang chủ"); invalidate()
                }
            })
            .addItem(row("Xoá lịch sử, cookie và bộ nhớ đệm") {
                browser.clearData(); toast("Đã xoá dữ liệu duyệt web")
            })
            .build()

        return ListTemplate.Builder()
            .setTitle("Cài đặt")
            .setHeaderAction(Action.BACK)
            .setSingleList(items)
            .build()
    }
}
