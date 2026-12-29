package com.smartprompter.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class FloatingPrompterServiceTest {

    private lateinit var controller: ServiceController<FloatingPrompterService>
    private lateinit var service: FloatingPrompterService
    private lateinit var floatView: View

    private val script = buildString {
        repeat(100) { i ->
            append("悬浮第").append(i + 1).append("句：**重要提醒**确保悬浮窗半屏回退与AI跟读流畅稳定。\n")
        }
    }

    @Before
    fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        controller = Robolectric.buildService(FloatingPrompterService::class.java)
        controller.create()
        service = controller.get()

        val intent = Intent(app, FloatingPrompterService::class.java)
            .putExtra(FloatingPrompterService.EXTRA_SCRIPT, script)
        controller.startCommand(0, 0)
        service.onStartCommand(intent, 0, 1)

        val field = FloatingPrompterService::class.java.getDeclaredField("floatView")
        field.isAccessible = true
        floatView = field.get(service) as View
        assertNotNull(floatView)

        val paramsField = FloatingPrompterService::class.java.getDeclaredField("params")
        paramsField.isAccessible = true
        val lp = paramsField.get(service) as android.view.WindowManager.LayoutParams
        lp.width = 900
        lp.height = 600
        val wm = service.getSystemService(android.content.Context.WINDOW_SERVICE) as android.view.WindowManager
        wm.updateViewLayout(floatView, lp)

        floatView.measure(
            View.MeasureSpec.makeMeasureSpec(900, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY)
        )
        floatView.layout(0, 0, 900, 600)
        shadowOf(app.mainLooper).idleFor(100, TimeUnit.MILLISECONDS)
    }

    @After
    fun tearDown() {
        try {
            controller.destroy()
        } catch (_: Throwable) {
        } finally {
            ShadowChoreographer.reset()
        }
    }

    private fun getCurrentScrollY(): Float {
        val f = FloatingPrompterService::class.java.getDeclaredField("currentScrollY")
        f.isAccessible = true
        return f.getFloat(service)
    }

    private fun setCurrentScrollY(y: Float) {
        val f = FloatingPrompterService::class.java.getDeclaredField("currentScrollY")
        f.isAccessible = true
        f.setFloat(service, y)
    }

    @Test
    fun floatWindow_hudIsTranslucentAndBackHalfWorks() {
        val hud = floatView.findViewById<TextView>(R.id.tvFloatHud)
        val btnBackHalf = floatView.findViewById<Button>(R.id.btnFloatBackHalf)
        assertFalse(hud.isClickable)

        // At top -> clear top indicator
        btnBackHalf.performClick()
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(150, TimeUnit.MILLISECONDS)
        assertEquals(View.VISIBLE, hud.visibility)
        assertTrue("Float HUD must be subtle (<= 0.55f, was ${hud.alpha})", hud.alpha <= 0.55f)
        assertTrue(hud.text.toString().contains("顶部"))

        // Scrolled down -> btnFloatBackHalf rolls back ~half viewport
        setCurrentScrollY(500f)
        btnBackHalf.performClick()
        repeat(25) {
            shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(16, TimeUnit.MILLISECONDS)
        }
        assertTrue("Expected scrollback from 500f, got ${getCurrentScrollY()}", getCurrentScrollY() <= 260f)
        assertTrue(hud.text.toString().contains("回退半屏"))
    }

    @Test
    fun floatWindow_doubleTapOnScrollContainer_rollsBackHalfScreen() {
        val scrollContainer = floatView.findViewById<View>(R.id.floatScrollContainer)
        val hud = floatView.findViewById<TextView>(R.id.tvFloatHud)
        setCurrentScrollY(500f)

        val t0 = SystemClock.uptimeMillis()
        val d1 = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 200f, 200f, 0)
        val u1 = MotionEvent.obtain(t0, t0 + 30, MotionEvent.ACTION_UP, 200f, 200f, 0)
        scrollContainer.dispatchTouchEvent(d1)
        scrollContainer.dispatchTouchEvent(u1)
        d1.recycle(); u1.recycle()

        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(120, TimeUnit.MILLISECONDS)

        val t1 = SystemClock.uptimeMillis()
        val d2 = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 201f, 202f, 0)
        val u2 = MotionEvent.obtain(t1, t1 + 30, MotionEvent.ACTION_UP, 201f, 202f, 0)
        scrollContainer.dispatchTouchEvent(d2)
        scrollContainer.dispatchTouchEvent(u2)
        d2.recycle(); u2.recycle()

        repeat(25) {
            shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(16, TimeUnit.MILLISECONDS)
        }
        assertTrue("Float double-tap should scroll back from 500f (${getCurrentScrollY()})", getCurrentScrollY() <= 260f)
        assertTrue(hud.text.toString().contains("双击"))
    }

    @Test
    fun floatWindow_aiPauseResume_keepsAiEnabled() {
        val btnAi = floatView.findViewById<Button>(R.id.btnFloatAi)
        val btnPlay = floatView.findViewById<Button>(R.id.btnFloatPlay)
        val hud = floatView.findViewById<TextView>(R.id.tvFloatHud)
        val aiField = FloatingPrompterService::class.java.getDeclaredField("isAiOn")
        aiField.isAccessible = true
        val aiPausedField = FloatingPrompterService::class.java.getDeclaredField("isAiPaused")
        aiPausedField.isAccessible = true

        btnAi.performClick()
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(150, TimeUnit.MILLISECONDS)
        assertTrue(aiField.getBoolean(service))
        assertFalse(aiPausedField.getBoolean(service))

        // Tapping Play/Pause toggles AI pause without turning off AI
        btnPlay.performClick()
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idleFor(120, TimeUnit.MILLISECONDS)
        assertTrue("AI must stay enabled when paused", aiField.getBoolean(service))
        assertTrue(aiPausedField.getBoolean(service))
        assertTrue(hud.text.toString().contains("暂停 AI"))

        btnPlay.performClick()
        assertTrue(aiField.getBoolean(service))
        assertFalse(aiPausedField.getBoolean(service))
        assertTrue(hud.text.toString().contains("继续 AI"))
    }

    private fun advanceClockAndFrames(totalMs: Long, stepMs: Long = 16L) {
        val looper = shadowOf(RuntimeEnvironment.getApplication().mainLooper)
        var remaining = totalMs
        while (remaining > 0L) {
            val step = minOf(stepMs, remaining)
            looper.idleFor(step, TimeUnit.MILLISECONDS)
            remaining -= step
        }
    }

    @Test
    fun floatWindow_earbudNextTrackRewindsImmediately_andPlayPauseHasZeroDelay() {
        val playingField = FloatingPrompterService::class.java.getDeclaredField("isPlaying")
            .apply { isAccessible = true }
        val mediaSessionField = FloatingPrompterService::class.java.getDeclaredField("mediaSession")
            .apply { isAccessible = true }
        val mediaSession = mediaSessionField.get(service) as MediaSessionCompat
        val btnPlay = floatView.findViewById<Button>(R.id.btnFloatPlay)
        val hud = floatView.findViewById<TextView>(R.id.tvFloatHud)

        fun readField(target: Any, name: String): Any? {
            var cls: Class<*>? = target.javaClass
            while (cls != null) {
                try {
                    return cls.getDeclaredField(name).apply { isAccessible = true }.get(target)
                } catch (_: NoSuchFieldException) {
                    cls = cls.superclass
                }
            }
            throw NoSuchFieldException("$name not found in ${target.javaClass.name}")
        }
        val impl = readField(mediaSession, "mImpl")!!
        val metadata = readField(impl, "mMetadata") as MediaMetadataCompat?
        val queue = readField(impl, "mQueue") as List<*>?
        val pbState = readField(impl, "mPlaybackState") as PlaybackStateCompat?
        val callback = readField(impl, "mCallback") as MediaSessionCompat.Callback?
        assertNotNull(metadata)
        assertTrue((metadata?.getLong(MediaMetadataCompat.METADATA_KEY_DURATION) ?: 0L) > 0L)
        assertEquals(3, queue?.size)
        assertNotNull(pbState)
        assertEquals(1L, pbState!!.activeQueueItemId)
        assertTrue((pbState.actions and PlaybackStateCompat.ACTION_SKIP_TO_NEXT) != 0L)
        assertTrue((pbState.actions and PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS) != 0L)
        assertTrue((pbState.actions and PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM) != 0L)
        assertNotNull(callback)

        val activeSessionField = PrompterMediaButtonReceiver::class.java.getDeclaredField("activeSessionRef").apply { isAccessible = true }
        val registeredRef = activeSessionField.get(null) as java.lang.ref.WeakReference<*>
        assertEquals("PrompterMediaButtonReceiver must track FloatingPrompterService's active session", mediaSession, registeredRef.get())

        // Start playback cleanly, move down to y=500f (well above bottom with 100-line script)
        val wrapper = floatView.findViewById<View>(R.id.floatTextWrapper)
        assertTrue("Expected tall text wrapper for scrollback test, was ${wrapper.height}", wrapper.height > 1200)
        btnPlay.performClick()
        assertTrue(playingField.getBoolean(service))
        setCurrentScrollY(500f)

        val playIntent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
            putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        }
        val nextIntent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
            putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))
        }
        val receiver = PrompterMediaButtonReceiver()
        receiver.onReceive(service, nextIntent)
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()

        // 1. Single KEYCODE_MEDIA_PLAY pauses immediately with 0ms delay
        assertTrue(callback!!.onMediaButtonEvent(playIntent))
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
        assertFalse("Float PLAY key must pause immediately without delay", playingField.getBoolean(service))

        // Second tap 300ms later cleanly resumes without rewinding
        advanceClockAndFrames(300)
        assertTrue(callback.onMediaButtonEvent(playIntent))
        shadowOf(RuntimeEnvironment.getApplication().mainLooper).idle()
        assertTrue("Second PLAY tap 300ms later must resume cleanly", playingField.getBoolean(service))
        assertTrue("Play/Pause taps must NOT rewind (${getCurrentScrollY()})", getCurrentScrollY() >= 450f)

        // 2. KEYCODE_MEDIA_NEXT rewinds immediately WITHOUT pausing
        setCurrentScrollY(500f)
        assertTrue(callback.onMediaButtonEvent(nextIntent))
        advanceClockAndFrames(400)
        assertTrue("Float NEXT key must NOT pause playback", playingField.getBoolean(service))
        assertTrue("Float NEXT key must scroll back half screen (${getCurrentScrollY()})", getCurrentScrollY() <= 280f)
        assertTrue("HUD should include '回退半屏', got '${hud.text}'", hud.text.toString().contains("回退半屏"))
        assertTrue("HUD should include '耳机下一首', got '${hud.text}'", hud.text.toString().contains("耳机下一首"))

        // 3. onSkipToNext() & onSkipToQueueItem(0L) rewind immediately WITHOUT pausing
        setCurrentScrollY(500f)
        advanceClockAndFrames(100)
        callback.onSkipToNext()
        advanceClockAndFrames(400)
        assertTrue("Float onSkipToNext() must NOT pause playback", playingField.getBoolean(service))
        assertTrue("Float onSkipToNext() must scroll back half screen (${getCurrentScrollY()})", getCurrentScrollY() <= 280f)

        setCurrentScrollY(500f)
        advanceClockAndFrames(100)
        callback.onSkipToQueueItem(0L)
        advanceClockAndFrames(400)
        assertTrue("Float onSkipToQueueItem(0L) must NOT pause playback", playingField.getBoolean(service))
        assertTrue("Float onSkipToQueueItem(0L) must scroll back half screen (${getCurrentScrollY()})", getCurrentScrollY() <= 280f)
        assertTrue("HUD should include '耳机上一首', got '${hud.text}'", hud.text.toString().contains("耳机上一首"))

        // 4. Orphan ACTION_UP KEYCODE_MEDIA_NEXT rewinds once; normal DOWN+UP does not double rewind
        setCurrentScrollY(600f)
        advanceClockAndFrames(300)
        val nextUpIntent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
            putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT))
        }
        assertTrue(callback.onMediaButtonEvent(nextUpIntent))
        advanceClockAndFrames(400)
        assertTrue("Orphan ACTION_UP NEXT must scroll back half screen (${getCurrentScrollY()})", getCurrentScrollY() <= 380f)

        setCurrentScrollY(600f)
        advanceClockAndFrames(100)
        assertTrue(callback.onMediaButtonEvent(nextIntent))
        assertTrue(callback.onMediaButtonEvent(nextUpIntent))
        advanceClockAndFrames(400)
        val afterDownUpY = getCurrentScrollY()
        assertTrue("Normal DOWN+UP NEXT should rewind ~half viewport once (got $afterDownUpY)", afterDownUpY in 250f..400f)

        // 5. SilentMediaKeepAlive stays desired-active while running and stops on destroy
        val keepAliveField = FloatingPrompterService::class.java.getDeclaredField("silentKeepAlive").apply { isAccessible = true }
        val keepAlive = keepAliveField.get(service) as SilentMediaKeepAlive
        assertTrue("Float keepalive must be desired-active while service is running", keepAlive.isDesiredActive)
        controller.destroy()
        assertFalse("Float keepalive must stop on destroy", keepAlive.isDesiredActive)
    }

    @Test
    fun floatWindow_v83Interactions_pauseByDefault_lockHidesChrome_micToggleAndHeadings() {
        val playingField = FloatingPrompterService::class.java.getDeclaredField("isPlaying").apply { isAccessible = true }
        assertFalse("Floating window should start paused-ready instead of auto-scrolling", playingField.getBoolean(service))

        val dragHandle = floatView.findViewById<View>(R.id.floatDragHandle)
        val bottomBar = floatView.findViewById<View>(R.id.floatBottomBar)
        val btnLock = floatView.findViewById<Button>(R.id.btnFloatLock)
        val btnOpacity = floatView.findViewById<Button>(R.id.btnFloatOpacityToggle)
        val opacityBar = floatView.findViewById<View>(R.id.layoutFloatOpacityBar)
        val btnMic = floatView.findViewById<View>(R.id.btnFloatMic)
        val hud = floatView.findViewById<TextView>(R.id.tvFloatHud)

        // Toggle collapsible opacity bar
        assertEquals(View.GONE, opacityBar.visibility)
        btnOpacity.performClick()
        assertEquals(View.VISIBLE, opacityBar.visibility)

        // Lock hides drag handle, bottom bar, and opacity bar
        btnLock.performClick()
        assertEquals(View.GONE, dragHandle.visibility)
        assertEquals(View.GONE, bottomBar.visibility)
        assertEquals(View.GONE, opacityBar.visibility)
        assertTrue(hud.text.toString().contains("锁定穿透"))

        // Unlock action restores drag handle and bottom bar
        val unlockIntent = Intent(RuntimeEnvironment.getApplication(), FloatingPrompterService::class.java)
            .setAction(FloatingPrompterService.ACTION_UNLOCK)
        service.onStartCommand(unlockIntent, 0, 2)
        assertEquals(View.VISIBLE, dragHandle.visibility)
        assertEquals(View.VISIBLE, bottomBar.visibility)
        assertTrue(hud.text.toString().contains("解锁"))

        // Mic source toggle works in floating bar
        btnMic.performClick()
        assertTrue("Expected mic toggle HUD, got ${hud.text}", hud.text.toString().contains("麦"))

        // Heading syntax renders with hidden '#' prefix via ScaleXSpan(0f)
        val headingIntent = Intent(RuntimeEnvironment.getApplication(), FloatingPrompterService::class.java)
            .putExtra(FloatingPrompterService.EXTRA_SCRIPT, "# 第一章节标题\n正文内容包含**重点词**。")
        service.onStartCommand(headingIntent, 0, 3)
        val tvText = floatView.findViewById<TextView>(R.id.tvFloatText)
        val spanned = tvText.text as android.text.Spanned
        val scaleSpans = spanned.getSpans(0, spanned.length, android.text.style.ScaleXSpan::class.java)
        assertTrue("Expected hidden syntax ScaleXSpan(0f) for heading + bold markers", scaleSpans.size >= 3)
    }
}
