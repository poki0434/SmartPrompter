package com.smartprompter.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

/**
 * 二级草稿编辑页右侧竖向可拖动进度条，适配长文稿快速定位。
 */
public class EditorVerticalScrubberView extends View {

    public interface OnScrubListener {
        void onScrub(float progress01, boolean fromUser);
        void onScrubStateChanged(boolean dragging);
    }

    private final Paint trackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint thumbPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF trackRect = new RectF();
    private final RectF thumbRect = new RectF();

    private float progress01 = 0f;
    private boolean isDragging = false;
    private boolean scrollEnabled = true;
    private OnScrubListener listener;

    private final float density;

    public EditorVerticalScrubberView(Context context) {
        this(context, null);
    }

    public EditorVerticalScrubberView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public EditorVerticalScrubberView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        trackPaint.setColor(Color.parseColor("#334155"));
        thumbPaint.setColor(Color.parseColor("#38BDF8"));
    }

    public void setOnScrubListener(OnScrubListener listener) {
        this.listener = listener;
    }

    public void setScrollEnabled(boolean enabled) {
        if (this.scrollEnabled == enabled) return;
        this.scrollEnabled = enabled;
        if (!enabled) {
            this.isDragging = false;
            this.progress01 = 0f;
            setAlpha(0.28f);
        } else {
            setAlpha(1.0f);
        }
        invalidate();
    }

    public void setProgress(float progress01) {
        float clamped = Math.max(0f, Math.min(1f, progress01));
        if (Math.abs(clamped - this.progress01) > 0.001f) {
            this.progress01 = clamped;
            invalidate();
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int w = getWidth();
        int h = getHeight();
        if (w <= 0 || h <= 0) return;

        float padV = 6f * density;
        float trackW = 4f * density;
        float thumbW = isDragging ? 10f * density : 7f * density;
        float thumbH = Math.max(32f * density, h * 0.10f);
        float usableH = Math.max(1f, h - padV * 2f - thumbH);

        float cx = w / 2f;
        trackRect.set(cx - trackW / 2f, padV, cx + trackW / 2f, h - padV);
        canvas.drawRoundRect(trackRect, trackW / 2f, trackW / 2f, trackPaint);

        float thumbTop = padV + progress01 * usableH;
        thumbRect.set(cx - thumbW / 2f, thumbTop, cx + thumbW / 2f, thumbTop + thumbH);
        thumbPaint.setColor(isDragging ? Color.parseColor("#60A5FA") : Color.parseColor("#38BDF8"));
        canvas.drawRoundRect(thumbRect, thumbW / 2f, thumbW / 2f, thumbPaint);
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (!scrollEnabled) return false;
        int h = getHeight();
        if (h <= 0) return super.onTouchEvent(event);

        float padV = 6f * density;
        float thumbH = Math.max(32f * density, h * 0.10f);
        float usableH = Math.max(1f, h - padV * 2f - thumbH);

        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                getParent().requestDisallowInterceptTouchEvent(true);
                isDragging = true;
                if (listener != null) listener.onScrubStateChanged(true);
                updateFromTouchY(event.getY(), padV, thumbH, usableH);
                return true;
            case MotionEvent.ACTION_MOVE:
                updateFromTouchY(event.getY(), padV, thumbH, usableH);
                return true;
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                isDragging = false;
                if (listener != null) listener.onScrubStateChanged(false);
                invalidate();
                return true;
        }
        return super.onTouchEvent(event);
    }

    private void updateFromTouchY(float y, float padV, float thumbH, float usableH) {
        float p = (y - padV - thumbH / 2f) / usableH;
        progress01 = Math.max(0f, Math.min(1f, p));
        invalidate();
        if (listener != null) {
            listener.onScrub(progress01, true);
        }
    }
}
