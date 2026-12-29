package com.smartprompter.app

import android.Manifest
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import java.time.Duration
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w1200dp-h540dp-land-xhdpi")
class MainActivityPrompterTest {

    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var activity: MainActivity

    private val longMarkdownScript = buildString {
        append("# 标题段落一\n")
        repeat(120) { idx ->
            append("这是第").append(idx + 1).append("句台词，包含**重点词汇**和日常口播节奏测试，确保半屏回退与AI状态清晰。\n")
        }
    }

    @Before
    fun setUp() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        activity = controller.get()

        // Navigate DraftList -> Editor
        activity.findViewById<Button>(R.id.btnNewDraft).performClick()
        activity.findViewById<EditText>(R.id.etScript).setText(longMarkdownScript)
    }

    @After
    fun tearDown() {
        try {
            val prompter = activity.findViewById<View>(R.id.layoutPrompter)
            if (prompter != null && prompter.visibility == View.VISIBLE) {
                activity.findViewById<ImageButton>(R.id.btnPrompterExit).performClick()
            }
            controller.pause().stop().destroy()
        } catch (_: Throwable) {
        } finally {
            ShadowChoreographer.reset()
        }
    }

    private fun advanceClockAndFrames(totalMs: Long, stepMs: Long = 16L) {
        var remaining = totalMs
        while (remaining > 0L) {
            val step = minOf(stepMs, remaining)
            shadowOf(activity.mainLooper).idleFor(step, TimeUnit.MILLISECONDS)
            remaining -= step
        }
    }

    private fun launchPrompterPreview(withCountdown: Boolean, withAi: Boolean) {
        activity.findViewById<CheckBox>(R.id.cbCountdown).isChecked = withCountdown
        activity.findViewById<CheckBox>(R.id.cbVoiceFollow).isChecked = withAi
        activity.findViewById<Button>(R.id.btnLaunchPrompter).performClick()

        val canvas = activity.findViewById<PrompterCanvasView>(R.id.prompterCanvasView)
        if (canvas.width <= 0 || canvas.height <= 0) {
            canvas.measure(
                View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY)
            )
            canvas.layout(0, 0, 2400, 1080)
        }
        advanceClockAndFrames(150)
    }

    @Test
    fun allInteractivePromptsAndBars_haveConfiguredTransparency() {
        launchPrompterPreview(withCountdown = true, withAi = false)

        val focusLine = activity.findViewById<View>(R.id.viewFocusLine)
        val focusBg = focusLine.background as? ColorDrawable
        assertNotNull(focusBg)
        assertTrue("Focus line alpha should be translucent (<= 0x60)", Color.alpha(focusBg!!.color) <= 0x60)

        val countdown = activity.findViewById<TextView>(R.id.tvCountdownOverlay)
        assertEquals(View.VISIBLE, countdown.visibility)
        val cdBg = countdown.background as? ColorDrawable
        assertNotNull(cdBg)
        assertTrue("Countdown backdrop should be light translucent (<= 0x50)", Color.alpha(cdBg!!.color) <= 0x50)
        assertTrue("Countdown text should be semi-transparent (<= 0xC8)", Color.alpha(countdown.currentTextColor) <= 0xC8)

        // Skip countdown -> shows HUD
        countdown.performClick()
        advanceClockAndFrames(200)

        val hud = activity.findViewById<TextView>(R.id.tvPrompterHud)
        assertEquals(View.VISIBLE, hud.visibility)
        assertFalse(hud.isClickable)
        assertTrue("HUD alpha should be subtle (<= 0.55f, was ${hud.alpha})", hud.alpha <= 0.55f)
        val hudLp = hud.layoutParams as android.widget.FrameLayout.LayoutParams
        val maxHudTop = (45f * activity.resources.displayMetrics.density).toInt()
        assertTrue("HUD must be tucked near top edge (<= ${maxHudTop}px), was ${hudLp.topMargin}px", hudLp.topMargin <= maxHudTop)

        val chapterBubble = activity.findViewById<TextView>(R.id.tvChapterBubble)
        assertFalse(chapterBubble.isClickable)
        assertTrue("Chapter bubble alpha should be subtle (<= 0.55f, was ${chapterBubble.alpha})", chapterBubble.alpha <= 0.55f)

        val spacingPanel = activity.findViewById<LinearLayout>(R.id.layoutLineSpacingPanel)
        assertTrue(spacingPanel.alpha <= 0.85f)

        val floatingBar = activity.findViewById<View>(R.id.layoutFloatingBar)
        val topProgress = activity.findViewById<View>(R.id.layoutTopProgress)
        val exitBtn = activity.findViewById<View>(R.id.btnPrompterExit)
        assertTrue("Awake bar alpha should be ~0.80f (was ${floatingBar.alpha})", floatingBar.alpha in 0.75f..0.85f)
        assertTrue("Awake progress alpha should be ~0.76f (was ${topProgress.alpha})", topProgress.alpha in 0.70f..0.82f)
        assertTrue("Awake exit alpha should be ~0.80f (was ${exitBtn.alpha})", exitBtn.alpha in 0.75f..0.85f)

        // Wait >3s while actively playing -> dims to low distraction
        advanceClockAndFrames(3500)
        assertTrue("Idle bar alpha while playing should dim (<= 0.35f), was ${floatingBar.alpha}", floatingBar.alpha <= 0.35f)
        assertTrue("Idle progress alpha while playing should dim (<= 0.38f), was ${topProgress.alpha}", topProgress.alpha <= 0.38f)

        // Pause via Bluetooth KEYCODE_MEDIA_PLAY single tap -> lifts bars back to ~80% opacity (20% transparency) and stays visible!
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        advanceClockAndFrames(700)
        assertTrue("Paused bar alpha must lift to ~0.80f (>= 0.75f), was ${floatingBar.alpha}", floatingBar.alpha >= 0.75f)
        assertTrue("Paused progress alpha must lift to ~0.76f (>= 0.70f), was ${topProgress.alpha}", topProgress.alpha >= 0.70f)
        assertTrue("Paused exit alpha must lift to ~0.80f (>= 0.75f), was ${exitBtn.alpha}", exitBtn.alpha >= 0.75f)

        // Wait another 4s while paused -> must NOT dim!
        advanceClockAndFrames(4000)
        assertTrue("Paused bar alpha must remain clear (>= 0.75f) even after 4s idle, was ${floatingBar.alpha}", floatingBar.alpha >= 0.75f)
        assertTrue("Paused progress alpha must remain clear (>= 0.70f) even after 4s idle, was ${topProgress.alpha}", topProgress.alpha >= 0.70f)
    }

    @Test
    fun mirrorButtonInBottomBar_halfScreenScrollback_worksFromSkipKeysReceiverScreenDoubleTapAndOnDraw() {
        launchPrompterPreview(withCountdown = false, withAi = false)
        val canvas = activity.findViewById<PrompterCanvasView>(R.id.prompterCanvasView)
        val hud = activity.findViewById<TextView>(R.id.tvPrompterHud)
        val btnBackHalf = activity.findViewById<Button>(R.id.btnPrompterBackHalf)
        val btnPlayPause = activity.findViewById<ImageButton>(R.id.btnPrompterPlayPause)
        val playingField = MainActivity::class.java.getDeclaredField("isPlaying").apply { isAccessible = true }
        val mediaSessionField = MainActivity::class.java.getDeclaredField("mediaSession").apply { isAccessible = true }
        val mediaSession = mediaSessionField.get(activity) as MediaSessionCompat

        // Verify AVRCP metadata, 3-item queue, actions via MediaSessionCompat mImpl (Robolectric stubs binder MediaController getters)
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
        assertNotNull("MediaSession metadata must be populated", metadata)
        assertTrue("METADATA_KEY_DURATION must be > 0", (metadata?.getLong(MediaMetadataCompat.METADATA_KEY_DURATION) ?: 0L) > 0L)
        assertEquals("MediaSession queue must have 3 items (prev/current/next)", 3, queue?.size)
        assertNotNull(pbState)
        assertEquals(1L, pbState!!.activeQueueItemId)
        assertTrue((pbState.actions and PlaybackStateCompat.ACTION_SKIP_TO_NEXT) != 0L)
        assertTrue((pbState.actions and PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS) != 0L)
        assertTrue((pbState.actions and PlaybackStateCompat.ACTION_SKIP_TO_QUEUE_ITEM) != 0L)
        assertNotNull("MediaSession callback must be registered", callback)
        assertNotNull("MediaControllerCompat must be bound while prompter is active", MediaControllerCompat.getMediaController(activity))

        // All 5 functional buttons must be directly in the main bottom bar, NOT tucked into the style drawer
        val floatingBarInner = activity.findViewById<LinearLayout>(R.id.layoutFloatingBarInner)
        val spacingPanel = activity.findViewById<LinearLayout>(R.id.layoutLineSpacingPanel)
        val unfoldedIds = listOf(
            R.id.btnPrompterMirror to "Mirror",
            R.id.btnPrompterAlign to "Align",
            R.id.btnPrompterMic to "Mic",
            R.id.btnPrompterOrientation to "Orientation",
            R.id.btnPrompterRestart to "Restart"
        )
        for ((resId, label) in unfoldedIds) {
            val btn = activity.findViewById<View>(resId)
            assertNotNull("$label button must exist", btn)
            assertTrue("$label button must be a direct child of layoutFloatingBarInner", floatingBarInner.indexOfChild(btn) >= 0)
            assertNull("$label button must NOT remain inside layoutLineSpacingPanel", spacingPanel.findViewById<View>(resId))
        }

        // Pause and reset cleanly to top -> at scrollY == 0 shows top feedback
        btnPlayPause.performClick()
        canvas.resetToTop()
        btnBackHalf.performClick()
        advanceClockAndFrames(150)
        assertTrue("Expected top indicator HUD, got '${hud.text}'", hud.text.toString().contains("已在文稿顶部"))

        // Helper to simulate hardware-accelerated RenderNode frame redraws ONLY via onDraw()
        fun pumpOnDrawFrames(count: Int = 25) {
            val bmp = android.graphics.Bitmap.createBitmap(canvas.width, canvas.height, android.graphics.Bitmap.Config.ARGB_8888)
            val c = android.graphics.Canvas(bmp)
            repeat(count) {
                advanceClockAndFrames(16)
                canvas.draw(c)
            }
            bmp.recycle()
        }

        // Move deep into script
        canvas.seekToProgress(0.65f, false)
        var pos = canvas.scrollYPos
        assertTrue("Expected pos > 900f (was $pos)", pos > 900f)

        // 1. Toolbar button rollback (driven purely via onDraw)
        btnBackHalf.performClick()
        pumpOnDrawFrames()
        assertTrue("Button should scroll back half screen via onDraw ($pos -> ${canvas.scrollYPos})", pos - canvas.scrollYPos >= 450f)
        assertTrue(hud.text.toString().contains("回退半屏"))

        // 2. Skip keys (NEXT / PREVIOUS / REWIND / FAST_FORWARD) immediately rewind WITHOUT pausing
        btnPlayPause.performClick()
        assertTrue(playingField.getBoolean(activity))
        for ((kc, expectedLabel) in listOf(
            KeyEvent.KEYCODE_MEDIA_NEXT to "耳机下一首",
            KeyEvent.KEYCODE_MEDIA_PREVIOUS to "耳机上一首",
            KeyEvent.KEYCODE_MEDIA_REWIND to "耳机上一首",
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD to "耳机下一首"
        )) {
            canvas.seekToProgress(0.70f, false)
            pos = canvas.scrollYPos
            advanceClockAndFrames(100)
            activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, kc))
            pumpOnDrawFrames()
            assertTrue("${KeyEvent.keyCodeToString(kc)} must NOT pause playback", playingField.getBoolean(activity))
            assertTrue("${KeyEvent.keyCodeToString(kc)} should scroll back ($pos -> ${canvas.scrollYPos})", pos - canvas.scrollYPos >= 450f)
            assertTrue("HUD should include '$expectedLabel', got '${hud.text}'", hud.text.toString().contains(expectedLabel))
        }

        // 3. PrompterMediaButtonReceiver active session tracking + onReceive + Callback onMediaButtonEvent / onSkipToNext / onSkipToQueueItem
        val activeSessionField = PrompterMediaButtonReceiver::class.java.getDeclaredField("activeSessionRef").apply { isAccessible = true }
        val registeredRef = activeSessionField.get(null) as java.lang.ref.WeakReference<*>
        assertEquals("PrompterMediaButtonReceiver must track MainActivity's active session", mediaSession, registeredRef.get())

        val receiver = PrompterMediaButtonReceiver()
        val nextIntent = Intent(Intent.ACTION_MEDIA_BUTTON).apply {
            putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT))
        }
        receiver.onReceive(activity, nextIntent)
        shadowOf(activity.mainLooper).idle()

        canvas.seekToProgress(0.75f, false)
        pos = canvas.scrollYPos
        advanceClockAndFrames(100)
        assertTrue("onMediaButtonEvent must consume KEYCODE_MEDIA_NEXT", callback!!.onMediaButtonEvent(nextIntent))
        pumpOnDrawFrames()
        assertTrue("MediaButton NEXT must NOT pause playback", playingField.getBoolean(activity))
        assertTrue("MediaButton NEXT must rewind half screen ($pos -> ${canvas.scrollYPos})", pos - canvas.scrollYPos >= 450f)
        assertTrue("HUD should include '耳机下一首', got '${hud.text}'", hud.text.toString().contains("耳机下一首"))

        canvas.seekToProgress(0.75f, false)
        pos = canvas.scrollYPos
        advanceClockAndFrames(100)
        callback.onSkipToNext()
        pumpOnDrawFrames()
        assertTrue("onSkipToNext() must NOT pause playback", playingField.getBoolean(activity))
        assertTrue("onSkipToNext() must rewind half screen ($pos -> ${canvas.scrollYPos})", pos - canvas.scrollYPos >= 450f)

        canvas.seekToProgress(0.75f, false)
        pos = canvas.scrollYPos
        advanceClockAndFrames(100)
        callback.onSkipToQueueItem(0L)
        pumpOnDrawFrames()
        assertTrue("onSkipToQueueItem(0L) must NOT pause playback", playingField.getBoolean(activity))
        assertTrue("onSkipToQueueItem(0L) must rewind half screen ($pos -> ${canvas.scrollYPos})", pos - canvas.scrollYPos >= 450f)
        assertTrue("HUD should include '耳机上一首', got '${hud.text}'", hud.text.toString().contains("耳机上一首"))

        // 4. Isolated debounce: KEYCODE_MEDIA_NEXT sent 20ms after KEYCODE_MEDIA_PLAY must NOT be dropped
        canvas.seekToProgress(0.75f, false)
        pos = canvas.scrollYPos
        advanceClockAndFrames(100)
        val tIso = SystemClock.uptimeMillis()
        activity.dispatchKeyEvent(KeyEvent(tIso, tIso, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY, 0))
        assertFalse("Single PLAY must immediately toggle to paused", playingField.getBoolean(activity))
        advanceClockAndFrames(20)
        val tSkip = SystemClock.uptimeMillis()
        activity.dispatchKeyEvent(KeyEvent(tSkip, tSkip, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, 0))
        pumpOnDrawFrames()
        assertTrue("NEXT 20ms after PLAY must NOT be dropped by debounce ($pos -> ${canvas.scrollYPos})",
            pos - canvas.scrollYPos >= 450f)

        // 5. Relaxed 420ms screen double-tap reverts brief 300ms pause and rewinds half screen
        if (!playingField.getBoolean(activity)) {
            btnPlayPause.performClick()
        }
        assertTrue(playingField.getBoolean(activity))
        canvas.seekToProgress(0.75f, false)
        advanceClockAndFrames(100)
        val tScr1 = SystemClock.uptimeMillis()
        val sDown1 = android.view.MotionEvent.obtain(tScr1, tScr1, android.view.MotionEvent.ACTION_DOWN, 400f, 500f, 0)
        val sUp1 = android.view.MotionEvent.obtain(tScr1, tScr1 + 30, android.view.MotionEvent.ACTION_UP, 400f, 500f, 0)
        canvas.onTouchEvent(sDown1); canvas.onTouchEvent(sUp1)
        sDown1.recycle(); sUp1.recycle()
        advanceClockAndFrames(420)
        val posBeforeScrTap2 = canvas.scrollYPos
        val tScr2 = SystemClock.uptimeMillis()
        val sDown2 = android.view.MotionEvent.obtain(tScr2, tScr2, android.view.MotionEvent.ACTION_DOWN, 580f, 500f, 0)
        val sUp2 = android.view.MotionEvent.obtain(tScr2, tScr2 + 30, android.view.MotionEvent.ACTION_UP, 580f, 500f, 0)
        canvas.onTouchEvent(sDown2); canvas.onTouchEvent(sUp2)
        sDown2.recycle(); sUp2.recycle()
        pumpOnDrawFrames()
        assertTrue("Relaxed 420ms screen double-tap must restore playing state", playingField.getBoolean(activity))
        assertTrue("Relaxed 420ms screen double-tap must rewind half screen ($posBeforeScrTap2 -> ${canvas.scrollYPos})",
            posBeforeScrTap2 - canvas.scrollYPos >= 450f)
        assertTrue(hud.text.toString().contains("双击屏幕"))

        // 5b. Orphan ACTION_UP-only KEYCODE_MEDIA_NEXT triggers half-screen rewind; normal DOWN+UP rewinds ONLY once
        canvas.seekToProgress(0.75f, false)
        pos = canvas.scrollYPos
        advanceClockAndFrames(1700)
        val nextUpEvent = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT)
        activity.dispatchKeyEvent(nextUpEvent)
        pumpOnDrawFrames()
        assertTrue("Orphan ACTION_UP NEXT must trigger half-screen rewind ($pos -> ${canvas.scrollYPos})",
            pos - canvas.scrollYPos >= 450f)

        canvas.seekToProgress(0.75f, false)
        pos = canvas.scrollYPos
        advanceClockAndFrames(150)
        val tPair = SystemClock.uptimeMillis()
        activity.dispatchKeyEvent(KeyEvent(tPair, tPair, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_NEXT, 0))
        activity.dispatchKeyEvent(KeyEvent(tPair, tPair + 30, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_NEXT, 0))
        pumpOnDrawFrames()
        val pairDelta = pos - canvas.scrollYPos
        assertTrue("Normal DOWN+UP NEXT should rewind ~half screen ONCE (delta=$pairDelta)",
            pairDelta in 450f..700f)

        // 5c. SilentMediaKeepAlive lifecycle & BT mic routing suppression
        val keepAliveField = MainActivity::class.java.getDeclaredField("silentKeepAlive").apply { isAccessible = true }
        val keepAlive = keepAliveField.get(activity) as SilentMediaKeepAlive
        assertTrue("Keepalive must be desired-active while prompter is active", keepAlive.isDesiredActive)
        controller.pause()
        assertFalse("Keepalive must stop on onPause()", keepAlive.isDesiredActive)
        controller.resume()
        assertTrue("Keepalive must restart on onResume()", keepAlive.isDesiredActive)
        keepAlive.setSuppressedForVoiceComm(true)
        assertTrue("Keepalive suppression flag must reflect BT voice comm", keepAlive.isSuppressedForVoiceComm)
        keepAlive.setSuppressedForVoiceComm(false)
        assertFalse(keepAlive.isSuppressedForVoiceComm)

        // 6. Pure-black cutout/window colors during prompter, restored to #0F172A on exit; MediaController unbound on exit
        val rootContainer = activity.findViewById<View>(R.id.rootContainer)
        val layoutPrompter = activity.findViewById<View>(R.id.layoutPrompter)
        assertEquals(Color.BLACK, activity.window.statusBarColor)
        assertEquals(Color.BLACK, activity.window.navigationBarColor)
        assertEquals(Color.BLACK, (rootContainer.background as ColorDrawable).color)
        assertEquals(Color.BLACK, (layoutPrompter.background as ColorDrawable).color)

        activity.findViewById<ImageButton>(R.id.btnPrompterExit).performClick()
        assertFalse("Keepalive must stop when exiting prompter", keepAlive.isDesiredActive)
        assertNull("MediaControllerCompat must be cleared when exiting prompter", MediaControllerCompat.getMediaController(activity))
        val defaultSlate = Color.parseColor("#0F172A")
        assertEquals(defaultSlate, activity.window.statusBarColor)
        assertEquals(defaultSlate, activity.window.navigationBarColor)
        assertEquals(defaultSlate, (rootContainer.background as ColorDrawable).color)
    }

    @Test
    fun earbudPlayPause_togglesImmediatelyWithoutDelay_andRapidSecondTapResumes() {
        launchPrompterPreview(withCountdown = false, withAi = false)
        val canvas = activity.findViewById<PrompterCanvasView>(R.id.prompterCanvasView)
        val hud = activity.findViewById<TextView>(R.id.tvPrompterHud)
        val playingField = MainActivity::class.java.getDeclaredField("isPlaying").apply { isAccessible = true }

        canvas.seekToProgress(0.6f, false)
        val posBefore = canvas.scrollYPos
        assertTrue(playingField.getBoolean(activity))

        // First tap pauses immediately with 0ms wait
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE))
        shadowOf(activity.mainLooper).idle()
        assertFalse("PLAY_PAUSE must pause immediately without waiting 550ms", playingField.getBoolean(activity))
        assertTrue("Expected TWS pause HUD, got '${hud.text}'",
            hud.text.toString().contains("暂停滚动") && hud.text.toString().contains("TWS耳机"))

        // Second tap 300ms later cleanly resumes without rewinding
        advanceClockAndFrames(300)
        activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
        shadowOf(activity.mainLooper).idle()
        assertTrue("Second PLAY tap 300ms later must resume cleanly", playingField.getBoolean(activity))
        assertTrue("Play/Pause taps must NOT rewind half screen ($posBefore -> ${canvas.scrollYPos})",
            posBefore - canvas.scrollYPos < 50f)
    }

    @Test
    fun aiVoiceFollowFlow_preservesAiModeAcrossPauseResumeAndLifecycle() {
        launchPrompterPreview(withCountdown = false, withAi = false)
        val cbAiEditor = activity.findViewById<CheckBox>(R.id.cbVoiceFollow)
        val btnAi = activity.findViewById<Button>(R.id.btnPrompterAi)
        val btnPlayPause = activity.findViewById<ImageButton>(R.id.btnPrompterPlayPause)
        val aiPill = activity.findViewById<LinearLayout>(R.id.layoutAiStatusPill)
        val aiStatusText = activity.findViewById<TextView>(R.id.tvAiStatusText)
        val hud = activity.findViewById<TextView>(R.id.tvPrompterHud)
        val aiPausedField = MainActivity::class.java.getDeclaredField("isAiPaused")
        aiPausedField.isAccessible = true

        assertEquals(View.GONE, aiPill.visibility)

        // Enable AI follow from prompter bar
        btnAi.performClick()
        advanceClockAndFrames(150)
        assertTrue(cbAiEditor.isChecked)
        assertFalse(aiPausedField.getBoolean(activity))
        assertEquals(View.VISIBLE, aiPill.visibility)
        assertTrue("AI status pill must be translucent (<= 0.82f)", aiPill.alpha <= 0.82f)

        // Clicking play/pause or tapping AI pill pauses AI without disabling AI mode!
        btnPlayPause.performClick()
        advanceClockAndFrames(120)
        assertTrue("AI checkbox must stay enabled when pausing AI", cbAiEditor.isChecked)
        assertTrue(aiPausedField.getBoolean(activity))
        assertEquals(View.VISIBLE, aiPill.visibility)
        assertTrue("HUD should indicate AI pause, got '${hud.text}'", hud.text.toString().contains("暂停 AI"))
        assertTrue("Pill should prompt tap to resume, got '${aiStatusText.text}'", aiStatusText.text.toString().contains("暂停"))

        // Simulate background -> foreground while paused: must remain paused!
        controller.pause().stop()
        controller.start().resume()
        advanceClockAndFrames(150)
        assertTrue(cbAiEditor.isChecked)
        assertTrue(aiPausedField.getBoolean(activity))
        assertTrue(aiStatusText.text.toString().contains("暂停"))

        // Tap AI pill to resume AI listening
        aiPill.performClick()
        assertFalse("isAiPaused should immediately turn false on pill tap", aiPausedField.getBoolean(activity))
        assertTrue("HUD should indicate AI resume immediately, got '${hud.text}'", hud.text.toString().contains("继续 AI"))
        advanceClockAndFrames(150)
        assertFalse(aiPausedField.getBoolean(activity))

        // Toggle AI off hides pill cleanly
        btnAi.performClick()
        advanceClockAndFrames(120)
        assertFalse(cbAiEditor.isChecked)
        assertEquals(View.GONE, aiPill.visibility)

        // Exit returns to editor and hides all overlays
        activity.findViewById<ImageButton>(R.id.btnPrompterExit).performClick()
        assertEquals(View.GONE, activity.findViewById<View>(R.id.layoutPrompter).visibility)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.layoutEditor).visibility)
    }

    @Test
    fun stylePanelDismiss_doesNotTogglePlayPause_andPlayAtBottomRestartsFromTop() {
        launchPrompterPreview(withCountdown = false, withAi = false)
        val canvas = activity.findViewById<PrompterCanvasView>(R.id.prompterCanvasView)
        val hud = activity.findViewById<TextView>(R.id.tvPrompterHud)
        val panel = activity.findViewById<LinearLayout>(R.id.layoutLineSpacingPanel)
        val btnStyle = activity.findViewById<Button>(R.id.btnPrompterLineSpacing)
        val btnPlayPause = activity.findViewById<ImageButton>(R.id.btnPrompterPlayPause)
        val playingField = MainActivity::class.java.getDeclaredField("isPlaying").apply { isAccessible = true }

        assertTrue(playingField.getBoolean(activity))
        btnStyle.performClick()
        assertEquals(View.VISIBLE, panel.visibility)

        // Single tap on canvas should close style drawer WITHOUT toggling play/pause
        val t = SystemClock.uptimeMillis()
        val down = android.view.MotionEvent.obtain(t, t, android.view.MotionEvent.ACTION_DOWN, 500f, 500f, 0)
        val up = android.view.MotionEvent.obtain(t, t + 30, android.view.MotionEvent.ACTION_UP, 500f, 500f, 0)
        canvas.onTouchEvent(down)
        canvas.onTouchEvent(up)
        down.recycle(); up.recycle()
        advanceClockAndFrames(android.view.ViewConfiguration.getDoubleTapTimeout().toLong() + 100L)

        assertEquals("Style drawer should dismiss on single tap", View.GONE, panel.visibility)
        assertTrue("Dismissing style drawer must NOT pause playback", playingField.getBoolean(activity))

        // Seek to bottom, pause, then press Play -> auto resets to top and starts scrolling
        canvas.seekToProgress(1.0f, false)
        assertTrue(canvas.isAtBottom)
        btnPlayPause.performClick()
        assertFalse(playingField.getBoolean(activity))

        btnPlayPause.performClick()
        assertTrue(playingField.getBoolean(activity))
        assertTrue("Expected scroll position near top after bottom-play reset, got ${canvas.scrollYPos}",
            canvas.scrollYPos < 50f)
        assertTrue("HUD should confirm restart from top, got '${hud.text}'",
            hud.text.toString().contains("已回顶并开始滚动"))
    }

    @Test
    fun orientationPref_persistsAndEditorClearConfirmAndMarkdownHelpersWork() {
        launchPrompterPreview(withCountdown = false, withAi = false)
        val landField = MainActivity::class.java.getDeclaredField("isLandscape").apply { isAccessible = true }
        assertTrue(landField.getBoolean(activity))

        // Toggle to portrait, exit, re-open -> portrait preference persists
        activity.findViewById<ImageButton>(R.id.btnPrompterOrientation).performClick()
        assertFalse(landField.getBoolean(activity))
        activity.findViewById<ImageButton>(R.id.btnPrompterExit).performClick()

        launchPrompterPreview(withCountdown = false, withAi = false)
        assertFalse("Orientation preference must persist across sessions", landField.getBoolean(activity))
        activity.findViewById<ImageButton>(R.id.btnPrompterExit).performClick()

        // Editor clear confirmation + Markdown helpers
        val etScript = activity.findViewById<EditText>(R.id.etScript)
        assertTrue(etScript.text.toString().isNotEmpty())
        activity.findViewById<Button>(R.id.btnClearScript).performClick()
        assertTrue("Clicking clear on non-empty script must ask confirmation first",
            etScript.text.toString().isNotEmpty())
        val dialog = org.robolectric.shadows.ShadowAlertDialog.getLatestDialog() as androidx.appcompat.app.AlertDialog
        dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).performClick()
        advanceClockAndFrames(100)
        assertEquals("", etScript.text.toString())

        activity.findViewById<Button>(R.id.btnInsertChapter).performClick()
        activity.findViewById<Button>(R.id.btnInsertHighlight).performClick()
        val inserted = etScript.text.toString()
        assertTrue("Expected '# ' chapter prefix in '$inserted'", inserted.contains("# "))
        assertTrue("Expected '**重点词**' markup in '$inserted'", inserted.contains("**重点词**"))

        // Verify RecyclerView draft list displays draft items
        activity.findViewById<Button>(R.id.btnBackToDrafts).performClick()
        val rv = activity.findViewById<androidx.recyclerview.widget.RecyclerView>(R.id.rvDraftList)
        assertTrue("RecyclerView should hold drafts", (rv.adapter?.itemCount ?: 0) >= 1)
    }
}
