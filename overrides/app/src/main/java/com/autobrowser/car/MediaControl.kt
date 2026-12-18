package com.autobrowser.car

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import org.json.JSONArray

/**
 * Báo cho điện thoại/xe biết trang web đang phát nhạc, để nút ⏮ ⏯ ⏭ trên vô-lăng
 * và màn hình điều khiển được video YouTube đang mở.
 */
class MediaControl(context: Context, private val browser: CarBrowser) {

    private val handler = Handler(Looper.getMainLooper())
    private val session = MediaSession(context, "AutoBrowser")
    private var playing = false
    private var hasVideo = false
    private var title = ""

    private val poll = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 2000)
        }
    }

    init {
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = run(PLAY_JS)
            override fun onPause() = run(PAUSE_JS)
            override fun onStop() = run(PAUSE_JS)
            override fun onSkipToNext() = run(NEXT_JS)
            override fun onSkipToPrevious() = run(PREV_JS)
        })
        setState(false)
        handler.post(poll)
    }

    fun next() = run(NEXT_JS)
    fun previous() = run(PREV_JS)

    private fun run(js: String) {
        browser.webView?.evaluateJavascript(js, null)
        handler.postDelayed({ refresh() }, 700)
    }

    private fun refresh() {
        val wv = browser.webView ?: return
        wv.evaluateJavascript(STATUS_JS) { raw ->
            val s = try { JSONArray("[$raw]").optString(0, "") } catch (e: Exception) { "" }
            if (s.isEmpty() || s == "null") {
                if (hasVideo) {
                    hasVideo = false
                    setState(false)
                    session.isActive = false
                }
                return@evaluateJavascript
            }
            val isPlaying = s.startsWith("P")
            val t = s.substringAfter("|")
            if (!hasVideo) {
                hasVideo = true
                session.isActive = true
            }
            if (isPlaying != playing) setState(isPlaying)
            if (t != title) {
                title = t
                session.setMetadata(
                    MediaMetadata.Builder()
                        .putString(MediaMetadata.METADATA_KEY_TITLE, t.ifBlank { "Video" })
                        .putString(MediaMetadata.METADATA_KEY_ARTIST, "Auto Browser")
                        .build(),
                )
            }
        }
    }

    private fun setState(isPlaying: Boolean) {
        playing = isPlaying
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                        PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS,
                )
                .setState(
                    if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f,
                )
                .build(),
        )
    }

    fun release() {
        handler.removeCallbacksAndMessages(null)
        session.isActive = false
        session.release()
    }

    companion object {
        private const val STATUS_JS =
            "(function(){var v=document.querySelector('video');if(!v||!(v.currentSrc||v.src))return '';" +
                "return (v.paused?'p':'P')+'|'+document.title.replace(/ - YouTube$/,'');})()"
        private const val PLAY_JS = "(function(){var v=document.querySelector('video');if(v)v.play();})()"
        private const val PAUSE_JS = "(function(){var v=document.querySelector('video');if(v)v.pause();})()"

        /** Bài tiếp: nút ⏭ của trình phát YouTube, không có thì mở video đề xuất đầu tiên. */
        private const val NEXT_JS =
            "(function(){var b=document.querySelector('.ytp-next-button,.player-controls-next-button,button[aria-label*=\"tiếp theo\" i],button[aria-label*=\"Next\" i]');" +
                "if(b&&b.offsetParent!==null){b.click();return 'btn';}" +
                "var a=document.querySelector('ytd-compact-video-renderer a#thumbnail,ytd-watch-next-secondary-results-renderer a#thumbnail,ytm-compact-video-renderer a,ytm-video-with-context-renderer a');" +
                "if(a){a.click();return 'link';}return 'none';})()"

        /** Bài trước: đang phát quá 5 giây thì quay về đầu bài, không thì về video trước. */
        private const val PREV_JS =
            "(function(){var v=document.querySelector('video');if(v&&v.currentTime>5){v.currentTime=0;return;}history.back();})()"
    }
}
