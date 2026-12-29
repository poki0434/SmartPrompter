package com.smartprompter.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.SystemClock;
import android.util.AttributeSet;
import android.util.TypedValue;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.View;
import android.widget.OverScroller;

import java.util.ArrayList;
import java.util.List;

/**
 * 原生 Canvas 直绘提词引擎（v82 增强版）：
 * 1. 零 RecyclerView / 零 TextView，彻底避免长文本内存异常与卡顿
 * 2. Run 级别保留原始文稿 [rawStart, rawEnd) 映射，彻底修复 # 标题与 **加粗** 导致的 KTV 染色偏移
 * 3. 自适应横竖屏阅读参考线，支持屏幕双击半屏回滚与持续阻尼平滑 AI 追随滚动
 * 4. 自动识别 Markdown # 标题，支持顶部进度条实时同步与按标题快速跳转
 */
public class PrompterCanvasView extends View {

    public interface OnPrompterInteractionListener {
        void onSingleTap();
        void onDoubleTap();
        void onLongPressOffset(int charOffset);
        void onUserScrollFinished();
        void onReachBottom();
        void onScrollProgress(float progress01, String currentChapterTitle);
        void onReadingLineChanged(float readingLineYPx);
    }

    public static class Chapter {
        public final String title;
        public final int charOffset;
        public final float scrollY;

        public Chapter(String title, int charOffset, float scrollY) {
            this.title = title;
            this.charOffset = charOffset;
            this.scrollY = scrollY;
        }
    }

    private static class Run {
        final String text;
        final boolean isBold;
        final float width;
        final int rawStart;
        final int rawEnd;

        Run(String text, boolean isBold, float width, int rawStart, int rawEnd) {
            this.text = text;
            this.isBold = isBold;
            this.width = width;
            this.rawStart = rawStart;
            this.rawEnd = rawEnd;
        }
    }

    private static class LineItem {
        final int startOffset;
        final int endOffset;
        final List<Run> runs;
        final float totalWidth;
        final boolean isHeading;

        LineItem(int startOffset, int endOffset, List<Run> runs, float totalWidth, boolean isHeading) {
            this.startOffset = startOffset;
            this.endOffset = endOffset;
            this.runs = runs;
            this.totalWidth = totalWidth;
            this.isHeading = isHeading;
        }
    }

    private static final int COLOR_YELLOW = Color.parseColor("#FACC15");
    private static final int COLOR_CYAN = Color.parseColor("#22D3EE");
    private static final int COLOR_HEADING = Color.parseColor("#38BDF8");

    private final Paint normalPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint boldPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final List<LineItem> lines = new ArrayList<>();
    private final List<Chapter> chapters = new ArrayList<>();

    private String rawScript = "";
    private float fontSizeSp = 48f;
    private float lineSpacingMult = 1.15f;
    private int horizontalMarginPct = 0;
    private int safeInsetLeft = 0;
    private int safeInsetTop = 0;
    private int safeInsetRight = 0;
    private int safeInsetBottom = 0;
    private float effectiveLeftPadPx = 0f;
    private float effectiveRightPadPx = 0f;
    private float effectiveMaxLineW = 120f;
    private boolean isAlignLeft = false;
    private boolean isMirror = false;

    private int targetHighlightedIndex = 0;
    private float animatedHighlightIndex = 0f;

    private float scrollY = 0f;
    private float scrollSubPixelRemainder = 0f;
    private int lastNotifiedPermille = -1;
    private float maxScrollY = 0f;
    private float lineHeightPx = 80f;
    private float topPadPx = 0f;
    private float bottomPadPx = 0f;
    private float horizPadPx = 0f;
    private float baselineOffsetPx = 0f;

    // AI 跟读平滑阻尼跟随状态
    private boolean aiSmoothFollowActive = false;
    private float aiTargetScrollY = 0f;

    // 手势隔离与宽松双击状态（支持 550ms 及较大手指位移的屏幕双击回退，并避免误触发暂停）
    private static final long RELAXED_DOUBLE_TAP_WINDOW_MS = 550L;
    private boolean justDoubleTapped = false;
    private long lastDoubleTapUptimeMs = 0L;
    private long lastSingleTapUpMs = -1L;
    private boolean suppressNextSingleTapConfirmed = false;
    private boolean isUserDragging = false;
    private boolean isUserFlinging = false;

    private final OverScroller scroller;
    private final GestureDetector gestureDetector;
    private OnPrompterInteractionListener interactionListener;

    public PrompterCanvasView(Context context) {
        this(context, null);
    }

    public PrompterCanvasView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public PrompterCanvasView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        normalPaint.setTypeface(Typeface.DEFAULT);
        boldPaint.setTypeface(Typeface.DEFAULT_BOLD);
        setLayerType(LAYER_TYPE_NONE, null);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);

        float density = context.getResources().getDisplayMetrics().density;
        horizPadPx = 28f * density;
        updateViewportPadding(context.getResources().getDisplayMetrics().heightPixels);

        scroller = new OverScroller(context);
        gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
            @Override
            public boolean onDown(MotionEvent e) {
                long nowUptime = SystemClock.uptimeMillis();
                // Android GestureDetector 在第二次点击 ACTION_DOWN 时先调用 onDoubleTap 再调用 onDown，
                // 此处保留 120ms 内刚触发的双击滚动动画，避免被立即 abortAnimation() 打断。
                if (justDoubleTapped && (nowUptime - lastDoubleTapUptimeMs) < 120L) {
                    return true;
                }
                justDoubleTapped = false;
                aiSmoothFollowActive = false;
                if (!scroller.isFinished()) {
                    scroller.abortAnimation();
                }
                isUserDragging = false;
                isUserFlinging = false;
                return true;
            }

            @Override
            public boolean onSingleTapUp(MotionEvent e) {
                long now = SystemClock.uptimeMillis();
                if (!justDoubleTapped && lastSingleTapUpMs >= 0L
                        && (now - lastSingleTapUpMs) <= RELAXED_DOUBLE_TAP_WINDOW_MS) {
                    lastSingleTapUpMs = -1L;
                    justDoubleTapped = true;
                    lastDoubleTapUptimeMs = now;
                    suppressNextSingleTapConfirmed = true;
                    isUserDragging = false;
                    isUserFlinging = false;
                    if (interactionListener != null) {
                        interactionListener.onDoubleTap();
                    }
                    return true;
                } else if (!justDoubleTapped) {
                    lastSingleTapUpMs = now;
                    suppressNextSingleTapConfirmed = false;
                }
                return false;
            }

            @Override
            public boolean onSingleTapConfirmed(MotionEvent e) {
                if (suppressNextSingleTapConfirmed) {
                    suppressNextSingleTapConfirmed = false;
                    return true;
                }
                if (interactionListener != null) {
                    interactionListener.onSingleTap();
                }
                return true;
            }

            @Override
            public boolean onDoubleTap(MotionEvent e) {
                lastSingleTapUpMs = -1L;
                suppressNextSingleTapConfirmed = false;
                justDoubleTapped = true;
                lastDoubleTapUptimeMs = SystemClock.uptimeMillis();
                isUserDragging = false;
                isUserFlinging = false;
                if (interactionListener != null) {
                    interactionListener.onDoubleTap();
                }
                return true;
            }

            @Override
            public boolean onScroll(MotionEvent e1, MotionEvent e2, float distanceX, float distanceY) {
                if (justDoubleTapped) return true;
                lastSingleTapUpMs = -1L;
                isUserDragging = true;
                aiSmoothFollowActive = false;
                if (!scroller.isFinished()) {
                    scroller.abortAnimation();
                }
                scrollByDelta(distanceY);
                return true;
            }

            @Override
            public boolean onFling(MotionEvent e1, MotionEvent e2, float velocityX, float velocityY) {
                if (justDoubleTapped) return true;
                lastSingleTapUpMs = -1L;
                isUserDragging = true;
                isUserFlinging = true;
                aiSmoothFollowActive = false;
                float vy = -velocityY;
                scroller.fling(0, Math.round(scrollY), 0, Math.round(vy), 0, 0, 0, Math.round(maxScrollY));
                postInvalidateOnAnimation();
                return true;
            }

            @Override
            public void onLongPress(MotionEvent e) {
                lastSingleTapUpMs = -1L;
                if (interactionListener != null && !lines.isEmpty()) {
                    float touchY = e.getY();
                    int idx = (int) Math.floor((scrollY + touchY - topPadPx) / lineHeightPx);
                    idx = Math.max(0, Math.min(lines.size() - 1, idx));
                    interactionListener.onLongPressOffset(lines.get(idx).startOffset);
                }
            }
        });
    }

    private void updateViewportPadding(int viewH) {
        float density = getResources().getDisplayMetrics().density;
        int h = viewH > 0 ? viewH : getResources().getDisplayMetrics().heightPixels;
        float minTop = Math.max(84f * density, safeInsetTop + 48f * density);
        float maxTop = Math.max(minTop, 240f * density);
        topPadPx = Math.max(minTop, Math.min(maxTop, h * 0.30f));
        bottomPadPx = Math.max(220f * density, h * 0.65f) + safeInsetBottom;
        if (interactionListener != null) {
            interactionListener.onReadingLineChanged(topPadPx);
        }
    }

    public float getReadingLineY() {
        return topPadPx;
    }

    public void setInteractionListener(OnPrompterInteractionListener listener) {
        this.interactionListener = listener;
        if (this.interactionListener != null) {
            this.interactionListener.onReadingLineChanged(topPadPx);
        }
    }

    public void setScript(String script) {
        this.rawScript = script == null ? "" : script;
        this.targetHighlightedIndex = 0;
        this.animatedHighlightIndex = 0f;
        this.scrollY = 0f;
        this.scrollSubPixelRemainder = 0f;
        this.aiSmoothFollowActive = false;
        this.aiTargetScrollY = 0f;
        this.lastNotifiedPermille = -1;
        if (!scroller.isFinished()) scroller.abortAnimation();
        relayoutLines();
        notifyProgress();
        invalidate();
    }

    public void setStyleParams(float fontSizeSp, float lineSpacingMult, boolean alignLeft, boolean mirror) {
        boolean needRelayout = (this.fontSizeSp != fontSizeSp) || (this.lineSpacingMult != lineSpacingMult);
        this.fontSizeSp = fontSizeSp;
        this.lineSpacingMult = lineSpacingMult;
        this.isAlignLeft = alignLeft;
        this.isMirror = mirror;
        if (needRelayout) {
            relayoutLines();
        }
        invalidate();
    }

    public void setHighlightedIndex(int index, boolean smooth) {
        this.targetHighlightedIndex = Math.max(0, index);
        if (!smooth) {
            this.animatedHighlightIndex = this.targetHighlightedIndex;
        }
        invalidate();
    }

    public int getCharOffsetAtScrollY(float y) {
        if (lines.isEmpty() || lineHeightPx <= 0f) return 0;
        int idx = (int) Math.floor((y + lineHeightPx * 0.35f) / lineHeightPx);
        idx = Math.max(0, Math.min(lines.size() - 1, idx));
        return lines.get(idx).startOffset;
    }

    /**
     * 回退半屏内容：返回回退目标行的原始字符偏移，若已在顶部则返回 -1
     */
    public int scrollBackHalfScreen() {
        if (lines.isEmpty() || lineHeightPx <= 0f) return -1;
        aiSmoothFollowActive = false;
        if (!scroller.isFinished()) scroller.abortAnimation();
        if (scrollY <= 2f) {
            scrollY = 0f;
            scrollSubPixelRemainder = 0f;
            notifyProgress();
            invalidate();
            return -1;
        }
        int viewH = getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels;
        float deltaPx = Math.max(lineHeightPx * 2f, viewH * 0.5f);
        float targetY = Math.max(0f, scrollY - deltaPx);
        scrollSubPixelRemainder = 0f;
        int startY = Math.round(scrollY);
        int dy = Math.round(targetY - startY);
        if (Math.abs(dy) < 2) {
            scrollY = targetY;
            notifyProgress();
            invalidate();
            return getCharOffsetAtScrollY(targetY);
        }
        scroller.startScroll(0, startY, 0, dy, 280);
        postInvalidateOnAnimation();
        return getCharOffsetAtScrollY(targetY);
    }

    public void scrollBackLines(int lineCount) {
        if (lines.isEmpty() || lineHeightPx <= 0) return;
        aiSmoothFollowActive = false;
        if (!scroller.isFinished()) scroller.abortAnimation();
        float targetY = Math.max(0f, scrollY - lineCount * lineHeightPx);
        scrollSubPixelRemainder = 0f;
        int startY = Math.round(scrollY);
        int dy = Math.round(targetY - startY);
        if (Math.abs(dy) < 2) {
            scrollY = targetY;
            notifyProgress();
            invalidate();
            return;
        }
        scroller.startScroll(0, startY, 0, dy, 240);
        postInvalidateOnAnimation();
    }

    /**
     * AI 跟读平滑阻尼跟随：通过持续插值逐步逼近目标行，避免每字重启 scroller 导致生硬顿挫
     */
    public void smoothScrollToCharOffset(int offset) {
        if (lines.isEmpty()) return;
        int lineIdx = findLineForOffset(offset);
        aiTargetScrollY = Math.max(0f, Math.min(maxScrollY, lineIdx * lineHeightPx));
        if (Math.abs(aiTargetScrollY - scrollY) < 1.5f) {
            scrollY = aiTargetScrollY;
            aiSmoothFollowActive = false;
            notifyProgress();
            invalidate();
            return;
        }
        if (!scroller.isFinished()) scroller.abortAnimation();
        aiSmoothFollowActive = true;
        postInvalidateOnAnimation();
    }

    public int[] getVisibleCharRange() {
        if (lines.isEmpty()) return new int[]{0, 0};
        int viewH = getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels;
        int first = Math.max(0, (int) Math.floor((scrollY - topPadPx) / lineHeightPx));
        int last = Math.min(lines.size() - 1, (int) Math.ceil((scrollY + viewH - topPadPx) / lineHeightPx));
        if (first > last) first = last;
        return new int[]{lines.get(first).startOffset, lines.get(last).endOffset};
    }

    public int getFocusLineCharOffset() {
        return getCharOffsetAtScrollY(scrollY);
    }

    public float getScrollYPos() {
        return scrollY;
    }

    public boolean isAtBottom() {
        return maxScrollY > 0f && scrollY >= maxScrollY - 2f;
    }

    public void setHorizontalMarginPct(int pct) {
        int clamped = Math.max(0, Math.min(30, pct));
        if (this.horizontalMarginPct == clamped) return;
        float prevRatio = (maxScrollY > 0f) ? (scrollY / maxScrollY) : 0f;
        this.horizontalMarginPct = clamped;
        relayoutLines();
        if (prevRatio > 0f && maxScrollY > 0f) {
            scrollY = Math.max(0f, Math.min(maxScrollY, prevRatio * maxScrollY));
        }
        notifyProgress();
        invalidate();
    }

    public int getHorizontalMarginPct() {
        return horizontalMarginPct;
    }

    public void setSafeInsets(int left, int top, int right, int bottom) {
        int l = Math.max(0, left);
        int t = Math.max(0, top);
        int r = Math.max(0, right);
        int b = Math.max(0, bottom);
        if (safeInsetLeft == l && safeInsetTop == t && safeInsetRight == r && safeInsetBottom == b) {
            return;
        }
        float prevRatio = (maxScrollY > 0f) ? (scrollY / maxScrollY) : 0f;
        safeInsetLeft = l;
        safeInsetTop = t;
        safeInsetRight = r;
        safeInsetBottom = b;
        relayoutLines();
        if (prevRatio > 0f && maxScrollY > 0f) {
            scrollY = Math.max(0f, Math.min(maxScrollY, prevRatio * maxScrollY));
        }
        notifyProgress();
        invalidate();
    }

    public void restoreState(float savedScrollY, int savedHighlightIdx) {
        this.aiSmoothFollowActive = false;
        this.scrollY = Math.max(0f, Math.min(maxScrollY, savedScrollY));
        this.targetHighlightedIndex = Math.max(0, savedHighlightIdx);
        this.animatedHighlightIndex = this.targetHighlightedIndex;
        notifyProgress();
        invalidate();
    }

    public List<Chapter> getChapters() {
        return chapters;
    }

    public String getChapterTitleAtProgress(float progress01) {
        if (chapters.isEmpty()) return "";
        float targetY = Math.max(0f, Math.min(maxScrollY, progress01 * maxScrollY));
        String title = "";
        for (Chapter ch : chapters) {
            if (ch.scrollY <= targetY + lineHeightPx * 0.5f) {
                title = ch.title;
            } else {
                break;
            }
        }
        return title;
    }

    public void seekToProgress(float progress01, boolean snapToNearestChapter) {
        float targetY = Math.max(0f, Math.min(maxScrollY, progress01 * maxScrollY));
        if (snapToNearestChapter && !chapters.isEmpty() && maxScrollY > 0f) {
            float snapThreshold = Math.max(lineHeightPx * 2f, maxScrollY * 0.035f);
            Chapter best = null;
            float bestDist = Float.MAX_VALUE;
            for (Chapter ch : chapters) {
                float d = Math.abs(ch.scrollY - targetY);
                if (d < bestDist && d <= snapThreshold) {
                    bestDist = d;
                    best = ch;
                }
            }
            if (best != null) {
                targetY = Math.max(0f, Math.min(maxScrollY, best.scrollY));
            }
        }
        aiSmoothFollowActive = false;
        if (!scroller.isFinished()) scroller.abortAnimation();
        scrollY = targetY;
        notifyProgress();
        invalidate();
    }

    public void resetToTop() {
        this.targetHighlightedIndex = 0;
        this.animatedHighlightIndex = 0f;
        this.scrollY = 0f;
        this.scrollSubPixelRemainder = 0f;
        this.aiSmoothFollowActive = false;
        this.aiTargetScrollY = 0f;
        this.lastNotifiedPermille = -1;
        if (!scroller.isFinished()) scroller.abortAnimation();
        notifyProgress();
        invalidate();
    }

    public boolean scrollByDelta(float dy) {
        if (getWidth() <= 0 || getHeight() <= 0) {
            return true;
        }
        aiSmoothFollowActive = false;
        advanceScroller();
        if (!scroller.isFinished()) {
            return true;
        }
        if (maxScrollY <= 0f) {
            if (dy > 0 && interactionListener != null) {
                interactionListener.onReachBottom();
            }
            return false;
        }
        scrollSubPixelRemainder += dy;
        int intDy = (int) scrollSubPixelRemainder;
        if (intDy == 0) {
            return true;
        }
        scrollSubPixelRemainder -= intDy;

        float next = scrollY + intDy;
        if (next >= maxScrollY) {
            scrollY = Math.round(maxScrollY);
            scrollSubPixelRemainder = 0f;
            notifyProgress();
            invalidate();
            if (intDy > 0 && interactionListener != null) {
                interactionListener.onReachBottom();
            }
            return false;
        }
        scrollY = Math.max(0f, Math.round(next));
        notifyProgress();
        invalidate();
        return true;
    }

    private int findLineForOffset(int offset) {
        int lo = 0, hi = lines.size() - 1;
        while (lo < hi) {
            int mid = (lo + hi) >>> 1;
            if (offset < lines.get(mid).endOffset) {
                hi = mid;
            } else {
                lo = mid + 1;
            }
        }
        return lo;
    }

    private void notifyProgress() {
        if (interactionListener == null) return;
        float p = (maxScrollY > 0f) ? (scrollY / maxScrollY) : 0f;
        p = Math.max(0f, Math.min(1f, p));
        int permille = Math.round(p * 1000f);
        if (permille == lastNotifiedPermille) return;
        lastNotifiedPermille = permille;
        interactionListener.onScrollProgress(p, getChapterTitleAtProgress(p));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (h > 0) {
            updateViewportPadding(h);
        }
        if (w != oldw && w > 0) {
            float prevRatio = (maxScrollY > 0f) ? (scrollY / maxScrollY) : 0f;
            relayoutLines();
            if (prevRatio > 0f && maxScrollY > 0f) {
                scrollY = Math.max(0f, Math.min(maxScrollY, prevRatio * maxScrollY));
            }
            notifyProgress();
        } else if (h != oldh && h > 0) {
            float totalContentHeight = topPadPx + lines.size() * lineHeightPx + bottomPadPx;
            maxScrollY = Math.max(0f, totalContentHeight - h);
            if (scrollY > maxScrollY) scrollY = maxScrollY;
            notifyProgress();
            invalidate();
        }
    }

    private boolean advanceScroller() {
        if (scroller.computeScrollOffset()) {
            scrollY = Math.max(0f, Math.min(maxScrollY, scroller.getCurrY()));
            notifyProgress();
            return true;
        } else if (isUserFlinging) {
            isUserFlinging = false;
            isUserDragging = false;
            if (interactionListener != null) {
                interactionListener.onUserScrollFinished();
            }
        }
        return false;
    }

    @Override
    public void computeScroll() {
        if (advanceScroller()) {
            postInvalidateOnAnimation();
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        boolean handled = gestureDetector.onTouchEvent(event);
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (justDoubleTapped) {
                justDoubleTapped = false;
                isUserDragging = false;
            } else if (isUserDragging && !isUserFlinging) {
                isUserDragging = false;
                if (interactionListener != null) {
                    interactionListener.onUserScrollFinished();
                }
            } else {
                isUserDragging = false;
            }
        }
        return handled || super.onTouchEvent(event);
    }

    private void relayoutLines() {
        lines.clear();
        chapters.clear();
        int viewH = getHeight() > 0 ? getHeight() : getResources().getDisplayMetrics().heightPixels;
        updateViewportPadding(viewH);

        float textPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, fontSizeSp, getResources().getDisplayMetrics());
        normalPaint.setTextSize(textPx);
        boldPaint.setTextSize(textPx);

        Paint.FontMetrics fm = normalPaint.getFontMetrics();
        float rawHeight = fm.descent - fm.ascent;
        lineHeightPx = Math.max(20f, rawHeight * lineSpacingMult);
        baselineOffsetPx = -fm.ascent;

        float density = getResources().getDisplayMetrics().density;
        int viewW = getWidth();
        if (viewW <= 0) {
            viewW = getResources().getDisplayMetrics().widthPixels;
        }
        float baseH = horizPadPx;
        float extraSide = viewW * (horizontalMarginPct / 100f);
        float maxSideInset = Math.max(safeInsetLeft, safeInsetRight);
        float symmetricPad = Math.max(baseH, maxSideInset + 16f * density) + extraSide;
        effectiveLeftPadPx = symmetricPad;
        effectiveRightPadPx = symmetricPad;
        if (viewW - effectiveLeftPadPx - effectiveRightPadPx < 120f) {
            float spare = Math.max(0f, viewW - 120f);
            effectiveLeftPadPx = spare * 0.5f;
            effectiveRightPadPx = spare * 0.5f;
        }
        effectiveMaxLineW = Math.max(120f, viewW - effectiveLeftPadPx - effectiveRightPadPx);

        if (rawScript == null || rawScript.isEmpty()) {
            maxScrollY = 0f;
            return;
        }

        int len = rawScript.length();
        int i = 0;
        while (i < len) {
            int nl = rawScript.indexOf('\n', i);
            int segEnd = (nl == -1) ? len : nl;

            if (segEnd == i) {
                lines.add(new LineItem(i, Math.min(len, i + 1), new ArrayList<>(), 0f, false));
                i = (nl == -1) ? len : nl + 1;
                continue;
            }

            // 检测 Markdown 标题 (# 标题)
            int contentStart = i;
            boolean isHeading = false;
            int hashCount = 0;
            while (contentStart + hashCount < segEnd && rawScript.charAt(contentStart + hashCount) == '#') {
                hashCount++;
            }
            if (hashCount >= 1 && hashCount <= 6 && contentStart + hashCount < segEnd
                    && rawScript.charAt(contentStart + hashCount) == ' ') {
                isHeading = true;
                String headingTitle = rawScript.substring(contentStart + hashCount + 1, segEnd)
                        .replace("**", "").trim();
                float chapterY = lines.size() * lineHeightPx;
                chapters.add(new Chapter(headingTitle, i, chapterY));
                contentStart = contentStart + hashCount + 1;
            }

            List<Run> segRuns = parseRunsForSegment(rawScript, contentStart, segEnd, isHeading);
            wrapRunsIntoLines(segRuns, i, (nl == -1) ? len : nl + 1, effectiveMaxLineW, isHeading);
            i = (nl == -1) ? len : nl + 1;
        }

        float totalContentHeight = topPadPx + lines.size() * lineHeightPx + bottomPadPx;
        maxScrollY = Math.max(0f, totalContentHeight - viewH);
        if (scrollY > maxScrollY) scrollY = maxScrollY;
    }

    private List<Run> parseRunsForSegment(String s, int start, int end, boolean forceBold) {
        List<Run> out = new ArrayList<>();
        int idx = start;
        while (idx < end) {
            int open = s.indexOf("**", idx);
            if (open < 0 || open >= end) {
                if (idx < end) {
                    String part = s.substring(idx, end);
                    Paint p = forceBold ? boldPaint : normalPaint;
                    out.add(new Run(part, forceBold, p.measureText(part), idx, end));
                }
                break;
            }
            if (open > idx) {
                String pre = s.substring(idx, open);
                Paint p = forceBold ? boldPaint : normalPaint;
                out.add(new Run(pre, forceBold, p.measureText(pre), idx, open));
            }
            int close = s.indexOf("**", open + 2);
            if (close < 0 || close >= end) {
                String rest = s.substring(open, end);
                Paint p = forceBold ? boldPaint : normalPaint;
                out.add(new Run(rest, forceBold, p.measureText(rest), open, end));
                break;
            }
            String boldPart = s.substring(open + 2, close);
            if (!boldPart.isEmpty()) {
                out.add(new Run(boldPart, true, boldPaint.measureText(boldPart), open + 2, close));
            }
            idx = close + 2;
        }
        return out;
    }

    private void wrapRunsIntoLines(List<Run> segRuns, int segStartOffset, int segEndOffset, float maxLineW, boolean isHeading) {
        List<Run> curLineRuns = new ArrayList<>();
        float curW = 0f;
        int curStartOff = segStartOffset;

        for (Run r : segRuns) {
            Paint p = r.isBold ? boldPaint : normalPaint;
            String txt = r.text;
            int pos = 0;
            while (pos < txt.length()) {
                float avail = maxLineW - curW;
                int subRawStart = r.rawStart + pos;
                if (avail <= 4f && !curLineRuns.isEmpty()) {
                    lines.add(new LineItem(curStartOff, subRawStart, curLineRuns, curW, isHeading));
                    curLineRuns = new ArrayList<>();
                    curW = 0f;
                    curStartOff = subRawStart;
                    avail = maxLineW;
                }
                int fit = p.breakText(txt, pos, txt.length(), true, avail, null);
                if (fit <= 0) fit = 1;
                String sub = txt.substring(pos, pos + fit);
                float subW = p.measureText(sub);
                int subRawEnd = subRawStart + fit;
                curLineRuns.add(new Run(sub, r.isBold, subW, subRawStart, subRawEnd));
                curW += subW;
                pos += fit;
            }
        }
        lines.add(new LineItem(curStartOff, Math.max(curStartOff, segEndOffset), curLineRuns, curW, isHeading));
    }

    private int blendColor(int cFrom, int cTo, float t) {
        t = Math.max(0f, Math.min(1f, t));
        int a = Math.round(Color.alpha(cFrom) + (Color.alpha(cTo) - Color.alpha(cFrom)) * t);
        int r = Math.round(Color.red(cFrom) + (Color.red(cTo) - Color.red(cFrom)) * t);
        int g = Math.round(Color.green(cFrom) + (Color.green(cTo) - Color.green(cFrom)) * t);
        int b = Math.round(Color.blue(cFrom) + (Color.blue(cTo) - Color.blue(cFrom)) * t);
        return Color.argb(a, r, g, b);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (lines.isEmpty()) return;

        boolean needMoreAnim = advanceScroller();

        // 平滑推进 AI 目标滚动位置
        if (aiSmoothFollowActive) {
            float scrollDiff = aiTargetScrollY - scrollY;
            if (Math.abs(scrollDiff) <= 0.8f) {
                scrollY = aiTargetScrollY;
                aiSmoothFollowActive = false;
            } else {
                float step = scrollDiff * 0.16f;
                if (Math.abs(step) < 0.6f) {
                    step = Math.copySign(Math.min(Math.abs(scrollDiff), 0.6f), scrollDiff);
                }
                scrollY = Math.max(0f, Math.min(maxScrollY, scrollY + step));
                needMoreAnim = true;
            }
            notifyProgress();
        }

        // 平滑推进 KTV 高亮游标
        float diff = targetHighlightedIndex - animatedHighlightIndex;
        if (Math.abs(diff) > 0.08f) {
            animatedHighlightIndex += diff * 0.28f;
            needMoreAnim = true;
        } else {
            animatedHighlightIndex = targetHighlightedIndex;
        }

        int viewW = getWidth();
        int viewH = getHeight();
        if (viewW <= 0 || viewH <= 0) return;

        boolean hasSafeClip = safeInsetLeft > 0 || safeInsetTop > 0 || safeInsetRight > 0;
        if (hasSafeClip) {
            canvas.save();
            canvas.clipRect(safeInsetLeft, safeInsetTop, viewW - safeInsetRight, viewH);
        }

        if (isMirror) {
            canvas.save();
            canvas.scale(-1f, 1f, viewW / 2f, viewH / 2f);
        }

        int firstLine = Math.max(0, (int) Math.floor((scrollY - topPadPx) / lineHeightPx) - 1);
        int lastLine = Math.min(lines.size() - 1, (int) Math.ceil((scrollY + viewH - topPadPx) / lineHeightPx) + 1);

        int yellow = COLOR_YELLOW;
        int cyan = COLOR_CYAN;
        int headingColor = COLOR_HEADING;

        for (int idx = firstLine; idx <= lastLine; idx++) {
            LineItem line = lines.get(idx);
            if (line.runs.isEmpty()) continue;

            float y = topPadPx + idx * lineHeightPx - scrollY + baselineOffsetPx;
            float x = isAlignLeft
                    ? effectiveLeftPadPx
                    : Math.max(effectiveLeftPadPx, effectiveLeftPadPx + (effectiveMaxLineW - line.totalWidth) / 2f);

            boolean fullyRead = animatedHighlightIndex >= line.endOffset;
            boolean fullyUnread = animatedHighlightIndex <= line.startOffset;

            if (fullyRead || fullyUnread) {
                for (int r = 0; r < line.runs.size(); r++) {
                    Run run = line.runs.get(r);
                    Paint p = run.isBold ? boldPaint : normalPaint;
                    int unreadCol = line.isHeading ? headingColor : (run.isBold ? cyan : Color.WHITE);
                    p.setColor(fullyRead ? yellow : unreadCol);
                    canvas.drawText(run.text, x, y, p);
                    x += run.width;
                }
            } else {
                for (int r = 0; r < line.runs.size(); r++) {
                    Run run = line.runs.get(r);
                    float runStartX = x;
                    Paint p = run.isBold ? boldPaint : normalPaint;
                    int unreadCol = line.isHeading ? headingColor : (run.isBold ? cyan : Color.WHITE);

                    if (animatedHighlightIndex >= run.rawEnd) {
                        p.setColor(yellow);
                        canvas.drawText(run.text, runStartX, y, p);
                    } else if (animatedHighlightIndex <= run.rawStart) {
                        p.setColor(unreadCol);
                        canvas.drawText(run.text, runStartX, y, p);
                    } else {
                        int rLen = run.text.length();
                        float localLimit = Math.max(0f, animatedHighlightIndex - run.rawStart);
                        int split = Math.min(rLen, Math.max(0, (int) Math.floor(localLimit)));
                        float edgeFrac = localLimit - split;
                        float drawX = runStartX;
                        if (split > 0) {
                            String readPart = run.text.substring(0, split);
                            p.setColor(yellow);
                            canvas.drawText(readPart, drawX, y, p);
                            drawX += p.measureText(readPart);
                        }
                        if (split < rLen) {
                            String edgeChar = run.text.substring(split, split + 1);
                            p.setColor(blendColor(unreadCol, yellow, edgeFrac));
                            canvas.drawText(edgeChar, drawX, y, p);
                            drawX += p.measureText(edgeChar);
                            if (split + 1 < rLen) {
                                String rest = run.text.substring(split + 1);
                                p.setColor(unreadCol);
                                canvas.drawText(rest, drawX, y, p);
                            }
                        }
                    }
                    x = runStartX + run.width;
                }
            }
        }

        if (isMirror) {
            canvas.restore();
        }
        if (hasSafeClip) {
            canvas.restore();
        }
        if (needMoreAnim) {
            postInvalidateOnAnimation();
        }
    }
}
