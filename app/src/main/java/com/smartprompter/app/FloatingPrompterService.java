package com.smartprompter.app;

import android.animation.ValueAnimator;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.SystemClock;
import android.support.v4.media.session.MediaSessionCompat;
import android.support.v4.media.session.PlaybackStateCompat;
import android.text.Layout;
import android.text.Spannable;
import android.text.SpannableString;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.util.DisplayMetrics;
import android.view.Choreographer;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.media.session.MediaButtonReceiver;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 半透明悬浮窗提词服务 (v82)
 * 支持拖动位置、拉伸宽高、背景透明度、点击穿透锁定、屏幕/耳机双击半屏回滚、以及共享 AI 语义对齐引擎
 */
public class FloatingPrompterService extends Service {

    public static final String EXTRA_SCRIPT = "extra_script";
    public static final String ACTION_UNLOCK = "com.smartprompter.app.ACTION_UNLOCK_FLOAT";
    public static final String ACTION_CLOSE = "com.smartprompter.app.ACTION_CLOSE_FLOAT";

    private static final String PREF_NAME = "SmartPrompterPrefs";
    private static final String KEY_FLOAT_X = "key_float_x";
    private static final String KEY_FLOAT_Y = "key_float_y";
    private static final String KEY_FLOAT_W = "key_float_w";
    private static final String KEY_FLOAT_H = "key_float_h";
    private static final String KEY_FLOAT_ALPHA = "key_float_alpha";
    private static final String KEY_FLOAT_FONT_SIZE = "key_float_font_size";
    private static final String KEY_FLOAT_SPEED = "key_float_speed";
    private static final String KEY_ALIGN_LEFT = "key_align_left";
    private static final String KEY_MIRROR = "key_mirror";
    private static final String KEY_VOICE_FOLLOW = "key_voice_follow";
    private static final String KEY_BT_MIC = "key_bt_mic";

    private WindowManager windowManager;
    private View floatView;
    private WindowManager.LayoutParams params;

    private LinearLayout floatRootContainer;
    private View floatDragHandle;
    private View layoutFloatOpacityBar;
    private TextView tvFloatOpacityVal;
    private Button btnFloatOpacityToggle;
    private View floatBottomBar;
    private LinearLayout layoutFloatAiBadge;
    private View viewFloatAiDot;
    private TextView tvFloatAiStatus;
    private LinearLayout floatTextWrapper;
    private ScrollView floatScrollContainer;
    private TextView tvFloatText;
    private TextView tvFloatHud;
    private TextView tvFloatSpeed;
    private Button btnFloatPlay;
    private ImageButton btnFloatMirror;
    private ImageButton btnFloatAlign;
    private Button btnFloatAi;
    private ImageButton btnFloatMic;

    private String scriptText = "";
    private int currentSpeed = 30;
    private int floatFontSize = 20;
    private int floatAlpha = 55; // 5 ~ 90 (%)
    private boolean isAlignLeft = false;
    private boolean isPlaying = false;
    private boolean isMirror = false;
    private boolean isAiOn = false;
    private boolean isAiPaused = false;
    private boolean useBluetoothMic = false;
    private String cachedFloatAiText = "AI 聆听中";
    private long ignoreAiMatchUntilMs = 0L;
    private boolean isFloatHudVisibleRequested = false;
    private final ForegroundColorSpan ktvSpan = new ForegroundColorSpan(Color.parseColor("#FACC15"));
    private boolean isLocked = false;

    private float currentScrollY = 0f;
    private long lastFrameTime = 0L;
    private int highlightedIndex = 0;
    private ValueAnimator scrollBackAnimator;

    private final Runnable revertFloatAiPreviewRunnable = () -> {
        if (isAiOn && !isAiPaused && tvFloatAiStatus != null) {
            tvFloatAiStatus.setText(cachedFloatAiText);
        }
    };

    private void syncFloatMicButton() {
        if (btnFloatMic == null) return;
        btnFloatMic.setImageResource(useBluetoothMic ? R.drawable.ic_mic_bluetooth : R.drawable.ic_mic_phone);
        btnFloatMic.setColorFilter(Color.parseColor(useBluetoothMic ? "#38BDF8" : "#CBD5E1"));
    }

    private VoiceFollower voiceFollower;
    private final SpeechScriptMatcher scriptMatcher = new SpeechScriptMatcher();
    private MediaSessionCompat mediaSession;
    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SilentMediaKeepAlive silentKeepAlive = new SilentMediaKeepAlive("FloatSilentKeepAlive");

    private long lastPlayPauseKeyTime = -1000L;
    private long lastSkipKeyTime = -1000L;
    private long lastPlayPauseDownMs = -1L;
    private long lastSkipDownMs = -1L;
    private final Runnable hideFloatHudRunnable = () -> {
        if (tvFloatHud == null) return;
        isFloatHudVisibleRequested = false;
        tvFloatHud.animate().cancel();
        tvFloatHud.animate().alpha(0f).setDuration(200).withEndAction(() -> {
            if (!isFloatHudVisibleRequested && tvFloatHud != null) {
                tvFloatHud.setVisibility(View.GONE);
            }
        }).start();
    };

    private GestureDetector tapDetector;
    private int touchSlopPx = 12;
    private float touchDownY = 0f;
    private float lastTouchY = 0f;
    private boolean isDraggingText = false;
    private boolean justDoubleTapped = false;
    private long lastDoubleTapUptimeMs = 0L;
    private static final long RELAXED_DOUBLE_TAP_WINDOW_MS = 550L;
    private static final long SCREEN_LATE_DOUBLE_TAP_REVERT_MS = 650L;
    private long lastSingleTapUpMs = -1L;
    private boolean suppressNextSingleTapConfirmed = false;
    private long lastScreenSingleTapToggleMs = -1L;
    private boolean lastScreenSingleTapWasAi = false;
    private boolean lastScreenSingleTapPrePlaying = false;
    private boolean lastScreenSingleTapPreAiPaused = false;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
        silentKeepAlive.setLoggerContext(this);
        touchSlopPx = ViewConfiguration.get(this).getScaledTouchSlop();
        setupMediaSession();
        startForegroundNotification(false);
        initOverlayWindow();
        reclaimFloatMediaFocus();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null) {
            String action = intent.getAction();
            if (ACTION_UNLOCK.equals(action)) {
                setLocked(false);
                return START_STICKY;
            } else if (ACTION_CLOSE.equals(action)) {
                stopSelf();
                return START_NOT_STICKY;
            }
            String s = intent.getStringExtra(EXTRA_SCRIPT);
            if (s != null) {
                scriptText = s;
                scriptMatcher.setScript(scriptText);
                highlightedIndex = 0;
                isAiPaused = false;
                ignoreAiMatchUntilMs = 0L;
                currentScrollY = 0f;
                if (scrollBackAnimator != null) scrollBackAnimator.cancel();
                if (floatTextWrapper != null) floatTextWrapper.setTranslationY(0f);
                renderText();
            }
        }
        reclaimFloatMediaFocus();
        return START_STICKY;
    }

    private void startForegroundNotification(boolean locked) {
        String channelId = "float_prompter_channel";
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && nm != null) {
            NotificationChannel ch = new NotificationChannel(
                    channelId, "悬浮窗提词", NotificationManager.IMPORTANCE_LOW);
            nm.createNotificationChannel(ch);
        }

        Intent unlockIntent = new Intent(this, FloatingPrompterService.class);
        unlockIntent.setAction(ACTION_UNLOCK);
        int pFlags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent unlockPi = PendingIntent.getService(this, 1, unlockIntent, pFlags);

        Intent closeIntent = new Intent(this, FloatingPrompterService.class);
        closeIntent.setAction(ACTION_CLOSE);
        PendingIntent closePi = PendingIntent.getService(this, 2, closeIntent, pFlags);

        NotificationCompat.Builder builder = new NotificationCompat.Builder(this, channelId)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle("悬浮提词器运行中")
                .setContentText(locked ? "已锁定穿透：点此解锁悬浮窗" : "可随时拖动或调整大小")
                .setOngoing(true)
                .setContentIntent(unlockPi)
                .addAction(0, "解锁", unlockPi)
                .addAction(0, "关闭", closePi);
        if (mediaSession != null) {
            builder.setStyle(new androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession.getSessionToken()));
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(1002, builder.build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(1002, builder.build());
        }
    }

    private void safeUpdateOverlayLayout() {
        if (windowManager == null || floatView == null || params == null) return;
        try {
            windowManager.updateViewLayout(floatView, params);
        } catch (Exception ignored) {}
    }

    private void clampWindowBounds(DisplayMetrics dm, int minW, int minH) {
        int maxW = Math.max(minW, dm.widthPixels);
        int maxH = Math.max(minH, dm.heightPixels);
        params.width = Math.max(minW, Math.min(maxW, params.width));
        params.height = Math.max(minH, Math.min(maxH, params.height));
        int minVisible = Math.min(params.width, Math.round(48f * dm.density));
        params.x = Math.max(-params.width + minVisible, Math.min(dm.widthPixels - minVisible, params.x));
        params.y = Math.max(0, Math.min(Math.max(0, dm.heightPixels - Math.round(48f * dm.density)), params.y));
    }

    private void initOverlayWindow() {
        windowManager = (WindowManager) getSystemService(WINDOW_SERVICE);
        floatView = LayoutInflater.from(this).inflate(R.layout.floating_prompter, null);

        SharedPreferences sp = getSharedPreferences(PREF_NAME, MODE_PRIVATE);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        float density = dm.density;
        int minW = (int) (200 * density);
        int minH = (int) (130 * density);
        int defW = (int) (310 * density);
        int defH = (int) (210 * density);

        int x = sp.getInt(KEY_FLOAT_X, (int) (20 * density));
        int y = sp.getInt(KEY_FLOAT_Y, (int) (40 * density));
        int w = sp.getInt(KEY_FLOAT_W, defW);
        int h = sp.getInt(KEY_FLOAT_H, defH);
        floatAlpha = Math.max(5, Math.min(90, sp.getInt(KEY_FLOAT_ALPHA, 55)));
        floatFontSize = Math.max(14, Math.min(36, sp.getInt(KEY_FLOAT_FONT_SIZE, 20)));
        currentSpeed = Math.max(10, Math.min(200, sp.getInt(KEY_FLOAT_SPEED, 30)));
        isAlignLeft = sp.getBoolean(KEY_ALIGN_LEFT, false);
        isMirror = sp.getBoolean(KEY_MIRROR, false);
        isAiOn = sp.getBoolean(KEY_VOICE_FOLLOW, false);
        useBluetoothMic = sp.getBoolean(KEY_BT_MIC, false);

        int type = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
                : WindowManager.LayoutParams.TYPE_PHONE;

        params = new WindowManager.LayoutParams(
                w, h, type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
        );
        params.gravity = Gravity.TOP | Gravity.START;
        params.x = x;
        params.y = y;
        clampWindowBounds(dm, minW, minH);

        floatRootContainer = floatView.findViewById(R.id.floatRootContainer);
        floatDragHandle = floatView.findViewById(R.id.floatDragHandle);
        layoutFloatOpacityBar = floatView.findViewById(R.id.layoutFloatOpacityBar);
        tvFloatOpacityVal = floatView.findViewById(R.id.tvFloatOpacityVal);
        btnFloatOpacityToggle = floatView.findViewById(R.id.btnFloatOpacityToggle);
        floatBottomBar = floatView.findViewById(R.id.floatBottomBar);
        layoutFloatAiBadge = floatView.findViewById(R.id.layoutFloatAiBadge);
        viewFloatAiDot = floatView.findViewById(R.id.viewFloatAiDot);
        tvFloatAiStatus = floatView.findViewById(R.id.tvFloatAiStatus);
        floatTextWrapper = floatView.findViewById(R.id.floatTextWrapper);
        floatScrollContainer = floatView.findViewById(R.id.floatScrollContainer);
        tvFloatText = floatView.findViewById(R.id.tvFloatText);
        tvFloatHud = floatView.findViewById(R.id.tvFloatHud);
        tvFloatSpeed = floatView.findViewById(R.id.tvFloatSpeed);
        btnFloatPlay = floatView.findViewById(R.id.btnFloatPlay);
        btnFloatMirror = floatView.findViewById(R.id.btnFloatMirror);
        btnFloatAlign = floatView.findViewById(R.id.btnFloatAlign);
        btnFloatAi = floatView.findViewById(R.id.btnFloatAi);
        btnFloatMic = floatView.findViewById(R.id.btnFloatMic);

        tvFloatSpeed.setText(String.valueOf(currentSpeed));
        tvFloatText.setLayerType(View.LAYER_TYPE_NONE, null);
        floatTextWrapper.setLayerType(View.LAYER_TYPE_NONE, null);
        tvFloatText.setTypeface(null, android.graphics.Typeface.NORMAL);
        tvFloatText.setTextSize(floatFontSize);
        if (tvFloatOpacityVal != null) {
            tvFloatOpacityVal.setText(floatAlpha + "%");
        }
        applyBackgroundAlpha();
        applyAlignment();
        applyMirror();
        syncFloatMicButton();
        btnFloatAi.setTextColor(Color.parseColor(isAiOn ? "#38BDF8" : "#CBD5E1"));
        if (layoutFloatAiBadge != null) {
            layoutFloatAiBadge.setOnClickListener(v -> {
                if (isAiOn) {
                    lastScreenSingleTapToggleMs = -1L;
                    togglePlayPause();
                }
            });
        }
        floatScrollContainer.addOnLayoutChangeListener((view, l, t, r, b, ol, ot, orr, ob) -> {
            floatScrollContainer.setPivotX((r - l) / 2.0f);
            floatScrollContainer.setPivotY((b - t) / 2.0f);
            applyMirror();
        });

        SeekBar opacitySeek = floatView.findViewById(R.id.floatOpacitySeek);
        opacitySeek.setProgress(floatAlpha);
        opacitySeek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                floatAlpha = Math.max(5, progress);
                if (tvFloatOpacityVal != null) tvFloatOpacityVal.setText(floatAlpha + "%");
                applyBackgroundAlpha();
                saveFloatPrefs();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        if (btnFloatOpacityToggle != null) {
            btnFloatOpacityToggle.setOnClickListener(v -> {
                if (layoutFloatOpacityBar == null) return;
                boolean show = layoutFloatOpacityBar.getVisibility() != View.VISIBLE;
                layoutFloatOpacityBar.setVisibility(show ? View.VISIBLE : View.GONE);
                btnFloatOpacityToggle.setTextColor(Color.parseColor(show ? "#38BDF8" : "#CBD5E1"));
            });
        }

        floatView.findViewById(R.id.btnFloatLock).setOnClickListener(v -> setLocked(true));
        floatView.findViewById(R.id.btnFloatClose).setOnClickListener(v -> stopSelf());

        btnFloatPlay.setOnClickListener(v -> {
            lastScreenSingleTapToggleMs = -1L;
            togglePlayPause();
        });
        floatView.findViewById(R.id.btnFloatRestart).setOnClickListener(v -> {
            if (scrollBackAnimator != null) scrollBackAnimator.cancel();
            highlightedIndex = 0;
            scriptMatcher.resetToRawOffset(0);
            if (voiceFollower != null) voiceFollower.resetStream();
            currentScrollY = 0f;
            floatTextWrapper.setTranslationY(0f);
            renderText();
            showFloatHud("⏮ 回到顶部");
        });
        floatView.findViewById(R.id.btnFloatBackHalf).setOnClickListener(v -> scrollBackHalfScreen("按钮"));
        floatView.findViewById(R.id.btnFloatSpeedMinus).setOnClickListener(v -> adjustSpeed(-10));
        floatView.findViewById(R.id.btnFloatSpeedPlus).setOnClickListener(v -> adjustSpeed(10));
        floatView.findViewById(R.id.btnFloatFontMinus).setOnClickListener(v -> {
            floatFontSize = Math.max(14, floatFontSize - 2);
            tvFloatText.setTextSize(floatFontSize);
            saveFloatPrefs();
        });
        floatView.findViewById(R.id.btnFloatFontPlus).setOnClickListener(v -> {
            floatFontSize = Math.min(36, floatFontSize + 2);
            tvFloatText.setTextSize(floatFontSize);
            saveFloatPrefs();
        });
        btnFloatMirror.setOnClickListener(v -> {
            isMirror = !isMirror;
            applyMirror();
            saveFloatPrefs();
        });

        btnFloatAlign.setOnClickListener(v -> {
            isAlignLeft = !isAlignLeft;
            applyAlignment();
            saveFloatPrefs();
        });
        btnFloatAi.setOnClickListener(v -> {
            lastScreenSingleTapToggleMs = -1L;
            isAiOn = !isAiOn;
            isAiPaused = false;
            btnFloatAi.setTextColor(Color.parseColor(isAiOn ? "#38BDF8" : "#CBD5E1"));
            saveFloatPrefs();
            if (isAiOn) {
                pauseScrolling();
                syncFloatHighlightToTopVisibleLine();
                updateFloatAiBadge(VoiceFollower.State.LOADING_MODEL, "正在启动 AI 跟读...");
                syncFloatPlayButton();
                startVoiceFollow();
                showFloatHud("🎙 AI跟读: 开");
            } else {
                if (voiceFollower != null) voiceFollower.stopListening();
                mainHandler.removeCallbacks(revertFloatAiPreviewRunnable);
                if (layoutFloatAiBadge != null) layoutFloatAiBadge.setVisibility(View.GONE);
                syncFloatPlayButton();
                showFloatHud("🎤 AI跟读: 关");
            }
        });
        if (btnFloatMic != null) {
            btnFloatMic.setOnClickListener(v -> {
                useBluetoothMic = !useBluetoothMic;
                syncFloatMicButton();
                saveFloatPrefs();
                if (voiceFollower != null) {
                    voiceFollower.setMicSource(useBluetoothMic
                            ? VoiceFollower.MicSource.BLUETOOTH_MIC
                            : VoiceFollower.MicSource.PHONE_MIC);
                }
                showFloatHud(useBluetoothMic ? "🎧 悬浮窗已切换为蓝牙麦" : "📱 悬浮窗已切换为手机麦");
            });
        }
        floatView.findViewById(R.id.btnFloatOrient).setOnClickListener(v -> {
            DisplayMetrics curDm = getResources().getDisplayMetrics();
            int tmp = params.width;
            params.width = params.height;
            params.height = tmp;
            clampWindowBounds(curDm, minW, minH);
            safeUpdateOverlayLayout();
            saveFloatPrefs();
        });

        // 顶部拖动手柄
        floatView.findViewById(R.id.floatDragHandle).setOnTouchListener(new View.OnTouchListener() {
            int initX, initY;
            float downX, downY;
            @Override public boolean onTouch(View v, MotionEvent event) {
                DisplayMetrics curDm = getResources().getDisplayMetrics();
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        initX = params.x; initY = params.y;
                        downX = event.getRawX(); downY = event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        params.x = initX + (int) (event.getRawX() - downX);
                        params.y = initY + (int) (event.getRawY() - downY);
                        clampWindowBounds(curDm, minW, minH);
                        safeUpdateOverlayLayout();
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        saveFloatPrefs();
                        return true;
                }
                return false;
            }
        });

        // 右下角缩放手柄
        floatView.findViewById(R.id.floatResizeHandle).setOnTouchListener(new View.OnTouchListener() {
            int initW, initH;
            float downX, downY;
            @Override public boolean onTouch(View v, MotionEvent event) {
                DisplayMetrics curDm = getResources().getDisplayMetrics();
                switch (event.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        initW = params.width; initH = params.height;
                        downX = event.getRawX(); downY = event.getRawY();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        params.width = initW + (int) (event.getRawX() - downX);
                        params.height = initH + (int) (event.getRawY() - downY);
                        clampWindowBounds(curDm, minW, minH);
                        safeUpdateOverlayLayout();
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        saveFloatPrefs();
                        return true;
                }
                return false;
            }
        });

        // 文本区单击启停 + 双击半屏回滚 + 上下拖拽调位置（宽松 550ms 双击识别 + 无感恢复误暂停）
        tapDetector = new GestureDetector(this, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onSingleTapUp(MotionEvent e) {
                long now = SystemClock.uptimeMillis();
                if (!justDoubleTapped && lastSingleTapUpMs >= 0L
                        && (now - lastSingleTapUpMs) <= RELAXED_DOUBLE_TAP_WINDOW_MS) {
                    lastSingleTapUpMs = -1L;
                    justDoubleTapped = true;
                    lastDoubleTapUptimeMs = now;
                    suppressNextSingleTapConfirmed = true;
                    isDraggingText = false;
                    handleFloatScreenDoubleTap();
                    return true;
                } else if (!justDoubleTapped) {
                    lastSingleTapUpMs = now;
                    suppressNextSingleTapConfirmed = false;
                }
                return false;
            }
            @Override public boolean onSingleTapConfirmed(MotionEvent e) {
                if (suppressNextSingleTapConfirmed) {
                    suppressNextSingleTapConfirmed = false;
                    return true;
                }
                lastScreenSingleTapToggleMs = SystemClock.uptimeMillis();
                lastScreenSingleTapWasAi = isAiOn;
                lastScreenSingleTapPrePlaying = isPlaying;
                lastScreenSingleTapPreAiPaused = isAiPaused;
                togglePlayPause();
                return true;
            }
            @Override public boolean onDoubleTap(MotionEvent e) {
                lastSingleTapUpMs = -1L;
                suppressNextSingleTapConfirmed = false;
                justDoubleTapped = true;
                lastDoubleTapUptimeMs = SystemClock.uptimeMillis();
                isDraggingText = false;
                handleFloatScreenDoubleTap();
                return true;
            }
        });
        floatScrollContainer.setOnTouchListener((v, event) -> {
            tapDetector.onTouchEvent(event);
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    if (justDoubleTapped && (SystemClock.uptimeMillis() - lastDoubleTapUptimeMs) < 120L) {
                        return true;
                    }
                    justDoubleTapped = false;
                    isDraggingText = false;
                    touchDownY = event.getRawY();
                    lastTouchY = touchDownY;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (justDoubleTapped) return true;
                    float rawY = event.getRawY();
                    if (!isDraggingText && Math.abs(rawY - touchDownY) > touchSlopPx) {
                        lastSingleTapUpMs = -1L;
                        isDraggingText = true;
                        if (scrollBackAnimator != null) scrollBackAnimator.cancel();
                    }
                    if (isDraggingText) {
                        float dy = lastTouchY - rawY;
                        int maxS = Math.max(0, floatTextWrapper.getHeight() - floatScrollContainer.getHeight());
                        currentScrollY = Math.max(0f, Math.min(maxS, currentScrollY + dy));
                        floatTextWrapper.setTranslationY(-currentScrollY);
                    }
                    lastTouchY = rawY;
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    if (justDoubleTapped) {
                        justDoubleTapped = false;
                        isDraggingText = false;
                        return true;
                    }
                    if (isDraggingText && isAiOn) {
                        syncFloatHighlightToTopVisibleLine();
                    }
                    isDraggingText = false;
                    break;
            }
            return true;
        });

        windowManager.addView(floatView, params);
        if (isAiOn) {
            isPlaying = false;
            isAiPaused = false;
            updateFloatAiBadge(VoiceFollower.State.LOADING_MODEL, "正在启动 AI 跟读...");
            syncFloatPlayButton();
            startVoiceFollow();
        } else {
            isPlaying = false;
            syncFloatPlayButton();
            showFloatHud("⏸ 悬浮窗就绪 · 轻点开始");
        }
    }

    private void showFloatHud(String msg) {
        if (tvFloatHud == null) return;
        isFloatHudVisibleRequested = true;
        tvFloatHud.setText(msg);
        tvFloatHud.animate().cancel();
        if (tvFloatHud.getVisibility() != View.VISIBLE) {
            tvFloatHud.setAlpha(0f);
            tvFloatHud.setVisibility(View.VISIBLE);
        }
        tvFloatHud.animate().alpha(0.48f).setDuration(100).start();
        mainHandler.removeCallbacks(hideFloatHudRunnable);
        mainHandler.postDelayed(hideFloatHudRunnable, 1200L);
    }

    private void setLocked(boolean locked) {
        isLocked = locked;
        if (locked) {
            params.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        } else {
            params.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        if (floatDragHandle != null) {
            floatDragHandle.setVisibility(locked ? View.GONE : View.VISIBLE);
        }
        if (floatBottomBar != null) {
            floatBottomBar.setVisibility(locked ? View.GONE : View.VISIBLE);
        }
        if (locked && layoutFloatOpacityBar != null) {
            layoutFloatOpacityBar.setVisibility(View.GONE);
        }
        safeUpdateOverlayLayout();
        startForegroundNotification(locked);
        showFloatHud(locked ? "🔒 已锁定穿透 · 下拉通知栏解锁" : "🔓 已解锁悬浮窗");
        if (locked) {
            try {
                android.widget.Toast.makeText(this, "悬浮窗已锁定穿透，可从通知栏点「解锁」", android.widget.Toast.LENGTH_SHORT).show();
            } catch (Throwable ignored) {}
        }
    }

    private void updateFloatAiBadge(VoiceFollower.State state, String detail) {
        if (layoutFloatAiBadge == null) return;
        if (!isAiOn) {
            layoutFloatAiBadge.setVisibility(View.GONE);
            return;
        }
        layoutFloatAiBadge.setVisibility(View.VISIBLE);
        if (detail != null && !detail.isEmpty()) {
            cachedFloatAiText = detail;
            if (tvFloatAiStatus != null) tvFloatAiStatus.setText(detail);
        }
        if (viewFloatAiDot != null && viewFloatAiDot.getBackground() instanceof android.graphics.drawable.GradientDrawable) {
            android.graphics.drawable.GradientDrawable gd =
                    (android.graphics.drawable.GradientDrawable) viewFloatAiDot.getBackground().mutate();
            int col;
            switch (state) {
                case LOADING_MODEL: col = Color.parseColor("#FACC15"); break;
                case LISTENING: col = Color.parseColor("#38BDF8"); break;
                case ERROR: col = Color.parseColor("#F43F5E"); break;
                default: col = Color.parseColor("#94A3B8"); break;
            }
            gd.setColor(col);
            if (state != VoiceFollower.State.LISTENING) {
                viewFloatAiDot.setScaleX(1f);
                viewFloatAiDot.setScaleY(1f);
            }
        }
    }

    private void applyBackgroundAlpha() {
        int a = Math.round((floatAlpha / 100.0f) * 255);
        floatRootContainer.setBackgroundColor(Color.argb(a, 15, 23, 42));
    }

    private void applyMirror() {
        if (floatScrollContainer.getWidth() > 0 && floatScrollContainer.getHeight() > 0) {
            floatScrollContainer.setPivotX(floatScrollContainer.getWidth() / 2.0f);
            floatScrollContainer.setPivotY(floatScrollContainer.getHeight() / 2.0f);
        }
        if (isMirror) {
            floatScrollContainer.setScaleX(-1.0f);
            floatScrollContainer.setRotation(0f);
            btnFloatMirror.setColorFilter(Color.parseColor("#38BDF8"));
        } else {
            floatScrollContainer.setScaleX(1.0f);
            floatScrollContainer.setRotation(0f);
            btnFloatMirror.setColorFilter(Color.parseColor("#CBD5E1"));
        }
    }

    private void applyAlignment() {
        if (isAlignLeft) {
            tvFloatText.setGravity(Gravity.START);
            btnFloatAlign.setImageResource(R.drawable.ic_align_left);
            btnFloatAlign.setColorFilter(Color.parseColor("#818CF8"));
        } else {
            tvFloatText.setGravity(Gravity.CENTER_HORIZONTAL);
            btnFloatAlign.setImageResource(R.drawable.ic_align_center);
            btnFloatAlign.setColorFilter(Color.parseColor("#CBD5E1"));
        }
    }

    private void adjustSpeed(int delta) {
        currentSpeed = Math.max(10, Math.min(200, currentSpeed + delta));
        tvFloatSpeed.setText(String.valueOf(currentSpeed));
        saveFloatPrefs();
        showFloatHud("⚡ 速度 " + currentSpeed);
    }

    private void syncFloatPlayButton() {
        boolean active = isAiOn ? !isAiPaused : isPlaying;
        btnFloatPlay.setText(active ? "⏸" : "▶");
        btnFloatPlay.setTextColor(Color.parseColor(active ? "#38BDF8" : "#CBD5E1"));
    }

    private void togglePlayPause() {
        if (isAiOn) {
            if (!isAiPaused) {
                isAiPaused = true;
                if (voiceFollower != null) voiceFollower.stopListening();
                mainHandler.removeCallbacks(revertFloatAiPreviewRunnable);
                updateFloatAiBadge(VoiceFollower.State.PAUSED, "AI 已暂停 · 点恢复");
                syncFloatPlayButton();
                showFloatHud("⏸ 暂停 AI 跟读");
            } else {
                isAiPaused = false;
                syncFloatHighlightToTopVisibleLine();
                updateFloatAiBadge(VoiceFollower.State.LOADING_MODEL, "正在恢复聆听...");
                startVoiceFollow();
                syncFloatPlayButton();
                showFloatHud("🎙 继续 AI 跟读");
            }
            return;
        }
        if (isPlaying) pauseScrolling(); else startScrolling();
    }

    private void startScrolling() {
        if (isPlaying) return;
        // 与 AI 跟读严格互斥：开启匀速滚动时自动关闭 AI 跟读
        if (isAiOn) {
            isAiOn = false;
            isAiPaused = false;
            btnFloatAi.setTextColor(Color.parseColor("#CBD5E1"));
            if (layoutFloatAiBadge != null) layoutFloatAiBadge.setVisibility(View.GONE);
            if (voiceFollower != null) voiceFollower.stopListening();
            saveFloatPrefs();
        }
        if (floatTextWrapper != null && floatScrollContainer != null) {
            int maxS = Math.max(0, floatTextWrapper.getHeight() - floatScrollContainer.getHeight());
            if (maxS > 0 && currentScrollY >= maxS - 2f) {
                currentScrollY = 0f;
                floatTextWrapper.setTranslationY(0f);
                showFloatHud("⏮ 已回顶并开始滚动");
            }
        }
        isPlaying = true;
        syncFloatPlayButton();
        lastFrameTime = 0L;
        Choreographer.getInstance().removeFrameCallback(frameCallback);
        Choreographer.getInstance().postFrameCallback(frameCallback);
    }

    private void pauseScrolling() {
        isPlaying = false;
        syncFloatPlayButton();
        Choreographer.getInstance().removeFrameCallback(frameCallback);
    }

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override public void doFrame(long frameTimeNanos) {
            if (!isPlaying) return;
            if (scrollBackAnimator != null && scrollBackAnimator.isRunning()) {
                lastFrameTime = frameTimeNanos;
                Choreographer.getInstance().postFrameCallback(this);
                return;
            }
            if (lastFrameTime == 0) lastFrameTime = frameTimeNanos;
            long elapsedNanos = frameTimeNanos - lastFrameTime;
            if (elapsedNanos > 0 && elapsedNanos < 15_000_000L) {
                Choreographer.getInstance().postFrameCallback(this);
                return;
            }
            float dt = elapsedNanos / 1_000_000_000.0f;
            lastFrameTime = frameTimeNanos;
            if (dt > 0f && dt < 0.1f) {
                currentScrollY += currentSpeed * dt;
                floatTextWrapper.setTranslationY(-currentScrollY);
            }
            int maxS = Math.max(0, floatTextWrapper.getHeight() - floatScrollContainer.getHeight());
            if (maxS > 0 && currentScrollY >= maxS) {
                pauseScrolling();
                return;
            }
            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private boolean isPlayPauseDebounced() {
        long now = SystemClock.uptimeMillis();
        if (now - lastPlayPauseKeyTime < 70L) return true;
        lastPlayPauseKeyTime = now;
        return false;
    }

    private boolean isSkipKeyDebounced() {
        long now = SystemClock.uptimeMillis();
        if (now - lastSkipKeyTime < 70L) return true;
        lastSkipKeyTime = now;
        return false;
    }

    private void runOnMain(Runnable action) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            action.run();
        } else {
            mainHandler.post(action);
        }
    }

    private void setupMediaSession() {
        mediaSession = new MediaSessionCompat(this, "FloatPrompterSession");
        mediaSession.setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS);
        PrompterMediaButtonReceiver.configureSessionMetadataAndQueue(this, mediaSession, 101, "智能提词器悬浮窗");
        mediaSession.setPlaybackState(PrompterMediaButtonReceiver.buildPlaybackState(PlaybackStateCompat.STATE_PLAYING));
        mediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override public void onPlay() {
                PrompterLogger.logEvent(FloatingPrompterService.this, "FloatMediaSession.onPlay()");
                runOnMain(FloatingPrompterService.this::handleTwsPlayPause);
            }
            @Override public void onPause() {
                PrompterLogger.logEvent(FloatingPrompterService.this, "FloatMediaSession.onPause()");
                runOnMain(FloatingPrompterService.this::handleTwsPlayPause);
            }
            @Override public void onStop() {
                PrompterLogger.logEvent(FloatingPrompterService.this, "FloatMediaSession.onStop()");
                runOnMain(FloatingPrompterService.this::handleTwsPlayPause);
            }
            @Override public void onSkipToNext() {
                PrompterLogger.logEvent(FloatingPrompterService.this, "FloatMediaSession.onSkipToNext()");
                runOnMain(() -> {
                    handleFloatSkipRewind("耳机下一首");
                    refreshFloatPlayingState();
                });
            }
            @Override public void onSkipToPrevious() {
                PrompterLogger.logEvent(FloatingPrompterService.this, "FloatMediaSession.onSkipToPrevious()");
                runOnMain(() -> {
                    handleFloatSkipRewind("耳机上一首");
                    refreshFloatPlayingState();
                });
            }
            @Override public void onFastForward() {
                PrompterLogger.logEvent(FloatingPrompterService.this, "FloatMediaSession.onFastForward()");
                runOnMain(() -> {
                    handleFloatSkipRewind("耳机下一首");
                    refreshFloatPlayingState();
                });
            }
            @Override public void onRewind() {
                PrompterLogger.logEvent(FloatingPrompterService.this, "FloatMediaSession.onRewind()");
                runOnMain(() -> {
                    handleFloatSkipRewind("耳机上一首");
                    refreshFloatPlayingState();
                });
            }
            @Override public void onSkipToQueueItem(long id) {
                PrompterLogger.logEvent(FloatingPrompterService.this, "FloatMediaSession.onSkipToQueueItem(" + id + ")");
                runOnMain(() -> {
                    handleFloatSkipRewind(id == 0L ? "耳机上一首" : "耳机下一首");
                    refreshFloatPlayingState();
                });
            }
            @Override public boolean onMediaButtonEvent(Intent mediaButtonEvent) {
                KeyEvent ev = mediaButtonEvent != null ? mediaButtonEvent.getParcelableExtra(Intent.EXTRA_KEY_EVENT) : null;
                if (ev != null) {
                    int kc = ev.getKeyCode();
                    int action = ev.getAction();
                    if (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP) {
                        PrompterLogger.logEvent(FloatingPrompterService.this,
                                "FloatMediaSession.onMediaButtonEvent key=" + KeyEvent.keyCodeToString(kc)
                                        + " action=" + action + " repeat=" + ev.getRepeatCount());
                    }
                    long now = SystemClock.uptimeMillis();
                    if (PrompterMediaButtonReceiver.isPlayPauseKey(kc)) {
                        if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                            lastPlayPauseDownMs = now;
                            runOnMain(FloatingPrompterService.this::handleTwsPlayPause);
                        } else if (action == KeyEvent.ACTION_UP) {
                            if (lastPlayPauseDownMs >= 0L && (now - lastPlayPauseDownMs) <= 1500L) {
                                lastPlayPauseDownMs = -1L;
                            } else {
                                lastPlayPauseDownMs = -1L;
                                runOnMain(FloatingPrompterService.this::handleTwsPlayPause);
                            }
                        }
                        return true;
                    } else if (PrompterMediaButtonReceiver.isSkipRewindKey(kc)) {
                        if (action == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                            lastSkipDownMs = now;
                            String label = PrompterMediaButtonReceiver.describeSkipSource(kc);
                            runOnMain(() -> {
                                handleFloatSkipRewind(label);
                                refreshFloatPlayingState();
                            });
                        } else if (action == KeyEvent.ACTION_UP) {
                            if (lastSkipDownMs >= 0L && (now - lastSkipDownMs) <= 1500L) {
                                lastSkipDownMs = -1L;
                            } else {
                                lastSkipDownMs = -1L;
                                String label = PrompterMediaButtonReceiver.describeSkipSource(kc);
                                runOnMain(() -> {
                                    handleFloatSkipRewind(label);
                                    refreshFloatPlayingState();
                                });
                            }
                        }
                        return true;
                    }
                }
                return super.onMediaButtonEvent(mediaButtonEvent);
            }
        });
        mediaSession.setActive(true);
        PrompterMediaButtonReceiver.registerActiveSession(mediaSession);
    }

    private void refreshFloatPlayingState() {
        if (mediaSession != null) {
            boolean activePlaying = isAiOn ? !isAiPaused : isPlaying;
            mediaSession.setPlaybackState(PrompterMediaButtonReceiver.buildPlaybackState(
                    activePlaying ? PlaybackStateCompat.STATE_PLAYING : PlaybackStateCompat.STATE_PAUSED));
        }
    }

    private void handleFloatSkipRewind(String label) {
        if (isSkipKeyDebounced()) return;
        lastScreenSingleTapToggleMs = -1L;
        scrollBackHalfScreen(label);
    }

    private void reclaimFloatMediaFocus() {
        if (voiceFollower != null && voiceFollower.isBluetoothMicActive()) {
            return;
        }
        if (audioManager != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (audioFocusRequest == null) {
                    audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                            .setAudioAttributes(new AudioAttributes.Builder()
                                    .setUsage(AudioAttributes.USAGE_MEDIA)
                                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                    .build())
                            .setAcceptsDelayedFocusGain(true)
                            .setOnAudioFocusChangeListener(focusChange -> {
                                if (focusChange == AudioManager.AUDIOFOCUS_LOSS
                                        || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                                    silentKeepAlive.stop();
                                } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN && mediaSession != null) {
                                    mainHandler.post(() -> {
                                        if (voiceFollower != null && voiceFollower.isBluetoothMicActive()) {
                                            return;
                                        }
                                        if (mediaSession != null) {
                                            mediaSession.setActive(false);
                                            mediaSession.setActive(true);
                                            refreshFloatPlayingState();
                                            PrompterMediaButtonReceiver.registerActiveSession(mediaSession);
                                            silentKeepAlive.start();
                                        }
                                    });
                                }
                            })
                            .build();
                }
                audioManager.requestAudioFocus(audioFocusRequest);
            } else {
                audioManager.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
            }
        }
        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.setActive(true);
            refreshFloatPlayingState();
            PrompterMediaButtonReceiver.registerActiveSession(mediaSession);
        }
        silentKeepAlive.start();
    }

    private void restoreFloatPreToggleStateSilently(boolean wasAi, boolean prePlaying, boolean preAiPaused) {
        if (wasAi && isAiOn) {
            isAiPaused = preAiPaused;
            if (!isAiPaused) {
                syncFloatHighlightToTopVisibleLine();
                updateFloatAiBadge(VoiceFollower.State.LOADING_MODEL, "正在恢复聆听...");
                startVoiceFollow();
            } else {
                if (voiceFollower != null) voiceFollower.stopListening();
                mainHandler.removeCallbacks(revertFloatAiPreviewRunnable);
                updateFloatAiBadge(VoiceFollower.State.PAUSED, "AI 已暂停 · 点恢复");
            }
            syncFloatPlayButton();
        } else if (!wasAi && !isAiOn) {
            if (isPlaying != prePlaying) {
                isPlaying = prePlaying;
                lastFrameTime = 0L;
                Choreographer.getInstance().removeFrameCallback(frameCallback);
                if (isPlaying) {
                    Choreographer.getInstance().postFrameCallback(frameCallback);
                }
                syncFloatPlayButton();
            }
        }
    }

    private void handleFloatScreenDoubleTap() {
        if (lastScreenSingleTapToggleMs >= 0L
                && (SystemClock.uptimeMillis() - lastScreenSingleTapToggleMs) <= SCREEN_LATE_DOUBLE_TAP_REVERT_MS) {
            lastScreenSingleTapToggleMs = -1L;
            restoreFloatPreToggleStateSilently(lastScreenSingleTapWasAi, lastScreenSingleTapPrePlaying, lastScreenSingleTapPreAiPaused);
        } else {
            lastScreenSingleTapToggleMs = -1L;
        }
        scrollBackHalfScreen("双击");
    }

    private void handleTwsPlayPause() {
        if (isPlayPauseDebounced()) return;
        lastScreenSingleTapToggleMs = -1L;
        togglePlayPause();
    }

    private void scrollBackHalfScreen(String source) {
        if (floatScrollContainer == null || floatTextWrapper == null) return;
        if (currentScrollY <= 2f) {
            currentScrollY = 0f;
            floatTextWrapper.setTranslationY(0f);
            showFloatHud("⏫ 已在文稿顶部");
            return;
        }
        int viewH = floatScrollContainer.getHeight();
        if (viewH <= 0 && params != null) viewH = params.height;
        float delta = Math.max(48f, viewH * 0.5f);
        float startY = currentScrollY;
        float targetY = Math.max(0f, startY - delta);
        if (scrollBackAnimator != null) scrollBackAnimator.cancel();

        if (isAiOn) {
            Layout layout = tvFloatText.getLayout();
            if (layout != null && !scriptText.isEmpty()) {
                int yInTextView = Math.max(0, Math.round(targetY) - tvFloatText.getTop());
                int targetLine = layout.getLineForVertical(yInTextView);
                highlightedIndex = Math.min(layout.getLineStart(targetLine), scriptText.length());
                scriptMatcher.resetToRawOffset(highlightedIndex);
                ignoreAiMatchUntilMs = SystemClock.uptimeMillis() + 300L;
                if (voiceFollower != null) voiceFollower.resetStream();
                renderText();
            }
        }

        if (Math.abs(targetY - startY) < 2f) {
            currentScrollY = targetY;
            floatTextWrapper.setTranslationY(-currentScrollY);
            showFloatHud("⏪ 回退半屏" + (source != null ? " (" + source + ")" : ""));
            return;
        }
        scrollBackAnimator = ValueAnimator.ofFloat(startY, targetY);
        scrollBackAnimator.setDuration(280L);
        scrollBackAnimator.setInterpolator(new DecelerateInterpolator());
        scrollBackAnimator.addUpdateListener(anim -> {
            currentScrollY = (float) anim.getAnimatedValue();
            if (floatTextWrapper != null) {
                floatTextWrapper.setTranslationY(-currentScrollY);
            }
        });
        scrollBackAnimator.start();
        showFloatHud("⏪ 回退半屏" + (source != null ? " (" + source + ")" : ""));
    }

    private void startVoiceFollow() {
        if (voiceFollower == null) {
            voiceFollower = new VoiceFollower(this, new VoiceFollower.Listener() {
                @Override public void onModelReady() {
                    if (isAiOn && !isAiPaused) {
                        updateFloatAiBadge(VoiceFollower.State.LISTENING, "AI 聆听中");
                        showFloatHud("🎤 模型就绪，请朗读");
                    }
                }
                @Override public void onStateChanged(@NonNull VoiceFollower.State state, @NonNull String detail) {
                    if (!isAiOn) return;
                    if (state == VoiceFollower.State.PAUSED) {
                        if (isAiPaused) {
                            updateFloatAiBadge(VoiceFollower.State.PAUSED, "AI 已暂停 · 点恢复");
                        }
                        return;
                    }
                    if (isAiPaused) return;
                    updateFloatAiBadge(state, detail);
                    if (state == VoiceFollower.State.ERROR && !detail.isEmpty()) {
                        showFloatHud("⚠️ " + detail);
                    }
                }
                @Override public void onAudioLevel(float level01, boolean isSpeech) {
                    if (!isAiOn || isAiPaused || viewFloatAiDot == null) return;
                    float targetScale = isSpeech ? (1.0f + Math.min(0.6f, level01 * 0.8f)) : 1.0f;
                    viewFloatAiDot.setScaleX(targetScale);
                    viewFloatAiDot.setScaleY(targetScale);
                }
                @Override public void onNewSpokenText(@NonNull String deltaText, @NonNull String recentPreview) {
                    if (!isAiOn || isAiPaused) return;
                    if (tvFloatAiStatus != null && !recentPreview.isEmpty()) {
                        tvFloatAiStatus.setText("🎙 " + recentPreview);
                        mainHandler.removeCallbacks(revertFloatAiPreviewRunnable);
                        mainHandler.postDelayed(revertFloatAiPreviewRunnable, 2000L);
                    }
                    matchSpokenFloat(deltaText);
                }
                @Override public void onError(@NonNull String msg) {
                    if (!isAiOn || isAiPaused) return;
                    updateFloatAiBadge(VoiceFollower.State.ERROR, msg);
                    showFloatHud("⚠️ " + msg);
                }
                @Override public void onBluetoothMicRoutingChanged(boolean active) {
                    silentKeepAlive.setSuppressedForVoiceComm(active);
                }
            });
        }
        voiceFollower.setMicSource(useBluetoothMic ? VoiceFollower.MicSource.BLUETOOTH_MIC : VoiceFollower.MicSource.PHONE_MIC);
        voiceFollower.initAndStart();
    }

    private void matchSpokenFloat(String deltaText) {
        if (scriptText.isEmpty() || highlightedIndex >= scriptText.length()) return;
        if (SystemClock.uptimeMillis() < ignoreAiMatchUntilMs) return;

        int visStart = highlightedIndex;
        int visEnd = scriptText.length();
        Layout layout = tvFloatText.getLayout();
        if (layout != null && floatScrollContainer != null) {
            int topY = Math.max(0, Math.round(currentScrollY) - tvFloatText.getTop());
            int botY = Math.max(topY, topY + floatScrollContainer.getHeight());
            int firstLine = Math.max(0, layout.getLineForVertical(topY));
            int lastLine = Math.min(layout.getLineCount() - 1, layout.getLineForVertical(botY));
            if (layout.getLineCount() > 0) {
                visStart = layout.getLineStart(firstLine);
                visEnd = layout.getLineEnd(lastLine);
            }
        }

        SpeechScriptMatcher.MatchResult res = scriptMatcher.onSpokenDelta(deltaText, visStart, visEnd);
        if (res.getAdvanced()) {
            highlightedIndex = res.getRawOffset();
            renderText();
            if (layout != null) {
                int line = layout.getLineForOffset(Math.min(highlightedIndex, scriptText.length()));
                int maxS = Math.max(0, floatTextWrapper.getHeight() - floatScrollContainer.getHeight());
                currentScrollY = Math.max(0f, Math.min(maxS, layout.getLineTop(line)));
                floatTextWrapper.animate().translationY(-currentScrollY).setDuration(180).start();
            }
            if (res.getReachedEnd()) {
                isAiPaused = true;
                if (voiceFollower != null) voiceFollower.stopListening();
                updateFloatAiBadge(VoiceFollower.State.PAUSED, "✅ 已读完文稿");
                syncFloatPlayButton();
                showFloatHud("✅ 已读完文稿");
            }
        }
    }

    private void syncFloatHighlightToTopVisibleLine() {
        Layout layout = tvFloatText.getLayout();
        if (layout == null || scriptText.isEmpty()) return;
        int yInTextView = Math.max(0, Math.round(currentScrollY) - tvFloatText.getTop());
        int firstVisibleLine = layout.getLineForVertical(yInTextView);
        highlightedIndex = Math.min(layout.getLineStart(firstVisibleLine), scriptText.length());
        scriptMatcher.resetToRawOffset(highlightedIndex);
        if (voiceFollower != null) voiceFollower.resetStream();
        renderText();
    }

    private void applyEmphasisSpans(Spannable sp, String text) {
        ForegroundColorSpan[] oldFg = sp.getSpans(0, sp.length(), ForegroundColorSpan.class);
        for (ForegroundColorSpan s : oldFg) {
            if (s != ktvSpan) sp.removeSpan(s);
        }
        StyleSpan[] oldStyles = sp.getSpans(0, sp.length(), StyleSpan.class);
        for (StyleSpan s : oldStyles) sp.removeSpan(s);
        android.text.style.ScaleXSpan[] oldScales = sp.getSpans(0, sp.length(), android.text.style.ScaleXSpan.class);
        for (android.text.style.ScaleXSpan s : oldScales) sp.removeSpan(s);

        int len = text.length();
        // 1. 隐藏 Markdown # 标题前缀并以天蓝色加粗渲染整行
        int lineStart = 0;
        while (lineStart < len) {
            int nl = text.indexOf('\n', lineStart);
            int lineEnd = (nl == -1) ? len : nl;
            int hashCount = 0;
            while (lineStart + hashCount < lineEnd && text.charAt(lineStart + hashCount) == '#') {
                hashCount++;
            }
            if (hashCount >= 1 && hashCount <= 6 && lineStart + hashCount < lineEnd
                    && text.charAt(lineStart + hashCount) == ' ') {
                int prefixEnd = lineStart + hashCount + 1;
                sp.setSpan(new android.text.style.ScaleXSpan(0f),
                        lineStart, prefixEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                sp.setSpan(new ForegroundColorSpan(Color.TRANSPARENT),
                        lineStart, prefixEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                if (prefixEnd < lineEnd) {
                    sp.setSpan(new StyleSpan(android.graphics.Typeface.BOLD),
                            prefixEnd, lineEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                    sp.setSpan(new ForegroundColorSpan(Color.parseColor("#38BDF8")),
                            prefixEnd, lineEnd, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }
            lineStart = (nl == -1) ? len : nl + 1;
        }

        // 2. 处理 **重点词** 加粗高亮
        int idx = 0;
        while (idx < len) {
            int open = text.indexOf("**", idx);
            if (open < 0) break;
            int close = text.indexOf("**", open + 2);
            if (close < 0) break;
            if (close > open + 2) {
                sp.setSpan(new android.text.style.ScaleXSpan(0f),
                        open, open + 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                sp.setSpan(new ForegroundColorSpan(Color.TRANSPARENT),
                        open, open + 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                sp.setSpan(new StyleSpan(android.graphics.Typeface.BOLD),
                        open + 2, close, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                sp.setSpan(new ForegroundColorSpan(Color.parseColor("#22D3EE")),
                        open + 2, close, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                sp.setSpan(new android.text.style.ScaleXSpan(0f),
                        close, close + 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
                sp.setSpan(new ForegroundColorSpan(Color.TRANSPARENT),
                        close, close + 2, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            idx = close + 2;
        }
    }

    private void renderText() {
        CharSequence cs = tvFloatText.getText();
        if (cs instanceof Spannable && cs.toString().equals(scriptText)) {
            Spannable sp = (Spannable) cs;
            sp.removeSpan(ktvSpan);
            int end = Math.min(highlightedIndex, sp.length());
            if (end > 0) sp.setSpan(ktvSpan, 0, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            tvFloatText.invalidate();
        } else {
            SpannableString ss = new SpannableString(scriptText);
            applyEmphasisSpans(ss, scriptText);
            int end = Math.min(highlightedIndex, scriptText.length());
            if (end > 0) ss.setSpan(ktvSpan, 0, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            tvFloatText.setText(ss, TextView.BufferType.SPANNABLE);
        }
    }

    private void saveFloatPrefs() {
        getSharedPreferences(PREF_NAME, MODE_PRIVATE).edit()
                .putInt(KEY_FLOAT_X, params.x)
                .putInt(KEY_FLOAT_Y, params.y)
                .putInt(KEY_FLOAT_W, params.width)
                .putInt(KEY_FLOAT_H, params.height)
                .putInt(KEY_FLOAT_ALPHA, floatAlpha)
                .putInt(KEY_FLOAT_FONT_SIZE, floatFontSize)
                .putInt(KEY_FLOAT_SPEED, currentSpeed)
                .putBoolean(KEY_ALIGN_LEFT, isAlignLeft)
                .putBoolean(KEY_MIRROR, isMirror)
                .putBoolean(KEY_VOICE_FOLLOW, isAiOn)
                .putBoolean(KEY_BT_MIC, useBluetoothMic)
                .apply();
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_LOW && !isAiOn) {
            if (voiceFollower != null) voiceFollower.stopListening();
            VoiceFollower.Companion.releaseSharedModelIfIdle();
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        isPlaying = false;
        lastSingleTapUpMs = -1L;
        suppressNextSingleTapConfirmed = false;
        lastScreenSingleTapToggleMs = -1L;
        Choreographer.getInstance().removeFrameCallback(frameCallback);
        if (scrollBackAnimator != null) scrollBackAnimator.cancel();
        mainHandler.removeCallbacksAndMessages(null);
        silentKeepAlive.release();
        if (voiceFollower != null) voiceFollower.release();
        if (mediaSession != null) {
            PrompterMediaButtonReceiver.unregisterActiveSession(mediaSession);
            try {
                mediaSession.setPlaybackState(new PlaybackStateCompat.Builder()
                        .setState(PlaybackStateCompat.STATE_NONE, 0, 1.0f).build());
                mediaSession.setActive(false);
                mediaSession.release();
            } catch (Exception ignored) {}
        }
        if (audioManager != null && audioFocusRequest != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try { audioManager.abandonAudioFocusRequest(audioFocusRequest); } catch (Exception ignored) {}
        }
        if (floatView != null && windowManager != null) {
            try { windowManager.removeView(floatView); } catch (Exception ignored) {}
        }
    }
}
