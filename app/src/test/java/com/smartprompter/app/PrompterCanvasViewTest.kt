package com.smartprompter.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PrompterCanvasViewTest {

    private lateinit var context: Context
    private lateinit var view: PrompterCanvasView

    private val sampleMarkdownScript = buildString {
        append("# 第一章 开场引言\n")
        repeat(120) { idx ->
            append("第").append(idx + 1).append("句：**重点内容**持续讲解关于")
                .append("微创护理与安全细节的核心要点，保持节奏平稳。\n")
        }
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        view = PrompterCanvasView(context)
    }

    private fun layoutView(width: Int, height: Int) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, width, height)
    }

    private fun drawFrame(width: Int, height: Int) {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        bmp.recycle()
    }

    @Test
    fun readingLineAdaptsToLandscapeAndPortraitHeights() {
        var reportedReadingY = -1f
        view.setInteractionListener(object : PrompterCanvasView.OnPrompterInteractionListener {
            override fun onSingleTap() {}
            override fun onDoubleTap() {}
            override fun onLongPressOffset(charOffset: Int) {}
            override fun onUserScrollFinished() {}
            override fun onReachBottom() {}
            override fun onScrollProgress(progress01: Float, currentChapterTitle: String?) {}
            override fun onReadingLineChanged(readingLineYPx: Float) {
                reportedReadingY = readingLineYPx
            }
        })

        view.setScript(sampleMarkdownScript)

        // Landscape viewport: 2400 x 1080 -> clamped cleanly in [84dp, 240dp]
        layoutView(2400, 1080)
        val density = context.resources.displayMetrics.density
        val expectedLand = maxOf(84f * density, minOf(240f * density, 1080f * 0.30f))
        assertEquals(expectedLand, reportedReadingY, 1.5f)
        assertEquals(reportedReadingY, view.readingLineY, 0.5f)

        // Portrait viewport: 1080 x 2400 -> capped at 240dp
        layoutView(1080, 2400)
        val maxTop = 240f * density
        assertEquals(maxTop, reportedReadingY, 1.5f)
    }

    @Test
    fun ktvHighlightAcrossHeadingsAndBoldMarkers_drawsCleanlyWithoutExceptions() {
        view.setStyleParams(44f, 1.2f, false, false)
        view.setScript(sampleMarkdownScript)
        layoutView(1080, 1920)

        var off = 0
        while (off <= sampleMarkdownScript.length) {
            view.setHighlightedIndex(off, false)
            drawFrame(1080, 1920)
            off += 37
        }
        view.setHighlightedIndex(sampleMarkdownScript.length, false)
        drawFrame(1080, 1920)
    }

    @Test
    fun scrollBackHalfScreen_returnsMinusOneAtTop_andRollsBackHalfViewportWhenScrolled() {
        view.setScript(sampleMarkdownScript)
        layoutView(2400, 1080)

        // At top -> -1
        assertEquals(-1, view.scrollBackHalfScreen())

        // Scroll down well past 1 screen height
        view.seekToProgress(0.6f, false)
        val beforeY = view.scrollYPos
        val beforeOffset = view.focusLineCharOffset
        assertTrue("Expected beforeY > 1080f (was $beforeY)", beforeY > 1080f)

        val targetOffset = view.scrollBackHalfScreen()
        assertTrue("Target char offset $targetOffset should be < $beforeOffset", targetOffset in 0 until beforeOffset)

        // Advance OverScroller animation frames
        repeat(25) {
            shadowOf(context.mainLooper).idleFor(16, TimeUnit.MILLISECONDS)
            view.computeScroll()
        }
        val afterY = view.scrollYPos
        val deltaScrolled = beforeY - afterY
        // Half viewport of 1080px is ~540px
        assertTrue("Expected ~540px scrollback, actual delta=$deltaScrolled", deltaScrolled in 480f..600f)
    }

    @Test
    fun renderNodeOnDraw_drivesHalfScreenScrollbackAnimationWithoutComputeScroll() {
        view.setScript(sampleMarkdownScript)
        layoutView(2400, 1080)
        view.seekToProgress(0.6f, false)
        val beforeY = view.scrollYPos
        assertTrue("Expected beforeY > 1080f (was $beforeY)", beforeY > 1080f)

        val targetOffset = view.scrollBackHalfScreen()
        assertTrue(targetOffset >= 0)

        // Drive ONLY via onDraw() (simulating hardware-accelerated RenderNode where computeScroll() is skipped)
        repeat(25) {
            shadowOf(context.mainLooper).idleFor(16, TimeUnit.MILLISECONDS)
            drawFrame(2400, 1080)
        }
        val deltaScrolled = beforeY - view.scrollYPos
        assertTrue("Expected ~540px scrollback purely via onDraw(), actual delta=$deltaScrolled", deltaScrolled in 480f..600f)
    }

    @Test
    fun realMotionEventDoubleTap_triggersHalfScreenScrollbackAndSurvivesOnDownAndJitter() {
        var singleTapCount = 0
        var doubleTapCount = 0
        var userScrollFinishedCount = 0
        view.setInteractionListener(object : PrompterCanvasView.OnPrompterInteractionListener {
            override fun onSingleTap() { singleTapCount++ }
            override fun onDoubleTap() {
                doubleTapCount++
                view.scrollBackHalfScreen()
            }
            override fun onLongPressOffset(charOffset: Int) {}
            override fun onUserScrollFinished() { userScrollFinishedCount++ }
            override fun onReachBottom() {}
            override fun onScrollProgress(progress01: Float, currentChapterTitle: String?) {}
            override fun onReadingLineChanged(readingLineYPx: Float) {}
        })

        view.setScript(sampleMarkdownScript)
        layoutView(2400, 1080)
        view.seekToProgress(0.6f, false)
        val startY = view.scrollYPos
        assertTrue(startY > 1080f)

        val t0 = SystemClock.uptimeMillis()
        val down1 = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 500f, 500f, 0)
        val up1 = MotionEvent.obtain(t0, t0 + 35, MotionEvent.ACTION_UP, 500f, 500f, 0)
        view.onTouchEvent(down1)
        view.onTouchEvent(up1)
        down1.recycle()
        up1.recycle()

        shadowOf(context.mainLooper).idleFor(120, TimeUnit.MILLISECONDS)

        val t1 = SystemClock.uptimeMillis()
        val down2 = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 501f, 502f, 0)
        val jitterMove = MotionEvent.obtain(t1, t1 + 15, MotionEvent.ACTION_MOVE, 503f, 504f, 0)
        val up2 = MotionEvent.obtain(t1, t1 + 35, MotionEvent.ACTION_UP, 502f, 503f, 0)
        view.onTouchEvent(down2)
        view.onTouchEvent(jitterMove)
        view.onTouchEvent(up2)
        down2.recycle()
        jitterMove.recycle()
        up2.recycle()

        shadowOf(context.mainLooper).idleFor(350, TimeUnit.MILLISECONDS)
        repeat(25) {
            shadowOf(context.mainLooper).idleFor(16, TimeUnit.MILLISECONDS)
            view.computeScroll()
        }

        assertEquals("onDoubleTap must fire once", 1, doubleTapCount)
        assertEquals("onSingleTap must not fire on double tap", 0, singleTapCount)
        assertEquals("onUserScrollFinished must not fire on double tap", 0, userScrollFinishedCount)
        assertTrue("OverScroller started by double tap must actually scroll back (start=$startY, end=${view.scrollYPos})",
            startY - view.scrollYPos >= 480f)
    }

    @Test
    fun singleTap_verticalDrag_andLongPress_behaveAccurately() {
        var singleTapCount = 0
        var scrollFinishedCount = 0
        var longPressedOffset = -1
        view.setInteractionListener(object : PrompterCanvasView.OnPrompterInteractionListener {
            override fun onSingleTap() { singleTapCount++ }
            override fun onDoubleTap() {}
            override fun onLongPressOffset(charOffset: Int) { longPressedOffset = charOffset }
            override fun onUserScrollFinished() { scrollFinishedCount++ }
            override fun onReachBottom() {}
            override fun onScrollProgress(progress01: Float, currentChapterTitle: String?) {}
            override fun onReadingLineChanged(readingLineYPx: Float) {}
        })

        view.setScript(sampleMarkdownScript)
        layoutView(1080, 1920)

        // Single tap
        val t0 = SystemClock.uptimeMillis()
        val d1 = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 400f, 400f, 0)
        val u1 = MotionEvent.obtain(t0, t0 + 30, MotionEvent.ACTION_UP, 400f, 400f, 0)
        view.onTouchEvent(d1)
        view.onTouchEvent(u1)
        d1.recycle()
        u1.recycle()
        shadowOf(context.mainLooper).idleFor(ViewConfiguration.getDoubleTapTimeout().toLong() + 100L, TimeUnit.MILLISECONDS)
        assertEquals(1, singleTapCount)

        // Vertical drag (smooth slow drag without triggering high-velocity fling)
        val tDrag = SystemClock.uptimeMillis()
        val dDown = MotionEvent.obtain(tDrag, tDrag, MotionEvent.ACTION_DOWN, 400f, 900f, 0)
        val dMove1 = MotionEvent.obtain(tDrag, tDrag + 150, MotionEvent.ACTION_MOVE, 400f, 750f, 0)
        val dMove2 = MotionEvent.obtain(tDrag, tDrag + 350, MotionEvent.ACTION_MOVE, 400f, 550f, 0)
        val dUp = MotionEvent.obtain(tDrag, tDrag + 600, MotionEvent.ACTION_UP, 400f, 550f, 0)
        view.onTouchEvent(dDown)
        view.onTouchEvent(dMove1)
        view.onTouchEvent(dMove2)
        view.onTouchEvent(dUp)
        dDown.recycle(); dMove1.recycle(); dMove2.recycle(); dUp.recycle()
        // If GestureDetector launched a fling, pump computeScroll until settled
        repeat(60) {
            shadowOf(context.mainLooper).idleFor(16, TimeUnit.MILLISECONDS)
            view.computeScroll()
        }
        assertTrue("Drag down should advance scrollY (${view.scrollYPos})", view.scrollYPos > 100f)
        assertTrue("onUserScrollFinished should fire once scroll/fling settles", scrollFinishedCount >= 1)

        // Long press below reading line -> positive char offset
        val tLp = SystemClock.uptimeMillis()
        val lpDown = MotionEvent.obtain(tLp, tLp, MotionEvent.ACTION_DOWN, 400f, view.readingLineY + 220f, 0)
        view.onTouchEvent(lpDown)
        shadowOf(context.mainLooper).idleFor(ViewConfiguration.getLongPressTimeout().toLong() + 120L, TimeUnit.MILLISECONDS)
        val lpUp = MotionEvent.obtain(tLp, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, 400f, view.readingLineY + 220f, 0)
        view.onTouchEvent(lpUp)
        lpDown.recycle(); lpUp.recycle()
        assertTrue("Long press offset should target script body ($longPressedOffset)", longPressedOffset > 0)
    }

    @Test
    fun smoothAiFollow_convergesSmoothlyAndStopsOnTouch() {
        view.setScript(sampleMarkdownScript)
        layoutView(2400, 1080)

        val targetChar = sampleMarkdownScript.indexOf("第30句")
        assertTrue(targetChar > 0)
        view.smoothScrollToCharOffset(targetChar)

        repeat(45) {
            drawFrame(2400, 1080)
        }
        val convergedY = view.scrollYPos
        assertTrue("Smooth AI follow should scroll to target line ($convergedY)", convergedY >= 590f)

        // Subsequent manual touch down cancels AI smooth follow
        view.smoothScrollToCharOffset(sampleMarkdownScript.indexOf("第60句"))
        drawFrame(2400, 1080)
        val yBeforeTouch = view.scrollYPos
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, 300f, 300f, 0)
        val up = MotionEvent.obtain(t, t + 20, MotionEvent.ACTION_UP, 300f, 300f, 0)
        view.onTouchEvent(down)
        view.onTouchEvent(up)
        down.recycle(); up.recycle()

        drawFrame(2400, 1080)
        assertEquals("Manual touch must halt AI smooth scroll animation", yBeforeTouch, view.scrollYPos, 0.5f)
    }

    @Test
    fun horizontalMargin_safeInsets_andIsAtBottom_workProperly() {
        view.setScript(sampleMarkdownScript)
        layoutView(2400, 1080)
        assertEquals(0, view.horizontalMarginPct)
        assertTrue("Fresh canvas at scrollY=0 should not be at bottom", !view.isAtBottom)

        val maxField = PrompterCanvasView::class.java.getDeclaredField("maxScrollY").apply { isAccessible = true }
        val baseMaxScroll = maxField.getFloat(view)

        view.setSafeInsets(120, 90, 60, 50)
        assertTrue("Top reading line should accommodate safe top inset", view.readingLineY >= 90f)
        val insetMaxScroll = maxField.getFloat(view)
        assertTrue("Bottom safe inset should keep valid scroll range", insetMaxScroll >= baseMaxScroll)

        view.horizontalMarginPct = 25
        assertEquals(25, view.horizontalMarginPct)

        view.seekToProgress(1.0f, false)
        assertTrue("Canvas seeked to 1.0f should report isAtBottom", view.isAtBottom)
    }

    @Test
    fun relaxedDoubleTap_420msAndWideDistance_triggersDoubleTapAndSuppressesSecondSingleTap() {
        var singleTapCount = 0
        var doubleTapCount = 0
        view.setInteractionListener(object : PrompterCanvasView.OnPrompterInteractionListener {
            override fun onSingleTap() { singleTapCount++ }
            override fun onDoubleTap() {
                doubleTapCount++
                view.scrollBackHalfScreen()
            }
            override fun onLongPressOffset(charOffset: Int) {}
            override fun onUserScrollFinished() {}
            override fun onReachBottom() {}
            override fun onScrollProgress(progress01: Float, currentChapterTitle: String?) {}
            override fun onReadingLineChanged(readingLineYPx: Float) {}
        })

        view.setScript(sampleMarkdownScript)
        layoutView(2400, 1080)
        view.seekToProgress(0.6f, false)
        val startY = view.scrollYPos

        val t0 = SystemClock.uptimeMillis()
        val down1 = MotionEvent.obtain(t0, t0, MotionEvent.ACTION_DOWN, 400f, 500f, 0)
        val up1 = MotionEvent.obtain(t0, t0 + 30, MotionEvent.ACTION_UP, 400f, 500f, 0)
        view.onTouchEvent(down1)
        view.onTouchEvent(up1)
        down1.recycle(); up1.recycle()

        // Wait 420ms (past system 300ms doubleTapTimeout) and tap 180px away (past system doubleTapSlop)
        shadowOf(context.mainLooper).idleFor(420, TimeUnit.MILLISECONDS)
        val t1 = SystemClock.uptimeMillis()
        val down2 = MotionEvent.obtain(t1, t1, MotionEvent.ACTION_DOWN, 580f, 500f, 0)
        val up2 = MotionEvent.obtain(t1, t1 + 30, MotionEvent.ACTION_UP, 580f, 500f, 0)
        view.onTouchEvent(down2)
        view.onTouchEvent(up2)
        down2.recycle(); up2.recycle()

        shadowOf(context.mainLooper).idleFor(400, TimeUnit.MILLISECONDS)
        repeat(25) {
            shadowOf(context.mainLooper).idleFor(16, TimeUnit.MILLISECONDS)
            drawFrame(2400, 1080)
        }

        assertEquals("Relaxed 420ms wide double-tap must fire onDoubleTap once", 1, doubleTapCount)
        assertTrue("Second tap must not trigger a second single tap ($singleTapCount)", singleTapCount <= 1)
        assertTrue("Relaxed double-tap must scroll back half screen ($startY -> ${view.scrollYPos})",
            startY - view.scrollYPos >= 480f)
    }

    @Test
    fun safeCutoutInsets_neverPaintBlackOverlayAndNeverClipFirstCharInNormalOrMirrorMode() {
        val density = context.resources.displayMetrics.density
        val viewW = 2400
        val viewH = 1080
        val testConfigs = listOf(
            intArrayOf(120, 90, 0, 0),
            intArrayOf(0, 90, 120, 0)
        )
        for (insets in testConfigs) {
            val safeL = insets[0]
            val safeT = insets[1]
            val safeR = insets[2]
            val safeB = insets[3]
            for (mirror in listOf(false, true)) {
                for (alignLeft in listOf(true, false)) {
                    val v = PrompterCanvasView(context)
                    v.setStyleParams(44f, 1.15f, alignLeft, mirror)
                    v.setScript(sampleMarkdownScript)
                    v.measure(
                        View.MeasureSpec.makeMeasureSpec(viewW, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(viewH, View.MeasureSpec.EXACTLY)
                    )
                    v.layout(0, 0, viewW, viewH)
                    v.setSafeInsets(safeL, safeT, safeR, safeB)
                    v.seekToProgress(0.3f, false)

                    var drawRectCalls = 0
                    var drawTextCalls = 0
                    var clippedCorrectly = false
                    val recordingCanvas = object : Canvas() {
                        override fun clipRect(left: Float, top: Float, right: Float, bottom: Float): Boolean {
                            if (left == safeL.toFloat() && top == safeT.toFloat()
                                && right == (viewW - safeR).toFloat() && bottom == viewH.toFloat()
                            ) {
                                clippedCorrectly = true
                            }
                            return true
                        }

                        override fun clipRect(left: Int, top: Int, right: Int, bottom: Int): Boolean {
                            if (left == safeL && top == safeT
                                && right == (viewW - safeR) && bottom == viewH
                            ) {
                                clippedCorrectly = true
                            }
                            return true
                        }

                        override fun drawRect(left: Float, top: Float, right: Float, bottom: Float, paint: android.graphics.Paint) {
                            drawRectCalls++
                        }

                        override fun drawText(text: String, x: Float, y: Float, paint: android.graphics.Paint) {
                            drawTextCalls++
                            val w = paint.measureText(text)
                            val screenLeft = if (mirror) (viewW - (x + w)) else x
                            val screenRight = if (mirror) (viewW - x) else (x + w)
                            val minAllowedX = safeL + 16f * density - 0.5f
                            val maxAllowedX = viewW - safeR - 16f * density + 0.5f
                            assertTrue(
                                "Glyph '$text' clipped on left (mirror=$mirror alignLeft=$alignLeft insets=${insets.contentToString()} screenLeft=$screenLeft min=$minAllowedX)",
                                screenLeft >= minAllowedX
                            )
                            assertTrue(
                                "Glyph '$text' clipped on right (mirror=$mirror alignLeft=$alignLeft insets=${insets.contentToString()} screenRight=$screenRight max=$maxAllowedX)",
                                screenRight <= maxAllowedX
                            )
                        }
                    }
                    v.draw(recordingCanvas)

                    assertEquals("Fake black overlay drawRect must NEVER be drawn in onDraw()", 0, drawRectCalls)
                    assertTrue("Expected clipRect for non-zero cutout insets", clippedCorrectly)
                    assertTrue("Expected drawText calls during draw", drawTextCalls > 0)
                }
            }
        }
    }
}
