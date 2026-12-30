package com.smartprompter.app;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.Manifest;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ActivityInfo;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.bluetooth.BluetoothA2dp;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.SystemClock;
import android.support.v4.media.session.MediaControllerCompat;
import android.support.v4.media.session.MediaSessionCompat;
import androidx.media.session.MediaButtonReceiver;
import android.support.v4.media.session.PlaybackStateCompat;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Choreographer;
import android.view.FrameMetrics;
import android.view.GestureDetector;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 智能提词器主界面 (v83 - 全场景拍摄交互优化)
 * 一级界面：草稿列表（RecyclerView + 快捷开拍 + 搜索清空 + 置顶/复制/导出）
 * 二级界面：编辑标题、快捷 Markdown 标注、可折叠参数抽屉
 * 三级界面：全屏提词（异形屏安全区、左右边距调节、6键精简控制栏 + 样式抽屉）
 */
public class MainActivity extends AppCompatActivity {

    private static final String PREF_NAME = "SmartPrompterPrefs";
    private static final String KEY_DRAFTS_JSON = "key_drafts_json";
    private static final String KEY_SPEED = "key_speed";
    private static final String KEY_FONT_SIZE = "key_font_size";
    private static final String KEY_LINE_SPACING = "key_line_spacing";
    private static final String KEY_HORIZ_MARGIN = "key_horiz_margin";
    private static final String KEY_MIRROR = "key_mirror";
    private static final String KEY_FOCUS_LINE = "key_focus_line";
    private static final String KEY_ALIGN_LEFT = "key_align_left";
    private static final String KEY_VOICE_FOLLOW = "key_voice_follow";
    private static final String KEY_COUNTDOWN = "key_countdown";
    private static final String KEY_BT_MIC = "key_bt_mic";
    private static final String KEY_LANDSCAPE = "key_landscape";

    private static final int SPEED_STEP = 10;

    private static final String DEFAULT_SAMPLE = "大家好，欢迎来到今天的分享。\n\n"
            + "今天我们要聊的是：如何用科技让工作与创作更高效。\n\n"
            + "当你站在镜头前，眼神要坚定，语速要平稳，自然呼吸。\n\n"
            + "通过蓝牙耳机遥控，双手无需触碰屏幕，按一下耳机即可随时暂停或继续；\n\n"
            + "感觉语速跟不上？上下滑动屏幕或耳机音量键，每次加减 10 px/s 滚动速度！\n\n"
            + "祝你拍摄顺利，录制一遍过！";

    private static class Draft {
        String id;
        String title;
        String content;
        boolean pinned;
        long updatedAt;

        Draft(String id, String title, String content, boolean pinned) {
            this(id, title, content, pinned, 0L);
        }

        Draft(String id, String title, String content, boolean pinned, long updatedAt) {
            this.id = id;
            this.title = title;
            this.content = content;
            this.pinned = pinned;
            this.updatedAt = updatedAt;
        }
    }

    // 三级视图容器
    private View rootContainer;
    private LinearLayout layoutDraftList;
    private LinearLayout layoutEditor;
    private FrameLayout layoutPrompter;

    // 一级：草稿列表控件
    private RecyclerView rvDraftList;
    private DraftAdapter draftAdapter;
    private final List<Integer> filteredDraftIndices = new ArrayList<>();
    private TextView tvDraftEmptyState;
    private Button btnClearSearch;
    private TextView tvDraftCount;
    private EditText etSearchDrafts;
    private String searchQuery = "";
    private CheckBox cbCountdown;
    private TextView tvCountdownOverlay;
    private boolean isCountdownEnabled = true;
    private Draft pendingExportDraft = null;
    private String pendingExportFormat = "txt";

    // 二级：编辑与参数控件
    private EditText etDraftTitle;
    private EditText etScript;
    private TextView tvWordCount;
    private Button btnShowShortcutHelp;
    private Button btnInsertHighlight;
    private Button btnInsertChapter;
    private Button btnUndoMdClean;
    private LinearLayout layoutEditorParamsHeader;
    private TextView tvEditorParamsSummary;
    private TextView tvEditorParamsArrow;
    private LinearLayout layoutEditorParamsBody;
    private SeekBar seekSpeed;
    private TextView tvSpeedValue;
    private SeekBar seekFontSize;
    private TextView tvFontSizeValue;
    private CheckBox cbMirror;
    private CheckBox cbFocusLine;
    private CheckBox cbVoiceFollow;
    private CheckBox cbBtMic;
    private CheckBox cbLandscapePref;
    private EditorVerticalScrubberView editorVerticalScrubber;
    private boolean isDraggingEditorSeek = false;
    private String lastPreMdText = null;
    private TextView tvRemoteSignalBadge;

    // 三级：提词控件
    private View viewFocusLine;
    private PrompterCanvasView prompterCanvasView;
    private LinearLayout layoutTopProgress;
    private SeekBar seekPrompterProgress;
    private TextView tvProgressPercent;
    private TextView tvChapterBubble;
    private boolean isUserSeekingProgress = false;
    private int lastProgressPct = -1;
    private int lastSeekBarPermille = -1;
    private long lastSeekBarUpdateMs = 0L;
    private int frameCounter = 0;
    private final AtomicLong maxFrameMsInSec = new AtomicLong(0L);
    private final AtomicInteger jankFramesInPeriod = new AtomicInteger(0);
    private long lastHeartbeatTimeNs = 0L;
    private HandlerThread frameMetricsThread;
    private Handler frameMetricsHandler;
    private Window.OnFrameMetricsAvailableListener frameMetricsListener;
    private boolean isFrameMetricsRegistered = false;
    private LinearLayout layoutAiStatusPill;
    private View viewAiMicDot;
    private TextView tvAiStatusText;
    private TextView tvPrompterHud;
    private ImageButton btnPrompterExit;
    private HorizontalScrollView layoutFloatingBar;
    private LinearLayout layoutFloatingBarInner;
    private Button btnPrompterBackHalf;
    private ImageButton btnPrompterMirror;
    private ImageButton btnPrompterAlign;
    private Button btnPrompterAi;
    private ImageButton btnPrompterMic;
    private Button btnPrompterLineSpacing;
    private LinearLayout layoutLineSpacingPanel;
    private SeekBar seekLineSpacing;
    private TextView tvLineSpacingVal;
    private SeekBar seekHorizMargin;
    private TextView tvHorizMarginVal;
    private TextView tvPrompterFontSizeVal;
    private float currentLineSpacing = 1.15f;
    private int currentHorizMarginPct = 0;
    private ImageButton btnPrompterOrientation;
    private ImageButton btnPrompterPlayPause;
    private TextView tvPrompterSpeedIndicator;

    // 数据与状态
    private final List<Draft> drafts = new ArrayList<>();
    private int currentDraftIndex = -1;
    private boolean isNewUnsavedDraft = false;
    private String originalDraftTitle = "";
    private String originalDraftContent = "";
    private boolean isUpdatingEditorFields = false;

    private int currentSpeed = 45;
    private int currentFontSize = 48;
    private boolean isMirror = false;
    private boolean showFocusLine = true;
    private boolean isAlignLeft = false;
    private boolean isVoiceFollow = false;
    private boolean useBluetoothMic = false;
    private int highlightedIndex = 0;
    private String currentPrompterScript = "";
    private VoiceFollower voiceFollower;
    private final SpeechScriptMatcher scriptMatcher = new SpeechScriptMatcher();
    private boolean isAiPaused = false;
    private String cachedAiStateText = "AI 聆听中";
    private long ignoreAiMatchUntilMs = 0L;
    private long lastRestartConfirmMs = -3000L;
    private boolean isPlaying = false;
    private boolean isPrompterActive = false;
    private boolean isLandscape = true;
    private boolean isHudVisibleRequested = false;

    private long lastFrameTime = 0;

    // 蓝牙耳机 MediaSession 与切后台重抢控制
    private static final long SCREEN_LATE_DOUBLE_TAP_REVERT_MS = 650L;
    private MediaSessionCompat mediaSession;
    private AudioManager audioManager;
    private AudioFocusRequest audioFocusRequest;
    private VolumeChangeReceiver volumeReceiver;
    private int midVolume = 7;
    private int savedOriginalVolume = -1;
    private float savedOriginalBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE;
    private int currentSafeTop = 0;
    private static final int REQ_RECORD_AUDIO = 200;
    private static final int REQ_BT_CONNECT = 201;
    private long lastPlayPauseKeyTime = -1000L;
    private long lastSkipKeyTime = -1000L;
    private long lastPlayPauseDownMs = -1L;
    private long lastSkipDownMs = -1L;
    private long lastScreenSingleTapToggleMs = -1L;
    private boolean lastScreenSingleTapWasAi = false;
    private boolean lastScreenSingleTapPrePlaying = false;
    private boolean lastScreenSingleTapPreAiPaused = false;
    private volatile boolean isActivityResumed = false;
    private boolean needReclaimOnFocus = false;
    private boolean wasVoiceFollowBeforePause = false;
    private long ignoreVolumeBroadcastUntilMs = 0L;
    private long lastReclaimTimeMs = -1000L;
    private boolean musicActiveFallbackScheduled = false;
    private int scoWaitRetryCount = 0;
    private final SilentMediaKeepAlive silentKeepAlive = new SilentMediaKeepAlive("MainSilentKeepAlive");
    private android.media.AudioDeviceCallback audioDeviceCallback = null;
    private boolean loggedFirstMediaKeyDiag = false;
    private final Runnable postKeepAliveDiagRunnable = () -> {
        if (isPrompterActive && isActivityResumed) {
            logBluetoothDiagnostics("保活启动后校验");
        }
    };
    private Runnable pendingReclaimRunnable = null;
    private final Runnable revertAiPreviewRunnable = () -> {
        if (isPrompterActive && isVoiceFollow && !isAiPaused && tvAiStatusText != null) {
            tvAiStatusText.setText(cachedAiStateText);
        }
    };
    private final Runnable hideUndoMdCleanRunnable = () -> {
        if (btnUndoMdClean != null) {
            btnUndoMdClean.setVisibility(View.GONE);
        }
        lastPreMdText = null;
    };

    private final ActivityResultLauncher<String[]> importFileLauncher = registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),
            uri -> {
                if (uri == null) return;
                try {
                    String fileName = DraftFileHelper.getFileName(getContentResolver(), uri);
                    String content = DraftFileHelper.readTextFromUri(getContentResolver(), uri, fileName);
                    String title = DraftFileHelper.stripExtension(fileName);
                    drafts.add(0, new Draft(UUID.randomUUID().toString(), title, content, false, System.currentTimeMillis()));
                    sortDraftsByPin();
                    saveDrafts();
                    renderDraftList();
                    Toast.makeText(this, "已导入: " + title, Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "导入失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
    );

    private final ActivityResultLauncher<String> exportFileLauncher = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("*/*"),
            uri -> {
                if (uri == null || pendingExportDraft == null) return;
                try {
                    DraftFileHelper.writeExportToUri(getContentResolver(), uri,
                            pendingExportDraft.title, pendingExportDraft.content, pendingExportFormat);
                    Toast.makeText(this, "导出成功", Toast.LENGTH_SHORT).show();
                } catch (Exception e) {
                    Toast.makeText(this, "导出失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
    );

    private final ActivityResultLauncher<String> exportLogLauncher = registerForActivityResult(
            new ActivityResultContracts.CreateDocument("text/plain"),
            uri -> {
                if (uri == null) return;
                try (java.io.OutputStream os = getContentResolver().openOutputStream(uri)) {
                    if (os != null) {
                        String logs = PrompterLogger.getRecentLogsCombined(this);
                        os.write(logs.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                        os.flush();
                        Toast.makeText(this, "运行日志导出成功", Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception e) {
                    Toast.makeText(this, "导出失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
                }
            }
    );

    private final Handler hudHandler = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            try {
                String trace = android.util.Log.getStackTraceString(e);
                PrompterLogger.logCrashSync(this, trace);
                getSharedPreferences("CrashPrefs", MODE_PRIVATE)
                        .edit()
                        .putString("last_crash", trace)
                        .commit();
            } catch (Throwable ignored) {}
            android.os.Process.killProcess(android.os.Process.myPid());
            System.exit(1);
        });
        super.onCreate(savedInstanceState);
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        force60HzRefreshRate();
        setContentView(R.layout.activity_main);

        initViews();
        setupPrompterInsets();
        applyPrompterFullscreenWindow(false);
        loadSavedPreferences();
        setupMediaSessionAndAudioFocus();
        silentKeepAlive.setLoggerContext(this);
        setupVolumeReceiver();
        setupEventListeners();
        renderDraftList();
        showLastCrashIfAny();
        clearPrompterSessionState();
        restorePrompterSessionFromBundle(savedInstanceState);
    }

    private void applyPrompterFullscreenWindow(boolean active) {
        Window window = getWindow();
        if (window == null) return;
        View decorView = window.getDecorView();
        if (active) {
            window.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
            decorView.setBackgroundColor(Color.BLACK);
            if (rootContainer != null) rootContainer.setBackgroundColor(Color.BLACK);
            if (layoutPrompter != null) layoutPrompter.setBackgroundColor(Color.BLACK);
            window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
            window.clearFlags(WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
                    | WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
            window.setStatusBarColor(Color.BLACK);
            window.setNavigationBarColor(Color.BLACK);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                window.setStatusBarContrastEnforced(false);
                window.setNavigationBarContrastEnforced(false);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams wlp = window.getAttributes();
                wlp.layoutInDisplayCutoutMode = (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R)
                        ? WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                        : WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                window.setAttributes(wlp);
            }
            WindowCompat.setDecorFitsSystemWindows(window, false);
            WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, decorView);
            if (controller != null) {
                controller.setAppearanceLightStatusBars(false);
                controller.setAppearanceLightNavigationBars(false);
                controller.setSystemBarsBehavior(
                        WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                controller.hide(WindowInsetsCompat.Type.systemBars());
            }
            decorView.setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                            | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_FULLSCREEN
                            | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                            | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
            if (layoutPrompter != null) {
                ViewCompat.requestApplyInsets(layoutPrompter);
                layoutPrompter.post(() -> {
                    if (isPrompterActive && layoutPrompter != null) {
                        ViewCompat.requestApplyInsets(layoutPrompter);
                    }
                });
            }
        } else {
            int defaultBg = Color.parseColor("#0F172A");
            window.setBackgroundDrawable(new ColorDrawable(defaultBg));
            decorView.setBackgroundColor(defaultBg);
            if (rootContainer != null) rootContainer.setBackgroundColor(defaultBg);
            window.setStatusBarColor(defaultBg);
            window.setNavigationBarColor(defaultBg);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                WindowManager.LayoutParams wlp = window.getAttributes();
                wlp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_DEFAULT;
                window.setAttributes(wlp);
            }
            WindowCompat.setDecorFitsSystemWindows(window, true);
            WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, decorView);
            if (controller != null) {
                controller.setAppearanceLightStatusBars(false);
                controller.setAppearanceLightNavigationBars(false);
                controller.show(WindowInsetsCompat.Type.systemBars());
            }
            decorView.setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
        }
    }

    private void setupPrompterInsets() {
        if (layoutPrompter == null) return;
        ViewCompat.setOnApplyWindowInsetsListener(layoutPrompter, (v, windowInsets) -> {
            androidx.core.graphics.Insets sysIns = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars());
            androidx.core.graphics.Insets cutIns = windowInsets.getInsets(WindowInsetsCompat.Type.displayCutout());
            int safeL = Math.max(sysIns.left, cutIns.left);
            int safeT = Math.max(sysIns.top, cutIns.top);
            int safeR = Math.max(sysIns.right, cutIns.right);
            int safeB = Math.max(sysIns.bottom, cutIns.bottom);
            currentSafeTop = safeT;
            float density = getResources().getDisplayMetrics().density;
            if (prompterCanvasView != null) {
                if (prompterCanvasView.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) prompterCanvasView.getLayoutParams();
                    lp.leftMargin = safeL;
                    lp.topMargin = safeT;
                    lp.rightMargin = safeR;
                    lp.bottomMargin = 0;
                    prompterCanvasView.setLayoutParams(lp);
                }
                prompterCanvasView.setSafeInsets(0, 0, 0, safeB);
            }
            if (viewFocusLine != null && viewFocusLine.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) viewFocusLine.getLayoutParams();
                lp.leftMargin = safeL;
                lp.rightMargin = safeR;
                if (prompterCanvasView != null) {
                    lp.topMargin = currentSafeTop + Math.max(0, Math.round(prompterCanvasView.getReadingLineY() - 2f * density));
                }
                viewFocusLine.setLayoutParams(lp);
            }
            if (layoutTopProgress != null && layoutTopProgress.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) layoutTopProgress.getLayoutParams();
                lp.topMargin = safeT;
                lp.leftMargin = safeL;
                lp.rightMargin = safeR;
                layoutTopProgress.setLayoutParams(lp);
            }
            if (layoutAiStatusPill != null && layoutAiStatusPill.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) layoutAiStatusPill.getLayoutParams();
                lp.topMargin = safeT + Math.round(38f * density);
                lp.setMarginStart(safeL + Math.round(12f * density));
                layoutAiStatusPill.setLayoutParams(lp);
            }
            if (btnPrompterExit != null && btnPrompterExit.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) btnPrompterExit.getLayoutParams();
                lp.topMargin = safeT + Math.round(38f * density);
                lp.setMarginEnd(safeR + Math.round(12f * density));
                btnPrompterExit.setLayoutParams(lp);
            }
            if (tvPrompterHud != null && tvPrompterHud.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) tvPrompterHud.getLayoutParams();
                lp.topMargin = safeT + Math.round(34f * density);
                tvPrompterHud.setLayoutParams(lp);
            }
            if (tvChapterBubble != null && tvChapterBubble.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) tvChapterBubble.getLayoutParams();
                lp.topMargin = safeT + Math.round(34f * density);
                tvChapterBubble.setLayoutParams(lp);
            }
            if (layoutFloatingBar != null && layoutFloatingBar.getLayoutParams() instanceof FrameLayout.LayoutParams) {
                FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) layoutFloatingBar.getLayoutParams();
                lp.bottomMargin = safeB + Math.round(26f * density);
                layoutFloatingBar.setLayoutParams(lp);
            }
            return windowInsets;
        });
    }

    private void showLastCrashIfAny() {
        SharedPreferences cp = getSharedPreferences("CrashPrefs", MODE_PRIVATE);
        String crash = cp.getString("last_crash", null);
        if (crash != null && !crash.isEmpty()) {
            cp.edit().remove("last_crash").apply();
            String preview = crash.length() > 1200 ? crash.substring(0, 1200) + "..." : crash;
            new AlertDialog.Builder(this)
                    .setTitle("检测到上次闪退日志")
                    .setMessage(preview)
                    .setPositiveButton("复制日志", (d, w) -> {
                        android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        if (cm != null) {
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("crash", crash));
                            Toast.makeText(this, "已复制完整闪退日志", Toast.LENGTH_SHORT).show();
                        }
                    })
                    .setNegativeButton("关闭", null)
                    .show();
        }
    }

    private void initViews() {
        rootContainer = findViewById(R.id.rootContainer);
        layoutDraftList = findViewById(R.id.layoutDraftList);
        layoutEditor = findViewById(R.id.layoutEditor);
        layoutPrompter = findViewById(R.id.layoutPrompter);

        rvDraftList = findViewById(R.id.rvDraftList);
        if (rvDraftList != null) {
            rvDraftList.setLayoutManager(new LinearLayoutManager(this));
            draftAdapter = new DraftAdapter();
            rvDraftList.setAdapter(draftAdapter);
        }
        tvDraftEmptyState = findViewById(R.id.tvDraftEmptyState);
        btnClearSearch = findViewById(R.id.btnClearSearch);
        tvDraftCount = findViewById(R.id.tvDraftCount);
        etSearchDrafts = findViewById(R.id.etSearchDrafts);
        cbCountdown = findViewById(R.id.cbCountdown);
        tvCountdownOverlay = findViewById(R.id.tvCountdownOverlay);

        etDraftTitle = findViewById(R.id.etDraftTitle);
        etScript = findViewById(R.id.etScript);
        tvWordCount = findViewById(R.id.tvWordCount);
        btnShowShortcutHelp = findViewById(R.id.btnShowShortcutHelp);
        btnInsertHighlight = findViewById(R.id.btnInsertHighlight);
        btnInsertChapter = findViewById(R.id.btnInsertChapter);
        btnUndoMdClean = findViewById(R.id.btnUndoMdClean);
        layoutEditorParamsHeader = findViewById(R.id.layoutEditorParamsHeader);
        tvEditorParamsSummary = findViewById(R.id.tvEditorParamsSummary);
        tvEditorParamsArrow = findViewById(R.id.tvEditorParamsArrow);
        layoutEditorParamsBody = findViewById(R.id.layoutEditorParamsBody);
        seekSpeed = findViewById(R.id.seekSpeed);
        tvSpeedValue = findViewById(R.id.tvSpeedValue);
        seekFontSize = findViewById(R.id.seekFontSize);
        tvFontSizeValue = findViewById(R.id.tvFontSizeValue);
        cbMirror = findViewById(R.id.cbMirror);
        cbFocusLine = findViewById(R.id.cbFocusLine);
        cbVoiceFollow = findViewById(R.id.cbVoiceFollow);
        cbBtMic = findViewById(R.id.cbBtMic);
        cbLandscapePref = findViewById(R.id.cbLandscapePref);
        editorVerticalScrubber = findViewById(R.id.editorVerticalScrubber);
        tvRemoteSignalBadge = findViewById(R.id.tvRemoteSignalBadge);

        viewFocusLine = findViewById(R.id.viewFocusLine);
        prompterCanvasView = findViewById(R.id.prompterCanvasView);
        layoutTopProgress = findViewById(R.id.layoutTopProgress);
        seekPrompterProgress = findViewById(R.id.seekPrompterProgress);
        tvProgressPercent = findViewById(R.id.tvProgressPercent);
        layoutAiStatusPill = findViewById(R.id.layoutAiStatusPill);
        viewAiMicDot = findViewById(R.id.viewAiMicDot);
        tvAiStatusText = findViewById(R.id.tvAiStatusText);
        if (layoutAiStatusPill != null) {
            layoutAiStatusPill.setOnClickListener(v -> {
                if (isPrompterActive && isVoiceFollow) {
                    lastScreenSingleTapToggleMs = -1L;
                    toggleAiPauseResume("状态栏");
                }
            });
        }
        tvChapterBubble = findViewById(R.id.tvChapterBubble);
        prompterCanvasView.setInteractionListener(new PrompterCanvasView.OnPrompterInteractionListener() {
            @Override
            public void onSingleTap() {
                if (isPrompterActive) {
                    if (isCountdownVisible()) {
                        lastScreenSingleTapToggleMs = -1L;
                        startPrompter("点击跳过倒计时");
                        return;
                    }
                    if (layoutLineSpacingPanel != null && layoutLineSpacingPanel.getVisibility() == View.VISIBLE) {
                        layoutLineSpacingPanel.setVisibility(View.GONE);
                        syncToolbarHighlights();
                        wakeFloatingBar();
                        return;
                    }
                    lastScreenSingleTapToggleMs = SystemClock.uptimeMillis();
                    lastScreenSingleTapWasAi = isVoiceFollow;
                    lastScreenSingleTapPrePlaying = isPlaying;
                    lastScreenSingleTapPreAiPaused = isAiPaused;
                    togglePrompterPlayPause("点击屏幕");
                    wakeFloatingBar();
                }
            }
            @Override
            public void onDoubleTap() {
                if (isPrompterActive && !isCountdownVisible()) {
                    if (lastScreenSingleTapToggleMs >= 0L
                            && (SystemClock.uptimeMillis() - lastScreenSingleTapToggleMs) <= SCREEN_LATE_DOUBLE_TAP_REVERT_MS) {
                        lastScreenSingleTapToggleMs = -1L;
                        restorePreToggleStateSilently(
                                lastScreenSingleTapWasAi,
                                lastScreenSingleTapPrePlaying,
                                lastScreenSingleTapPreAiPaused);
                    } else {
                        lastScreenSingleTapToggleMs = -1L;
                    }
                    scrollBackHalfScreen("双击屏幕");
                    wakeFloatingBar();
                }
            }
            @Override
            public void onLongPressOffset(int charOffset) {
                if (isPrompterActive) {
                    jumpAndStartVoiceFollow(charOffset);
                }
            }
            @Override
            public void onUserScrollFinished() {
                if (isVoiceFollow) {
                    syncHighlightedIndexToTopVisibleLine();
                }
                wakeFloatingBar();
            }
            @Override
            public void onReachBottom() {
                pausePrompter("台词结束");
            }
            @Override
            public void onScrollProgress(float progress01, String currentChapterTitle) {
                int permille = Math.round(progress01 * 1000f);
                long nowMs = SystemClock.uptimeMillis();
                if (!isUserSeekingProgress && seekPrompterProgress != null) {
                    if (permille == 0 || permille == 1000
                            || Math.abs(permille - lastSeekBarPermille) >= 5
                            || (nowMs - lastSeekBarUpdateMs) >= 200L) {
                        lastSeekBarPermille = permille;
                        lastSeekBarUpdateMs = nowMs;
                        seekPrompterProgress.setProgress(permille);
                    }
                }
                int pct = Math.round(progress01 * 100f);
                if (tvProgressPercent != null && pct != lastProgressPct) {
                    lastProgressPct = pct;
                    tvProgressPercent.setText(pct + "%");
                }
            }
            @Override
            public void onReadingLineChanged(float readingLineYPx) {
                if (viewFocusLine != null) {
                    FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) viewFocusLine.getLayoutParams();
                    float density = getResources().getDisplayMetrics().density;
                    int newTop = currentSafeTop + Math.max(0, Math.round(readingLineYPx - 2f * density));
                    if (lp.topMargin != newTop) {
                        lp.topMargin = newTop;
                        viewFocusLine.setLayoutParams(lp);
                    }
                }
            }
        });
        tvPrompterHud = findViewById(R.id.tvPrompterHud);
        btnPrompterExit = findViewById(R.id.btnPrompterExit);
        layoutFloatingBar = findViewById(R.id.layoutFloatingBar);
        layoutFloatingBarInner = findViewById(R.id.layoutFloatingBarInner);
        btnPrompterBackHalf = findViewById(R.id.btnPrompterBackHalf);
        btnPrompterMirror = findViewById(R.id.btnPrompterMirror);
        btnPrompterAlign = findViewById(R.id.btnPrompterAlign);
        btnPrompterAi = findViewById(R.id.btnPrompterAi);
        btnPrompterMic = findViewById(R.id.btnPrompterMic);
        btnPrompterLineSpacing = findViewById(R.id.btnPrompterLineSpacing);
        layoutLineSpacingPanel = findViewById(R.id.layoutLineSpacingPanel);
        seekLineSpacing = findViewById(R.id.seekLineSpacing);
        tvLineSpacingVal = findViewById(R.id.tvLineSpacingVal);
        seekHorizMargin = findViewById(R.id.seekHorizMargin);
        tvHorizMarginVal = findViewById(R.id.tvHorizMarginVal);
        tvPrompterFontSizeVal = findViewById(R.id.tvPrompterFontSizeVal);
        btnPrompterOrientation = findViewById(R.id.btnPrompterOrientation);
        btnPrompterPlayPause = findViewById(R.id.btnPrompterPlayPause);
        tvPrompterSpeedIndicator = findViewById(R.id.tvPrompterSpeedIndicator);
    }

    private void loadSavedPreferences() {
        SharedPreferences sp = getSharedPreferences(PREF_NAME, MODE_PRIVATE);
        currentSpeed = Math.max(10, Math.min(200, sp.getInt(KEY_SPEED, 45)));
        currentFontSize = Math.max(24, Math.min(90, sp.getInt(KEY_FONT_SIZE, 48)));
        currentLineSpacing = Math.max(1.00f, Math.min(2.00f, sp.getFloat(KEY_LINE_SPACING, 1.15f)));
        currentHorizMarginPct = Math.max(0, Math.min(30, sp.getInt(KEY_HORIZ_MARGIN, 0)));
        isMirror = sp.getBoolean(KEY_MIRROR, false);
        showFocusLine = sp.getBoolean(KEY_FOCUS_LINE, true);
        isAlignLeft = sp.getBoolean(KEY_ALIGN_LEFT, false);
        isVoiceFollow = sp.getBoolean(KEY_VOICE_FOLLOW, false);
        isCountdownEnabled = sp.getBoolean(KEY_COUNTDOWN, true);
        useBluetoothMic = sp.getBoolean(KEY_BT_MIC, false);
        isLandscape = sp.getBoolean(KEY_LANDSCAPE, true);

        seekSpeed.setProgress(currentSpeed);
        tvSpeedValue.setText(currentSpeed + " px/s");
        tvPrompterSpeedIndicator.setText(String.valueOf(currentSpeed));

        seekFontSize.setProgress(currentFontSize);
        tvFontSizeValue.setText(currentFontSize + " sp");
        if (tvPrompterFontSizeVal != null) {
            tvPrompterFontSizeVal.setText(currentFontSize + " sp");
        }

        if (seekLineSpacing != null) {
            seekLineSpacing.setProgress(Math.max(0, Math.min(100, Math.round((currentLineSpacing - 1.00f) * 100f))));
        }
        if (tvLineSpacingVal != null) {
            tvLineSpacingVal.setText(String.format(Locale.US, "%.2fx", currentLineSpacing));
        }
        if (seekHorizMargin != null) {
            seekHorizMargin.setProgress(currentHorizMarginPct);
        }
        if (tvHorizMarginVal != null) {
            tvHorizMarginVal.setText(currentHorizMarginPct + "%");
        }

        syncEditorCheckboxesFromState();

        drafts.clear();
        String json = sp.getString(KEY_DRAFTS_JSON, "");
        if (!json.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject obj = arr.getJSONObject(i);
                    drafts.add(new Draft(
                            obj.optString("id", UUID.randomUUID().toString()),
                            obj.optString("title", "文档" + (i + 1)),
                            obj.optString("content", ""),
                            obj.optBoolean("pinned", false),
                            obj.optLong("updatedAt", 0L)
                    ));
                }
            } catch (Exception ignored) {}
        }

        if (drafts.isEmpty()) {
            drafts.add(new Draft(UUID.randomUUID().toString(), "文档1（示例）", DEFAULT_SAMPLE, false, System.currentTimeMillis()));
            saveDrafts();
        }
    }

    private void saveDrafts() {
        try {
            JSONArray arr = new JSONArray();
            for (Draft d : drafts) {
                JSONObject obj = new JSONObject();
                obj.put("id", d.id);
                obj.put("title", d.title);
                obj.put("content", d.content);
                obj.put("pinned", d.pinned);
                obj.put("updatedAt", d.updatedAt);
                arr.put(obj);
            }
            getSharedPreferences(PREF_NAME, MODE_PRIVATE)
                    .edit()
                    .putString(KEY_DRAFTS_JSON, arr.toString())
                    .apply();
        } catch (Exception ignored) {}
    }

    private void saveSettings() {
        getSharedPreferences(PREF_NAME, MODE_PRIVATE).edit()
                .putInt(KEY_SPEED, currentSpeed)
                .putInt(KEY_FONT_SIZE, currentFontSize)
                .putFloat(KEY_LINE_SPACING, currentLineSpacing)
                .putInt(KEY_HORIZ_MARGIN, currentHorizMarginPct)
                .putBoolean(KEY_MIRROR, isMirror)
                .putBoolean(KEY_FOCUS_LINE, showFocusLine)
                .putBoolean(KEY_ALIGN_LEFT, isAlignLeft)
                .putBoolean(KEY_VOICE_FOLLOW, isVoiceFollow)
                .putBoolean(KEY_COUNTDOWN, isCountdownEnabled)
                .putBoolean(KEY_BT_MIC, useBluetoothMic)
                .putBoolean(KEY_LANDSCAPE, isLandscape)
                .apply();
    }

    private void syncEditorCheckboxesFromState() {
        if (cbMirror != null) cbMirror.setChecked(isMirror);
        if (cbFocusLine != null) cbFocusLine.setChecked(showFocusLine);
        if (cbVoiceFollow != null) cbVoiceFollow.setChecked(isVoiceFollow);
        if (cbCountdown != null) cbCountdown.setChecked(isCountdownEnabled);
        if (cbBtMic != null) cbBtMic.setChecked(useBluetoothMic);
        if (cbLandscapePref != null) cbLandscapePref.setChecked(isLandscape);
        updateEditorParamsSummary();
    }

    // =========================================================================
    // 一级界面：草稿列表渲染与交互
    // =========================================================================

    private void sortDraftsByPin() {
        java.util.Collections.sort(drafts, (a, b) -> Boolean.compare(b.pinned, a.pinned));
    }

    private void confirmDeleteDraft(int index) {
        if (index < 0 || index >= drafts.size()) return;
        Draft d = drafts.get(index);
        String name = (d.title == null || d.title.trim().isEmpty()) ? "未命名草稿" : d.title.trim();
        new AlertDialog.Builder(this)
                .setTitle("删除草稿")
                .setMessage("确定要删除“" + name + "”吗？此操作无法撤销。")
                .setPositiveButton("删除", (dialog, which) -> {
                    if (index >= 0 && index < drafts.size()) {
                        drafts.remove(index);
                        if (currentDraftIndex == index) {
                            currentDraftIndex = -1;
                        } else if (currentDraftIndex > index) {
                            currentDraftIndex--;
                        }
                        saveDrafts();
                        renderDraftList();
                        Toast.makeText(this, "已删除草稿", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void duplicateDraft(int index) {
        if (index < 0 || index >= drafts.size()) return;
        Draft src = drafts.get(index);
        String baseTitle = (src.title == null || src.title.trim().isEmpty()) ? "未命名草稿" : src.title.trim();
        drafts.add(0, new Draft(
                UUID.randomUUID().toString(),
                baseTitle + " (副本)",
                src.content,
                false,
                System.currentTimeMillis()
        ));
        sortDraftsByPin();
        saveDrafts();
        renderDraftList();
        Toast.makeText(this, "已复制草稿", Toast.LENGTH_SHORT).show();
    }

    private void showDraftActionMenu(int index) {
        if (index < 0 || index >= drafts.size()) return;
        Draft d = drafts.get(index);
        String[] options = {
                d.pinned ? "取消置顶" : "📌 置顶草稿",
                "📄 复制草稿",
                "导出为 Word (.docx)",
                "导出为 Markdown (.md)",
                "导出为 TXT (.txt)",
                "🗑 删除草稿"
        };
        new AlertDialog.Builder(this)
                .setTitle(d.title.isEmpty() ? "草稿操作" : d.title)
                .setItems(options, (dialog, which) -> {
                    if (which == 0) {
                        d.pinned = !d.pinned;
                        sortDraftsByPin();
                        saveDrafts();
                        renderDraftList();
                        Toast.makeText(this, d.pinned ? "已置顶" : "已取消置顶", Toast.LENGTH_SHORT).show();
                    } else if (which == 1) {
                        duplicateDraft(index);
                    } else if (which == 2 || which == 3 || which == 4) {
                        pendingExportDraft = d;
                        pendingExportFormat = which == 2 ? "docx" : (which == 3 ? "md" : "txt");
                        String safeTitle = (d.title == null || d.title.trim().isEmpty()) ? "提词文稿" : d.title.trim();
                        exportFileLauncher.launch(safeTitle + "." + pendingExportFormat);
                    } else if (which == 5) {
                        confirmDeleteDraft(index);
                    }
                })
                .show();
    }

    private String formatCleanPreview(String content) {
        if (content == null || content.isEmpty()) return "";
        String cleaned = content.replaceAll("(?m)^#{1,6}\\s+", "").replace("**", "");
        return cleaned.replace("\n", " ").trim();
    }

    private class DraftAdapter extends RecyclerView.Adapter<DraftAdapter.VH> {
        class VH extends RecyclerView.ViewHolder {
            final TextView tvTitle;
            final Button btnQuickStart;
            final Button btnMore;
            final TextView tvPreview;
            final TextView tvMeta;

            VH(LinearLayout card, TextView tvTitle, Button btnQuickStart, Button btnMore,
               TextView tvPreview, TextView tvMeta) {
                super(card);
                this.tvTitle = tvTitle;
                this.btnQuickStart = btnQuickStart;
                this.btnMore = btnMore;
                this.tvPreview = tvPreview;
                this.tvMeta = tvMeta;
            }
        }

        @NonNull
        @Override
        public VH onCreateViewHolder(@NonNull android.view.ViewGroup parent, int viewType) {
            float density = parent.getResources().getDisplayMetrics().density;
            int pad = (int) (14 * density);
            int marginBottom = (int) (12 * density);

            LinearLayout card = new LinearLayout(parent.getContext());
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(pad, pad, pad, pad);

            GradientDrawable bg = new GradientDrawable();
            bg.setColor(Color.parseColor("#1E293B"));
            bg.setCornerRadius(12 * density);
            bg.setStroke((int) (1 * density), Color.parseColor("#334155"));
            card.setBackground(bg);

            RecyclerView.LayoutParams lp = new RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
            );
            lp.bottomMargin = marginBottom;
            card.setLayoutParams(lp);

            LinearLayout topRow = new LinearLayout(parent.getContext());
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setGravity(android.view.Gravity.CENTER_VERTICAL);

            TextView tvTitle = new TextView(parent.getContext());
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            tvTitle.setTextColor(Color.WHITE);
            tvTitle.setTextSize(16f);
            tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
            tvTitle.setMaxLines(1);
            tvTitle.setEllipsize(android.text.TextUtils.TruncateAt.END);

            Button btnQuickStart = new Button(parent.getContext(), null, android.R.attr.borderlessButtonStyle);
            btnQuickStart.setText("▶ 提词");
            btnQuickStart.setTextColor(Color.parseColor("#38BDF8"));
            btnQuickStart.setTextSize(12f);
            btnQuickStart.setMinimumWidth(0);
            btnQuickStart.setMinWidth(0);
            btnQuickStart.setPadding((int) (8 * density), 0, (int) (6 * density), 0);

            Button btnMore = new Button(parent.getContext(), null, android.R.attr.borderlessButtonStyle);
            btnMore.setText("⋮");
            btnMore.setTextColor(Color.parseColor("#94A3B8"));
            btnMore.setTextSize(16f);
            btnMore.setMinimumWidth(0);
            btnMore.setMinWidth(0);
            btnMore.setPadding((int) (8 * density), 0, (int) (4 * density), 0);

            topRow.addView(tvTitle);
            topRow.addView(btnQuickStart);
            topRow.addView(btnMore);

            TextView tvPreview = new TextView(parent.getContext());
            tvPreview.setTextColor(Color.parseColor("#94A3B8"));
            tvPreview.setTextSize(13f);
            tvPreview.setMaxLines(2);
            tvPreview.setEllipsize(android.text.TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams prevLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            prevLp.topMargin = (int) (4 * density);
            tvPreview.setLayoutParams(prevLp);

            TextView tvMeta = new TextView(parent.getContext());
            tvMeta.setTextColor(Color.parseColor("#818CF8"));
            tvMeta.setTextSize(11f);
            LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
            );
            metaLp.topMargin = (int) (8 * density);
            tvMeta.setLayoutParams(metaLp);

            card.addView(topRow);
            card.addView(tvPreview);
            card.addView(tvMeta);
            return new VH(card, tvTitle, btnQuickStart, btnMore, tvPreview, tvMeta);
        }

        @Override
        public void onBindViewHolder(@NonNull VH holder, int position) {
            int draftIdx = filteredDraftIndices.get(position);
            Draft draft = drafts.get(draftIdx);
            String baseTitle = draft.title.isEmpty() ? "未命名草稿" : draft.title;
            holder.tvTitle.setText(draft.pinned ? "📌 " + baseTitle : baseTitle);

            String cleanContent = formatCleanPreview(draft.content);
            holder.tvPreview.setText(cleanContent.isEmpty() ? "（暂无内容，点击编辑）" : cleanContent);

            int len = countSpokenChars(draft.content);
            int sec = Math.round((len / 240.0f) * 60);
            String meta = len + " 字 · 约 " + sec + " 秒";
            if (draft.updatedAt > 0L) {
                meta += " · " + new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(draft.updatedAt));
            }
            holder.tvMeta.setText(meta);

            holder.btnQuickStart.setOnClickListener(v -> {
                int pos = holder.getAdapterPosition();
                if (pos >= 0 && pos < filteredDraftIndices.size()) {
                    openDraftAndStartPrompter(filteredDraftIndices.get(pos));
                }
            });
            holder.btnMore.setOnClickListener(v -> {
                int pos = holder.getAdapterPosition();
                if (pos >= 0 && pos < filteredDraftIndices.size()) {
                    showDraftActionMenu(filteredDraftIndices.get(pos));
                }
            });
            holder.itemView.setOnClickListener(v -> {
                int pos = holder.getAdapterPosition();
                if (pos >= 0 && pos < filteredDraftIndices.size()) {
                    openDraftInEditor(filteredDraftIndices.get(pos));
                }
            });
            holder.itemView.setOnLongClickListener(v -> {
                int pos = holder.getAdapterPosition();
                if (pos >= 0 && pos < filteredDraftIndices.size()) {
                    showDraftActionMenu(filteredDraftIndices.get(pos));
                }
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return filteredDraftIndices.size();
        }
    }

    private void renderDraftList() {
        sortDraftsByPin();
        filteredDraftIndices.clear();
        String q = searchQuery == null ? "" : searchQuery.trim().toLowerCase(Locale.ROOT);
        for (int i = 0; i < drafts.size(); i++) {
            Draft draft = drafts.get(i);
            if (!q.isEmpty()) {
                boolean matchTitle = draft.title != null && draft.title.toLowerCase(Locale.ROOT).contains(q);
                boolean matchBody = draft.content != null && draft.content.toLowerCase(Locale.ROOT).contains(q);
                if (!matchTitle && !matchBody) continue;
            }
            filteredDraftIndices.add(i);
        }

        if (draftAdapter != null) {
            draftAdapter.notifyDataSetChanged();
        }
        if (tvDraftEmptyState != null) {
            tvDraftEmptyState.setVisibility(filteredDraftIndices.isEmpty() ? View.VISIBLE : View.GONE);
        }
        if (tvDraftCount != null) {
            if (q.isEmpty()) {
                tvDraftCount.setText("共 " + drafts.size() + " 篇提词文稿（点「▶ 提词」直接开拍）");
            } else {
                tvDraftCount.setText("筛选显示 " + filteredDraftIndices.size() + " / 共 " + drafts.size() + " 篇提词文稿");
            }
        }
    }

    private String getTodayDateTitle() {
        return new SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(new Date());
    }

    private void copyLogsToClipboard(String logs, String successMsg) {
        try {
            String clipText = logs == null ? "" : logs;
            boolean truncated = false;
            if (clipText.length() > 180_000) {
                clipText = "...(日志过长已截取最新部分，完整内容请使用“导出最近 3 次运行日志 (.txt)”)\n"
                        + clipText.substring(clipText.length() - 180_000);
                truncated = true;
            }
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("prompter_logs", clipText));
                Toast.makeText(this, truncated ? "日志较长，已复制最新部分（完整请导出TXT）" : successMsg, Toast.LENGTH_SHORT).show();
            }
        } catch (Throwable t) {
            Toast.makeText(this, "日志过大无法直接复制，请使用“导出最近 3 次运行日志 (.txt)”", Toast.LENGTH_LONG).show();
        }
    }

    private void showSettingsDialog() {
        String ver = "1.89.0";
        try {
            ver = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {}
        final String versionStr = ver;
        String[] items = {
                "📋 一键复制最近 3 次运行日志",
                "查看最近 3 次提词运行日志",
                "导出最近 3 次运行日志 (.txt)",
                "关于智能提词器 (v" + versionStr + ")",
                "清空本地运行日志"
        };
        new AlertDialog.Builder(this)
                .setTitle("设置")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        String logs = PrompterLogger.getRecentLogsCombined(this);
                        copyLogsToClipboard(logs, "已一键复制最近 3 次运行日志");
                    } else if (which == 1) {
                        String logs = PrompterLogger.getRecentLogsCombined(this);
                        String preview = logs.length() > 3000 ? logs.substring(0, 3000) + "\n...(完整内容请用一键复制或导出)" : logs;
                        new AlertDialog.Builder(this)
                                .setTitle("最近 3 次提词运行日志")
                                .setMessage(preview)
                                .setPositiveButton("复制全部", (d2, w2) -> copyLogsToClipboard(logs, "已复制全部日志"))
                                .setNegativeButton("关闭", null)
                                .show();
                    } else if (which == 2) {
                        String dateTag = new SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(new Date());
                        exportLogLauncher.launch("SmartPrompter_Logs_" + dateTag + ".txt");
                    } else if (which == 3) {
                        new AlertDialog.Builder(this)
                                .setTitle("关于智能提词器")
                                .setMessage("版本：v" + versionStr + "\n"
                                        + "设备：" + Build.MANUFACTURER + " " + Build.MODEL + " (Android " + Build.VERSION.RELEASE + ")\n\n"
                                        + "核心功能：\n"
                                        + "• 原生 Canvas 视口直绘引擎（60Hz 锁帧防卡顿）\n"
                                        + "• 离线 AI 严格跟读（支持手机麦 / 蓝牙麦切换）\n"
                                        + "• **重点词**加粗高亮 & # 章节标题进度跳转\n"
                                        + "• 蓝牙耳机免触控遥控 & 半透明悬浮窗\n"
                                        + "• 草稿置顶、复制、搜索与 Word/MD/TXT 导入导出")
                                .setPositiveButton("确定", null)
                                .show();
                    } else if (which == 4) {
                        PrompterLogger.clearAllLogs(this);
                        Toast.makeText(this, "已清空本地运行日志", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("返回", null)
                .show();
    }

    private void createNewDraft() {
        isNewUnsavedDraft = true;
        currentDraftIndex = -1;
        originalDraftTitle = getTodayDateTitle();
        originalDraftContent = "";
        lastPreMdText = null;
        if (btnUndoMdClean != null) btnUndoMdClean.setVisibility(View.GONE);

        isUpdatingEditorFields = true;
        etDraftTitle.setText(originalDraftTitle);
        etScript.setText("");
        isUpdatingEditorFields = false;

        updateWordCount();
        updateEditorParamsSummary();
        layoutDraftList.setVisibility(View.GONE);
        layoutEditor.setVisibility(View.VISIBLE);
    }

    private void openDraftInEditor(int index) {
        if (index < 0 || index >= drafts.size()) return;
        isNewUnsavedDraft = false;
        currentDraftIndex = index;
        Draft d = drafts.get(index);
        originalDraftTitle = d.title;
        originalDraftContent = d.content;
        lastPreMdText = null;
        if (btnUndoMdClean != null) btnUndoMdClean.setVisibility(View.GONE);

        isUpdatingEditorFields = true;
        etDraftTitle.setText(d.title);
        etScript.setText(d.content);
        isUpdatingEditorFields = false;

        updateWordCount();
        updateEditorParamsSummary();

        layoutDraftList.setVisibility(View.GONE);
        layoutEditor.setVisibility(View.VISIBLE);
    }

    private void openDraftAndStartPrompter(int index) {
        openDraftInEditor(index);
        openPrompter();
    }

    private void backToDraftList() {
        String currentTitle = etDraftTitle.getText().toString().trim();
        String currentContent = etScript.getText().toString();
        boolean hasText = !currentContent.trim().isEmpty();
        boolean isModified = isNewUnsavedDraft
                || !currentTitle.equals(originalDraftTitle)
                || !currentContent.equals(originalDraftContent);

        if (hasText && isModified) {
            new AlertDialog.Builder(this)
                    .setTitle("保存草稿")
                    .setMessage("内容栏中有未保存的文字，是否保存到草稿列表？")
                    .setPositiveButton("保存", (dialog, which) -> {
                        saveCurrentDraftFromEditor();
                        finishBackToDraftList();
                    })
                    .setNegativeButton("不保存", (dialog, which) -> finishBackToDraftList())
                    .setNeutralButton("取消", null)
                    .show();
        } else {
            finishBackToDraftList();
        }
    }

    private void finishBackToDraftList() {
        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        renderDraftList();
        layoutEditor.setVisibility(View.GONE);
        layoutDraftList.setVisibility(View.VISIBLE);
    }


    private final Runnable autoSaveRunnable = this::saveCurrentDraftFromEditor;

    private void scheduleAutoSave() {
        hudHandler.removeCallbacks(autoSaveRunnable);
        hudHandler.postDelayed(autoSaveRunnable, 800);
    }

    private void saveCurrentDraftFromEditor() {
        String title = etDraftTitle.getText().toString().trim();
        if (title.isEmpty()) title = getTodayDateTitle();
        String content = etScript.getText().toString();
        long now = System.currentTimeMillis();

        if (isNewUnsavedDraft) {
            drafts.add(0, new Draft(UUID.randomUUID().toString(), title, content, false, now));
            currentDraftIndex = 0;
            isNewUnsavedDraft = false;
        } else if (currentDraftIndex >= 0 && currentDraftIndex < drafts.size()) {
            Draft d = drafts.get(currentDraftIndex);
            d.title = title;
            d.content = content;
            d.updatedAt = now;
        }
        originalDraftTitle = title;
        originalDraftContent = content;
        saveDrafts();
    }

    // =========================================================================
    // 蓝牙耳机保活与 MediaSession 拦截 (OPPO / ColorOS 深度适配)
    // =========================================================================

    private void setupMediaSessionAndAudioFocus() {
        audioManager = (AudioManager) getSystemService(Context.AUDIO_SERVICE);

        mediaSession = new MediaSessionCompat(this, "PrompterMediaSession");
        mediaSession.setFlags(MediaSessionCompat.FLAG_HANDLES_MEDIA_BUTTONS
                | MediaSessionCompat.FLAG_HANDLES_TRANSPORT_CONTROLS);
        PrompterMediaButtonReceiver.configureSessionMetadataAndQueue(this, mediaSession, 0, "智能提词器");

        updatePlaybackState(PlaybackStateCompat.STATE_NONE);

        mediaSession.setCallback(new MediaSessionCompat.Callback() {
            @Override
            public void onPlay() {
                PrompterLogger.logEvent(MainActivity.this, "MediaSession.onPlay() active=" + isPrompterActive + " playing=" + isPlaying);
                runOnUiThread(() -> handleEarbudPlayPauseTap("onPlay"));
            }

            @Override
            public void onPause() {
                PrompterLogger.logEvent(MainActivity.this, "MediaSession.onPause() active=" + isPrompterActive + " playing=" + isPlaying);
                runOnUiThread(() -> handleEarbudPlayPauseTap("onPause"));
            }

            @Override
            public void onStop() {
                PrompterLogger.logEvent(MainActivity.this, "MediaSession.onStop() active=" + isPrompterActive);
                runOnUiThread(() -> handleEarbudPlayPauseTap("onStop"));
            }

            @Override
            public void onSkipToNext() {
                runOnUiThread(() -> {
                    handleEarbudSkipRewindCommand("耳机下一首", "onSkipToNext");
                    if (isPrompterActive && isActivityResumed) {
                        syncActiveMediaSessionState();
                    }
                });
            }

            @Override
            public void onSkipToPrevious() {
                runOnUiThread(() -> {
                    handleEarbudSkipRewindCommand("耳机上一首", "onSkipToPrevious");
                    if (isPrompterActive && isActivityResumed) {
                        syncActiveMediaSessionState();
                    }
                });
            }

            @Override
            public void onFastForward() {
                runOnUiThread(() -> {
                    handleEarbudSkipRewindCommand("耳机下一首", "onFastForward");
                    if (isPrompterActive && isActivityResumed) {
                        syncActiveMediaSessionState();
                    }
                });
            }

            @Override
            public void onRewind() {
                runOnUiThread(() -> {
                    handleEarbudSkipRewindCommand("耳机上一首", "onRewind");
                    if (isPrompterActive && isActivityResumed) {
                        syncActiveMediaSessionState();
                    }
                });
            }

            @Override
            public void onSkipToQueueItem(long id) {
                runOnUiThread(() -> {
                    handleEarbudSkipRewindCommand(id == 0L ? "耳机上一首" : "耳机下一首", "onSkipToQueueItem(" + id + ")");
                    if (isPrompterActive && isActivityResumed) {
                        syncActiveMediaSessionState();
                    }
                });
            }

            @Override
            public boolean onMediaButtonEvent(Intent mediaButtonEvent) {
                KeyEvent event = mediaButtonEvent != null ? mediaButtonEvent.getParcelableExtra(Intent.EXTRA_KEY_EVENT) : null;
                if (event != null) {
                    int keyCode = event.getKeyCode();
                    int action = event.getAction();
                    if (action == KeyEvent.ACTION_DOWN || action == KeyEvent.ACTION_UP) {
                        PrompterLogger.logEvent(MainActivity.this, "MediaSession.onMediaButtonEvent key=" + KeyEvent.keyCodeToString(keyCode)
                                + " action=" + action + " repeat=" + event.getRepeatCount() + " src=" + event.getSource());
                        if (!loggedFirstMediaKeyDiag && action == KeyEvent.ACTION_DOWN) {
                            loggedFirstMediaKeyDiag = true;
                            logBluetoothDiagnostics("首次媒体键快照");
                        }
                    }
                    long now = SystemClock.uptimeMillis();
                    if (PrompterMediaButtonReceiver.isPlayPauseKey(keyCode)) {
                        if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                            lastPlayPauseDownMs = now;
                            runOnUiThread(() -> handleEarbudPlayPauseTap("MediaButton:" + KeyEvent.keyCodeToString(keyCode)));
                        } else if (action == KeyEvent.ACTION_UP) {
                            if (lastPlayPauseDownMs >= 0L && (now - lastPlayPauseDownMs) <= 1500L) {
                                lastPlayPauseDownMs = -1L;
                            } else {
                                lastPlayPauseDownMs = -1L;
                                runOnUiThread(() -> handleEarbudPlayPauseTap("MediaButtonUP:" + KeyEvent.keyCodeToString(keyCode)));
                            }
                        }
                        return true;
                    } else if (PrompterMediaButtonReceiver.isSkipRewindKey(keyCode)) {
                        if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                            lastSkipDownMs = now;
                            String label = PrompterMediaButtonReceiver.describeSkipSource(keyCode);
                            runOnUiThread(() -> {
                                handleEarbudSkipRewindCommand(label, KeyEvent.keyCodeToString(keyCode));
                                if (isPrompterActive && isActivityResumed) {
                                    syncActiveMediaSessionState();
                                }
                            });
                        } else if (action == KeyEvent.ACTION_UP) {
                            if (lastSkipDownMs >= 0L && (now - lastSkipDownMs) <= 1500L) {
                                lastSkipDownMs = -1L;
                            } else {
                                lastSkipDownMs = -1L;
                                String label = PrompterMediaButtonReceiver.describeSkipSource(keyCode);
                                runOnUiThread(() -> {
                                    handleEarbudSkipRewindCommand(label, "UP:" + KeyEvent.keyCodeToString(keyCode));
                                    if (isPrompterActive && isActivityResumed) {
                                        syncActiveMediaSessionState();
                                    }
                                });
                            }
                        }
                        return true;
                    }
                }
                return super.onMediaButtonEvent(mediaButtonEvent);
            }
        });

        mediaSession.setActive(false);
        tvRemoteSignalBadge.setText("🟢 蓝牙耳机按键与音量监听已就绪");
        tvRemoteSignalBadge.setTextColor(Color.parseColor("#34D399"));
    }

    private boolean isPlayPauseDebounced() {
        long now = SystemClock.uptimeMillis();
        if (now - lastPlayPauseKeyTime < 70L) {
            return true;
        }
        lastPlayPauseKeyTime = now;
        return false;
    }

    private boolean isSkipKeyDebounced() {
        long now = SystemClock.uptimeMillis();
        if (now - lastSkipKeyTime < 70L) {
            return true;
        }
        lastSkipKeyTime = now;
        return false;
    }

    private void handleEarbudSkipRewindCommand(String label, String src) {
        if (isSkipKeyDebounced()) return;
        lastScreenSingleTapToggleMs = -1L;
        if (!isPrompterActive) {
            tvRemoteSignalBadge.setText("🟢 收到" + label + "指令 (开启提词后将向上翻半屏)");
            return;
        }
        PrompterLogger.logEvent(this, "MediaSession." + src + "() -> " + label + "回退半屏");
        scrollBackHalfScreen(label);
    }

    private void restorePreToggleStateSilently(boolean wasAi, boolean prePlaying, boolean preAiPaused) {
        if (wasAi && isVoiceFollow) {
            isAiPaused = preAiPaused;
            if (!isAiPaused) {
                syncHighlightedIndexToTopVisibleLine();
                updateAiMicIndicator(VoiceFollower.State.LOADING_MODEL, "正在恢复聆听...");
                ensureMicPermissionAndInitVoice();
            } else {
                if (voiceFollower != null) voiceFollower.stopListening();
                hudHandler.removeCallbacks(revertAiPreviewRunnable);
                updateAiMicIndicator(VoiceFollower.State.PAUSED, "AI 已暂停 · 轻点恢复");
            }
            syncToolbarHighlights();
            wakeFloatingBar();
        } else if (!wasAi && !isVoiceFollow) {
            if (isPlaying != prePlaying) {
                isPlaying = prePlaying;
                lastFrameTime = 0L;
                Choreographer.getInstance().removeFrameCallback(frameCallback);
                if (isPlaying) {
                    if (voiceFollower != null) voiceFollower.stopListening();
                    Choreographer.getInstance().postFrameCallback(frameCallback);
                }
            }
            syncToolbarHighlights();
            wakeFloatingBar();
        }
    }

    private void handleEarbudPlayPauseTap(String src) {
        if (isPlayPauseDebounced()) return;
        lastScreenSingleTapToggleMs = -1L;
        if (!isPrompterActive) {
            tvRemoteSignalBadge.setText("🟢 收到耳机播放/暂停指令 (开启提词后生效)");
            return;
        }
        if (isCountdownVisible()) {
            startPrompter("TWS耳机跳过倒计时");
        } else {
            togglePrompterPlayPause("TWS耳机");
        }
    }

    private void scrollBackHalfScreen(String source) {
        if (prompterCanvasView == null) return;
        int targetOffset = prompterCanvasView.scrollBackHalfScreen();
        if (targetOffset < 0) {
            PrompterLogger.logEvent(this, "回退半屏已达顶部 (" + source + ")");
            showHud("⏫ 已在文稿顶部");
            return;
        }
        if (isVoiceFollow) {
            int sentenceStart = findSentenceStart(targetOffset);
            highlightedIndex = sentenceStart;
            scriptMatcher.resetToRawOffset(sentenceStart);
            prompterCanvasView.setHighlightedIndex(highlightedIndex, false);
            ignoreAiMatchUntilMs = SystemClock.uptimeMillis() + 300L;
            if (voiceFollower != null) voiceFollower.resetStream();
        }
        PrompterLogger.logEvent(this, "往回滚动半屏 (" + source + ")");
        showHud("⏪ 回退半屏 (" + source + ")");
    }

    private void cancelPendingReclaim() {
        if (pendingReclaimRunnable != null) {
            hudHandler.removeCallbacks(pendingReclaimRunnable);
            pendingReclaimRunnable = null;
        }
    }

    private void scheduleReclaimMediaControl(String reason, long delayMs) {
        cancelPendingReclaim();
        if (!isPrompterActive || !isActivityResumed) return;
        pendingReclaimRunnable = () -> {
            pendingReclaimRunnable = null;
            if (!isPrompterActive || !isActivityResumed) return;
            if (SystemClock.uptimeMillis() - lastReclaimTimeMs < 200L
                    && !reason.startsWith("兜底") && !reason.startsWith("等待")) {
                return;
            }
            reclaimMediaButtonControl(reason);
        };
        hudHandler.postDelayed(pendingReclaimRunnable, delayMs);
    }

    private void reclaimMediaButtonControl(String reason) {
        if (!isPrompterActive || !isActivityResumed || isFinishing() || isDestroyed()) return;
        if (voiceFollower != null && voiceFollower.isBluetoothMicActive()) {
            PrompterLogger.logEvent(this, "抢回媒体控制跳过(" + reason + "): 蓝牙麦占用通信路由");
            return;
        }
        if (audioManager != null && audioManager.getMode() != AudioManager.MODE_NORMAL) {
            PrompterLogger.logEvent(this, "抢回媒体控制延后(" + reason + "): 当前音频mode=" + audioManager.getMode());
            if (scoWaitRetryCount < 3) {
                scoWaitRetryCount++;
                scheduleReclaimMediaControl("等待通话音频模式恢复", 700L);
            }
            return;
        }
        scoWaitRetryCount = 0;
        lastReclaimTimeMs = SystemClock.uptimeMillis();

        boolean otherAudioActive = !silentKeepAlive.isTrackPlaying()
                && audioManager != null
                && audioManager.isMusicActive();

        abandonAudioFocusInternal();
        requestExclusiveAudioFocus();

        if (mediaSession != null) {
            mediaSession.setActive(false);
            mediaSession.setActive(true);
            // 同步真实播放/暂停状态并发布 MediaStyle 媒体控制通知，确保 ColorOS / Android 16
            // 蓝牙 AVRCP 同时稳定路由单击（PLAY/PAUSE）与双击（NEXT/PREVIOUS）指令
            PrompterMediaButtonReceiver.registerActiveSession(mediaSession);
            MediaControllerCompat.setMediaController(this, mediaSession.getController());
            syncActiveMediaSessionState();
        }

        silentKeepAlive.start();
        hudHandler.removeCallbacks(postKeepAliveDiagRunnable);
        hudHandler.postDelayed(postKeepAliveDiagRunnable, 500L);
        PrompterLogger.logEvent(this, "已刷新MediaSession并启动静音保活 (" + reason + ")");

        if (!musicActiveFallbackScheduled && otherAudioActive) {
            musicActiveFallbackScheduled = true;
            scheduleReclaimMediaControl("兜底重抢(其他音频流活跃)", 500L);
        }
    }

    private void captureAndLockMidVolume() {
        if (audioManager == null) return;
        try {
            if (savedOriginalVolume == -1) {
                savedOriginalVolume = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
            }
            ignoreVolumeBroadcastUntilMs = SystemClock.uptimeMillis() + 500L;
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, midVolume, 0);
        } catch (Exception ignored) {}
    }

    private void restoreOriginalVolume() {
        if (audioManager != null && savedOriginalVolume != -1) {
            try {
                ignoreVolumeBroadcastUntilMs = SystemClock.uptimeMillis() + 500L;
                audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, savedOriginalVolume, 0);
            } catch (Exception ignored) {
            } finally {
                savedOriginalVolume = -1;
            }
        }
    }

    private void abandonAudioFocusInternal() {
        if (audioManager == null) return;
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (audioFocusRequest != null) {
                    audioManager.abandonAudioFocusRequest(audioFocusRequest);
                }
            } else {
                audioManager.abandonAudioFocus(null);
            }
        } catch (Exception ignored) {}
    }

    private void requestExclusiveAudioFocus() {
        if (audioManager == null) return;
        int res;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (audioFocusRequest == null) {
                audioFocusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setAcceptsDelayedFocusGain(true)
                        .setOnAudioFocusChangeListener(focusChange -> {
                            String fcName;
                            switch (focusChange) {
                                case AudioManager.AUDIOFOCUS_GAIN: fcName = "GAIN"; break;
                                case AudioManager.AUDIOFOCUS_LOSS: fcName = "LOSS(被其他应用永久抢占)"; break;
                                case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT: fcName = "LOSS_TRANSIENT(被临时抢占)"; break;
                                case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK: fcName = "LOSS_CAN_DUCK"; break;
                                default: fcName = String.valueOf(focusChange); break;
                            }
                            if (focusChange == AudioManager.AUDIOFOCUS_LOSS || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                                needReclaimOnFocus = true;
                                silentKeepAlive.stop();
                            }
                            if (isPrompterActive) {
                                PrompterLogger.logEvent(MainActivity.this, "AudioFocus变化: " + fcName);
                                if (focusChange == AudioManager.AUDIOFOCUS_LOSS || focusChange == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                                    logBluetoothDiagnostics("焦点丢失快照");
                                } else if (focusChange == AudioManager.AUDIOFOCUS_GAIN && isActivityResumed) {
                                    scheduleReclaimMediaControl("AudioFocus恢复GAIN", 300L);
                                }
                            }
                        })
                        .build();
            }
            res = audioManager.requestAudioFocus(audioFocusRequest);
        } else {
            res = audioManager.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN);
        }
        if (isPrompterActive) {
            String resStr = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ? "GRANTED(1)"
                    : (res == AudioManager.AUDIOFOCUS_REQUEST_DELAYED ? "DELAYED(2)" : "FAILED(" + res + ")");
            PrompterLogger.logEvent(this, "AudioFocus申请结果: " + resStr);
        }
    }

    private void logBluetoothDiagnostics(String tag) {
        try {
            StringBuilder sb = new StringBuilder();
            sb.append("蓝牙诊断[").append(tag).append("]: ");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                boolean btPerm = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                        == PackageManager.PERMISSION_GRANTED;
                sb.append("BT_CONNECT权限=").append(btPerm ? "允许" : "拒绝");
            } else {
                sb.append("BT权限=旧版免检");
            }
            if (audioManager != null) {
                sb.append(" | mode=").append(audioManager.getMode())
                  .append(" | a2dpOn=").append(audioManager.isBluetoothA2dpOn())
                  .append(" | scoOn=").append(audioManager.isBluetoothScoOn())
                  .append(" | musicActive=").append(audioManager.isMusicActive())
                  .append(" | keepAlivePlaying=").append(silentKeepAlive.isTrackPlaying())
                  .append(" | 通知权限=").append(PrompterMediaButtonReceiver.isNotificationPermissionGranted(this) ? "允许" : "拒绝");
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    int activePlaybacks = audioManager.getActivePlaybackConfigurations().size();
                    sb.append(" | 系统活跃音频流=").append(activePlaybacks);
                }
                int curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC);
                int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                sb.append(" | 媒体音量=").append(curVol).append("/").append(maxVol);

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    StringBuilder outBt = new StringBuilder();
                    for (AudioDeviceInfo d : audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)) {
                        int t = d.getType();
                        if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                                || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                                || t == 26 /* TYPE_BLE_HEADSET */
                                || t == 27 /* TYPE_BLE_SPEAKER */
                                || t == AudioDeviceInfo.TYPE_HEARING_AID) {
                            if (outBt.length() > 0) outBt.append(", ");
                            outBt.append(d.getProductName()).append("(type=").append(t).append(")");
                        }
                    }
                    sb.append(" | 蓝牙输出=[").append(outBt.length() > 0 ? outBt : "无").append("]");

                    StringBuilder inBt = new StringBuilder();
                    for (AudioDeviceInfo d : audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                        int t = d.getType();
                        if (t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                                || t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                                || t == 26 /* TYPE_BLE_HEADSET */) {
                            if (inBt.length() > 0) inBt.append(", ");
                            inBt.append(d.getProductName()).append("(type=").append(t).append(")");
                        }
                    }
                    sb.append(" | 蓝牙输入=[").append(inBt.length() > 0 ? inBt : "无").append("]");
                }
            }
            if (mediaSession != null) {
                PlaybackStateCompat ps = mediaSession.getController() != null
                        ? mediaSession.getController().getPlaybackState() : null;
                sb.append(" | MediaSession active=").append(mediaSession.isActive())
                  .append(" state=").append(ps != null ? ps.getState() : "null");
            } else {
                sb.append(" | MediaSession=null");
            }
            PrompterLogger.logEvent(this, sb.toString());
        } catch (Throwable t) {
            PrompterLogger.logEvent(this, "蓝牙诊断异常: " + t.getMessage());
        }
    }

    private void updatePlaybackState(int state) {
        if (mediaSession == null) return;
        mediaSession.setPlaybackState(PrompterMediaButtonReceiver.buildPlaybackState(state));
    }

    private boolean isLogicalPrompterPlaying() {
        if (isVoiceFollow) {
            return !isAiPaused;
        }
        return isPlaying || isCountdownVisible();
    }

    private void syncActiveMediaSessionState() {
        if (mediaSession == null || !isPrompterActive || !isActivityResumed) return;
        boolean activePlaying = isLogicalPrompterPlaying();
        // 实测 ColorOS 16 + OPPO Enco Air5 Pro 在 STATE_PLAYING 下会吞掉单击 PAUSE，
        // 而在 MediaPlayer 静音保活(musicActive=true) + STATE_PAUSED 组合下：
        // 单击稳定下发 KEYCODE_MEDIA_PLAY（用于切换暂停/继续），双击稳定下发 KEYCODE_MEDIA_NEXT（用于回退半屏）。
        updatePlaybackState(PlaybackStateCompat.STATE_PAUSED);
        PrompterMediaButtonReceiver.showMediaControlNotification(this, mediaSession, activePlaying, "智能提词器");
    }

    private void setupVolumeReceiver() {
        if (audioManager != null) {
            int maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            midVolume = Math.max(1, maxVol / 2);
        }

        volumeReceiver = new VolumeChangeReceiver();
        IntentFilter filter = new IntentFilter();
        filter.addAction("android.media.VOLUME_CHANGED_ACTION");
        filter.addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED);
        filter.addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY);
        filter.addAction(AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(volumeReceiver, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(volumeReceiver, filter);
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioManager != null && audioDeviceCallback == null) {
            audioDeviceCallback = new android.media.AudioDeviceCallback() {
                @Override
                public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) {
                    if (!isPrompterActive || !isActivityResumed || addedDevices == null) return;
                    StringBuilder addedBt = new StringBuilder();
                    for (AudioDeviceInfo d : addedDevices) {
                        if (!d.isSink()) continue;
                        int t = d.getType();
                        if (t == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
                                || t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                                || t == 26 /* TYPE_BLE_HEADSET */
                                || t == 27 /* TYPE_BLE_SPEAKER */) {
                            if (addedBt.length() > 0) addedBt.append(", ");
                            addedBt.append(d.getProductName()).append("(type=").append(t).append(")");
                        }
                    }
                    if (addedBt.length() > 0) {
                        PrompterLogger.logEvent(MainActivity.this, "检测到蓝牙音频设备接入: [" + addedBt + "]");
                        scheduleReclaimMediaControl("蓝牙音频设备接入", 350L);
                    }
                }
            };
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, hudHandler);
        }
    }

    private class VolumeChangeReceiver extends BroadcastReceiver {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent != null ? intent.getAction() : null;
            if (action == null) return;
            if (BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED.equals(action)
                    || BluetoothHeadset.ACTION_CONNECTION_STATE_CHANGED.equals(action)) {
                int state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1);
                int prev = intent.getIntExtra(BluetoothProfile.EXTRA_PREVIOUS_STATE, -1);
                if (isPrompterActive) {
                    PrompterLogger.logEvent(MainActivity.this, "蓝牙连接状态变化: " + action + " " + prev + "->" + state);
                    if (state == BluetoothProfile.STATE_CONNECTED && isActivityResumed) {
                        scheduleReclaimMediaControl("蓝牙设备重连", 500L);
                    }
                }
                return;
            }
            if (AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(action)) {
                if (isPrompterActive) {
                    PrompterLogger.logEvent(MainActivity.this, "蓝牙音频断开(BECOMING_NOISY)");
                }
                return;
            }
            if (AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED.equals(action)) {
                int scoState = intent.getIntExtra(AudioManager.EXTRA_SCO_AUDIO_STATE, -1);
                if (isPrompterActive) {
                    PrompterLogger.logEvent(MainActivity.this, "蓝牙SCO状态变化: state=" + scoState);
                    if (scoState == AudioManager.SCO_AUDIO_STATE_DISCONNECTED && isActivityResumed) {
                        if (voiceFollower == null || !voiceFollower.isBluetoothMicActive()) {
                            scheduleReclaimMediaControl("蓝牙SCO通话结束", 450L);
                        }
                    }
                }
                return;
            }
            if (!isPrompterActive || !isActivityResumed) return;
            if ("android.media.VOLUME_CHANGED_ACTION".equals(action)) {
                if (SystemClock.uptimeMillis() < ignoreVolumeBroadcastUntilMs) return;
                if (audioManager != null && audioManager.getMode() != AudioManager.MODE_NORMAL) return;

                int streamType = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1);
                if (streamType != -1 && streamType != AudioManager.STREAM_MUSIC) return;

                int volume = intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_VALUE", -1);
                if (volume == -1 || volume == midVolume) return;

                PrompterLogger.logEvent(MainActivity.this, "音量变化广播: mid=" + midVolume + " -> new=" + volume);
                if (volume > midVolume) {
                    adjustSpeed(SPEED_STEP, "耳机音量上滑 ➔ 加速");
                } else {
                    adjustSpeed(-SPEED_STEP, "耳机音量下滑 ➔ 减速");
                }

                if (audioManager != null) {
                    try {
                        ignoreVolumeBroadcastUntilMs = SystemClock.uptimeMillis() + 300L;
                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, midVolume, 0);
                    } catch (Exception ignored) {}
                }
            }
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int keyCode = event.getKeyCode();
        if (isPrompterActive) {
            int action = event.getAction();
            if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) {
                if (action == KeyEvent.ACTION_DOWN) {
                    adjustSpeed(SPEED_STEP, "音量加 ➔ 加速");
                }
                return true;
            } else if (keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                if (action == KeyEvent.ACTION_DOWN) {
                    adjustSpeed(-SPEED_STEP, "音量减 ➔ 减速");
                }
                return true;
            } else if (PrompterMediaButtonReceiver.isPlayPauseKey(keyCode)
                    || keyCode == KeyEvent.KEYCODE_SPACE
                    || PrompterMediaButtonReceiver.isSkipRewindKey(keyCode)) {
                long now = SystemClock.uptimeMillis();
                if (action == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                    PrompterLogger.logEvent(this, "dispatchKeyEvent按键(DOWN): " + KeyEvent.keyCodeToString(keyCode));
                    if (keyCode == KeyEvent.KEYCODE_SPACE) {
                        if (!isPlayPauseDebounced()) togglePrompterPlayPause("空格键");
                    } else if (PrompterMediaButtonReceiver.isSkipRewindKey(keyCode)) {
                        lastSkipDownMs = now;
                        String label = PrompterMediaButtonReceiver.describeSkipSource(keyCode);
                        handleEarbudSkipRewindCommand(label, "dispatchKey:" + KeyEvent.keyCodeToString(keyCode));
                        if (isPrompterActive && isActivityResumed) {
                            syncActiveMediaSessionState();
                        }
                    } else {
                        lastPlayPauseDownMs = now;
                        handleEarbudPlayPauseTap("dispatchKey:" + KeyEvent.keyCodeToString(keyCode));
                    }
                } else if (action == KeyEvent.ACTION_UP && keyCode != KeyEvent.KEYCODE_SPACE) {
                    PrompterLogger.logEvent(this, "dispatchKeyEvent按键(UP): " + KeyEvent.keyCodeToString(keyCode));
                    if (PrompterMediaButtonReceiver.isSkipRewindKey(keyCode)) {
                        if (lastSkipDownMs >= 0L && (now - lastSkipDownMs) <= 1500L) {
                            lastSkipDownMs = -1L;
                        } else {
                            lastSkipDownMs = -1L;
                            String label = PrompterMediaButtonReceiver.describeSkipSource(keyCode);
                            handleEarbudSkipRewindCommand(label, "dispatchKeyUP:" + KeyEvent.keyCodeToString(keyCode));
                            if (isPrompterActive && isActivityResumed) {
                                syncActiveMediaSessionState();
                            }
                        }
                    } else {
                        if (lastPlayPauseDownMs >= 0L && (now - lastPlayPauseDownMs) <= 1500L) {
                            lastPlayPauseDownMs = -1L;
                        } else {
                            lastPlayPauseDownMs = -1L;
                            handleEarbudPlayPauseTap("dispatchKeyUP:" + KeyEvent.keyCodeToString(keyCode));
                        }
                    }
                }
                return true;
            } else if (action == KeyEvent.ACTION_DOWN
                    && keyCode != KeyEvent.KEYCODE_BACK
                    && keyCode != KeyEvent.KEYCODE_HOME
                    && keyCode != KeyEvent.KEYCODE_APP_SWITCH) {
                PrompterLogger.logEvent(this, "dispatchKeyEvent其他按键: "
                        + KeyEvent.keyCodeToString(keyCode) + " code=" + keyCode + " src=" + event.getSource());
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private void setupEventListeners() {
        findViewById(R.id.btnOpenSettings).setOnClickListener(v -> showSettingsDialog());
        findViewById(R.id.btnNewDraft).setOnClickListener(v -> createNewDraft());
        findViewById(R.id.btnImportDraft).setOnClickListener(v ->
                importFileLauncher.launch(new String[]{
                        "text/plain",
                        "text/markdown",
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                        "*/*"
                })
        );
        if (btnClearSearch != null) {
            btnClearSearch.setOnClickListener(v -> {
                if (etSearchDrafts != null) etSearchDrafts.setText("");
            });
        }
        if (etSearchDrafts != null) {
            etSearchDrafts.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    searchQuery = s == null ? "" : s.toString();
                    if (btnClearSearch != null) {
                        btnClearSearch.setVisibility(searchQuery.isEmpty() ? View.GONE : View.VISIBLE);
                    }
                    renderDraftList();
                }
                @Override public void afterTextChanged(Editable s) {}
            });
        }
        if (btnShowShortcutHelp != null) {
            btnShowShortcutHelp.setOnClickListener(v -> new AlertDialog.Builder(this)
                    .setTitle("操作与快捷键说明")
                    .setMessage("🎧 蓝牙耳机：\n"
                            + "• 单击（播放/暂停）：立即开始 / 暂停滚动（或暂停 / 恢复 AI 跟读），零延迟\n"
                            + "• 双击 / 切歌（下一首 / 上一首）：直接向上回退半屏（不暂停滚动）\n"
                            + "• 滑动调节音量：滚动速度 ±10 px/s\n\n"
                            + "📱 屏幕手势：\n"
                            + "• 单击屏幕：开始 / 暂停（展开样式栏时先收起样式栏）\n"
                            + "• 双击屏幕：回滚半屏内容\n"
                            + "• 长按某句：AI 跟读从该句精准开始")
                    .setPositiveButton("知道了", null)
                    .show());
        }
        if (layoutEditorParamsHeader != null && layoutEditorParamsBody != null) {
            layoutEditorParamsHeader.setOnClickListener(v -> {
                boolean show = layoutEditorParamsBody.getVisibility() != View.VISIBLE;
                layoutEditorParamsBody.setVisibility(show ? View.VISIBLE : View.GONE);
                if (tvEditorParamsArrow != null) {
                    tvEditorParamsArrow.setText(show ? "▴ 收起" : "▾ 展开");
                }
            });
        }
        if (cbCountdown != null) {
            cbCountdown.setOnCheckedChangeListener((buttonView, isChecked) -> {
                isCountdownEnabled = isChecked;
                updateEditorParamsSummary();
                saveSettings();
            });
        }
        if (cbLandscapePref != null) {
            cbLandscapePref.setOnCheckedChangeListener((buttonView, isChecked) -> {
                isLandscape = isChecked;
                updateEditorParamsSummary();
                saveSettings();
            });
        }
        findViewById(R.id.btnBackToDrafts).setOnClickListener(v -> backToDraftList());

        TextWatcher draftWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!isUpdatingEditorFields) {
                    updateWordCount();
                    scheduleAutoSave();
                }
            }
            @Override public void afterTextChanged(Editable s) {}
        };
        etDraftTitle.addTextChangedListener(draftWatcher);
        etScript.addTextChangedListener(new TextWatcher() {
            private boolean isCleaningMd = false;
            private int lastInsertedCount = 0;

            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                lastInsertedCount = count;
                if (!isUpdatingEditorFields && !isCleaningMd) {
                    updateWordCount();
                    scheduleAutoSave();
                }
            }
            @Override public void afterTextChanged(Editable s) {
                if (!isCleaningMd && !isUpdatingEditorFields && lastInsertedCount > 5 && s != null) {
                    String raw = s.toString();
                    if (DraftFileHelper.hasMarkdownSyntax(raw)) {
                        String cleaned = DraftFileHelper.parseMarkdownToPrompter(raw);
                        if (!cleaned.equals(raw)) {
                            lastPreMdText = raw;
                            isCleaningMd = true;
                            int sel = Math.min(etScript.getSelectionStart(), cleaned.length());
                            s.replace(0, s.length(), cleaned);
                            if (sel >= 0 && sel <= cleaned.length()) {
                                etScript.setSelection(Math.min(sel, s.length()));
                            }
                            isCleaningMd = false;
                            updateWordCount();
                            scheduleAutoSave();
                            if (btnUndoMdClean != null) {
                                btnUndoMdClean.setVisibility(View.VISIBLE);
                                hudHandler.removeCallbacks(hideUndoMdCleanRunnable);
                                hudHandler.postDelayed(hideUndoMdCleanRunnable, 6000L);
                            }
                            Toast.makeText(MainActivity.this, "已优化 Markdown 格式（点「撤销转换」可还原）", Toast.LENGTH_SHORT).show();
                        }
                    }
                }
                lastInsertedCount = 0;
            }
        });

        if (btnUndoMdClean != null) {
            btnUndoMdClean.setOnClickListener(v -> {
                if (lastPreMdText != null) {
                    isUpdatingEditorFields = true;
                    etScript.setText(lastPreMdText);
                    etScript.setSelection(Math.min(lastPreMdText.length(), etScript.getText().length()));
                    isUpdatingEditorFields = false;
                    lastPreMdText = null;
                    btnUndoMdClean.setVisibility(View.GONE);
                    hudHandler.removeCallbacks(hideUndoMdCleanRunnable);
                    updateWordCount();
                    scheduleAutoSave();
                    Toast.makeText(this, "已撤销 Markdown 转换", Toast.LENGTH_SHORT).show();
                }
            });
        }

        if (btnInsertHighlight != null) {
            btnInsertHighlight.setOnClickListener(v -> insertEmphasisMarkup());
        }
        if (btnInsertChapter != null) {
            btnInsertChapter.setOnClickListener(v -> insertChapterMarkup());
        }

        findViewById(R.id.btnLoadSample).setOnClickListener(v -> {
            String cur = etScript.getText().toString();
            if (cur.trim().isEmpty()) {
                etScript.setText(DEFAULT_SAMPLE);
                Toast.makeText(this, "已载入示例台词", Toast.LENGTH_SHORT).show();
            } else {
                new AlertDialog.Builder(this)
                        .setTitle("载入示例台词")
                        .setMessage("当前已有内容，载入示例将会替换现有台词，是否继续？")
                        .setPositiveButton("替换并载入", (d, w) -> {
                            etScript.setText(DEFAULT_SAMPLE);
                            Toast.makeText(this, "已载入示例台词", Toast.LENGTH_SHORT).show();
                        })
                        .setNegativeButton("取消", null)
                        .show();
            }
        });

        findViewById(R.id.btnClearScript).setOnClickListener(v -> {
            String cur = etScript.getText().toString();
            if (cur.trim().isEmpty()) {
                etScript.setText("");
                return;
            }
            new AlertDialog.Builder(this)
                    .setTitle("清空文稿内容")
                    .setMessage("确定要清空当前文稿中的所有台词吗？")
                    .setPositiveButton("清空", (d, w) -> {
                        etScript.setText("");
                        Toast.makeText(this, "已清空文稿", Toast.LENGTH_SHORT).show();
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });

        seekSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                currentSpeed = Math.max(10, progress);
                tvSpeedValue.setText(currentSpeed + " px/s");
                tvPrompterSpeedIndicator.setText(String.valueOf(currentSpeed));
                updateEditorParamsSummary();
                saveSettings();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        seekFontSize.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                currentFontSize = Math.max(24, progress);
                tvFontSizeValue.setText(currentFontSize + " sp");
                if (tvPrompterFontSizeVal != null) {
                    tvPrompterFontSizeVal.setText(currentFontSize + " sp");
                }
                updateEditorParamsSummary();
                saveSettings();
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) {}
        });

        cbMirror.setOnCheckedChangeListener((btn, isChecked) -> {
            isMirror = isChecked;
            updateEditorParamsSummary();
            saveSettings();
        });

        cbFocusLine.setOnCheckedChangeListener((btn, isChecked) -> {
            showFocusLine = isChecked;
            updateEditorParamsSummary();
            saveSettings();
        });

        cbVoiceFollow.setOnCheckedChangeListener((btn, isChecked) -> {
            isVoiceFollow = isChecked;
            updateEditorParamsSummary();
            saveSettings();
        });

        cbBtMic.setOnCheckedChangeListener((btn, isChecked) -> {
            useBluetoothMic = isChecked;
            updateEditorParamsSummary();
            saveSettings();
        });

        if (editorVerticalScrubber != null) {
            editorVerticalScrubber.setOnScrubListener(new EditorVerticalScrubberView.OnScrubListener() {
                @Override
                public void onScrub(float progress01, boolean fromUser) {
                    if (fromUser && etScript != null && etScript.getLayout() != null) {
                        int contentH = etScript.getLayout().getHeight();
                        int visibleH = etScript.getHeight() - etScript.getTotalPaddingTop() - etScript.getTotalPaddingBottom();
                        int maxScroll = Math.max(0, contentH - visibleH);
                        etScript.scrollTo(0, Math.round(progress01 * maxScroll));
                    }
                }
                @Override
                public void onScrubStateChanged(boolean dragging) {
                    isDraggingEditorSeek = dragging;
                }
            });
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && etScript != null) {
            etScript.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                if (isDraggingEditorSeek || etScript.getLayout() == null) return;
                int contentH = etScript.getLayout().getHeight();
                int visibleH = etScript.getHeight() - etScript.getTotalPaddingTop() - etScript.getTotalPaddingBottom();
                int maxScroll = Math.max(0, contentH - visibleH);
                float ratio = maxScroll > 0 ? Math.max(0f, Math.min(1f, scrollY / (float) maxScroll)) : 0f;
                if (editorVerticalScrubber != null) editorVerticalScrubber.setProgress(ratio);
            });
        }

        findViewById(R.id.btnLaunchPrompter).setOnClickListener(v -> openPrompter());
        findViewById(R.id.btnLaunchFloating).setOnClickListener(v -> launchFloatingPrompter());
        findViewById(R.id.btnPrompterExit).setOnClickListener(v -> exitPrompter());
        findViewById(R.id.btnPrompterRestart).setOnClickListener(v -> restartPrompter());
        if (btnPrompterBackHalf != null) {
            btnPrompterBackHalf.setOnClickListener(v -> {
                if (isPrompterActive && !isCountdownVisible()) {
                    scrollBackHalfScreen("工具栏");
                    wakeFloatingBar();
                }
            });
        }
        btnPrompterPlayPause.setOnClickListener(v -> {
            lastScreenSingleTapToggleMs = -1L;
            togglePrompterPlayPause("屏幕按钮");
        });
        findViewById(R.id.btnPrompterSpeedMinus).setOnClickListener(v -> adjustSpeed(-SPEED_STEP, "手动减速"));
        findViewById(R.id.btnPrompterSpeedPlus).setOnClickListener(v -> adjustSpeed(SPEED_STEP, "手动加速"));
        btnPrompterMirror.setOnClickListener(v -> {
            isMirror = !isMirror;
            cbMirror.setChecked(isMirror);
            applyMirror();
            applyAlignment();
            syncToolbarHighlights();
            saveSettings();
            showHud("🪞 提词器镜像: " + (isMirror ? "开" : "关"));
            wakeFloatingBar();
        });

        btnPrompterAlign.setOnClickListener(v -> {
            isAlignLeft = !isAlignLeft;
            applyAlignment();
            saveSettings();
            showHud(isAlignLeft ? "📐 已切换为左对齐" : "📐 已切换为居中对齐");
            wakeFloatingBar();
        });

        btnPrompterAi.setOnClickListener(v -> {
            lastScreenSingleTapToggleMs = -1L;
            cancelCountdown();
            isVoiceFollow = !isVoiceFollow;
            isAiPaused = false;
            cbVoiceFollow.setChecked(isVoiceFollow);
            saveSettings();
            if (isVoiceFollow) {
                // 开启AI跟读时自动暂停匀速滚动
                if (isPlaying) {
                    pausePrompter("切换AI跟读");
                }
                if (layoutAiStatusPill != null) layoutAiStatusPill.setVisibility(View.VISIBLE);
                syncHighlightedIndexToTopVisibleLine();
                updateAiMicIndicator(VoiceFollower.State.LOADING_MODEL, "正在启动 AI 跟读...");
                ensureMicPermissionAndInitVoice();
                syncToolbarHighlights();
                showHud("🎤 AI跟读: 开");
            } else {
                if (voiceFollower != null) voiceFollower.stopListening();
                if (layoutAiStatusPill != null) layoutAiStatusPill.setVisibility(View.GONE);
                syncToolbarHighlights();
                showHud("🎤 AI跟读: 关 (轻点播放匀速滚动)");
            }
            wakeFloatingBar();
        });

        btnPrompterMic.setOnClickListener(v -> {
            useBluetoothMic = !useBluetoothMic;
            cbBtMic.setChecked(useBluetoothMic);
            saveSettings();
            syncToolbarHighlights();
            if (useBluetoothMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                    && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                    != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.BLUETOOTH_CONNECT}, REQ_BT_CONNECT);
                showHud("🎧 请授予蓝牙权限以启用耳机收音");
                wakeFloatingBar();
                return;
            }
            if (voiceFollower != null) {
                voiceFollower.setMicSource(useBluetoothMic ? VoiceFollower.MicSource.BLUETOOTH_MIC : VoiceFollower.MicSource.PHONE_MIC);
            }
            showHud(useBluetoothMic ? "🎧 已切换为蓝牙耳机收音" : "📱 已切换为手机麦克风收音");
            wakeFloatingBar();
        });

        btnPrompterLineSpacing.setOnClickListener(v -> {
            boolean show = layoutLineSpacingPanel.getVisibility() != View.VISIBLE;
            layoutLineSpacingPanel.setVisibility(show ? View.VISIBLE : View.GONE);
            syncToolbarHighlights();
            wakeFloatingBar();
        });

        if (seekPrompterProgress != null) {
            seekPrompterProgress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    if (!fromUser || !isPrompterActive) return;
                    float p = progress / 1000f;
                    prompterCanvasView.seekToProgress(p, false);
                    String ch = prompterCanvasView.getChapterTitleAtProgress(p);
                    int pct = Math.round(p * 100f);
                    if (tvChapterBubble != null) {
                        tvChapterBubble.setText(ch.isEmpty() ? ("进度 " + pct + "%") : ("📑 " + ch + " (" + pct + "%)"));
                        tvChapterBubble.setVisibility(View.VISIBLE);
                    }
                    wakeFloatingBar();
                }
                @Override
                public void onStartTrackingTouch(SeekBar seekBar) {
                    isUserSeekingProgress = true;
                    if (isVoiceFollow && layoutAiStatusPill != null && layoutAiStatusPill.getVisibility() == View.VISIBLE) {
                        layoutAiStatusPill.setVisibility(View.INVISIBLE);
                    }
                }
                @Override
                public void onStopTrackingTouch(SeekBar seekBar) {
                    isUserSeekingProgress = false;
                    float p = seekBar.getProgress() / 1000f;
                    prompterCanvasView.seekToProgress(p, true);
                    if (tvChapterBubble != null) tvChapterBubble.setVisibility(View.GONE);
                    if (isVoiceFollow && layoutAiStatusPill != null) {
                        layoutAiStatusPill.setVisibility(View.VISIBLE);
                    }
                    if (isVoiceFollow) {
                        syncHighlightedIndexToTopVisibleLine();
                    }
                }
            });
        }

        seekLineSpacing.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                currentLineSpacing = 1.00f + (progress * 0.01f);
                tvLineSpacingVal.setText(String.format(Locale.US, "%.2fx", currentLineSpacing));
                if (fromUser && isPrompterActive) {
                    prompterCanvasView.setStyleParams(currentFontSize, currentLineSpacing, isAlignLeft, isMirror);
                    wakeFloatingBar();
                }
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) {}
            @Override public void onStopTrackingTouch(SeekBar seekBar) { saveSettings(); }
        });

        if (seekHorizMargin != null) {
            seekHorizMargin.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override
                public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                    currentHorizMarginPct = Math.max(0, Math.min(30, progress));
                    if (tvHorizMarginVal != null) {
                        tvHorizMarginVal.setText(currentHorizMarginPct + "%");
                    }
                    if (fromUser && isPrompterActive) {
                        prompterCanvasView.setHorizontalMarginPct(currentHorizMarginPct);
                        wakeFloatingBar();
                    }
                }
                @Override public void onStartTrackingTouch(SeekBar seekBar) {}
                @Override public void onStopTrackingTouch(SeekBar seekBar) { saveSettings(); }
            });
        }

        btnPrompterOrientation.setOnClickListener(v -> {
            isLandscape = !isLandscape;
            if (cbLandscapePref != null) cbLandscapePref.setChecked(isLandscape);
            if (isLandscape) {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
                showHud("📱 已切换为横屏");
            } else {
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
                showHud("📱 已切换为竖屏");
            }
            updateEditorParamsSummary();
            saveSettings();
            syncToolbarHighlights();
            updateFloatingBarSpacing();
            wakeFloatingBar();
        });

        findViewById(R.id.btnPrompterFontMinus).setOnClickListener(v -> {
            adjustFontSize(-4);
            wakeFloatingBar();
        });
        findViewById(R.id.btnPrompterFontPlus).setOnClickListener(v -> {
            adjustFontSize(4);
            wakeFloatingBar();
        });
    }

    private int countSpokenChars(String text) {
        if (text == null || text.isEmpty()) return 0;
        int n = 0;
        for (int i = 0; i < text.length(); i++) {
            if (Character.isLetterOrDigit(text.charAt(i))) {
                n++;
            }
        }
        return n;
    }

    private void insertEmphasisMarkup() {
        if (etScript == null) return;
        Editable ed = etScript.getText();
        int start = Math.max(0, Math.min(etScript.getSelectionStart(), etScript.getSelectionEnd()));
        int end = Math.max(0, Math.max(etScript.getSelectionStart(), etScript.getSelectionEnd()));
        if (start == end) {
            ed.insert(start, "**重点词**");
            etScript.setSelection(start + 2, start + 5);
        } else {
            ed.insert(end, "**");
            ed.insert(start, "**");
            etScript.setSelection(start + 2, end + 2);
        }
    }

    private void insertChapterMarkup() {
        if (etScript == null) return;
        Editable ed = etScript.getText();
        int cursor = Math.max(0, etScript.getSelectionStart());
        String s = ed.toString();
        int lineStart = s.lastIndexOf('\n', Math.max(0, cursor - 1));
        lineStart = (lineStart < 0) ? 0 : lineStart + 1;
        if (s.startsWith("# ", lineStart)) {
            ed.delete(lineStart, lineStart + 2);
        } else {
            ed.insert(lineStart, "# ");
            etScript.setSelection(Math.min(ed.length(), cursor + 2));
        }
    }

    private void updateEditorParamsSummary() {
        if (tvEditorParamsSummary == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append("⚙ 参数 · ").append(currentSpeed).append(" px/s · ")
                .append(currentFontSize).append("sp · ")
                .append(isLandscape ? "横屏" : "竖屏");
        if (isVoiceFollow) sb.append(" · AI跟读");
        if (isCountdownEnabled) sb.append(" · 倒计时");
        if (isMirror) sb.append(" · 镜像");
        tvEditorParamsSummary.setText(sb.toString());
    }

    private void updateWordCount() {
        int count = countSpokenChars(etScript.getText().toString());
        int estimatedSec = Math.round((count / 240.0f) * 60);
        tvWordCount.setText(count + " 字 · 约 " + estimatedSec + " 秒");
    }

    private void launchFloatingPrompter() {
        saveCurrentDraftFromEditor();
        saveSettings();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "请先开启“显示在其他应用上层”权限", Toast.LENGTH_LONG).show();
            Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(intent);
            return;
        }
        Intent svc = new Intent(this, FloatingPrompterService.class);
        svc.putExtra(FloatingPrompterService.EXTRA_SCRIPT, etScript.getText().toString());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
        moveTaskToBack(true);
    }

    private void openPrompter() {
        openPrompterInternal(true);
    }

    private void openPrompterInternal(boolean allowAutoStart) {
        saveCurrentDraftFromEditor();
        cancelCountdown();
        cancelPendingReclaim();
        lastScreenSingleTapToggleMs = -1L;
        isPrompterActive = true;
        needReclaimOnFocus = false;
        musicActiveFallbackScheduled = false;
        scoWaitRetryCount = 0;
        loggedFirstMediaKeyDiag = false;
        wasVoiceFollowBeforePause = false;
        lastSeekBarPermille = -1;
        lastSeekBarUpdateMs = 0L;
        lastProgressPct = -1;
        saveSettings();

        setRequestedOrientation(isLandscape
                ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
        updateFloatingBarSpacing();

        layoutEditor.setVisibility(View.GONE);
        layoutPrompter.setVisibility(View.VISIBLE);
        if (btnPrompterExit != null) {
            btnPrompterExit.setVisibility(View.VISIBLE);
            btnPrompterExit.setAlpha(0.80f);
        }

        // 自动将屏幕亮度调至最高 (100%)
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        savedOriginalBrightness = lp.screenBrightness;
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL;
        getWindow().setAttributes(lp);

        applyPrompterFullscreenWindow(true);

        currentPrompterScript = etScript.getText().toString();
        scriptMatcher.setScript(currentPrompterScript);
        highlightedIndex = 0;
        isAiPaused = false;
        ignoreAiMatchUntilMs = 0L;
        lastRestartConfirmMs = -3000L;
        cachedAiStateText = "AI 聆听中";
        prompterCanvasView.setStyleParams(currentFontSize, currentLineSpacing, isAlignLeft, isMirror);
        prompterCanvasView.setHorizontalMarginPct(currentHorizMarginPct);
        if (tvPrompterFontSizeVal != null) tvPrompterFontSizeVal.setText(currentFontSize + " sp");
        if (tvHorizMarginVal != null) tvHorizMarginVal.setText(currentHorizMarginPct + "%");
        if (seekHorizMargin != null) seekHorizMargin.setProgress(currentHorizMarginPct);
        String verName = "1.89.0";
        try { verName = getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception ignored) {}
        PrompterLogger.startNewSession(this, verName, currentPrompterScript.length(),
                currentSpeed, currentFontSize, currentLineSpacing, isMirror, isVoiceFollow, useBluetoothMic);

        captureAndLockMidVolume();
        reclaimMediaButtonControl("会话开始");
        logBluetoothDiagnostics("会话开始");

        prompterCanvasView.setScript(currentPrompterScript);
        startPerformanceMonitoring();

        applyMirror();
        applyAlignment();
        if (layoutAiStatusPill != null) {
            layoutAiStatusPill.setVisibility(isVoiceFollow ? View.VISIBLE : View.GONE);
        }
        viewFocusLine.setVisibility(showFocusLine ? View.VISIBLE : View.GONE);
        if (!allowAutoStart) {
            isPlaying = false;
            if (isVoiceFollow) {
                isAiPaused = true;
                updateAiMicIndicator(VoiceFollower.State.PAUSED, "AI 已暂停 · 轻点恢复");
            }
            syncToolbarHighlights();
        } else if (isVoiceFollow) {
            isPlaying = false;
            isAiPaused = false;
            syncToolbarHighlights();
            updateAiMicIndicator(VoiceFollower.State.LOADING_MODEL, "正在启动 AI 跟读...");
            ensureMicPermissionAndInitVoice();
            showHud("🎤 正在启动 AI 严格跟读...");
        } else if (isCountdownEnabled && tvCountdownOverlay != null) {
            runCountdownAndStart();
        } else {
            startPrompter("开启提词");
        }
        wakeFloatingBar();
    }

    private int countdownRemain = 0;
    private final Runnable countdownTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isPrompterActive || tvCountdownOverlay == null) return;
            if (countdownRemain <= 0) {
                tvCountdownOverlay.setVisibility(View.GONE);
                startPrompter("倒计时完成");
            } else {
                String numStr = String.valueOf(countdownRemain);
                SpannableString ss = new SpannableString(numStr + "\n轻点屏幕或按耳机立即开始");
                ss.setSpan(new RelativeSizeSpan(0.16f),
                        numStr.length(), ss.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ss.setSpan(new ForegroundColorSpan(Color.parseColor("#99E2E8F0")),
                        numStr.length(), ss.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                tvCountdownOverlay.setText(ss);
                countdownRemain--;
                hudHandler.postDelayed(this, 1000);
            }
        }
    };

    private boolean isCountdownVisible() {
        return tvCountdownOverlay != null && tvCountdownOverlay.getVisibility() == View.VISIBLE;
    }

    private void cancelCountdown() {
        hudHandler.removeCallbacks(countdownTickRunnable);
        countdownRemain = 0;
        if (tvCountdownOverlay != null) {
            tvCountdownOverlay.setVisibility(View.GONE);
        }
    }

    private void runCountdownAndStart() {
        isPlaying = false;
        syncToolbarHighlights();
        countdownRemain = 3;
        tvCountdownOverlay.setVisibility(View.VISIBLE);
        tvCountdownOverlay.setOnClickListener(v -> {
            if (isPrompterActive) {
                startPrompter("点击跳过倒计时");
            }
        });
        hudHandler.removeCallbacks(countdownTickRunnable);
        countdownTickRunnable.run();
    }

    private void exitPrompter() {
        cancelCountdown();
        hudHandler.removeCallbacks(revertAiPreviewRunnable);
        hudHandler.removeCallbacks(hideFloatingBarRunnable);
        hudHandler.removeCallbacks(postKeepAliveDiagRunnable);
        lastScreenSingleTapToggleMs = -1L;
        cancelPendingReclaim();
        stopPerformanceMonitoring();
        pausePrompter("退出提词");
        silentKeepAlive.stop();
        if (voiceFollower != null) voiceFollower.release();
        wasVoiceFollowBeforePause = false;
        isAiPaused = false;
        isPrompterActive = false;
        needReclaimOnFocus = false;
        clearPrompterSessionState();
        if (mediaSession != null) {
            PrompterMediaButtonReceiver.unregisterActiveSession(mediaSession);
            PrompterMediaButtonReceiver.cancelMediaControlNotification(this);
            MediaControllerCompat.setMediaController(this, null);
            updatePlaybackState(PlaybackStateCompat.STATE_NONE);
            mediaSession.setActive(false);
        }
        abandonAudioFocusInternal();
        restoreOriginalVolume();
        PrompterLogger.endSession(this, "用户退出提词");

        setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);

        if (layoutAiStatusPill != null) layoutAiStatusPill.setVisibility(View.GONE);
        if (layoutLineSpacingPanel != null) layoutLineSpacingPanel.setVisibility(View.GONE);
        if (tvChapterBubble != null) tvChapterBubble.setVisibility(View.GONE);
        if (tvPrompterHud != null) tvPrompterHud.setVisibility(View.GONE);
        layoutPrompter.setVisibility(View.GONE);
        layoutEditor.setVisibility(View.VISIBLE);
        syncEditorCheckboxesFromState();

        // 恢复进入提词前的屏幕亮度设置
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.screenBrightness = savedOriginalBrightness;
        getWindow().setAttributes(lp);

        applyPrompterFullscreenWindow(false);
    }

    private void applyMirror() {
        prompterCanvasView.setStyleParams(currentFontSize, currentLineSpacing, isAlignLeft, isMirror);
        btnPrompterMirror.setColorFilter(isMirror ? Color.parseColor("#38BDF8") : Color.parseColor("#CBD5E1"));
    }

    /**
     * 统一同步底部工具栏所有开关图标的常亮状态
     */
    private void syncToolbarHighlights() {
        int activeColor = Color.parseColor("#38BDF8");
        int normalColor = Color.parseColor("#CBD5E1");
        boolean activeModeRunning = isVoiceFollow ? !isAiPaused : isPlaying;
        if (btnPrompterPlayPause != null) {
            btnPrompterPlayPause.setImageResource(
                    activeModeRunning ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play);
            btnPrompterPlayPause.setColorFilter(activeModeRunning ? activeColor : normalColor);
        }
        if (btnPrompterMirror != null) {
            btnPrompterMirror.setColorFilter(isMirror ? activeColor : normalColor);
        }
        if (btnPrompterAlign != null) {
            btnPrompterAlign.setColorFilter(isAlignLeft ? activeColor : normalColor);
        }
        if (btnPrompterAi != null) {
            btnPrompterAi.setTextColor(isVoiceFollow ? activeColor : normalColor);
        }
        if (btnPrompterMic != null) {
            btnPrompterMic.setImageResource(useBluetoothMic ? R.drawable.ic_mic_bluetooth : R.drawable.ic_mic_phone);
            btnPrompterMic.setColorFilter(useBluetoothMic ? activeColor : normalColor);
        }
        if (btnPrompterLineSpacing != null) {
            boolean panelOpen = layoutLineSpacingPanel != null && layoutLineSpacingPanel.getVisibility() == View.VISIBLE;
            btnPrompterLineSpacing.setTextColor(panelOpen ? activeColor : normalColor);
        }
        if (btnPrompterOrientation != null) {
            btnPrompterOrientation.setColorFilter(isLandscape ? activeColor : normalColor);
        }
    }

    private void applyAlignment() {
        if (isAlignLeft) {
            btnPrompterAlign.setImageResource(R.drawable.ic_align_left);
            btnPrompterAlign.setColorFilter(Color.parseColor("#818CF8"));
        } else {
            btnPrompterAlign.setImageResource(R.drawable.ic_align_center);
            btnPrompterAlign.setColorFilter(Color.parseColor("#CBD5E1"));
        }
        prompterCanvasView.setStyleParams(currentFontSize, currentLineSpacing, isAlignLeft, isMirror);
    }

    private void startPrompter(String source) {
        cancelCountdown();
        if (isPlaying) return;
        // 与 AI 跟读严格互斥：开启匀速滚动时自动关闭 AI 跟读
        if (isVoiceFollow) {
            isVoiceFollow = false;
            isAiPaused = false;
            wasVoiceFollowBeforePause = false;
            cbVoiceFollow.setChecked(false);
            if (layoutAiStatusPill != null) layoutAiStatusPill.setVisibility(View.GONE);
            if (voiceFollower != null) voiceFollower.stopListening();
            saveSettings();
        }
        boolean restartedFromBottom = false;
        if (prompterCanvasView != null && prompterCanvasView.isAtBottom()) {
            prompterCanvasView.resetToTop();
            highlightedIndex = 0;
            scriptMatcher.resetToRawOffset(0);
            restartedFromBottom = true;
        }
        isPlaying = true;
        if (mediaSession == null || !mediaSession.isActive() || needReclaimOnFocus) {
            reclaimMediaButtonControl("开始滚动(" + source + ")");
        } else {
            syncActiveMediaSessionState();
        }
        lastFrameTime = 0L;
        Choreographer.getInstance().removeFrameCallback(frameCallback);
        if (voiceFollower != null) voiceFollower.stopListening();
        Choreographer.getInstance().postFrameCallback(frameCallback);
        syncToolbarHighlights();
        wakeFloatingBar();
        PrompterLogger.logEvent(this, (restartedFromBottom ? "已回顶并开始滚动 (" : "开始滚动 (") + source + ")");
        showHud(restartedFromBottom ? "⏮ 已回顶并开始滚动 (" + source + ")" : "▶ 开始滚动 (" + source + ")");
    }

    private void pausePrompter(String source) {
        if (!isPlaying) return;
        isPlaying = false;
        if (mediaSession != null && isPrompterActive && isActivityResumed) {
            // 前台暂停时仍保持 STATE_PLAYING 以避免后台音乐/抖音抢走耳机按键路由
            syncActiveMediaSessionState();
        }
        Choreographer.getInstance().removeFrameCallback(frameCallback);
        syncToolbarHighlights();
        wakeFloatingBar();
        PrompterLogger.logEvent(this, "暂停滚动 (" + source + ")");
        showHud("⏸ 暂停滚动 (" + source + ")");
    }

    private void toggleAiPauseResume(String source) {
        if (!isPrompterActive || !isVoiceFollow) return;
        if (!isAiPaused) {
            isAiPaused = true;
            if (voiceFollower != null) voiceFollower.stopListening();
            hudHandler.removeCallbacks(revertAiPreviewRunnable);
            updateAiMicIndicator(VoiceFollower.State.PAUSED, "AI 已暂停 · 轻点恢复");
            syncToolbarHighlights();
            wakeFloatingBar();
            syncActiveMediaSessionState();
            PrompterLogger.logEvent(this, "暂停 AI 跟读 (" + source + ")");
            showHud("⏸ 暂停 AI 跟读 (" + source + ")");
        } else {
            isAiPaused = false;
            syncHighlightedIndexToTopVisibleLine();
            updateAiMicIndicator(VoiceFollower.State.LOADING_MODEL, "正在恢复聆听...");
            ensureMicPermissionAndInitVoice();
            syncToolbarHighlights();
            wakeFloatingBar();
            syncActiveMediaSessionState();
            PrompterLogger.logEvent(this, "继续 AI 跟读 (" + source + ")");
            showHud("🎙 继续 AI 跟读 (" + source + ")");
        }
    }

    private void togglePrompterPlayPause(String source) {
        if (isCountdownVisible()) {
            startPrompter(source);
            return;
        }
        if (isVoiceFollow) {
            toggleAiPauseResume(source);
            return;
        }
        if (isPlaying) {
            pausePrompter(source);
        } else {
            startPrompter(source);
        }
    }

    private void restartPrompter() {
        long now = SystemClock.uptimeMillis();
        if (prompterCanvasView != null && prompterCanvasView.getScrollYPos() > 100f
                && (now - lastRestartConfirmMs) > 2200L) {
            lastRestartConfirmMs = now;
            showHud("⚠️ 再次点击「重开」确认回到开头");
            return;
        }
        lastRestartConfirmMs = -3000L;
        if (layoutLineSpacingPanel != null && layoutLineSpacingPanel.getVisibility() == View.VISIBLE) {
            layoutLineSpacingPanel.setVisibility(View.GONE);
        }
        highlightedIndex = 0;
        scriptMatcher.resetToRawOffset(0);
        if (voiceFollower != null) voiceFollower.resetStream();
        prompterCanvasView.resetToTop();
        if (isVoiceFollow && isAiPaused) {
            isAiPaused = false;
            ensureMicPermissionAndInitVoice();
        }
        syncToolbarHighlights();
        showHud("⏮ 回到文稿开头");
    }

    private void ensureMicPermissionAndInitVoice() {
        List<String> missing = new ArrayList<>();
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.RECORD_AUDIO);
        }
        if (useBluetoothMic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (!missing.isEmpty()) {
            ActivityCompat.requestPermissions(this, missing.toArray(new String[0]), REQ_RECORD_AUDIO);
            return;
        }
        initAndStartVoiceFollower();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD_AUDIO) {
            boolean audioGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO)
                    == PackageManager.PERMISSION_GRANTED;
            if (audioGranted) {
                initAndStartVoiceFollower();
            } else {
                isVoiceFollow = false;
                isAiPaused = false;
                cbVoiceFollow.setChecked(false);
                if (layoutAiStatusPill != null) layoutAiStatusPill.setVisibility(View.GONE);
                syncToolbarHighlights();
                saveSettings();
                Toast.makeText(this, "需要麦克风权限才能使用 AI 跟读", Toast.LENGTH_SHORT).show();
            }
        } else if (requestCode == REQ_BT_CONNECT) {
            boolean btGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.S
                    || ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT)
                    == PackageManager.PERMISSION_GRANTED;
            if (btGranted && voiceFollower != null && isVoiceFollow && useBluetoothMic) {
                voiceFollower.stopListening();
                voiceFollower.setMicSource(VoiceFollower.MicSource.BLUETOOTH_MIC);
                voiceFollower.initAndStart();
                showHud("🎧 已切换为蓝牙耳机收音");
            } else if (!btGranted && useBluetoothMic) {
                Toast.makeText(this, "未授予蓝牙权限，将使用手机麦克风", Toast.LENGTH_SHORT).show();
            }
        }
    }

    private void setAiStatusDotColor(int color) {
        if (viewAiMicDot != null && viewAiMicDot.getBackground() instanceof GradientDrawable) {
            GradientDrawable gd = (GradientDrawable) viewAiMicDot.getBackground().mutate();
            gd.setColor(color);
        }
    }

    private void updateAiMicIndicator(VoiceFollower.State state, String detail) {
        if (!isPrompterActive || !isVoiceFollow || layoutAiStatusPill == null) return;
        layoutAiStatusPill.setVisibility(View.VISIBLE);
        if (detail != null && !detail.isEmpty()) {
            cachedAiStateText = detail;
            if (tvAiStatusText != null) tvAiStatusText.setText(detail);
        }
        switch (state) {
            case LOADING_MODEL:
                setAiStatusDotColor(Color.parseColor("#FACC15"));
                break;
            case LISTENING:
                setAiStatusDotColor(Color.parseColor("#38BDF8"));
                break;
            case PAUSED:
                setAiStatusDotColor(Color.parseColor("#94A3B8"));
                if (viewAiMicDot != null) {
                    viewAiMicDot.setScaleX(1f);
                    viewAiMicDot.setScaleY(1f);
                }
                break;
            case ERROR:
                setAiStatusDotColor(Color.parseColor("#F43F5E"));
                break;
            default:
                setAiStatusDotColor(Color.parseColor("#64748B"));
                break;
        }
    }

    private void initAndStartVoiceFollower() {
        if (voiceFollower == null) {
            voiceFollower = new VoiceFollower(this, new VoiceFollower.Listener() {
                @Override
                public void onModelReady() {
                    if (isPrompterActive && isVoiceFollow && !isAiPaused) {
                        updateAiMicIndicator(VoiceFollower.State.LISTENING, cachedAiStateText);
                        showHud("🎤 语音模型就绪，请开始朗读");
                    }
                }

                @Override
                public void onStateChanged(@NonNull VoiceFollower.State state, @NonNull String detail) {
                    if (!isPrompterActive || !isVoiceFollow) return;
                    if (state == VoiceFollower.State.PAUSED) {
                        // 由界面控制态负责显示更明确的“轻点恢复”或“已读完文稿”，避免被底层异步 PAUSED 覆盖或闪烁
                        return;
                    }
                    if (!isAiPaused) {
                        updateAiMicIndicator(state, detail);
                    }
                }

                @Override
                public void onAudioLevel(float level01, boolean isSpeech) {
                    if (!isPrompterActive || !isVoiceFollow || isAiPaused || viewAiMicDot == null) return;
                    float s = 0.85f + Math.max(0f, Math.min(1f, level01)) * 0.55f;
                    viewAiMicDot.setScaleX(s);
                    viewAiMicDot.setScaleY(s);
                    setAiStatusDotColor(isSpeech ? Color.parseColor("#34D399") : Color.parseColor("#38BDF8"));
                }

                @Override
                public void onNewSpokenText(@NonNull String deltaText, @NonNull String recentPreview) {
                    if (!isPrompterActive || !isVoiceFollow || isAiPaused) return;
                    if (tvAiStatusText != null && !recentPreview.isEmpty()) {
                        tvAiStatusText.setText("🎙 " + recentPreview);
                        hudHandler.removeCallbacks(revertAiPreviewRunnable);
                        hudHandler.postDelayed(revertAiPreviewRunnable, 2200L);
                    }
                    if (SystemClock.uptimeMillis() < ignoreAiMatchUntilMs) return;
                    if (prompterCanvasView == null || currentPrompterScript.isEmpty()) return;

                    int[] visibleRange = prompterCanvasView.getVisibleCharRange();
                    SpeechScriptMatcher.MatchResult res = scriptMatcher.onSpokenDelta(
                            deltaText, visibleRange[0], visibleRange[1]);
                    if (res.getAdvanced()) {
                        highlightedIndex = res.getRawOffset();
                        renderKtvText();
                        scrollToHighlightedLine();
                        if (res.getReachedEnd()) {
                            isAiPaused = true;
                            if (voiceFollower != null) voiceFollower.stopListening();
                            updateAiMicIndicator(VoiceFollower.State.PAUSED, "✅ 已读完文稿");
                            syncToolbarHighlights();
                            showHud("✅ 台词已读完");
                        }
                    }
                }

                @Override
                public void onError(@NonNull String msg) {
                    if (!isPrompterActive || !isVoiceFollow) return;
                    updateAiMicIndicator(VoiceFollower.State.ERROR, msg);
                    showHud("⚠️ " + msg);
                }

                @Override
                public void onBluetoothMicRoutingChanged(boolean active) {
                    silentKeepAlive.setSuppressedForVoiceComm(active);
                }
            });
        }
        voiceFollower.setMicSource(useBluetoothMic ? VoiceFollower.MicSource.BLUETOOTH_MIC : VoiceFollower.MicSource.PHONE_MIC);
        voiceFollower.initAndStart();
    }

    private int skipPunctuation(int idx) {
        while (idx < currentPrompterScript.length() && isIgnorableChar(currentPrompterScript.charAt(idx))) {
            idx++;
        }
        return idx;
    }

    private boolean isIgnorableChar(char c) {
        return !Character.isLetterOrDigit(c);
    }

    private void renderKtvText() {
        prompterCanvasView.setHighlightedIndex(highlightedIndex, true);
    }

    private int findSentenceStart(int offset) {
        if (currentPrompterScript == null || currentPrompterScript.isEmpty()) return 0;
        int clamped = Math.min(Math.max(0, offset), currentPrompterScript.length() - 1);
        int i = clamped;
        int minHardStart = Math.max(0, clamped - 45);
        boolean foundHard = false;
        while (i > minHardStart) {
            char prev = currentPrompterScript.charAt(i - 1);
            if (prev == '\n' || prev == '。' || prev == '！' || prev == '？'
                    || prev == '.' || prev == '!' || prev == '?') {
                foundHard = true;
                break;
            }
            i--;
        }
        if (foundHard || i == 0) {
            return skipPunctuation(i);
        }
        // 长句内回退不超过 24 字找逗号/分号边界，避免跨过半页把焦点拉回屏幕上方
        int j = clamped;
        int minClause = Math.max(0, clamped - 24);
        while (j > minClause) {
            char prev = currentPrompterScript.charAt(j - 1);
            if (prev == '，' || prev == '；' || prev == '：' || prev == ',' || prev == ';' || prev == ':') {
                return skipPunctuation(j);
            }
            j--;
        }
        return skipPunctuation(clamped);
    }

    private void jumpAndStartVoiceFollow(int targetOffset) {
        cancelCountdown();
        int sentenceStart = findSentenceStart(targetOffset);
        highlightedIndex = sentenceStart;
        scriptMatcher.resetToRawOffset(sentenceStart);
        prompterCanvasView.setHighlightedIndex(highlightedIndex, false);
        prompterCanvasView.smoothScrollToCharOffset(highlightedIndex);
        ignoreAiMatchUntilMs = SystemClock.uptimeMillis() + 260L;
        isAiPaused = false;
        if (!isVoiceFollow) {
            isVoiceFollow = true;
            cbVoiceFollow.setChecked(true);
            saveSettings();
            if (isPlaying) {
                pausePrompter("指定句开启AI跟读");
            }
        }
        if (layoutAiStatusPill != null) {
            layoutAiStatusPill.setVisibility(View.VISIBLE);
        }
        syncToolbarHighlights();
        if (voiceFollower != null) voiceFollower.resetStream();
        ensureMicPermissionAndInitVoice();
        showHud("🎯 已定位到该句，开始 AI 跟读");
        wakeFloatingBar();
    }

    private void syncHighlightedIndexToTopVisibleLine() {
        int focusOffset = prompterCanvasView.getFocusLineCharOffset();
        highlightedIndex = findSentenceStart(focusOffset);
        scriptMatcher.resetToRawOffset(highlightedIndex);
        if (voiceFollower != null) voiceFollower.resetStream();
        prompterCanvasView.setHighlightedIndex(highlightedIndex, false);
    }

    private void scrollToHighlightedLine() {
        prompterCanvasView.smoothScrollToCharOffset(highlightedIndex);
    }

    private void adjustFontSize(int delta) {
        currentFontSize = Math.max(24, Math.min(90, currentFontSize + delta));
        seekFontSize.setProgress(currentFontSize);
        tvFontSizeValue.setText(currentFontSize + " sp");
        if (tvPrompterFontSizeVal != null) {
            tvPrompterFontSizeVal.setText(currentFontSize + " sp");
        }
        prompterCanvasView.setStyleParams(currentFontSize, currentLineSpacing, isAlignLeft, isMirror);
        updateEditorParamsSummary();
        showHud("🔤 字号: " + currentFontSize + " sp");
        saveSettings();
    }

    private void adjustSpeed(int delta, String trigger) {
        currentSpeed = Math.max(10, Math.min(200, currentSpeed + delta));
        seekSpeed.setProgress(currentSpeed);
        tvSpeedValue.setText(currentSpeed + " px/s");
        tvPrompterSpeedIndicator.setText(String.valueOf(currentSpeed));
        updateEditorParamsSummary();
        showHud("⚡ 速度: " + currentSpeed + " px/s (" + trigger + ")");
        saveSettings();
    }

    private final Choreographer.FrameCallback frameCallback = new Choreographer.FrameCallback() {
        @Override
        public void doFrame(long frameTimeNanos) {
            if (!isPlaying) return;
            if (lastFrameTime == 0) {
                lastFrameTime = frameTimeNanos;
            }
            long elapsedNanos = frameTimeNanos - lastFrameTime;
            // 节流至 ~60fps：高刷屏(120Hz)跳过过密帧，显著降低CPU与GPU发热占用
            if (elapsedNanos > 0 && elapsedNanos < 15_000_000L) {
                Choreographer.getInstance().postFrameCallback(this);
                return;
            }
            float deltaSeconds = elapsedNanos / 1_000_000_000.0f;
            lastFrameTime = frameTimeNanos;

            frameCounter++;
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
                long intervalMs = elapsedNanos / 1_000_000L;
                updateMaxFrameMetric(intervalMs);
                if (intervalMs > 24L) {
                    jankFramesInPeriod.incrementAndGet();
                }
            }
            if (deltaSeconds > 0f && deltaSeconds < 0.1f) {
                float dy = currentSpeed * deltaSeconds;
                if (dy > 0f && !prompterCanvasView.scrollByDelta(dy)) {
                    return;
                }
            }

            Choreographer.getInstance().postFrameCallback(this);
        }
    };

    private void updateMaxFrameMetric(long durationMs) {
        while (true) {
            long cur = maxFrameMsInSec.get();
            if (durationMs <= cur) break;
            if (maxFrameMsInSec.compareAndSet(cur, durationMs)) break;
        }
    }

    private void startPerformanceMonitoring() {
        hudHandler.removeCallbacks(memoryWatchdogRunnable);
        frameCounter = 0;
        maxFrameMsInSec.set(0L);
        jankFramesInPeriod.set(0);
        lastHeartbeatTimeNs = System.nanoTime();
        hudHandler.postDelayed(memoryWatchdogRunnable, 10_000L);

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && !isFrameMetricsRegistered) {
            try {
                if (frameMetricsThread == null) {
                    frameMetricsThread = new HandlerThread("FrameMetrics");
                    frameMetricsThread.start();
                    frameMetricsHandler = new Handler(frameMetricsThread.getLooper());
                }
                if (frameMetricsListener == null) {
                    frameMetricsListener = (window, frameMetrics, dropCountSinceLastInvocation) -> {
                        if (!isPrompterActive || !isActivityResumed) return;
                        long totalNs = frameMetrics.getMetric(FrameMetrics.TOTAL_DURATION);
                        long totalMs = totalNs / 1_000_000L;
                        updateMaxFrameMetric(totalMs);
                        if (totalMs > 20L) {
                            jankFramesInPeriod.incrementAndGet();
                        }
                    };
                }
                getWindow().addOnFrameMetricsAvailableListener(frameMetricsListener, frameMetricsHandler);
                isFrameMetricsRegistered = true;
            } catch (Throwable ignored) {}
        }
    }

    private void stopPerformanceMonitoring() {
        hudHandler.removeCallbacks(memoryWatchdogRunnable);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N && isFrameMetricsRegistered && frameMetricsListener != null) {
            try {
                getWindow().removeOnFrameMetricsAvailableListener(frameMetricsListener);
            } catch (Throwable ignored) {}
            isFrameMetricsRegistered = false;
        }
    }

    private void showHud(String message) {
        if (tvPrompterHud == null) return;
        isHudVisibleRequested = true;
        tvPrompterHud.setText(message);
        tvPrompterHud.animate().cancel();
        if (tvPrompterHud.getVisibility() != View.VISIBLE) {
            tvPrompterHud.setAlpha(0f);
            tvPrompterHud.setVisibility(View.VISIBLE);
        }
        tvPrompterHud.animate().alpha(0.48f).setDuration(100).start();
        if (tvRemoteSignalBadge != null) {
            tvRemoteSignalBadge.setText(message);
        }

        hudHandler.removeCallbacks(hideHudRunnable);
        hudHandler.postDelayed(hideHudRunnable, 1200);
    }

    private final Runnable memoryWatchdogRunnable = new Runnable() {
        @Override
        public void run() {
            if (!isPrompterActive || !isActivityResumed) return;
            try {
                long nowNs = System.nanoTime();
                double elapsedSec = Math.max(0.5, (nowNs - lastHeartbeatTimeNs) / 1_000_000_000.0);
                lastHeartbeatTimeNs = nowNs;

                int frames = frameCounter;
                frameCounter = 0;
                int fps = (int) Math.round(frames / elapsedSec);
                long maxF = maxFrameMsInSec.getAndSet(0L);
                int jank = jankFramesInPeriod.getAndSet(0);

                PrompterLogger.logHeartbeat(MainActivity.this, fps, maxF, jank,
                        isPlaying, Math.max(0, lastProgressPct));

                Runtime rt = Runtime.getRuntime();
                long used = rt.totalMemory() - rt.freeMemory();
                long max = rt.maxMemory();
                if (max > 0 && (used * 100L / max) >= 70L && !isVoiceFollow) {
                    VoiceFollower.Companion.releaseSharedModelIfIdle();
                }
            } catch (Exception ignored) {}
            hudHandler.postDelayed(this, 10_000L);
        }
    };

    private final Runnable hideHudRunnable = () -> {
        if (tvPrompterHud == null) return;
        isHudVisibleRequested = false;
        tvPrompterHud.animate().cancel();
        tvPrompterHud.animate().alpha(0f).setDuration(220).withEndAction(() -> {
            if (!isHudVisibleRequested && tvPrompterHud != null) {
                tvPrompterHud.setVisibility(View.GONE);
            }
        }).start();
    };

    private void updateFloatingBarSpacing() {
        if (layoutFloatingBarInner == null) return;
        float density = getResources().getDisplayMetrics().density;
        int gapPx = isLandscape ? (int) (6 * density) : (int) (2 * density);
        int padH = isLandscape ? (int) (10 * density) : (int) (6 * density);
        int padV = isLandscape ? (int) (6 * density) : (int) (4 * density);
        layoutFloatingBarInner.setPadding(padH, padV, padH, padV);

        for (int i = 0; i < layoutFloatingBarInner.getChildCount(); i++) {
            View child = layoutFloatingBarInner.getChildAt(i);
            LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) child.getLayoutParams();
            lp.setMarginStart(i == 0 ? 0 : gapPx);
            child.setLayoutParams(lp);
        }
    }

    private boolean isPrompterPausedState() {
        return isPrompterActive && (isVoiceFollow ? isAiPaused : !isPlaying);
    }

    private boolean isStylePanelOpen() {
        return layoutLineSpacingPanel != null && layoutLineSpacingPanel.getVisibility() == View.VISIBLE;
    }

    private void wakeFloatingBar() {
        layoutFloatingBar.setVisibility(View.VISIBLE);
        layoutFloatingBar.animate().cancel();
        layoutFloatingBar.animate().alpha(0.80f).setDuration(120).start();
        if (layoutTopProgress != null) {
            layoutTopProgress.animate().cancel();
            layoutTopProgress.animate().alpha(0.76f).setDuration(120).start();
        }
        if (btnPrompterExit != null) {
            btnPrompterExit.animate().cancel();
            btnPrompterExit.animate().alpha(0.80f).setDuration(120).start();
        }
        hudHandler.removeCallbacks(hideFloatingBarRunnable);
        if (!isPrompterPausedState() && !isStylePanelOpen()) {
            hudHandler.postDelayed(hideFloatingBarRunnable, 3000);
        }
    }

    private final Runnable hideFloatingBarRunnable = () -> {
        if (isPrompterActive && !isPrompterPausedState() && !isStylePanelOpen()) {
            // 仅在滚动进行中静置 3 秒后淡化至高透明，暂停状态与样式调节时始终保持清晰可见
            layoutFloatingBar.animate().alpha(0.28f).setDuration(300).start();
            if (layoutTopProgress != null) layoutTopProgress.animate().alpha(0.32f).setDuration(300).start();
            if (btnPrompterExit != null) btnPrompterExit.animate().alpha(0.26f).setDuration(300).start();
        }
    };

    private void clearPrompterSessionState() {
        getSharedPreferences(PREF_NAME, MODE_PRIVATE).edit()
                .putBoolean("prompter_session_active", false)
                .apply();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (isPrompterActive) {
            outState.putBoolean("prompter_session_active", true);
            outState.putInt("prompter_session_draft_idx", currentDraftIndex);
            outState.putFloat("prompter_session_scroll_y", prompterCanvasView != null ? prompterCanvasView.getScrollYPos() : 0f);
            outState.putInt("prompter_session_highlight_idx", highlightedIndex);
            outState.putBoolean("prompter_session_landscape", isLandscape);
        }
    }

    private void restorePrompterSessionFromBundle(Bundle savedInstanceState) {
        if (savedInstanceState == null || !savedInstanceState.getBoolean("prompter_session_active", false)) return;
        int dIdx = savedInstanceState.getInt("prompter_session_draft_idx", 0);
        float savedScrollY = savedInstanceState.getFloat("prompter_session_scroll_y", 0f);
        int savedHighlight = savedInstanceState.getInt("prompter_session_highlight_idx", 0);
        boolean savedLand = savedInstanceState.getBoolean("prompter_session_landscape", true);
        if (dIdx >= 0 && dIdx < drafts.size()) {
            openDraftInEditor(dIdx);
            openPrompterInternal(false);
            isPlaying = false;
            syncToolbarHighlights();
            if (!savedLand) {
                isLandscape = false;
                setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            }
            prompterCanvasView.post(() -> {
                highlightedIndex = savedHighlight;
                scriptMatcher.resetToRawOffset(savedHighlight);
                prompterCanvasView.restoreState(savedScrollY, savedHighlight);
            });
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent != null) {
            PrompterLogger.logEvent(this, "onNewIntent action=" + intent.getAction());
            if (Intent.ACTION_MEDIA_BUTTON.equals(intent.getAction())
                    && mediaSession != null && mediaSession.isActive()) {
                MediaButtonReceiver.handleIntent(mediaSession, intent);
            }
        }
    }

    @Override
    public void onConfigurationChanged(@NonNull android.content.res.Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (isPrompterActive && layoutPrompter != null) {
            ViewCompat.requestApplyInsets(layoutPrompter);
            layoutPrompter.post(() -> {
                if (isPrompterActive && layoutPrompter != null) {
                    ViewCompat.requestApplyInsets(layoutPrompter);
                }
            });
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        isActivityResumed = false;
        silentKeepAlive.stop();
        if (isPrompterActive) {
            cancelCountdown();
            pausePrompter("切入后台");
            if (isVoiceFollow && voiceFollower != null && !isAiPaused) {
                wasVoiceFollowBeforePause = true;
                voiceFollower.stopListening();
            }
        }
    }

    @Override
    protected void onStop() {
        super.onStop();
        silentKeepAlive.stop();
        if (isPrompterActive) {
            stopPerformanceMonitoring();
            cancelPendingReclaim();
            hudHandler.removeCallbacks(postKeepAliveDiagRunnable);
            if (mediaSession != null) {
                PrompterMediaButtonReceiver.unregisterActiveSession(mediaSession);
            PrompterMediaButtonReceiver.cancelMediaControlNotification(this);
                MediaControllerCompat.setMediaController(this, null);
                updatePlaybackState(PlaybackStateCompat.STATE_NONE);
                mediaSession.setActive(false);
            }
            abandonAudioFocusInternal();
            restoreOriginalVolume();
            needReclaimOnFocus = true;
            PrompterLogger.logEvent(this, "切入后台(onStop)，已释放媒体焦点与音量");
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        isActivityResumed = true;
        force60HzRefreshRate();
        if (!isPrompterActive) {
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            if (mediaSession != null) {
                PrompterMediaButtonReceiver.unregisterActiveSession(mediaSession);
            PrompterMediaButtonReceiver.cancelMediaControlNotification(this);
                MediaControllerCompat.setMediaController(this, null);
                updatePlaybackState(PlaybackStateCompat.STATE_NONE);
                mediaSession.setActive(false);
            }
        } else {
            setRequestedOrientation(isLandscape
                    ? ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    : ActivityInfo.SCREEN_ORIENTATION_PORTRAIT);
            applyPrompterFullscreenWindow(true);
            captureAndLockMidVolume();
            startPerformanceMonitoring();
            needReclaimOnFocus = false;
            musicActiveFallbackScheduled = false;
            scoWaitRetryCount = 0;
            reclaimMediaButtonControl("回到前台");
            if (wasVoiceFollowBeforePause && isVoiceFollow && !isAiPaused) {
                wasVoiceFollowBeforePause = false;
                ensureMicPermissionAndInitVoice();
            }
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus && isPrompterActive) {
            applyPrompterFullscreenWindow(true);
        }
        if (hasFocus && isPrompterActive && isActivityResumed && needReclaimOnFocus) {
            needReclaimOnFocus = false;
            scheduleReclaimMediaControl("窗口恢复焦点", 250L);
        }
    }

    @Override
    public void onBackPressed() {
        if (isPrompterActive) {
            exitPrompter();
        } else if (layoutEditor.getVisibility() == View.VISIBLE) {
            backToDraftList();
        } else {
            super.onBackPressed();
        }
    }

    private void force60HzRefreshRate() {
        try {
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.preferredRefreshRate = 60.0f;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                android.view.Display display = getWindowManager().getDefaultDisplay();
                if (display != null) {
                    android.view.Display.Mode current = display.getMode();
                    android.view.Display.Mode best60 = null;
                    float bestDiff = Float.MAX_VALUE;
                    for (android.view.Display.Mode m : display.getSupportedModes()) {
                        if (m.getPhysicalWidth() == current.getPhysicalWidth()
                                && m.getPhysicalHeight() == current.getPhysicalHeight()) {
                            float diff = Math.abs(m.getRefreshRate() - 60.0f);
                            if (diff < bestDiff) {
                                bestDiff = diff;
                                best60 = m;
                            }
                        }
                    }
                    if (best60 != null && bestDiff <= 5.0f) {
                        lp.preferredDisplayModeId = best60.getModeId();
                    }
                }
            }
            getWindow().setAttributes(lp);
        } catch (Exception ignored) {}
    }

    @Override
    public void onLowMemory() {
        super.onLowMemory();
        if (isPrompterActive) {
            PrompterLogger.logEvent(this, "系统严重低内存回调 onLowMemory()");
        }
    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (isPrompterActive) {
            if (level == TRIM_MEMORY_UI_HIDDEN) {
                PrompterLogger.logEvent(this, "界面隐藏(onTrimMemory level=20)");
            } else if (level >= TRIM_MEMORY_RUNNING_LOW) {
                PrompterLogger.logEvent(this, "系统内存警告 onTrimMemory level=" + level);
            }
        }
        if (level >= TRIM_MEMORY_RUNNING_LOW && !isVoiceFollow) {
            if (voiceFollower != null) voiceFollower.stopListening();
            VoiceFollower.Companion.releaseSharedModelIfIdle();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        isActivityResumed = false;
        stopPerformanceMonitoring();
        cancelCountdown();
        cancelPendingReclaim();
        restoreOriginalVolume();
        if (isPrompterActive) {
            PrompterLogger.endSession(this, "页面销毁");
            isPrompterActive = false;
        }
        if (frameMetricsThread != null) {
            try { frameMetricsThread.quitSafely(); } catch (Exception ignored) {}
            frameMetricsThread = null;
            frameMetricsHandler = null;
        }
        silentKeepAlive.release();
        if (mediaSession != null) {
            PrompterMediaButtonReceiver.unregisterActiveSession(mediaSession);
            PrompterMediaButtonReceiver.cancelMediaControlNotification(this);
            MediaControllerCompat.setMediaController(this, null);
            try {
                updatePlaybackState(PlaybackStateCompat.STATE_NONE);
                mediaSession.setActive(false);
                mediaSession.release();
            } catch (Exception ignored) {}
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && audioManager != null && audioDeviceCallback != null) {
            try { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback); } catch (Exception ignored) {}
            audioDeviceCallback = null;
        }
        if (volumeReceiver != null) {
            try { unregisterReceiver(volumeReceiver); } catch (Exception ignored) {}
        }
        abandonAudioFocusInternal();
        Choreographer.getInstance().removeFrameCallback(frameCallback);
        if (voiceFollower != null) voiceFollower.release();
        hudHandler.removeCallbacksAndMessages(null);
    }
}
