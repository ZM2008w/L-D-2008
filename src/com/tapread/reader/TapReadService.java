package com.tapread.reader;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Color;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.LayerDrawable;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.os.Build;
import android.os.Handler;
import android.os.SystemClock;
import android.hardware.HardwareBuffer;
import android.speech.tts.TextToSpeech;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextPaint;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.google.android.gms.tasks.OnFailureListener;
import com.google.android.gms.tasks.OnSuccessListener;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import java.util.Locale;

public class TapReadService extends AccessibilityService {

    private static final int STATE_COLLAPSED = 0;
    private static final int STATE_ACTIVE = 1;

    private static TapReadService instance;

    public static TapReadService getInstance() {
        return instance;
    }

    public void say(String text) {
        speak(text);
    }

    private WindowManager wm;
    private Button floatBtn;
    private View overlay;
    private WindowManager.LayoutParams overlayParams;
    private final Runnable imeOverlayTask = new Runnable() {
        @Override
        public void run() {
            refreshImeOverlay();
        }
    };
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private boolean hintEnabled = true;
    private boolean pillStyle = true;
    private boolean debugInfo = false;
    private int swipeDelay = 60;   // 注入前固定等待，不再暴露给用户
    private int scrollIdle = 350;  // 滚动让行：多少毫秒没滚动就恢复点读
    private java.util.Set<String> launcherPkgs = new java.util.HashSet<String>();
    private java.util.Set<String> allowlist = new java.util.HashSet<String>();
    private boolean allowlistInited = false;   // 是否已经选过“可以朗读的应用”
    private boolean speakOnLock = false;       // 锁屏时继续朗读
    private boolean continueOnLeave = true;    // 离开可朗读页面后继续朗读
    private boolean continueReading = false;    // 正在“离开页面后继续念”的状态：保留停止按钮
    private String currentPkg = "";
    private boolean hiddenByBlacklist = false;
    private boolean masterEnabled = true;   // 总开关
    private boolean screenLocked = false;    // 锁屏/熄屏期间不显示
    private android.content.BroadcastReceiver screenReceiver;
    private boolean clipBypass = false;      // 剪贴板朗读期间跳过黑名单
    private String lastUtteranceId = "";
    private String lastSpokenText = "";
    private long lastSpeakAt = 0;
    private int speakSession = 0;
    private int imeTop = -1;              // 输入法键盘在屏幕上的上边界；-1 表示键盘没弹出
    private boolean catchKeyboardTap = false; // 朗读时接管键盘第一次触摸：一碰键盘就停止朗读
    private View menuView;
    private WindowManager.LayoutParams menuParams;
    private int ttsRetry = 0;
    private int state = STATE_COLLAPSED;

    // 点按兜底：节点树取不到文字时，截屏识别点按位置那一行
    private boolean tapOcrBusy = false;
    private int tapOcrGen = 0;

    // 临时诊断：点按后只弹窗口/节点信息，不朗读不点击
    private static final boolean TAP_DEBUG_PANEL = true;
    private View tapDebugPanel;

    // ==== 识屏 / 翻译 ====
    private boolean ocrButtonEnabled = false;
    private Button ocrBtn;
    private LinearLayout ocrFloatBar;
    private WindowManager.LayoutParams ocrBtnParams;
    private View ocrOverlay;
    private WindowManager.LayoutParams ocrOverlayParams;
    private OcrLayerView ocrLayer;
    private View ocrSelPopup;
    private TextView[] ocrOptEngBtns;
    private TextView[] ocrOptDirBtns;
    private Button ocrTransBtn;
    private boolean ocrShowingDst = false;
    private boolean ocrTranslating = false;
    private volatile boolean ocrBusy = false;
    private boolean ocrAutoTransAfter = false;
    private int ocrTransGen = 0;
    private TextView ocrEngTag;
    private TextView ocrDebugView;
    private View ocrDebugBox;
    private android.widget.ScrollView ocrDebugScroll;
    private TextView ocrDebugMini;
    private boolean ocrDebugMin = false;
    private LinearLayout ocrBarView;
    private FrameLayout.LayoutParams ocrBarLp;
    private FrameLayout.LayoutParams ocrDebugMiniLp;
    private final java.util.List<String> ocrDbgLines = new java.util.ArrayList<String>();
    private Runnable ocrRefreshRunnable = null;
    // 翻译缓存：最近 10000 条（同方向+同原文直接命中）
    private static final java.util.LinkedHashMap<String, String> TRANS_CACHE =
            new java.util.LinkedHashMap<String, String>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(java.util.Map.Entry<String, String> eldest) {
                    return size() > 10000;
                }
            };

    private SharedPreferences sp;
    private SharedPreferences.OnSharedPreferenceChangeListener prefListener;

    private final Handler handler = new Handler();
    private WindowManager.LayoutParams floatBtnParams;

    private static final int COLOR_OFF = 0xFF8A8A8A;
    private static final int COLOR_ON = 0xFF3CB371;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        sp = getSharedPreferences("tapread_settings", Context.MODE_PRIVATE);
        hintEnabled = sp.getBoolean("hint_enabled", true);
        masterEnabled = sp.getBoolean("master_enabled", true);
        pillStyle = sp.getBoolean("pill_style", true);
        debugInfo = sp.getBoolean("debug_info", false);
        ocrDebugMin = sp.getBoolean("ocr_debug_min", false);
        scrollIdle = sp.getInt("scroll_idle", 350);
        allowlist = new java.util.HashSet<String>(
                sp.getStringSet("allowlist", new java.util.HashSet<String>()));
        allowlistInited = sp.getBoolean("allowlist_inited", false);
        speakOnLock = sp.getBoolean("speak_on_lock", false);
        continueOnLeave = sp.getBoolean("continue_on_leave", true);
        ocrButtonEnabled = sp.getBoolean("ocr_button_enabled", false);
        prefListener = new SharedPreferences.OnSharedPreferenceChangeListener() {
            @Override
            public void onSharedPreferenceChanged(SharedPreferences sharedPreferences, String key) {
                if ("hint_enabled".equals(key)) {
                    hintEnabled = sharedPreferences.getBoolean(key, true);
                } else if ("pill_style".equals(key)) {
                    pillStyle = sharedPreferences.getBoolean(key, true);
                    if (state == STATE_COLLAPSED) {
                        applyState();
                    }
                } else if ("debug_info".equals(key)) {
                    debugInfo = sharedPreferences.getBoolean(key, false);
                    if (!debugInfo) {
                        ocrDbgLines.clear();
                        ocrDebugMin = false;
                        sharedPreferences.edit().putBoolean("ocr_debug_min", false).apply();
                        if (ocrDebugView != null) ocrDebugView.setText("");
                        if (ocrDebugBox != null) ocrDebugBox.setVisibility(View.GONE);
                        if (ocrDebugMini != null) ocrDebugMini.setVisibility(View.GONE);
                    } else if (!ocrDbgLines.isEmpty()) {
                        renderDebugUi();
                    }
                } else if ("scroll_idle".equals(key)) {
                    scrollIdle = sharedPreferences.getInt(key, 350);
                } else if ("allowlist".equals(key) || "allowlist_inited".equals(key)) {
                    allowlist = new java.util.HashSet<String>(
                            sharedPreferences.getStringSet("allowlist", new java.util.HashSet<String>()));
                    allowlistInited = sharedPreferences.getBoolean("allowlist_inited", false);
                    applyBlacklist();
                } else if ("speak_on_lock".equals(key)) {
                    speakOnLock = sharedPreferences.getBoolean(key, false);
                } else if ("continue_on_leave".equals(key)) {
                    continueOnLeave = sharedPreferences.getBoolean(key, true);
                } else if ("ocr_button_enabled".equals(key)) {
                    ocrButtonEnabled = sharedPreferences.getBoolean(key, false);
                    if (ocrButtonEnabled) showOcrButton(); else hideOcrButton();
                } else if ("master_enabled".equals(key)) {
                    masterEnabled = sharedPreferences.getBoolean(key, true);
                    if (!masterEnabled) {
                        clipBypass = false;
                        continueReading = false;
                        dismissMenu();
                        if (state == STATE_ACTIVE) deactivate();
                        setFloatVisible(false);
                    } else {
                        setFloatVisible(true);
                    }
                }
            }
        };
        sp.registerOnSharedPreferenceChangeListener(prefListener);
        initTts();
        loadLauncherPkgs();
        showOverlay();
        showFloatButton();
        scheduleImeOverlayRefresh();
        if (ocrButtonEnabled) showOcrButton();
        registerScreenReceiver();
    }

    // 记录"真实应用"的包名（桌面 + 有图标的 app）。临时窗口（输入法/状态栏/系统UI/网页内核）
    // 不在里面，窗口切换时不把它们当成"离开了应用"，避免竖条被误藏。
    private void loadLauncherPkgs() {
        java.util.Set<String> set = new java.util.HashSet<String>();
        try {
            android.content.pm.PackageManager pm = getPackageManager();
            android.content.Intent home = new android.content.Intent(android.content.Intent.ACTION_MAIN);
            home.addCategory(android.content.Intent.CATEGORY_HOME);
            java.util.List<android.content.pm.ResolveInfo> hs = pm.queryIntentActivities(home, 0);
            if (hs != null) {
                for (android.content.pm.ResolveInfo ri : hs) {
                    set.add(ri.activityInfo.packageName);
                }
            }
            android.content.Intent it = new android.content.Intent(android.content.Intent.ACTION_MAIN);
            it.addCategory(android.content.Intent.CATEGORY_LAUNCHER);
            java.util.List<android.content.pm.ResolveInfo> ris = pm.queryIntentActivities(it, 0);
            if (ris != null) {
                for (android.content.pm.ResolveInfo ri : ris) {
                    set.add(ri.activityInfo.packageName);
                }
            }
        } catch (Exception e) {
        }
        launcherPkgs = set;
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private int dpF(float v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private GradientDrawable makeBgStroke(int color, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable g = makeBg(color, radiusDp);
        g.setStroke(dp(strokeDp), strokeColor);
        return g;
    }

    private GradientDrawable makeBg(int color, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private void initTts() {
        ttsReady = false;
        if (tts != null) {
            try {
                tts.shutdown();
            } catch (Exception e) {
            }
            tts = null;
        }
        tts = new TextToSpeech(this, new TextToSpeech.OnInitListener() {
            @Override
            public void onInit(int status) {
                if (status == TextToSpeech.SUCCESS) {
                    int r = tts.setLanguage(Locale.CHINA);
                    if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                        tts.setLanguage(Locale.getDefault());
                    }
                    tts.setSpeechRate(1.0f);
                    if (Build.VERSION.SDK_INT >= 21) {
                        AudioAttributes aa = new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                                .build();
                        tts.setAudioAttributes(aa);
                    }
                    try {
                        tts.setOnUtteranceProgressListener(new android.speech.tts.UtteranceProgressListener() {
                            @Override
                            public void onStart(String utteranceId) {
                            }

                            @Override
                            public void onDone(String utteranceId) {
                                handler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        onSpeakFinishedIfLast(utteranceId);
                                    }
                                });
                            }

                            @Override
                            public void onError(String utteranceId) {
                                handler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        onSpeakFinishedIfLast(utteranceId);
                                    }
                                });
                            }
                        });
                    } catch (Exception e) {
                    }
                    ttsReady = true;
                    ttsRetry = 0;
                } else {
                    ttsReady = false;
                    Toast.makeText(TapReadService.this, "朗读引擎初始化失败", Toast.LENGTH_LONG).show();
                    if (ttsRetry < 3) {
                        ttsRetry++;
                        handler.postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                if (!ttsReady) initTts();
                            }
                        }, 1000);
                    }
                }
            }
        });
    }

    private void ensureVolume() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
            int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
            if (cur <= 0 && max > 0) {
                am.setStreamVolume(AudioManager.STREAM_MUSIC, Math.max(1, max / 2), 0);
            }
        } catch (Exception e) {
        }
    }

    private int overlayType() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            return WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        }
        return WindowManager.LayoutParams.TYPE_PHONE;
    }

    private void showOverlay() {
        if (overlay != null) return;
        View v = new View(this);
        v.setBackgroundColor(0x00000000);
        v.setOnTouchListener(overlayTouch);
        overlayParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
                PixelFormat.TRANSLUCENT);
        overlayParams.gravity = Gravity.TOP | Gravity.START;
        overlay = v;
        try {
            wm.addView(overlay, overlayParams);
        } catch (Exception e) {
            overlay = null;
        }
    }

    private final View.OnTouchListener overlayTouch = new View.OnTouchListener() {
        float downX;
        float downY;
        long downTime;
        boolean sliding;
        boolean keyboardTouch;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    downTime = SystemClock.uptimeMillis();
                    sliding = false;
                    keyboardTouch = imeTop > 0 && downY >= imeTop;
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    if (keyboardTouch) return true;
                    float dist = (float) Math.hypot(ev.getRawX() - downX, ev.getRawY() - downY);
                    if (!sliding && dist > dp(10)) {
                        sliding = true;
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    if (keyboardTouch || (imeTop > 0 && ev.getRawY() >= imeTop)) {
                        onKeyboardTapDuringReading(ev.getRawX(), ev.getRawY());
                        return true;
                    }
                    if (sliding) {
                        long dur = SystemClock.uptimeMillis() - downTime;
                        forwardSwipe(downX, downY, ev.getRawX(), ev.getRawY(), dur);
                    } else {
                        handleTap(ev.getRawX(), ev.getRawY());
                    }
                    return true;
            }
            return false;
        }
    };

    private void forwardSwipe(float x1, float y1, float x2, float y2, long realDuration) {
        // 关键：注入的手势必须打给下层 App，所以先把覆盖层让开，否则会打回自己身上、页面不动
        setOverlayTouchable(false);
        // 进入“滚动让行”状态：让 App 自己滚，靠滚动事件判断什么时候停
        scrollHold = true;
        setFloatVisible(false);   // 滑动期间把按钮收起来，明确表示"现在点不了朗读"
        scrollHoldDeadline = SystemClock.uptimeMillis() + 4000;
        Path path = new Path();
        path.moveTo(x1, y1);
        path.lineTo(x2, y2);
        // 用真实手势时长还原速度，保证滚动手感与手指一致
        final long dur = Math.max(100, Math.min(realDuration, 500));
        GestureDescription.StrokeDescription stroke =
                new GestureDescription.StrokeDescription(path, 0, dur);
        final GestureDescription gesture = new GestureDescription.Builder().addStroke(stroke).build();
        final long waitMs = Math.max(0, Math.min(swipeDelay, 200));
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    dispatchGesture(gesture, new GestureResultCallback() {
                        @Override
                        public void onCompleted(GestureDescription g) {
                            scheduleRestore(idleMs());
                        }

                        @Override
                        public void onCancelled(GestureDescription g) {
                            scheduleRestore(idleMs());
                        }
                    }, null);
                } catch (Exception e) {
                    scheduleRestore(idleMs());
                }
            }
        }, waitMs);
        // 兜底：万一回调没回来、也没滚动事件，到点也恢复
        scheduleRestore(waitMs + dur + 250);
        // 硬保险：最长 4 秒，无论期间发生了什么（页面跳转、滚动不停），都强制把竖条叫回来
        if (hardRestoreTask != null) handler.removeCallbacks(hardRestoreTask);
        hardRestoreTask = new Runnable() {
            @Override
            public void run() {
                scrollHold = false;
                setFloatVisible(true);
                if (state == STATE_ACTIVE) setOverlayTouchable(true);
            }
        };
        handler.postDelayed(hardRestoreTask, 4000);
    }

    // ===== 滚动让行：滑动时先让开覆盖层，App 原生滚，滚停 0.35 秒后自动恢复点读 =====
    private long idleMs() {
        return Math.max(120, Math.min(scrollIdle, 3000));
    }
    private boolean scrollHold = false;
    private long scrollHoldDeadline = 0;
    private Runnable hardRestoreTask;

    private final Runnable restoreTask = new Runnable() {
        @Override
        public void run() {
            scrollHold = false;
            restoreOverlayTouch();
        }
    };

    private void registerScreenReceiver() {
        try {
            screenReceiver = new android.content.BroadcastReceiver() {
                @Override
                public void onReceive(Context context, android.content.Intent intent) {
                    if (intent == null || intent.getAction() == null) return;
                    String a = intent.getAction();
                    if (android.content.Intent.ACTION_SCREEN_OFF.equals(a)) {
                        screenLocked = true;
                        dismissMenu();
                        if (speakOnLock && state == STATE_ACTIVE) {
                            // 锁屏继续朗读：只藏竖条，不动朗读和点读状态
                            setFloatVisible(false);
                        } else {
                            clipBypass = false;
                            if (state == STATE_ACTIVE) deactivate();
                            setFloatVisible(false);
                        }
                    } else if (android.content.Intent.ACTION_SCREEN_ON.equals(a)) {
                        android.app.KeyguardManager km = (android.app.KeyguardManager) getSystemService(Context.KEYGUARD_SERVICE);
                        if (km != null && !km.isKeyguardLocked()) {
                            screenLocked = false;
                            applyBlacklist();
                        }
                    } else if (android.content.Intent.ACTION_USER_PRESENT.equals(a)) {
                        screenLocked = false;
                        applyBlacklist();
                    }
                }
            };
            android.content.IntentFilter f = new android.content.IntentFilter();
            f.addAction(android.content.Intent.ACTION_SCREEN_OFF);
            f.addAction(android.content.Intent.ACTION_SCREEN_ON);
            f.addAction(android.content.Intent.ACTION_USER_PRESENT);
            registerReceiver(screenReceiver, f);
        } catch (Exception e) {
        }
    }

    private boolean shouldShowFloat() {
        if (!masterEnabled) return false;
        if (screenLocked) return false;
        if (hiddenByBlacklist && !clipBypass && !continueReading) return false;
        return true;
    }

    // 滑动期间收起按钮、且让出那块窗口的触摸，滚停后再露出来
    private void setFloatVisible(boolean visible) {
        if (floatBtn == null || floatBtnParams == null || wm == null) return;
        if (visible && !shouldShowFloat()) visible = false;
        try {
            if (visible) {
                floatBtn.setVisibility(View.VISIBLE);
                floatBtnParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            } else {
                floatBtn.setVisibility(View.GONE);
                floatBtnParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            }
            wm.updateViewLayout(floatBtn, floatBtnParams);
        } catch (Exception e) {
        }
    }

    private void scheduleRestore(long delayMs) {
        handler.removeCallbacks(restoreTask);
        handler.postDelayed(restoreTask, Math.max(80, delayMs));
    }

    private void onScrolled() {
        if (!scrollHold) return;
        long now = SystemClock.uptimeMillis();
        if (now > scrollHoldDeadline) {
            // 超过硬上限：立即恢复，不再等滚动停
            scrollHold = false;
            restoreOverlayTouch();
            return;
        }
        scheduleRestore(idleMs());
    }

    private void restoreOverlayTouch() {
        // 竖条无条件恢复显示（最终显不显示由 shouldShowFloat 决定），覆盖层只在点读态接回触摸
        setFloatVisible(true);
        if (state == STATE_ACTIVE) {
            setOverlayTouchable(true);
        }
    }


    private void showFloatButton() {
        Button btn = new Button(this);
        btn.setAllCaps(false);
        btn.setTextColor(Color.WHITE);
        btn.setTextSize(15);
        btn.setGravity(Gravity.CENTER);
        btn.setMinWidth(0);
        btn.setMinHeight(0);
        btn.setOnTouchListener(floatBtnTouch);
        floatBtn = btn;

        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;

        floatBtnParams = new WindowManager.LayoutParams(
                dp(22),
                dp(44),
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        floatBtnParams.gravity = Gravity.TOP | Gravity.START;
        floatBtnParams.x = sw - dp(22);
        floatBtnParams.y = sh / 3;

        applyState();
        try {
            wm.addView(floatBtn, floatBtnParams);
        } catch (Exception e) {
        }
    }

    // 收起态：绿色半圆中间真正挖一个透明圆孔（能透出下面的手机画面）
    private Drawable makeHeadBg(boolean atLeft) {
        return new HeadHalfDrawable(atLeft, dp(15), dp(1));
    }

    private static class HeadHalfDrawable extends Drawable {
        private final boolean atLeft;
        private final float dotR;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);

        HeadHalfDrawable(boolean atLeft, int dotSizePx, int strokePx) {
            this.atLeft = atLeft;
            this.dotR = dotSizePx / 2f;
            fill.setColor(0xB33CB371);
            fill.setStyle(Paint.Style.FILL);
            stroke.setColor(0x55FFFFFF);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(strokePx);
        }

        @Override
        public void draw(Canvas canvas) {
            Rect b = getBounds();
            int save = canvas.save();
            canvas.translate(b.left, b.top);
            float w = b.width();
            float h = b.height();
            float r = Math.min(w, h / 2f);

            Path outer = new Path();
            if (atLeft) {
                outer.moveTo(0, 0);
                outer.lineTo(w - r, 0);
                outer.arcTo(new RectF(w - 2 * r, 0, w, 2 * r), -90, 180, false);
                outer.lineTo(0, h);
                outer.close();
            } else {
                outer.moveTo(w, 0);
                outer.lineTo(w, h);
                outer.lineTo(r, h);
                outer.arcTo(new RectF(0, 0, 2 * r, 2 * r), 90, 180, false);
                outer.close();
            }

            Path filled = new Path(outer);
            filled.setFillType(Path.FillType.EVEN_ODD);
            filled.addCircle(w / 2f, h / 2f, dotR, Path.Direction.CW);
            canvas.drawPath(filled, fill);
            canvas.drawPath(outer, stroke);
            canvas.restoreToCount(save);
        }

        @Override
        public void setAlpha(int alpha) {
        }

        @Override
        public void setColorFilter(android.graphics.ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
    }

    // 拖动松手后：靠近左右边就吸到边缘，其他地方只保证不跑出屏幕
    private void snapFloatToEdge() {
        if (floatBtn == null || floatBtnParams == null) return;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        int w = floatBtnParams.width > 0 ? floatBtnParams.width : dp(22);
        int h = floatBtnParams.height > 0 ? floatBtnParams.height : dp(44);
        int cx = floatBtnParams.x + w / 2;
        int edge = dp(72);
        if (cx < edge) {
            floatBtnParams.x = 0;
        } else if (cx > sw - edge) {
            floatBtnParams.x = sw - w;
        } else {
            if (floatBtnParams.x < 0) floatBtnParams.x = 0;
            if (floatBtnParams.x + w > sw) floatBtnParams.x = sw - w;
        }
        if (floatBtnParams.y < 0) floatBtnParams.y = 0;
        if (floatBtnParams.y + h > sh) floatBtnParams.y = sh - h;
        if (state == STATE_COLLAPSED && pillStyle) {
            floatBtn.setPadding(0, 0, 0, 0);
            boolean atLeft = (floatBtnParams.x + w / 2) < sw / 2;
            floatBtn.setBackground(makeHeadBg(atLeft));
        }
        try {
            wm.updateViewLayout(floatBtn, floatBtnParams);
        } catch (Exception e) {
        }
    }

    private boolean longPressed = false;

    private final Runnable longPressTask = new Runnable() {
        @Override
        public void run() {
            longPressed = true;
            onFloatLongPress();
        }
    };

    private final View.OnTouchListener floatBtnTouch = new View.OnTouchListener() {
        float downX;
        float downY;
        int startX;
        int startY;
        boolean moved;

        @Override
        public boolean onTouch(View v, MotionEvent ev) {
            switch (ev.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downX = ev.getRawX();
                    downY = ev.getRawY();
                    startX = floatBtnParams.x;
                    startY = floatBtnParams.y;
                    moved = false;
                    longPressed = false;
                    handler.removeCallbacks(longPressTask);
                    handler.postDelayed(longPressTask, 550);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    int dx = (int) (ev.getRawX() - downX);
                    int dy = (int) (ev.getRawY() - downY);
                    if (!moved && (Math.abs(dx) + Math.abs(dy)) > dp(24)) {
                        moved = true;
                        handler.removeCallbacks(longPressTask);
                    }
                    if (moved) {
                        floatBtnParams.x = startX + dx;
                        floatBtnParams.y = startY + dy;
                        try {
                            wm.updateViewLayout(floatBtn, floatBtnParams);
                        } catch (Exception e) {
                        }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                    handler.removeCallbacks(longPressTask);
                    if (moved) {
                        snapFloatToEdge();
                    } else if (!longPressed) {
                        onFloatButtonTap();
                    }
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPressTask);
                    if (moved) snapFloatToEdge();
                    return true;
            }
            return false;
        }
    };

    private void onFloatLongPress() {
        try {
            android.os.Vibrator v = (android.os.Vibrator) getSystemService(Context.VIBRATOR_SERVICE);
            if (v != null) v.vibrate(30);
        } catch (Exception e) {
        }
        if (state == STATE_ACTIVE) {
            readClipboard();
        } else {
            openSettingsPage();
        }
    }

    private void openSettingsPage() {
        try {
            android.content.Intent it = new android.content.Intent(this, MainActivity.class);
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(it);
        } catch (Exception e) {
        }
    }

    private final Runnable menuTimeout = new Runnable() {
        @Override
        public void run() {
            dismissMenu();
        }
    };

    private void showMenu(String[] labels, final Runnable[] actions) {
        dismissMenu();
        if (wm == null || floatBtnParams == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(6);
        box.setPadding(pad, pad, pad, pad);
        box.setBackground(makeBg(0xF01E1E1E, 16));
        for (int i = 0; i < labels.length; i++) {
            final Runnable act = actions[i];
            Button b = new Button(this);
            b.setAllCaps(false);
            b.setText(labels[i]);
            b.setTextColor(Color.WHITE);
            b.setTextSize(15);
            b.setMinWidth(0);
            b.setMinHeight(0);
            b.setPadding(dp(14), dp(8), dp(14), dp(8));
            b.setBackground(makeBg(COLOR_ON, 14));
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    dismissMenu();
                    try {
                        act.run();
                    } catch (Exception e) {
                    }
                }
            });
            box.addView(b);
        }
        menuParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        menuParams.gravity = Gravity.TOP | Gravity.START;
        int sw = getResources().getDisplayMetrics().widthPixels;
        int x = floatBtnParams.x - dp(96);
        if (x < dp(8)) x = dp(8);
        if (x > sw - dp(120)) x = sw - dp(120);
        menuParams.x = x;
        menuParams.y = floatBtnParams.y;
        menuView = box;
        try {
            wm.addView(menuView, menuParams);
        } catch (Exception e) {
            menuView = null;
            return;
        }
        handler.postDelayed(menuTimeout, 4500);
    }

    private void dismissMenu() {
        handler.removeCallbacks(menuTimeout);
        if (menuView != null && wm != null) {
            try {
                wm.removeView(menuView);
            } catch (Exception e) {
            }
            menuView = null;
        }
    }

    // 剪贴板朗读：期间跳过黑名单让竖条一直显示，念完自动回到黑名单状态（该藏就藏）
    public void sayClipboard(String text) {
        clipBypass = true;
        setFloatVisible(true);
        speak(text);
    }

    private void onSpeakFinishedIfLast(String utteranceId) {
        if (!clipBypass && !continueReading) return;
        if (utteranceId == null || !utteranceId.equals(lastUtteranceId)) return;
        if (tts != null && tts.isSpeaking()) return;
        if (clipBypass) {
            clipBypass = false;
        }
        if (continueReading) {
            // 念完了：退出点读态，按钮按当前应用是否可朗读重新决定显不显示
            continueReading = false;
            state = STATE_COLLAPSED;
            applyState();
        }
        applyBlacklist();
    }

    private void readClipboard() {
        try {
            android.content.Intent it = new android.content.Intent(this, ClipboardSpeakActivity.class);
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_NO_ANIMATION
                    | android.content.Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS);
            startActivity(it);
        } catch (Exception e) {
            speak("打不开读剪贴板的页面");
        }
    }

    // 黑名单里的应用一到前台就把小竖条收掉（连触摸一起让开），退出后再出来
    private void applyBlacklist() {
        // 选过“可以朗读的应用”之后：没打勾的应用不显示、不能朗读；没选过则默认全部可以
        boolean hide;
        if (!allowlistInited) {
            hide = false;
        } else {
            hide = currentPkg.isEmpty() || !allowlist.contains(currentPkg);
        }
        hiddenByBlacklist = hide;
        if (hide && !clipBypass) {
            dismissMenu();
            if (state == STATE_ACTIVE) {
                if (continueOnLeave) {
                    // 离开可朗读页面：继续把正在念的念完，按钮保留在屏幕上，点它就能停
                    exitReadingKeepSpeech();
                } else {
                    deactivate();
                }
            }
        }
        if (!hide && state == STATE_ACTIVE) {
            // 回到可朗读的应用：把点读层重新接上（离开时让开过）
            setOverlayTouchable(true);
        }
        setFloatVisible(true);
    }

    private void onFloatButtonTap() {
        if (state == STATE_ACTIVE) {
            deactivate();
        } else {
            activate();
        }
    }

    private void activate() {
        state = STATE_ACTIVE;
        applyState();
        refreshImeOverlay();
        setOverlayTouchable(true);
        ensureVolume();
        setFloatVisible(true);
        if (hintEnabled) {
            speak("点一下要读的文字");
        }
    }

    // 离开可朗读页面：覆盖层让开（不挡别的应用），但保持“停止”按钮可见，点一下就能停止朗读
    private void exitReadingKeepSpeech() {
        // 只有真的在朗读时才"离开页面继续念"；没在念就直接退出点读态、按白名单收起竖条
        if (tts == null || !tts.isSpeaking()) {
            deactivate();
            return;
        }
        continueReading = true;
        scrollHold = false;
        handler.removeCallbacks(restoreTask);
        if (hardRestoreTask != null) handler.removeCallbacks(hardRestoreTask);
        setOverlayTouchable(false);
        applyState();
        setFloatVisible(true);
    }

    private void deactivate() {
        state = STATE_COLLAPSED;
        clipBypass = false;
        continueReading = false;
        catchKeyboardTap = false;
        tapOcrGen++;
        scrollHold = false;
        handler.removeCallbacks(restoreTask);
        if (hardRestoreTask != null) handler.removeCallbacks(hardRestoreTask);
        setFloatVisible(true);
        applyState();
        setOverlayTouchable(false);
        if (tts != null) {
            tts.stop();
        }
    }

    private void scheduleImeOverlayRefresh() {
        handler.removeCallbacks(imeOverlayTask);
        handler.postDelayed(imeOverlayTask, 40);
    }

    // 记录键盘位置并决定覆盖层高度：
    // - 朗读时先盖住键盘，碰一下键盘就停止朗读并让开；
    // - 没在朗读或已让开时，覆盖层只到键盘上方，键盘触摸直接交给输入法
    private void refreshImeOverlay() {
        if (overlay == null || overlayParams == null || wm == null) return;
        int foundTop = -1;
        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null) {
                int screenH = getResources().getDisplayMetrics().heightPixels;
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null) continue;
                    if (win.getType() == AccessibilityWindowInfo.TYPE_INPUT_METHOD) {
                        Rect b = new Rect();
                        win.getBoundsInScreen(b);
                        if (b.height() > 0 && b.top > 0 && b.top < screenH) {
                            if (foundTop < 0 || b.top < foundTop) foundTop = b.top;
                        }
                    }
                }
            }
        } catch (Exception e) {
        }
        imeTop = foundTop;
        int desiredHeight = WindowManager.LayoutParams.MATCH_PARENT;
        if (imeTop > 0) {
            desiredHeight = (state == STATE_ACTIVE && catchKeyboardTap)
                    ? WindowManager.LayoutParams.MATCH_PARENT : imeTop;
        }
        if (overlayParams.height != desiredHeight) {
            overlayParams.height = desiredHeight;
            try {
                wm.updateViewLayout(overlay, overlayParams);
            } catch (Exception e) {
            }
        }
    }

    private boolean isEditableNode(AccessibilityNodeInfo node) {
        if (node == null) return false;
        try {
            if (node.isEditable()) return true;
        } catch (Exception e) {
        }
        CharSequence cls = node.getClassName();
        String clsName = cls != null ? cls.toString() : "";
        return clsName.contains("EditText") || clsName.contains("AutoCompleteTextView")
                || clsName.contains("SearchAutoComplete");
    }

    // 返回 null=没点到输入框；""=点到输入框但没有可读文字；非空=输入框当前文字
    private String findEditableText(AccessibilityNodeInfo node, int x, int y) {
        if (node == null) return null;
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (!r.contains(x, y)) return null;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                String res = findEditableText(child, x, y);
                child.recycle();
                if (res != null) return res;
            }
        }
        if (isEditableNode(node)) {
            if (node.isPassword()) return "";
            CharSequence t = node.getText();
            return t != null ? t.toString() : "";
        }
        return null;
    }

    // 朗读时碰到键盘：停止朗读、让开键盘，并把这次按键补发给输入法（第一下就能正常打字）
    private void onKeyboardTapDuringReading(final float x, final float y) {
        catchKeyboardTap = false;
        if (tts != null) {
            try {
                tts.stop();
            } catch (Exception e) {
            }
        }
        // 停止后允许马上再点文字重新朗读，不被“相同文字防重复”拦住
        lastSpokenText = "";
        lastSpeakAt = 0;
        refreshImeOverlay();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    Path path = new Path();
                    path.moveTo(x, y);
                    GestureDescription.StrokeDescription stroke =
                            new GestureDescription.StrokeDescription(path, 0, 40);
                    GestureDescription gd = new GestureDescription.Builder().addStroke(stroke).build();
                    dispatchGesture(gd, null, null);
                } catch (Exception e) {
                }
            }
        }, 80);
    }

    private void setOverlayTouchable(boolean touchable) {
        if (overlay == null || overlayParams == null) return;
        if (touchable) {
            overlayParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        } else {
            overlayParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
        }
        try {
            wm.updateViewLayout(overlay, overlayParams);
        } catch (Exception e) {
        }
    }

    private void applyState() {
        if (floatBtn == null || floatBtnParams == null) return;
        if (state == STATE_COLLAPSED) {
            if (pillStyle) {
                // 收起态：“停”按钮圆的一半（22×44 半圆），中间一个小圆点
                floatBtn.setText("");
                floatBtn.setTextSize(11);
                floatBtn.setPadding(0, 0, 0, 0);
                floatBtn.setBackground(makeHeadBg(false));
                floatBtnParams.width = dp(22);
                floatBtnParams.height = dp(44);
            } else {
                floatBtn.setText("读");
                floatBtn.setTextSize(15);
                floatBtn.setPadding(dp(16), dp(12), dp(16), dp(12));
                floatBtn.setBackground(makeBg(0xB38A8A8A, 22));
                floatBtnParams.width = WindowManager.LayoutParams.WRAP_CONTENT;
                floatBtnParams.height = WindowManager.LayoutParams.WRAP_CONTENT;
            }
        } else {
            floatBtn.setText("停");
            floatBtn.setTextSize(15);
            floatBtn.setPadding(0, 0, 0, 0);
            floatBtn.setBackground(makeBg(COLOR_ON, 22));
            floatBtnParams.width = dp(44);
            floatBtnParams.height = dp(44);
        }
        snapFloatToEdge();
    }

    private void handleTap(float x, float y) {
        if (TAP_DEBUG_PANEL) {
            showTapDebugPanel(x, y);
            return;
        }
        final int gen = ++tapOcrGen;
        if (handleNodeTap(x, y)) return;
        if (debugInfo) debugToast("节点没读到文字，截屏识别");
        startTapOcr(x, y, gen);
    }

    // 当前活动窗口 + 所有覆盖在点按位置上的窗口，都找一遍文字；
    // 找到输入框或文字就处理并返回 true；都没找到返回 false 交给截屏识别兜底。
    private boolean handleNodeTap(float x, float y) {
        List<AccessibilityNodeInfo> roots = collectTapRoots(x, y);
        try {
            boolean sawRoot = false;
            for (int i = 0; i < roots.size(); i++) {
                AccessibilityNodeInfo root = roots.get(i);
                if (root == null) continue;
                sawRoot = true;
                try {
                    String editText = findEditableText(root, (int) x, (int) y);
                    if (editText != null) {
                        // 输入框只朗读，不再注入轻点去动光标/弹键盘；要编辑时点键盘或点悬浮按钮停止朗读
                        if (editText.length() > 0) {
                            if (debugInfo) debugToast("文字 EditText " + editText);
                            speak(editText);
                        }
                        return true;
                    }
                    if (findTextAndSpeak(root, (int) x, (int) y)) return true;
                } catch (Exception e) {
                }
            }
            if (!sawRoot && debugInfo) debugToast("拿不到窗口节点");
            return false;
        } finally {
            for (int i = 0; i < roots.size(); i++) {
                AccessibilityNodeInfo root = roots.get(i);
                if (root != null) {
                    try {
                        root.recycle();
                    } catch (Exception e) {
                    }
                }
            }
        }
    }

    // 收集点按位置上的窗口根节点，按窗口层级从上到下；当前活动窗口排最前
    private List<AccessibilityNodeInfo> collectTapRoots(float x, float y) {
        List<AccessibilityNodeInfo> roots = new ArrayList<AccessibilityNodeInfo>();
        int ix = (int) x;
        int iy = (int) y;

        AccessibilityNodeInfo active = null;
        try {
            active = getRootInActiveWindow();
        } catch (Exception e) {
        }
        if (active != null) {
            Rect ab = new Rect();
            boolean gotBounds = false;
            try {
                active.getBoundsInScreen(ab);
                gotBounds = ab.width() > 0 && ab.height() > 0;
            } catch (Exception e) {
            }
            if (!gotBounds || ab.contains(ix, iy)) {
                roots.add(active);
            } else {
                try {
                    active.recycle();
                } catch (Exception e) {
                }
            }
        }

        try {
            List<AccessibilityWindowInfo> windows = getWindows();
            if (windows != null && !windows.isEmpty()) {
                List<AccessibilityWindowInfo> sorted = new ArrayList<AccessibilityWindowInfo>(windows);
                try {
                    Collections.sort(sorted, new Comparator<AccessibilityWindowInfo>() {
                        @Override
                        public int compare(AccessibilityWindowInfo a, AccessibilityWindowInfo b) {
                            int la = a != null ? a.getLayer() : 0;
                            int lb = b != null ? b.getLayer() : 0;
                            return lb - la;
                        }
                    });
                } catch (Exception e) {
                }
                for (int i = 0; i < sorted.size(); i++) {
                    AccessibilityWindowInfo win = sorted.get(i);
                    if (win == null) continue;
                    Rect wb = new Rect();
                    try {
                        win.getBoundsInScreen(wb);
                    } catch (Exception e) {
                        continue;
                    }
                    if (!wb.contains(ix, iy)) continue;
                    AccessibilityNodeInfo r = null;
                    try {
                        r = win.getRoot();
                    } catch (Exception e) {
                    }
                    if (r != null) roots.add(r);
                }
            }
        } catch (Exception e) {
        }
        return roots;
    }

    // 截屏 OCR 没识别到文字时，才按原来的逻辑点下面的控件
    private void clickControlAt(float x, float y) {
        List<AccessibilityNodeInfo> roots = collectTapRoots(x, y);
        try {
            for (int i = 0; i < roots.size(); i++) {
                AccessibilityNodeInfo root = roots.get(i);
                if (root == null) continue;
                try {
                    if (findControlAndClick(root, (int) x, (int) y)) return;
                } catch (Exception e) {
                }
            }
        } finally {
            for (int i = 0; i < roots.size(); i++) {
                AccessibilityNodeInfo root = roots.get(i);
                if (root != null) {
                    try {
                        root.recycle();
                    } catch (Exception e) {
                    }
                }
            }
        }
    }

    // 截屏识别点按位置附近的文字：先裁出点按上下各一段，识别后只取点按那一行/同段换行
    private void startTapOcr(final float x, final float y, final int gen) {
        if (gen != tapOcrGen || state != STATE_ACTIVE) return;
        if (Build.VERSION.SDK_INT < 30 || ocrBusy) {
            clickControlAt(x, y);
            return;
        }
        if (tapOcrBusy) {
            if (debugInfo) debugToast("正在识别文字");
            return;
        }
        tapOcrBusy = true;
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult result) {
                    Bitmap bmp = null;
                    try {
                        HardwareBuffer hb = result.getHardwareBuffer();
                        Bitmap hbmp = Bitmap.wrapHardwareBuffer(hb, result.getColorSpace());
                        if (hbmp != null) {
                            bmp = hbmp.copy(Bitmap.Config.ARGB_8888, false);
                        }
                        try {
                            hb.close();
                        } catch (Exception e) {
                        }
                    } catch (Throwable t) {
                        bmp = null;
                    }
                    if (bmp == null) {
                        tapOcrBusy = false;
                        if (gen == tapOcrGen && state == STATE_ACTIVE) clickControlAt(x, y);
                        return;
                    }
                    int top = Math.max(0, (int) y - dp(140));
                    int bottom = Math.min(bmp.getHeight(), (int) y + dp(140));
                    Bitmap crop = null;
                    final int offY = top;
                    try {
                        if (bottom > top && bmp.getWidth() > 0) {
                            crop = Bitmap.createBitmap(bmp, 0, top, bmp.getWidth(), bottom - top);
                        }
                    } catch (Throwable t) {
                        crop = null;
                    }
                    try {
                        bmp.recycle();
                    } catch (Exception e) {
                    }
                    final Bitmap ocrBmp = crop;
                    if (ocrBmp == null) {
                        tapOcrBusy = false;
                        if (gen == tapOcrGen && state == STATE_ACTIVE) clickControlAt(x, y);
                        return;
                    }
                    final int tapX = (int) x;
                    final int tapY = (int) y - offY;
                    try {
                        final TextRecognizer rec = TextRecognition.getClient(
                                new ChineseTextRecognizerOptions.Builder().build());
                        InputImage img = InputImage.fromBitmap(ocrBmp, 0);
                        rec.process(img).addOnSuccessListener(new OnSuccessListener<Text>() {
                            @Override
                            public void onSuccess(Text text) {
                                tapOcrBusy = false;
                                try {
                                    rec.close();
                                } catch (Exception e) {
                                }
                                String s = pickTapOcrText(text, ocrBmp, tapX, tapY);
                                try {
                                    ocrBmp.recycle();
                                } catch (Exception e) {
                                }
                                if (gen != tapOcrGen || state != STATE_ACTIVE) return;
                                if (s != null && s.trim().length() > 0) {
                                    speak(s.trim());
                                } else {
                                    clickControlAt(x, y);
                                }
                            }
                        }).addOnFailureListener(new OnFailureListener() {
                            @Override
                            public void onFailure(Exception e) {
                                tapOcrBusy = false;
                                try {
                                    rec.close();
                                } catch (Exception ex) {
                                }
                                try {
                                    ocrBmp.recycle();
                                } catch (Exception ex) {
                                }
                                if (gen == tapOcrGen && state == STATE_ACTIVE) clickControlAt(x, y);
                            }
                        });
                    } catch (Throwable t) {
                        tapOcrBusy = false;
                        try {
                            ocrBmp.recycle();
                        } catch (Exception ex) {
                        }
                        if (gen == tapOcrGen && state == STATE_ACTIVE) clickControlAt(x, y);
                    }
                }

                @Override
                public void onFailure(int errorCode) {
                    tapOcrBusy = false;
                    if (gen == tapOcrGen && state == STATE_ACTIVE) clickControlAt(x, y);
                }
            });
        } catch (Throwable t) {
            tapOcrBusy = false;
            if (gen == tapOcrGen && state == STATE_ACTIVE) clickControlAt(x, y);
        }
    }

    // 取 OCR 结果里点按位置那一行，并把同一段里紧挨着、字高和字色接近的换行一起拼上
    private String pickTapOcrText(Text text, Bitmap bmp, int x, int y) {
        if (text == null || bmp == null) return "";
        Text.TextBlock bestBlock = null;
        int bestBlockIdx = -1;
        int bestLineIdx = -1;
        Rect bestBox = null;
        long bestDist = Long.MAX_VALUE;
        int pad = dp(12);
        List<Text.TextBlock> blocks = text.getTextBlocks();
        if (blocks == null) return "";
        for (int bi = 0; bi < blocks.size(); bi++) {
            Text.TextBlock blk = blocks.get(bi);
            if (blk == null) continue;
            List<Text.Line> lines = blk.getLines();
            if (lines == null) continue;
            for (int li = 0; li < lines.size(); li++) {
                Text.Line ln = lines.get(li);
                if (ln == null) continue;
                String s = ln.getText();
                Rect r = ln.getBoundingBox();
                if (s == null || s.trim().length() == 0 || r == null || r.width() <= 0 || r.height() <= 0) continue;
                int dx = 0;
                if (x < r.left) dx = r.left - x;
                else if (x > r.right) dx = x - r.right;
                int dy = 0;
                if (y < r.top) dy = r.top - y;
                else if (y > r.bottom) dy = y - r.bottom;
                if (dx <= pad && dy <= pad) {
                    long d = (long) dx * dx + (long) dy * dy;
                    if (d < bestDist) {
                        bestDist = d;
                        bestBlock = blk;
                        bestBlockIdx = bi;
                        bestLineIdx = li;
                        bestBox = new Rect(r);
                    }
                }
            }
        }
        if (bestBlock == null || bestBox == null) return "";
        List<Text.Line> lines = bestBlock.getLines();
        if (lines == null || bestLineIdx < 0 || bestLineIdx >= lines.size()) return "";
        int lineH = Math.max(1, bestBox.height());
        int tapContrast = lineContrast(bmp, bestBox);

        int start = bestLineIdx;
        Rect curBox = new Rect(bestBox);
        while (start - 1 >= 0) {
            Text.Line prev = lines.get(start - 1);
            if (!canJoinOcrLine(prev, curBox, lineH, pad, tapContrast, bmp, true)) break;
            Rect pr = prev.getBoundingBox();
            if (pr != null) curBox = new Rect(pr);
            start--;
        }
        int end = bestLineIdx;
        curBox = new Rect(bestBox);
        while (end + 1 < lines.size()) {
            Text.Line next = lines.get(end + 1);
            if (!canJoinOcrLine(next, curBox, lineH, pad, tapContrast, bmp, false)) break;
            Rect nr = next.getBoundingBox();
            if (nr != null) curBox = new Rect(nr);
            end++;
        }

        StringBuilder sb = new StringBuilder();
        for (int i = start; i <= end; i++) {
            Text.Line ln = lines.get(i);
            if (ln == null) continue;
            String s = ln.getText();
            if (s == null) continue;
            s = s.trim();
            if (s.length() == 0) continue;
            if (sb.length() > 0) {
                char last = sb.charAt(sb.length() - 1);
                char first = s.charAt(0);
                boolean cjkLast = last >= 0x4e00 && last <= 0x9fff;
                boolean cjkFirst = first >= 0x4e00 && first <= 0x9fff;
                if (!cjkLast && !cjkFirst && last != '，' && last != '。' && last != ',' && last != '-') {
                    sb.append(' ');
                }
            }
            sb.append(s);
        }
        return sb.toString();
    }

    private boolean canJoinOcrLine(Text.Line ln, Rect baseBox, int lineH, int pad,
                                   int tapContrast, Bitmap bmp, boolean above) {
        if (ln == null) return false;
        String s = ln.getText();
        Rect r = ln.getBoundingBox();
        if (s == null || s.trim().length() == 0 || r == null || r.width() <= 0 || r.height() <= 0) return false;
        if (Math.abs(r.height() - lineH) > Math.max(dp(6), lineH * 45 / 100)) return false;
        if (Math.abs(r.left - baseBox.left) > Math.max(dp(18), lineH * 2)) return false;
        int gap = above ? (baseBox.top - r.bottom) : (r.top - baseBox.bottom);
        if (gap < -dp(4) || gap > Math.max(dp(8), lineH * 90 / 100)) return false;
        // 用户名、时间地点这些灰字对比度明显比正文低，避免把用户名一起念进来
        int contrast = lineContrast(bmp, r);
        if (contrast < 110 || contrast * 100 < Math.max(110, tapContrast) * 68) return false;
        return true;
    }

    private int lineContrast(Bitmap bmp, Rect box) {
        if (bmp == null || box == null || box.width() <= 0 || box.height() <= 0) return 0;
        int left = Math.max(0, box.left);
        int top = Math.max(0, box.top);
        int right = Math.min(bmp.getWidth(), box.right);
        int bottom = Math.min(bmp.getHeight(), box.bottom);
        if (left >= right || top >= bottom) return 0;
        int step = Math.max(1, Math.min(box.width(), box.height()) / 18);
        int min = 255, max = 0;
        for (int yy = top; yy < bottom; yy += step) {
            for (int xx = left; xx < right; xx += step) {
                int px = bmp.getPixel(xx, yy);
                int lum = (299 * Color.red(px) + 587 * Color.green(px) + 114 * Color.blue(px)) / 1000;
                if (lum < min) min = lum;
                if (lum > max) max = lum;
            }
        }
        return max - min;
    }

    private void showTapDebugPanel(float x, float y) {
        final String report = buildTapDebugText(x, y);
        dismissTapDebugPanel();
        if (wm == null) return;
        setOverlayTouchable(false);

        FrameLayout outer = new FrameLayout(this);
        outer.setBackgroundColor(0x66000000);
        outer.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissTapDebugPanel();
            }
        });
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setClickable(true);
        card.setBackground(makeBg(0xF0181818, 14));
        int pad = dp(10);
        card.setPadding(pad, pad, pad, pad);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("点按诊断信息");
        title.setTextColor(Color.WHITE);
        title.setTextSize(15);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1);
        head.addView(title, tlp);
        Button copy = new Button(this);
        copy.setAllCaps(false);
        copy.setText("复制");
        copy.setTextColor(Color.WHITE);
        copy.setTextSize(13);
        copy.setMinWidth(0);
        copy.setMinHeight(0);
        copy.setPadding(dp(10), dp(4), dp(10), dp(4));
        copy.setBackground(makeBg(COLOR_ON, 12));
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                    if (cm != null) {
                        cm.setPrimaryClip(android.content.ClipData.newPlainText("tapdebug", report));
                        Toast.makeText(TapReadService.this, "已复制诊断信息", Toast.LENGTH_SHORT).show();
                    }
                } catch (Exception e) {
                }
            }
        });
        head.addView(copy);
        Button close = new Button(this);
        close.setAllCaps(false);
        close.setText("关闭");
        close.setTextColor(Color.WHITE);
        close.setTextSize(13);
        close.setMinWidth(0);
        close.setMinHeight(0);
        close.setPadding(dp(10), dp(4), dp(10), dp(4));
        close.setBackground(makeBg(0xFFB3413F, 12));
        close.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissTapDebugPanel();
            }
        });
        head.addView(close);
        card.addView(head);

        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        tv.setText(report);
        tv.setTextColor(0xFFE8E8E8);
        tv.setTextSize(11);
        tv.setTypeface(android.graphics.Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setPadding(0, dp(6), 0, dp(4));
        sv.addView(tv);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1);
        card.addView(sv, slp);

        int w = (int) (getResources().getDisplayMetrics().widthPixels * 0.94f);
        int h = (int) (getResources().getDisplayMetrics().heightPixels * 0.74f);
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(w, h, Gravity.CENTER);
        outer.addView(card, clp);
        tapDebugPanel = outer;
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        try {
            wm.addView(tapDebugPanel, lp);
        } catch (Exception e) {
            tapDebugPanel = null;
            if (state == STATE_ACTIVE) setOverlayTouchable(true);
        }
    }

    private void dismissTapDebugPanel() {
        if (tapDebugPanel != null && wm != null) {
            try {
                wm.removeView(tapDebugPanel);
            } catch (Exception e) {
            }
        }
        tapDebugPanel = null;
        if (state == STATE_ACTIVE && !hiddenByBlacklist) {
            setOverlayTouchable(true);
        }
    }

    private String buildTapDebugText(float x, float y) {
        int ix = (int) x, iy = (int) y;
        StringBuilder sb = new StringBuilder();
        sb.append("点按 (").append(ix).append(",").append(iy).append(")\n");
        sb.append("当前包 ").append(currentPkg).append("\n");
        sb.append("屏幕 ").append(getResources().getDisplayMetrics().widthPixels)
                .append("x").append(getResources().getDisplayMetrics().heightPixels).append("\n");

        AccessibilityNodeInfo active = null;
        try {
            active = getRootInActiveWindow();
        } catch (Exception e) {
        }
        if (active != null) {
            sb.append("活动窗口 pkg=").append(strOf(active.getPackageName()))
                    .append(" root=").append(strOf(active.getClassName())).append("\n");
            int[] cnt = new int[]{0};
            collectTapDebugNodes(active, ix, iy, 0, sb, cnt);
            try {
                active.recycle();
            } catch (Exception e) {
            }
        } else {
            sb.append("活动窗口 null\n");
        }

        List<AccessibilityWindowInfo> wins = null;
        try {
            wins = getWindows();
        } catch (Exception e) {
        }
        if (wins == null || wins.isEmpty()) {
            sb.append("getWindows 无窗口\n");
            return sb.toString();
        }
        List<AccessibilityWindowInfo> sorted = new ArrayList<AccessibilityWindowInfo>(wins);
        try {
            Collections.sort(sorted, new Comparator<AccessibilityWindowInfo>() {
                @Override
                public int compare(AccessibilityWindowInfo a, AccessibilityWindowInfo b) {
                    int la = a != null ? a.getLayer() : 0;
                    int lb = b != null ? b.getLayer() : 0;
                    return lb - la;
                }
            });
        } catch (Exception e) {
        }
        sb.append("窗口数 ").append(sorted.size()).append("\n");
        for (int wi = 0; wi < sorted.size(); wi++) {
            AccessibilityWindowInfo win = sorted.get(wi);
            if (win == null) continue;
            Rect wb = new Rect();
            try {
                win.getBoundsInScreen(wb);
            } catch (Exception e) {
            }
            AccessibilityNodeInfo root = null;
            try {
                root = win.getRoot();
            } catch (Exception e) {
            }
            String pkg = root != null ? strOf(root.getPackageName()) : "";
            if (getPackageName().equals(pkg)) {
                if (root != null) {
                    try {
                        root.recycle();
                    } catch (Exception e) {
                    }
                }
                continue;
            }
            sb.append("窗口 ").append(wi + 1)
                    .append(" type=").append(windowTypeName(win.getType()))
                    .append(" layer=").append(win.getLayer())
                    .append(" active=").append(win.isActive())
                    .append(" focused=").append(win.isFocused())
                    .append(" bounds=").append(rectStr(wb)).append("\n");
            if (root == null) {
                sb.append("  root=null\n");
                continue;
            }
            sb.append("  pkg=").append(pkg).append(" root=").append(strOf(root.getClassName())).append("\n");
            if (wb.contains(ix, iy)) {
                int[] cnt = new int[]{0};
                collectTapDebugNodes(root, ix, iy, 0, sb, cnt);
            } else {
                sb.append("  (点按不在窗口范围)\n");
            }
            try {
                root.recycle();
            } catch (Exception e) {
            }
        }
        return sb.toString();
    }

    private void collectTapDebugNodes(AccessibilityNodeInfo node, int x, int y, int depth,
                                      StringBuilder sb, int[] count) {
        if (node == null || count[0] > 80) return;
        Rect r = new Rect();
        try {
            node.getBoundsInScreen(r);
        } catch (Exception e) {
            return;
        }
        if (!r.contains(x, y)) return;
        String text = "";
        try {
            CharSequence t = node.getText();
            if (t != null) text = t.toString();
        } catch (Exception e) {
        }
        String desc = "";
        try {
            CharSequence d = node.getContentDescription();
            if (d != null) desc = d.toString();
        } catch (Exception e) {
        }
        boolean clickable = false, editable = false, scrollable = false;
        try {
            clickable = node.isClickable();
            editable = node.isEditable();
            scrollable = node.isScrollable();
        } catch (Exception e) {
        }
        String cls = strOf(node.getClassName());
        boolean interesting = text.length() > 0 || desc.length() > 0 || clickable || editable || depth <= 2;
        if (interesting && count[0] <= 80) {
            count[0]++;
            sb.append("  d").append(depth).append(" ").append(cls);
            String id = "";
            try {
                id = node.getViewIdResourceName();
            } catch (Exception e) {
            }
            if (id != null && id.length() > 0) sb.append(" id=").append(id);
            sb.append(" text=\"").append(cleanDebug(text)).append("\"");
            sb.append(" desc=\"").append(cleanDebug(desc)).append("\"");
            if (clickable) sb.append(" click");
            if (editable) sb.append(" edit");
            if (scrollable) sb.append(" scroll");
            sb.append(" bounds=").append(rectStr(r)).append("\n");
            if (count[0] == 80) sb.append("  ...命中节点较多，后面省略\n");
        }
        if (depth >= 24) return;
        int n = 0;
        try {
            n = node.getChildCount();
        } catch (Exception e) {
        }
        for (int i = 0; i < n && count[0] < 80; i++) {
            AccessibilityNodeInfo c = null;
            try {
                c = node.getChild(i);
            } catch (Exception e) {
            }
            if (c != null) {
                collectTapDebugNodes(c, x, y, depth + 1, sb, count);
                try {
                    c.recycle();
                } catch (Exception e) {
                }
            }
        }
    }

    private String strOf(CharSequence cs) {
        return cs == null ? "" : cs.toString();
    }

    private String cleanDebug(String s) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ');
        if (s.length() > 90) s = s.substring(0, 90) + "…";
        return s;
    }

    private String rectStr(Rect r) {
        if (r == null) return "null";
        return "[" + r.left + "," + r.top + "][" + r.right + "," + r.bottom + "]";
    }

    private String windowTypeName(int type) {
        switch (type) {
            case AccessibilityWindowInfo.TYPE_APPLICATION: return "APP";
            case AccessibilityWindowInfo.TYPE_INPUT_METHOD: return "IME";
            case AccessibilityWindowInfo.TYPE_SYSTEM: return "SYS";
            case AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY: return "A11Y";
            case AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER: return "SPLIT";
            default: return String.valueOf(type);
        }
    }

    // 统计整棵节点树里"有文字或描述"的非控件节点数量，用于排查读不出
    private int countTextNodes(AccessibilityNodeInfo node) {
        int c = 0;
        String clsName = node.getClassName() != null ? node.getClassName().toString() : "";
        if (!isControl(clsName)) {
            String text = node.getText() != null ? node.getText().toString() : "";
            if (text.length() == 0) {
                CharSequence cd = node.getContentDescription();
                if (cd != null && cd.length() > 0) text = cd.toString();
            }
            if (text.length() > 0) c = 1;
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                c += countTextNodes(child);
                child.recycle();
            }
        }
        return c;
    }

    // 第一遍：全树找文字，读到就停；找不到才交给第二遍点控件
    private boolean findTextAndSpeak(AccessibilityNodeInfo node, int x, int y) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (!r.contains(x, y)) return false;

        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean done = findTextAndSpeak(child, x, y);
                child.recycle();
                if (done) return true;
            }
        }

        CharSequence cls = node.getClassName();
        String clsName = cls != null ? cls.toString() : "";
        if (isControl(clsName)) return false;

        String text = node.getText() != null ? node.getText().toString() : "";
        if (text.length() == 0) {
            CharSequence cd = node.getContentDescription();
            if (cd != null && cd.length() > 0) text = cd.toString();
        }
        if (text.length() > 0) {
            if (debugInfo) debugToast("文字 " + shortName(clsName) + " " + text);
            speak(text);
            return true;
        }
        return false;
    }

    // 第二遍：没文字才找可点控件，正常点进去
    private boolean findControlAndClick(AccessibilityNodeInfo node, int x, int y) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (!r.contains(x, y)) return false;

        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null) {
                boolean done = findControlAndClick(child, x, y);
                child.recycle();
                if (done) return true;
            }
        }

        if (node.isClickable() || node.isCheckable()) {
            CharSequence cls = node.getClassName();
            String clsName = cls != null ? cls.toString() : "";
            if (debugInfo) debugToast("点击 " + shortName(clsName));
            try {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            } catch (Exception e) {
            }
            return true;
        }
        return false;
    }

    private void debugToast(String msg) {
        // 调试信息统一用屏幕文字显示，不再抢着念出来
        try {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
        }
    }

    private String shortName(String clsName) {
        int i = clsName.lastIndexOf('.');
        return i >= 0 ? clsName.substring(i + 1) : clsName;
    }

    private boolean isControl(String clsName) {
        return clsName.contains("Button") || clsName.contains("Switch")
                || clsName.contains("CheckBox") || clsName.contains("RadioButton")
                || clsName.contains("SeekBar") || clsName.contains("Spinner")
                || clsName.contains("ImageButton") || clsName.contains("ImageView")
                || clsName.contains("EditText") || clsName.contains("ToggleButton");
    }

    private String findTextInSubtree(AccessibilityNodeInfo node) {
        CharSequence t = node.getText();
        if (t != null && t.length() > 0) return t.toString();
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            if (c != null) {
                String r = findTextInSubtree(c);
                c.recycle();
                if (r != null) return r;
            }
        }
        return null;
    }

    private void speak(String text) {
        if (text == null || text.length() == 0) return;
        long now = SystemClock.uptimeMillis();
        // 同一段文字被连续重复触发时，不让旧的还没念完就被 FLUSH 打断重来
        if (text.equals(lastSpokenText) && now - lastSpeakAt < 700) return;
        lastSpokenText = text;
        lastSpeakAt = now;
        if (state == STATE_ACTIVE && imeTop > 0) {
            catchKeyboardTap = true;
            refreshImeOverlay();
        }
        if (tts != null && ttsReady) {
            doSpeak(text);
        } else {
            final String t = text;
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (tts != null && ttsReady) {
                        doSpeak(t);
                    } else {
                        initTts();
                    }
                }
            }, 600);
        }
    }

    // 系统 TTS 单次最多约 4000 字，超了会直接不念（返回 ERROR，不报错）。
    // 所以长文本按上限切段，第一段 FLUSH、后面 ADD 排队，听起来还是连着念。
    private void doSpeak(String text) {
        if (tts == null || !ttsReady) return;
        final int session = ++speakSession;
        int max = 3600;
        try {
            int m = TextToSpeech.getMaxSpeechInputLength();
            if (m > 500) max = Math.min(max, m - 300);
        } catch (Throwable t) {
        }
        int start = 0;
        int idx = 0;
        int n = text.length();
        while (start < n) {
            int end = Math.min(start + max, n);
            if (end < n) {
                // 尽量在换行、句号、分号、逗号、空格处断开，读起来自然
                int cut = -1;
                int from = start + (end - start) * 6 / 10;
                for (int i = end - 1; i >= from; i--) {
                    char c = text.charAt(i);
                    if (c == '\n' || c == '。' || c == '；' || c == '，' || c == ';' || c == ',' || c == '\n' || c == ' ' || c == '}' || c == ';') {
                        cut = i + 1;
                        break;
                    }
                }
                if (cut > start) end = cut;
                // 不切断代理对
                if (end < n && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            }
            String part = text.substring(start, end);
            int mode = (idx == 0) ? TextToSpeech.QUEUE_FLUSH : TextToSpeech.QUEUE_ADD;
            String uid = "tapread_" + session + "_" + idx;
            tts.speak(part, mode, null, uid);
            lastUtteranceId = uid;
            start = end;
            idx++;
            if (idx > 500) break;
        }
    }

    @Override
    public void onAccessibilityEvent(android.view.accessibility.AccessibilityEvent event) {
        if (event == null) return;
        int t = event.getEventType();
        if (t == android.view.accessibility.AccessibilityEvent.TYPE_WINDOWS_CHANGED
                || t == android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            scheduleImeOverlayRefresh();
        }
        if (t == android.view.accessibility.AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            CharSequence p = event.getPackageName();
            if (p != null) {
                String pkg = p.toString();
                if (!pkg.equals(getPackageName()) && !pkg.equals(currentPkg)) {
                    // 只有"真实应用"（桌面/有图标的应用）才切换当前应用；临时窗口一律忽略
                    if (launcherPkgs.isEmpty() || launcherPkgs.contains(pkg)) {
                        currentPkg = pkg;
                        applyBlacklist();
                    }
                }
            }
        }
        if (t == android.view.accessibility.AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            if (scrollHold) {
                if (debugInfo) debugToast("还在滚");
                onScrolled();
            }
            return;
        }
        if (!debugInfo) return;
        if (t == android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_INTERACTION_START) {
            debugToast("开始" + (state == STATE_ACTIVE ? "拦" : "放"));
        } else if (t == android.view.accessibility.AccessibilityEvent.TYPE_TOUCH_INTERACTION_END) {
            debugToast("结束");
        }
    }

    @Override
    public void onInterrupt() {
    }

    // ================= 识屏 / 翻译 =================

    private void toast(String msg) {
        try {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        } catch (Exception e) {
        }
    }

    private void showOcrButton() {
        if (wm == null) return;
        if (ocrFloatBar != null) {
            ocrFloatBar.setVisibility(View.VISIBLE);
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER);
        box.setBackground(makeBgStroke(0xFF766161, 26, 0xFFF4AAAA, 1));
        box.setPadding(dp(6), dp(4), dp(6), dp(4));
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText("翻译");
        b.setTextColor(0xFFEAE1E1);
        b.setTextSize(15);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), dp(4), dp(12), dp(4));
        b.setBackground(null);
        b.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideOcrButton();
                ocrAutoTransAfter = true;
                startScreenOcr();
            }
        });
        Button x = new Button(this);
        x.setAllCaps(false);
        x.setText("×");
        x.setTextColor(0xFFEAE1E1);
        x.setTextSize(17);
        x.setMinWidth(0);
        x.setMinHeight(0);
        x.setMinimumWidth(0);
        x.setMinimumHeight(0);
        x.setPadding(dp(10), dp(4), dp(10), dp(4));
        x.setBackground(null);
        x.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideOcrButton();
            }
        });
        box.addView(b);
        box.addView(x);
        ocrBtnParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                overlayType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT);
        ocrBtnParams.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        ocrBtnParams.x = 0;
        ocrBtnParams.y = dp(56);
        ocrBtn = b;
        ocrFloatBar = box;
        attachOcrFloatDrag(box);
        attachOcrFloatDrag(b);
        attachOcrFloatDrag(x);
        try {
            wm.addView(ocrFloatBar, ocrBtnParams);
        } catch (Exception e) {
            ocrBtn = null;
            ocrFloatBar = null;
        }
    }

    private void hideOcrButton() {
        if (ocrFloatBar != null && wm != null) {
            try {
                wm.removeView(ocrFloatBar);
            } catch (Exception e) {
            }
        }
        ocrBtn = null;
        ocrFloatBar = null;
    }

    /** 给外部（手势 App 的 ScreenOcrActivity）或屏幕上的“识屏”按钮调用：截屏 + 识别文字 */
    public void startScreenOcr() {
        if (Build.VERSION.SDK_INT < 30) {
            toast("系统版本低于 Android 11，不支持截屏识屏");
            return;
        }
        if (ocrBusy) {
            toast("正在识屏，请稍等");
            return;
        }
        ocrBusy = true;
        dismissOcrOverlay();
        hideOcrButton();
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
        try {
            takeScreenshot(Display.DEFAULT_DISPLAY, getMainExecutor(), new TakeScreenshotCallback() {
                @Override
                public void onSuccess(ScreenshotResult result) {
                    Bitmap bmp = null;
                    try {
                        HardwareBuffer hb = result.getHardwareBuffer();
                        Bitmap hbmp = Bitmap.wrapHardwareBuffer(hb, result.getColorSpace());
                        if (hbmp != null) {
                            bmp = hbmp.copy(Bitmap.Config.ARGB_8888, false);
                        }
                        try {
                            hb.close();
                        } catch (Exception e) {
                        }
                    } catch (Throwable t) {
                        bmp = null;
                    }
                    if (bmp == null) {
                        ocrBusy = false;
                        toast("截图失败");
                        return;
                    }
                    runOcr(bmp);
                }

                @Override
                public void onFailure(int errorCode) {
                    ocrBusy = false;
                    toast("截图失败（错误码 " + errorCode + "），请确认无障碍服务已重新开启");
                }
            });
        } catch (Throwable t) {
            ocrBusy = false;
            toast("截图失败：" + t);
        }
            }
        }, 320);
    }

    private void runOcr(final Bitmap bmp) {
        try {
            final TextRecognizer rec = TextRecognition.getClient(new ChineseTextRecognizerOptions.Builder().build());
            InputImage img = InputImage.fromBitmap(bmp, 0);
            rec.process(img).addOnSuccessListener(new OnSuccessListener<Text>() {
                @Override
                public void onSuccess(Text text) {
                    ocrBusy = false;
                    try {
                        rec.close();
                    } catch (Exception e) {
                    }
                    buildOcrOverlay(text, bmp);
                }
            }).addOnFailureListener(new OnFailureListener() {
                @Override
                public void onFailure(Exception e) {
                    ocrBusy = false;
                    try {
                        rec.close();
                    } catch (Exception ex) {
                    }
                    try {
                        bmp.recycle();
                    } catch (Exception ex) {
                    }
                    toast("识别失败：" + e);
                }
            });
        } catch (Throwable t) {
            ocrBusy = false;
            toast("识别失败：" + t);
        }
    }

    private void dismissOcrOverlay() {
        if (ocrOverlay != null && wm != null) {
            try {
                wm.removeView(ocrOverlay);
            } catch (Exception e) {
            }
        }
        ocrOverlay = null;
        ocrLayer = null;
        ocrSelPopup = null;
        ocrOptEngBtns = null;
        ocrOptDirBtns = null;
        ocrTransBtn = null;
        ocrEngTag = null;
        ocrDebugView = null;
        ocrDebugBox = null;
        ocrDebugMini = null;
        ocrBarView = null;
        ocrBarLp = null;
        ocrDebugMiniLp = null;
        ocrDebugScroll = null;
        // 调试记录和最小化状态都跨轮保留，只有关掉调试总开关时才清空/恢复默认
        ocrShowingDst = false;
        ocrTranslating = false;
        ocrTransGen++;
        if (ocrButtonEnabled) showOcrButton();
    }

    /** 把截屏做轻量模糊，当识屏层的背景（像小布识屏那样） */
    private Bitmap blurShot(Bitmap src) {
        try {
            int sw = src.getWidth();
            int sh = src.getHeight();
            int w1 = Math.max(1, sw / 36);
            int h1 = Math.max(1, sh / 36);
            Bitmap small = Bitmap.createScaledBitmap(src, w1, h1, true);
            Bitmap big = Bitmap.createScaledBitmap(small, sw, sh, true);
            if (small != big) small.recycle();
            return big;
        } catch (Throwable t) {
            return null;
        }
    }

    private Button ocrBarButton(String label, int textColor, View.OnClickListener l) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextColor(textColor);
        b.setTextSize(15);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setBackground(makeBg(0x00000000, 14));
        b.setOnClickListener(l);
        return b;
    }

    /**
     * 识屏文字层：自己在一张画布上按原坐标画每一行（黑底白字），
     * 字号按那一行框的大小自动缩放，保证字不会忽大忽小、也不会互相盖住。
     */
    interface SelWatcher {
        void onSelChanged(boolean hasSel, float x, float yTop, float yBottom);
    }

    private class OcrLayerView extends View {
        final java.util.List<Rect> rects = new java.util.ArrayList<Rect>();
        final java.util.List<String> src = new java.util.ArrayList<String>();
        final java.util.List<String> dst = new java.util.ArrayList<String>();
        final java.util.List<Integer> colors = new java.util.ArrayList<Integer>();
        boolean showingDst = false;
        android.widget.ImageView bgView;
        Bitmap srcBmp, dstBmp;
        float[] extraBelow;
        java.util.List<java.util.List<float[]>> lineInfo;
        java.util.List<Rect> origRects = new java.util.ArrayList<Rect>();

        void setLineInfo(java.util.List<java.util.List<float[]>> li) {
            lineInfo = li;
        }
        Layout[] layouts;
        int[] layoutWidths;
        float[] layoutSizes;
        float[] prefSizes;
        final Paint bgPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint selPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint handlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final Paint handleEdgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        final TextPaint txtPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        final RectF rf = new RectF();
        final int touchSlop;

        // 选区：从 (anchorBlock, anchorOff) 到 (focusBlock, focusOff)，按字符算
        boolean hasSel = false;
        int anchorBlock = -1, anchorOff = 0, focusBlock = -1, focusOff = 0;
        SelWatcher watcher;

        void notifySel() {
            if (watcher == null) return;
            if (!hasSel || anchorBlock < 0) {
                watcher.onSelChanged(false, 0, 0, 0);
                return;
            }
            float[] e = handleXY(0);
            int[] se = new int[4];
            selEnds(se);
            float yTop = selEdgeY(se[0], se[1], true);
            float yBot = selEdgeY(se[2], se[3], false);
            watcher.onSelChanged(true, e[0], yTop, yBot);
        }

        float downX, downY;
        int downIdx = -1;
        int mode = 0;                 // 0 无；1 长按拖动；2 拖起点手柄；3 拖终点手柄
        boolean longPressFired = false;

        final Runnable longPressTask = new Runnable() {
            @Override
            public void run() {
                if (mode == 0 && downIdx >= 0) {
                    longPressFired = true;
                    mode = 1;
                    int[] bo = charAt(downX, downY);
                    anchorBlock = downIdx;
                    anchorOff = bo != null ? bo[1] : 0;
                    focusBlock = anchorBlock;
                    focusOff = anchorOff;
                    hasSel = true;
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS);
                    invalidate();
                    notifySel();
                }
            }
        };

        OcrLayerView(Context c) {
            super(c);
            setFocusable(false);
            touchSlop = android.view.ViewConfiguration.get(c).getScaledTouchSlop();
            strokePaint.setStyle(Paint.Style.STROKE);
            strokePaint.setStrokeWidth(dp(1));
            strokePaint.setColor(0x33FFFFFF);
            handlePaint.setStyle(Paint.Style.FILL);
            handleEdgePaint.setStyle(Paint.Style.STROKE);
            handleEdgePaint.setStrokeWidth(dp(2));
            handleEdgePaint.setColor(0xFFFFFFFF);
        }

        void setData(java.util.List<Rect> r, java.util.List<String> s,
                     java.util.List<Integer> cols, java.util.List<Float> sizes) {
            colors.clear();
            if (cols != null) colors.addAll(cols);
            rects.clear();
            rects.addAll(r);
            origRects.clear();
            for (int i = 0; i < r.size(); i++) origRects.add(new Rect(r.get(i)));
            src.clear();
            src.addAll(s);
            dst.clear();
            for (int i = 0; i < s.size(); i++) dst.add(null);
            layouts = new Layout[s.size()];
            layoutWidths = new int[s.size()];
            layoutSizes = new float[s.size()];
            prefSizes = new float[s.size()];
            for (int i = 0; i < s.size(); i++) {
                prefSizes[i] = sizes != null && i < sizes.size() && sizes.get(i) != null ? sizes.get(i) : 0f;
            }
            hasSel = false;
            anchorBlock = -1;
            focusBlock = -1;
        }

        void clearLayouts() {
            if (layouts != null) {
                for (int i = 0; i < layouts.length; i++) layouts[i] = null;
            }
        }

        String textAt(int i) {
            if (showingDst && i < dst.size() && dst.get(i) != null) return dst.get(i);
            return i < src.size() ? src.get(i) : "";
        }

        private Layout makeLayout(String text, int width, int height, float size) {
            txtPaint.setTextSize(size);
            if (Build.VERSION.SDK_INT >= 23) {
                return StaticLayout.Builder.obtain(text, 0, text.length(), txtPaint, Math.max(1, width))
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setIncludePad(false)
                        .setLineSpacing(0f, 1.0f)
                        .build();
            } else {
                return new StaticLayout(text, txtPaint, Math.max(1, width),
                        Layout.Alignment.ALIGN_NORMAL, 1.0f, 0f, false);
            }
        }

        private float fitSize(float pref, String text, int w, int h, boolean allowShrink, float extra) {
            if (pref <= 0f) pref = Math.max(10f, h * 0.855f);
            // 原文：字号固定等于原文字大小，绝不缩小
            if (!allowShrink) return pref;
            // 译文：先看不缩字号能不能往下面空隙排；排得下就不缩，排不下再在块内缩
            int roomH = (int) (h + Math.max(0f, extra));
            if (makeLayout(text, w, h, pref).getHeight() <= roomH) return pref;
            int maxH = (int) (h * 1.05f + 2f);
            float hi = pref;
            if (makeLayout(text, w, h, hi).getHeight() <= maxH) return hi;
            float lo = Math.max(8f, pref * 0.40f);
            float best = lo;
            for (int k = 0; k < 12; k++) {
                float mid = (lo + hi) / 2f;
                if (makeLayout(text, w, h, mid).getHeight() <= maxH) { best = mid; lo = mid; }
                else hi = mid;
            }
            return best;
        }

        Layout layoutFor(int i) {
            if (layouts == null || i < 0 || i >= rects.size() || i >= layouts.length) return null;
            if (layouts[i] != null) return layouts[i];
            Rect r = rects.get(i);
            String text = textAt(i);
            if (text == null) text = "";
            int padX = dp(3), padY = dp(1);
            int w = Math.max(1, r.width() - padX * 2);
            int h = Math.max(1, r.height() - padY * 2);
            float pref = prefSizes != null && i < prefSizes.length ? prefSizes[i] : 0f;
            float extra = extraBelow != null && i < extraBelow.length ? extraBelow[i] : 0f;
            float size = fitSize(pref, text, w, h, showingDst, extra);
            layoutWidths[i] = w;
            layoutSizes[i] = size;
            layouts[i] = makeLayout(text, w, h, size);
            return layouts[i];
        }

        void selEnds(int[] e) {
            int a = anchorBlock, ao = anchorOff, b = focusBlock, bo = focusOff;
            if (a < 0) { a = 0; ao = 0; }
            if (b < 0) { b = a; bo = ao; }
            if (a > b || (a == b && ao > bo)) {
                int t = a; a = b; b = t;
                t = ao; ao = bo; bo = t;
            }
            e[0] = a; e[1] = ao; e[2] = b; e[3] = bo;
        }

        /** 第 i 块被选中的字符范围 [from, to)，没被选中返回 null */
        int[] rangeFor(int i) {
            if (!hasSel || anchorBlock < 0 || focusBlock < 0) return null;
            int[] e = new int[4];
            selEnds(e);
            if (i < e[0] || i > e[2]) return null;
            String t = textAt(i);
            int len = t == null ? 0 : t.length();
            int f = (i == e[0]) ? Math.max(0, Math.min(e[1], len)) : 0;
            int tt = (i == e[2]) ? Math.max(0, Math.min(e[3], len)) : len;
            if (f > tt) {
                int x = f; f = tt; tt = x;
            }
            if (f == tt) return null;
            return new int[]{f, tt};
        }

        /** 选区起点/终点所在行的上边或下边 y */
        float selEdgeY(int b, int off, boolean top) {
            if (b < 0 || b >= rects.size()) return 0f;
            Rect r = rects.get(b);
            int padY = dp(1);
            if (!showingDst && lineInfo != null && b < lineInfo.size()) {
                java.util.List<float[]> ls = lineInfo.get(b);
                if (ls != null && !ls.isEmpty()) {
                    float[] pick = top ? ls.get(0) : ls.get(ls.size() - 1);
                    for (float[] ln : ls) {
                        int st = (int) ln[4], en = (int) ln[5];
                        if (top ? (off >= st && off < en) : (off > st && off <= en)) {
                            pick = ln;
                            break;
                        }
                    }
                    return top ? pick[1] : pick[3];
                }
            }
            Layout l = layoutFor(b);
            if (l != null) {
                int len = l.getText().length();
                int o = Math.max(0, Math.min(off, len));
                int line = top ? l.getLineForOffset(o) : l.getLineForOffset(Math.max(0, o - 1));
                return r.top + padY + (top ? l.getLineTop(line) : l.getLineBottom(line));
            }
            return top ? r.top : r.bottom;
        }

        float[] handleXY(int which) {
            int[] e = new int[4];
            selEnds(e);
            int b = which == 0 ? e[0] : e[2];
            int off = which == 0 ? e[1] : e[3];
            if (b < 0 || b >= rects.size()) return new float[]{0f, 0f};
            Rect r = rects.get(b);
            int padX = dp(3), padY = dp(1);
            float x = r.left + padX;
            float y = r.bottom;
            float[] tmpXY = new float[2];
            if (!showingDst && srcLineXY(b, off, tmpXY)) {
                return new float[]{tmpXY[0], tmpXY[1] + dp(4)};
            }
            Layout l = layoutFor(b);
            if (l != null) {
                int len = l.getText().length();
                off = Math.max(0, Math.min(off, len));
                int line = l.getLineForOffset(off);
                x = r.left + padX + l.getPrimaryHorizontal(off);
                y = r.top + padY + l.getLineBottom(line);
            }
            return new float[]{x, y + dp(4)};
        }

        private boolean drawSrcLineSel(Canvas canvas, int i, int[] rg) {
            if (lineInfo == null || i >= lineInfo.size()) return false;
            java.util.List<float[]> ls = lineInfo.get(i);
            if (ls == null || ls.isEmpty()) return false;
            selPaint.setColor(0x332A9D92);
            boolean any = false;
            for (float[] ln : ls) {
                int st = (int) ln[4], en = (int) ln[5];
                int lo = Math.max(rg[0], st);
                int hi = Math.min(rg[1], en);
                if (lo >= hi) continue;
                float w = ln[2] - ln[0];
                int len = Math.max(1, en - st);
                float x0 = ln[0] + w * (lo - st) / len;
                float x1 = ln[0] + w * (hi - st) / len;
                rf.set(x0 - dp(1), ln[1], Math.max(x1 + dp(1), x0 + dp(2)), ln[3]);
                canvas.drawRoundRect(rf, dp(3), dp(3), selPaint);
                any = true;
            }
            return any;
        }

        private boolean srcLineXY(int b, int off, float[] out) {
            if (lineInfo == null || b < 0 || b >= lineInfo.size()) return false;
            java.util.List<float[]> ls = lineInfo.get(b);
            if (ls == null || ls.isEmpty()) return false;
            float[] pick = ls.get(ls.size() - 1);
            for (float[] ln : ls) {
                int st = (int) ln[4], en = (int) ln[5];
                if (off >= st && off < en) { pick = ln; break; }
            }
            int st = (int) pick[4], en = (int) pick[5];
            float w = pick[2] - pick[0];
            int len = Math.max(1, en - st);
            int o = Math.max(st, Math.min(off, en));
            out[0] = pick[0] + w * (o - st) / len;
            out[1] = pick[3];
            return true;
        }

        private void drawHandle(Canvas canvas, float x, float y) {
            // 水滴固定不闪：青色主体 + 白内边 + 深色外边，任何底色都清楚又不晃眼
            float r = dp(13);
            float cy = y + dp(15);
            RectF oval = new RectF(x - r, cy - r, x + r, cy + r);
            float a0 = 170f, a1 = 10f;
            float sx0 = x + r * (float) Math.cos(Math.toRadians(a0));
            float sy0 = cy + r * (float) Math.sin(Math.toRadians(a0));
            float ex0 = x + r * (float) Math.cos(Math.toRadians(a1));
            float ey0 = cy + r * (float) Math.sin(Math.toRadians(a1));
            Path p = new Path();
            p.moveTo(x, y);
            p.quadTo(x - r * 0.55f, y + (cy - y) * 0.45f, sx0, sy0);
            p.arcTo(oval, a0, a1 - a0, false); // 负角度经过圆底，画出饱满圆肚
            p.quadTo(x + r * 0.55f, y + (cy - y) * 0.45f, x, y);
            p.close();
            handlePaint.setColor(0xFF4FD3C4);
            canvas.drawPath(p, handlePaint);
            // 外层深色描边
            handleEdgePaint.setColor(0xFF111111);
            handleEdgePaint.setStrokeWidth(dp(4));
            canvas.drawPath(p, handleEdgePaint);
            // 内层白色描边
            handleEdgePaint.setColor(0xFFFFFFFF);
            handleEdgePaint.setStrokeWidth(dp(2));
            canvas.drawPath(p, handleEdgePaint);
            // 只有尖端上方的小竖条黑白交替闪（约 0.6 秒一次）
            boolean whitePhase = ((android.os.SystemClock.uptimeMillis() / 600L) % 2L) == 0L;
            int fill = whitePhase ? 0xFFFFFFFF : 0xFF111111;
            int edge = whitePhase ? 0xFF111111 : 0xFFFFFFFF;
            float w = dp(4);
            float bt = y - dp(30), bb = y - dp(2);
            RectF br = new RectF(x - w / 2f, bt, x + w / 2f, bb);
            handlePaint.setColor(fill);
            canvas.drawRoundRect(br, w / 2f, w / 2f, handlePaint);
            handleEdgePaint.setColor(edge);
            handleEdgePaint.setStrokeWidth(dp(1));
            canvas.drawRoundRect(br, w / 2f, w / 2f, handleEdgePaint);
            handleEdgePaint.setStrokeWidth(dp(2));
            handleEdgePaint.setColor(0xFFFFFFFF);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float rad = dp(4);
            int n = rects.size();
            for (int i = 0; i < n; i++) {
                Rect r = rects.get(i);
                String text = textAt(i);
                if (text == null) text = "";
                Layout l = layoutFor(i);
                int[] rg = rangeFor(i);
                int tc = i < colors.size() && colors.get(i) != null ? colors.get(i) : 0xFFFFFFFF;

                int padX = dp(3), padY = dp(1);
                if (!showingDst && rg != null && drawSrcLineSel(canvas, i, rg)) {
                    // 原文模式：高亮按 OCR 原始行框画，不画字
                }
                if (text.length() > 0 && l != null) {
                    txtPaint.setColor(tc);
                    canvas.save();
                    canvas.translate(r.left + padX, r.top + padY);
                    if (rg != null && showingDst) {
                        // 选中不给日夜分色，统一用中间色做底，只换底、字色保持原样
                        selPaint.setColor(0x332A9D92);
                        for (int ln = 0; ln < l.getLineCount(); ln++) {
                            int ls = l.getLineStart(ln);
                            int le = l.getLineEnd(ln);
                            int lo = Math.max(rg[0], ls);
                            int hi = Math.min(rg[1], le);
                            if (lo >= hi) continue;
                            float x0 = l.getPrimaryHorizontal(lo);
                            float x1 = l.getPrimaryHorizontal(hi);
                            float top = l.getLineTop(ln);
                            float bot = l.getLineBottom(ln);
                            rf.set(x0 - dp(1), top, x1 + dp(1), bot);
                            canvas.drawRoundRect(rf, dp(3), dp(3), selPaint);
                        }
                    }
                    if (showingDst) l.draw(canvas);
                    canvas.restore();
                }
            }
            if (hasSel && anchorBlock >= 0) {
                float[] s = handleXY(0);
                float[] e = handleXY(1);
                drawHandle(canvas, s[0], s[1]);
                if (Math.abs(s[0] - e[0]) > dp(2) || Math.abs(s[1] - e[1]) > dp(2)) {
                    drawHandle(canvas, e[0], e[1]);
                }
                postInvalidateOnAnimation();
            }
        }

        boolean isInteractive(float x, float y) {
            if (hit(x, y) >= 0) return true;
            if (hasSel && anchorBlock >= 0) {
                float[] s0 = handleXY(0);
                float[] e0 = handleXY(1);
                float rr = dp(36) * dp(36);
                float ds = (x - s0[0]) * (x - s0[0]) + (y - s0[1]) * (y - s0[1]);
                float de = (x - e0[0]) * (x - e0[0]) + (y - e0[1]) * (y - e0[1]);
                if (ds <= rr || de <= rr) return true;
            }
            return false;
        }

        private int hit(float x, float y) {
            for (int i = rects.size() - 1; i >= 0; i--) {
                Rect r = rects.get(i);
                if (x >= r.left && x <= r.right && y >= r.top && y <= r.bottom) return i;
            }
            return -1;
        }

        int nearestIdx(float x, float y) {
            int idx = hit(x, y);
            if (idx >= 0) return idx;
            float best = Float.MAX_VALUE;
            for (int i = 0; i < rects.size(); i++) {
                Rect r = rects.get(i);
                float dx = x < r.left ? r.left - x : (x > r.right ? x - r.right : 0);
                float dy = y < r.top ? r.top - y : (y > r.bottom ? y - r.bottom : 0);
                float d = dx * dx + dy * dy;
                if (d < best) {
                    best = d;
                    idx = i;
                }
            }
            return idx;
        }

        /** 手指位置对应的（块号, 字符位置） */
        int[] charAt(float x, float y) {
            int b = nearestIdx(x, y);
            if (b < 0) return null;
            if (!showingDst && lineInfo != null && b < lineInfo.size()) {
                java.util.List<float[]> ls = lineInfo.get(b);
                if (ls != null && !ls.isEmpty()) {
                    float[] best = ls.get(0);
                    float bd = Float.MAX_VALUE;
                    for (float[] ln : ls) {
                        float cy = (ln[1] + ln[3]) / 2f;
                        float d = Math.abs(y - cy) + Math.abs(x - (ln[0] + ln[2]) / 2f) * 0.15f;
                        if (d < bd) { bd = d; best = ln; }
                    }
                    int st = (int) best[4], en = (int) best[5];
                    float w = Math.max(1f, best[2] - best[0]);
                    float frac = (x - best[0]) / w;
                    if (frac < 0f) frac = 0f;
                    if (frac > 1f) frac = 1f;
                    int off = st + Math.round(frac * (en - st));
                    if (off < st) off = st;
                    if (off > en) off = en;
                    return new int[]{b, off};
                }
            }
            Rect r = rects.get(b);
            Layout l = layoutFor(b);
            if (l == null) return new int[]{b, 0};
            int padX = dp(3), padY = dp(1);
            float lx = x - (r.left + padX);
            float ly = y - (r.top + padY);
            if (lx < 0) return new int[]{b, 0};
            if (ly < 0) ly = 0;
            if (ly > l.getHeight()) ly = l.getHeight();
            if (lx > layoutWidths[b]) lx = layoutWidths[b];
            int line = l.getLineForVertical((int) ly);
            int off = l.getOffsetForHorizontal(line, lx);
            int len = l.getText().length();
            if (off < 0) off = 0;
            if (off > len) off = len;
            return new int[]{b, off};
        }

        private int handleAt(float x, float y) {
            if (!hasSel || anchorBlock < 0) return 0;
            float[] s = handleXY(0);
            float[] e = handleXY(1);
            float rr = dp(38) * dp(38);
            float sy = s[1] + dp(15), ey = e[1] + dp(15);
            float ds = (x - s[0]) * (x - s[0]) + (y - sy) * (y - sy);
            float de = (x - e[0]) * (x - e[0]) + (y - ey) * (y - ey);
            if (ds <= rr && ds <= de) return 2;
            if (de <= rr) return 3;
            return 0;
        }

        void selectAll() {
            if (rects.isEmpty()) return;
            hasSel = true;
            anchorBlock = 0;
            anchorOff = 0;
            focusBlock = rects.size() - 1;
            focusOff = textAt(focusBlock).length();
            invalidate();
            notifySel();
        }

        void clearSelection() {
            hasSel = false;
            invalidate();
            notifySel();
        }

        void collapseSelectionToBlocks() {
            if (!hasSel || anchorBlock < 0) return;
            int[] e = new int[4];
            selEnds(e);
            anchorBlock = e[0];
            anchorOff = 0;
            focusBlock = e[2];
            focusOff = textAt(e[2]).length();
        }

        void setShowingDst(boolean b) {
            collapseSelectionToBlocks();
            showingDst = b;
            if (bgView != null) {
                Bitmap bm = b ? dstBmp : srcBmp;
                if (bm != null) bgView.setImageBitmap(bm);
            }
            clearLayouts();
            invalidate();
            notifySel();
        }

        private void restoreRects() {
            rects.clear();
            for (int i = 0; i < origRects.size(); i++) rects.add(new Rect(origRects.get(i)));
        }

        /** 译文整页重排：保持原字号，按顺序往下排，后段自动让位；顶到底才缩该段字号 */
        private void reflowDst() {
            int n = origRects.size();
            if (n == 0) return;
            rects.clear();
            for (int i = 0; i < n; i++) rects.add(new Rect(origRects.get(i)));
            java.util.List<Integer> ord = new java.util.ArrayList<Integer>();
            for (int i = 0; i < n; i++) ord.add(i);
            java.util.Collections.sort(ord, new java.util.Comparator<Integer>() {
                @Override
                public int compare(Integer a, Integer b) {
                    int d = origRects.get(a).top - origRects.get(b).top;
                    if (d != 0) return d;
                    return origRects.get(a).left - origRects.get(b).left;
                }
            });
            int padX = dp(3), padY = dp(1);
            int screenBottom = getResources().getDisplayMetrics().heightPixels - dp(10);
            int prevBottom = -1;
            int gapOrig = dp(8);
            for (int k = 0; k < ord.size(); k++) {
                int idx = ord.get(k);
                Rect o = origRects.get(idx);
                String text = textAt(idx);
                if (text == null) text = "";
                int w = Math.max(1, o.width() - padX * 2);
                float pref = prefSizes != null && idx < prefSizes.length && prefSizes[idx] > 0f
                        ? prefSizes[idx] : Math.max(10f, o.height() * 0.855f);
                int top = o.top;
                if (prevBottom >= 0) top = Math.max(o.top, prevBottom + gapOrig);
                int maxH = Math.max(o.height(), screenBottom - top);
                float size = pref;
                Layout l = makeLayout(text, w, maxH, size);
                if (text.length() > 0 && l.getHeight() + padY * 2 > maxH) {
                    float lo = Math.max(8f, pref * 0.40f), hi = pref;
                    float best = lo;
                    for (int t = 0; t < 12; t++) {
                        float mid = (lo + hi) / 2f;
                        Layout lm = makeLayout(text, w, maxH, mid);
                        if (lm.getHeight() + padY * 2 <= maxH) { best = mid; lo = mid; }
                        else hi = mid;
                    }
                    size = best;
                    l = makeLayout(text, w, maxH, size);
                }
                int nh = Math.max(o.height(), l.getHeight() + padY * 2);
                Rect nr = new Rect(o.left, top, o.right, top + nh);
                rects.set(idx, nr);
                layouts[idx] = l;
                layoutWidths[idx] = w;
                layoutSizes[idx] = size;
                prevBottom = nr.bottom;
                // 记录到下一块的原始段间空隙
                int nextTop = Integer.MAX_VALUE;
                for (int j = 0; j < n; j++) {
                    int jt = origRects.get(j).top;
                    if (jt > o.top && jt < nextTop) nextTop = jt;
                }
                if (nextTop != Integer.MAX_VALUE) {
                    gapOrig = Math.max(dp(6), Math.min(dp(60), nextTop - o.bottom));
                } else {
                    gapOrig = dp(8);
                }
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent ev) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                downX = ev.getX();
                downY = ev.getY();
                downIdx = hit(downX, downY);
                longPressFired = false;
                int hand = handleAt(downX, downY);
                if (hand != 0) {
                    int[] e = new int[4];
                    selEnds(e);
                    mode = hand;
                    if (hand == 2) {
                        anchorBlock = e[2];
                        anchorOff = e[3];
                        focusBlock = e[0];
                        focusOff = e[1];
                    } else {
                        anchorBlock = e[0];
                        anchorOff = e[1];
                        focusBlock = e[2];
                        focusOff = e[3];
                    }
                } else {
                    removeCallbacks(longPressTask);
                    if (downIdx >= 0) postDelayed(longPressTask, 350);
                    mode = 0;
                }
                return true;
            }
            if (action == MotionEvent.ACTION_MOVE) {
                if (mode != 0) {
                    int[] bo = charAt(ev.getX(), ev.getY());
                    if (bo != null && (bo[0] != focusBlock || bo[1] != focusOff)) {
                        focusBlock = bo[0];
                        focusOff = bo[1];
                        invalidate();
                        notifySel();
                    }
                    return true;
                }
                float dx = ev.getX() - downX;
                float dy = ev.getY() - downY;
                if (dx * dx + dy * dy > touchSlop * touchSlop) removeCallbacks(longPressTask);
                return true;
            }
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                removeCallbacks(longPressTask);
                if (action == MotionEvent.ACTION_UP && mode == 0 && !longPressFired) {
                    float dx = ev.getX() - downX;
                    float dy = ev.getY() - downY;
                    if (dx * dx + dy * dy <= touchSlop * touchSlop && downIdx >= 0) {
                        String t = textAt(downIdx);
                        int[] e = new int[4];
                        selEnds(e);
                        boolean same = hasSel && e[0] == downIdx && e[2] == downIdx
                                && e[1] == 0 && e[3] == (t == null ? 0 : t.length());
                        if (same) {
                            hasSel = false;
                        } else {
                            hasSel = true;
                            anchorBlock = downIdx;
                            anchorOff = 0;
                            focusBlock = downIdx;
                            focusOff = t == null ? 0 : t.length();
                        }
                        invalidate();
                        notifySel();
                    }
                } else if (action == MotionEvent.ACTION_UP && mode == 1 && longPressFired) {
                    int[] e = new int[4];
                    selEnds(e);
                    if (e[0] == e[2] && e[1] == e[3]) {
                        // 长按没拖动：直接选中这一整块
                        String t = textAt(anchorBlock);
                        anchorOff = 0;
                        focusOff = t == null ? 0 : t.length();
                        focusBlock = anchorBlock;
                        invalidate();
                        notifySel();
                    }
                } else if (action == MotionEvent.ACTION_CANCEL && mode == 1) {
                    int[] e = new int[4];
                    selEnds(e);
                    if (e[0] == e[2] && e[1] == e[3]) {
                        hasSel = false;
                        notifySel();
                    }
                }
                mode = 0;
                return true;
            }
            return true;
        }
    }

    /** 用文字框外圈的颜色把原字抹掉，并返回每块应该用的字色（浅底用深字、深底用白字） */
    private java.util.List<Integer> eraseTextRegions(Bitmap bmp, java.util.List<Rect> boxes) {
        java.util.List<Integer> out = new java.util.ArrayList<Integer>();
        if (bmp == null) {
            for (int i = 0; i < boxes.size(); i++) out.add(0xFFFFFFFF);
            return out;
        }
        int bw = bmp.getWidth(), bh = bmp.getHeight();
        Canvas c = new Canvas(bmp);
        Paint fp = new Paint();
        fp.setStyle(Paint.Style.FILL);
        int[] offs = {3, 7, 11};
        for (int i = 0; i < boxes.size(); i++) {
            Rect r = boxes.get(i);
            int[] rv = new int[24], gv = new int[24], bv = new int[24];
            int n = 0;
            for (int off : offs) {
                for (int k = 1; k <= 3 && n < 24; k++) {
                    int x = r.left + (r.width() * k) / 4;
                    int y1 = r.top - off, y2 = r.bottom + off;
                    if (x >= 0 && x < bw) {
                        if (y1 >= 0 && y1 < bh && n < 24) {
                            int px = bmp.getPixel(x, y1);
                            rv[n] = Color.red(px); gv[n] = Color.green(px); bv[n] = Color.blue(px); n++;
                        }
                        if (y2 >= 0 && y2 < bh && n < 24) {
                            int px = bmp.getPixel(x, y2);
                            rv[n] = Color.red(px); gv[n] = Color.green(px); bv[n] = Color.blue(px); n++;
                        }
                    }
                }
                int yy = r.top + r.height() / 2;
                int[] xs = {r.left - off, r.right + off};
                for (int x : xs) {
                    if (x >= 0 && x < bw && yy >= 0 && yy < bh && n < 24) {
                        int px = bmp.getPixel(x, yy);
                        rv[n] = Color.red(px); gv[n] = Color.green(px); bv[n] = Color.blue(px); n++;
                    }
                }
            }
            int sr = 0, sg = 0, sb = 0;
            if (n > 0) {
                java.util.Arrays.sort(rv, 0, n);
                java.util.Arrays.sort(gv, 0, n);
                java.util.Arrays.sort(bv, 0, n);
                sr = rv[n / 2];
                sg = gv[n / 2];
                sb = bv[n / 2];
            }
            int col = Color.rgb(sr, sg, sb);
            int lum = (int) (0.299 * sr + 0.587 * sg + 0.114 * sb);
            out.add(lum > 150 ? 0xFF1A1A1A : 0xFFFFFFFF);
            fp.setColor(col);
            Rect e = new Rect(r.left - 2, r.top - 2, r.right + 2, r.bottom + 2);
            e.intersect(0, 0, bw, bh);
            if (e.left < e.right && e.top < e.bottom) c.drawRect(e, fp);
        }
        return out;
    }

    /** 识屏结果直接按原位置盖在屏幕上（模糊背景 + 黑底白字），可点选、全选、复制、原位翻译 */
    private void buildOcrOverlay(Text text, Bitmap shot) {
        if (wm == null) {
            try {
                shot.recycle();
            } catch (Exception e) {
            }
            return;
        }
        final java.util.List<String> texts = new java.util.ArrayList<String>();
        final java.util.List<Rect> rects = new java.util.ArrayList<Rect>();
        final java.util.List<Float> lineHts = new java.util.ArrayList<Float>();
        final java.util.List<java.util.List<Rect>> lineBoxes = new java.util.ArrayList<java.util.List<Rect>>();
        final java.util.List<java.util.List<Integer>> lineStarts = new java.util.ArrayList<java.util.List<Integer>>();
        if (text != null) {
            java.util.List<Text.TextBlock> blocks = text.getTextBlocks();
            if (blocks != null) {
                for (int bi = 0; bi < blocks.size(); bi++) {
                    Text.TextBlock blk = blocks.get(bi);
                    java.util.List<Text.Line> lines = blk.getLines();
                    if (lines == null || lines.isEmpty()) continue;
                    StringBuilder para = new StringBuilder();
                    Rect u = null;
                    float lhSum = 0;
                    int lhN = 0;
                    java.util.List<Rect> blkBoxes = new java.util.ArrayList<Rect>();
                    java.util.List<Integer> blkStarts = new java.util.ArrayList<Integer>();
                    for (int li = 0; li < lines.size(); li++) {
                        Text.Line ln = lines.get(li);
                        String s = ln.getText();
                        Rect r = ln.getBoundingBox();
                        if (s == null || s.trim().length() == 0 || r == null || r.width() <= 0 || r.height() <= 0) continue;
                        // 图标上的字跟正文之间有明显空隙时剥掉
                        try {
                            java.util.List<Text.Element> els = ln.getElements();
                            if (els != null && els.size() >= 2) {
                                int lh0 = Math.max(1, r.height());
                                int gapTh = Math.max(18, (int) (lh0 * 0.45f));
                                for (int k = 1; k < els.size(); k++) {
                                    Rect ra = els.get(k - 1).getBoundingBox();
                                    Rect rb = els.get(k).getBoundingBox();
                                    if (ra == null || rb == null) continue;
                                    int gap = rb.left - ra.right;
                                    if (gap >= gapTh && ra.left <= r.left + lh0) {
                                        StringBuilder pre = new StringBuilder();
                                        for (int q = 0; q < k; q++) {
                                            String qt = els.get(q).getText();
                                            if (qt != null) pre.append(qt);
                                        }
                                        String raw = s;
                                        String pstr = pre.toString();
                                        int idx = raw.indexOf(pstr);
                                        String rest;
                                        if (idx >= 0 && idx <= 3 && pstr.length() > 0) {
                                            rest = raw.substring(idx + pstr.length()).trim();
                                        } else {
                                            rest = raw.length() > k ? raw.substring(k).trim() : "";
                                        }
                                        if (rest.length() > 0) {
                                            s = rest;
                                            r = new Rect(rb.left, r.top, r.right, r.bottom);
                                        }
                                        break;
                                    }
                                }
                            }
                        } catch (Throwable t) {
                        }
                        s = s.trim();
                        if (para.length() > 0) {
                            char last = para.charAt(para.length() - 1);
                            char first = s.charAt(0);
                            boolean cjkLast = last >= 0x4e00 && last <= 0x9fff;
                            boolean cjkFirst = first >= 0x4e00 && first <= 0x9fff;
                            if (!cjkLast && !cjkFirst && last != '-' && last != '，' && last != '。' && last != ',') {
                                para.append(' ');
                            }
                        }
                        blkStarts.add(para.length());
                        blkBoxes.add(new Rect(r));
                        para.append(s);
                        if (u == null) u = new Rect(r);
                        else u.union(r);
                        lhSum += r.height();
                        lhN++;
                    }
                    if (u != null && para.length() > 0) {
                        texts.add(para.toString());
                        rects.add(u);
                        lineHts.add(lhN > 0 ? lhSum / lhN : (float) u.height());
                        lineBoxes.add(blkBoxes);
                        lineStarts.add(blkStarts);
                    }
                }
            }
        }
        if (texts.isEmpty()) {
            try {
                shot.recycle();
            } catch (Exception e) {
            }
            toast("没识别到文字");
            return;
        }
        dismissOcrOverlay();

        int imgW = shot.getWidth();
        int imgH = shot.getHeight();
        Bitmap base = null;
        Bitmap origBmp = null;
        try {
            origBmp = shot.copy(Bitmap.Config.ARGB_8888, true);
            base = shot.copy(Bitmap.Config.ARGB_8888, true);
        } catch (Throwable t) {
        }
        try {
            shot.recycle();
        } catch (Exception e) {
        }
        java.util.List<Integer> textColors = eraseTextRegions(base, rects);
        int sw = getResources().getDisplayMetrics().widthPixels;
        int sh = getResources().getDisplayMetrics().heightPixels;
        float sx = imgW > 0 ? (float) sw / imgW : 1f;
        float sy = imgH > 0 ? (float) sh / imgH : 1f;

        final int edgeZone = dp(24);
        final int edgeDist = dp(24);
        final View[] barRef = new View[1];
        final OcrLayerView[] layerRef = new OcrLayerView[1];
        final View[] popupRef = new View[1];
        final View[] optRef = new View[1];
        FrameLayout root = new FrameLayout(this) {
            @Override
            public boolean dispatchKeyEvent(android.view.KeyEvent event) {
                if (event.getKeyCode() == android.view.KeyEvent.KEYCODE_BACK
                        || event.getKeyCode() == android.view.KeyEvent.KEYCODE_ESCAPE) {
                    if (event.getAction() == android.view.KeyEvent.ACTION_UP) dismissOcrOverlay();
                    return true;
                }
                return super.dispatchKeyEvent(event);
            }
            float ex0, ey0, dx0, dy0;
            boolean edge, pass;
            long edgeT;
            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                if (ev.getActionMasked() != MotionEvent.ACTION_DOWN) return false;
                float x = ev.getX(), y = ev.getY();
                edge = (x <= edgeZone || x >= getWidth() - edgeZone);
                ex0 = x;
                ey0 = y;
                dx0 = x;
                dy0 = y;
                edgeT = System.currentTimeMillis();
                View barV = barRef[0];
                boolean onBar = barV != null && barV.getVisibility() == View.VISIBLE
                        && x >= barV.getLeft() && x <= barV.getRight()
                        && y >= barV.getTop() && y <= barV.getBottom();
                boolean onText = layerRef[0] != null && layerRef[0].isInteractive(x, y);
                View popV = popupRef[0];
                boolean onPop = popV != null && popV.getVisibility() == View.VISIBLE
                        && x >= popV.getX() && x <= popV.getX() + popV.getWidth()
                        && y >= popV.getY() && y <= popV.getY() + popV.getHeight();
                View optV = optRef[0];
                boolean onOpt = optV != null && optV.getVisibility() == View.VISIBLE
                        && x >= optV.getX() && x <= optV.getX() + optV.getWidth()
                        && y >= optV.getY() && y <= optV.getY() + optV.getHeight();
                if (optV != null && optV.getVisibility() == View.VISIBLE && !onOpt && !onBar) {
                    optV.setVisibility(View.GONE);
                }
                pass = false; // 不再做点击穿透，操作真实界面统一由「原文」退出浮层
                return edge;
            }
            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                int a = ev.getActionMasked();
                if (a == MotionEvent.ACTION_MOVE) {
                    if (edge) {
                        float dx = ev.getX() - ex0, dy = ev.getY() - ey0;
                        float inward = ex0 <= edgeZone ? dx : -dx;
                        if (System.currentTimeMillis() - edgeT < 800
                                && inward > edgeDist && Math.abs(dy) < Math.abs(inward) * 1.5f + dp(20)) {
                            edge = false;
                            pass = false;
                            dismissOcrOverlay();
                        }
                    }
                    return true;
                }
                if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) {
                    if (pass && a == MotionEvent.ACTION_UP) {
                        float mx = ev.getX() - dx0, my = ev.getY() - dy0;
                        if (mx * mx + my * my <= dp(20) * dp(20)) {
                            forwardTapToBelow(ev.getRawX(), ev.getRawY());
                        }
                    }
                    pass = false;
                    edge = false;
                    return true;
                }
                return true;
            }
        };
        root.setBackgroundColor(0xFF101010);
        root.setFocusable(true);
        root.setFocusableInTouchMode(true);
        root.setClickable(true);
        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
            }
        });

        android.widget.ImageView bg = null;
        if (base != null) {
            bg = new android.widget.ImageView(this);
            bg.setScaleType(android.widget.ImageView.ScaleType.FIT_XY);
            bg.setImageBitmap(origBmp != null ? origBmp : base);
            root.addView(bg, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        }

        OcrLayerView layer = new OcrLayerView(this);
        layer.bgView = bg;
        layer.srcBmp = origBmp != null ? origBmp : base;
        layer.dstBmp = base;
        java.util.List<Rect> scr = new java.util.ArrayList<Rect>();
        java.util.List<Float> sizes = new java.util.ArrayList<Float>();
        java.util.List<String> sTexts = new java.util.ArrayList<String>();
        java.util.List<Integer> sColors = new java.util.ArrayList<Integer>();
        java.util.List<java.util.List<float[]>> lineInfos = new java.util.ArrayList<java.util.List<float[]>>();
        // 按屏幕从上到下重排 OCR 块，避免块顺序乱导致选区跳过中间行
        int cnt = texts.size();
        Integer[] order = new Integer[cnt];
        for (int i = 0; i < cnt; i++) order[i] = i;
        java.util.Arrays.sort(order, new java.util.Comparator<Integer>() {
            @Override
            public int compare(Integer a, Integer b) {
                Rect ra = rects.get(a), rb = rects.get(b);
                if (ra.top != rb.top) return ra.top - rb.top;
                return ra.left - rb.left;
            }
        });
        for (int oi = 0; oi < cnt; oi++) {
            int i = order[oi];
            Rect r = rects.get(i);
            scr.add(new Rect(
                    (int) (r.left * sx), (int) (r.top * sy),
                    (int) (r.right * sx), (int) (r.bottom * sy)));
            float lh = i < lineHts.size() ? lineHts.get(i) : (float) r.height();
            sizes.add(lh * sy * 0.855f);
            sTexts.add(texts.get(i));
            sColors.add(textColors != null && i < textColors.size() ? textColors.get(i) : 0xFFFFFFFF);
            java.util.List<float[]> li = new java.util.ArrayList<float[]>();
            if (i < lineBoxes.size()) {
                java.util.List<Rect> bs = lineBoxes.get(i);
                java.util.List<Integer> st = i < lineStarts.size() ? lineStarts.get(i) : null;
                int plen = i < texts.size() ? texts.get(i).length() : 0;
                for (int k = 0; k < bs.size(); k++) {
                    Rect b = bs.get(k);
                    int s0 = st != null && k < st.size() ? st.get(k) : 0;
                    int s1 = st != null && k + 1 < st.size() ? st.get(k + 1) : plen;
                    li.add(new float[]{
                            (float) (b.left * sx), (float) (b.top * sy),
                            (float) (b.right * sx), (float) (b.bottom * sy),
                            (float) s0, (float) s1});
                }
            }
            lineInfos.add(li);
        }
        float[] extraBelow = new float[scr.size()];
        int minGap = dp(6);
        int bottomLimit = sh - dp(10);
        for (int i = 0; i < scr.size(); i++) {
            Rect ri = scr.get(i);
            int nextTop = Integer.MAX_VALUE;
            for (int j = 0; j < scr.size(); j++) {
                if (j == i) continue;
                Rect rj = scr.get(j);
                if (rj.top > ri.top + dp(4) && rj.top < nextTop) nextTop = rj.top;
            }
            int room = nextTop != Integer.MAX_VALUE ? nextTop - ri.bottom - minGap : bottomLimit - ri.bottom;
            extraBelow[i] = Math.max(0f, (float) room);
        }
        layer.setLineInfo(lineInfos);
        layer.extraBelow = extraBelow;
        layer.setData(scr, sTexts, sColors, sizes);
        ocrLayer = layer;
        layerRef[0] = layer;
        layer.watcher = new SelWatcher() {
            @Override
            public void onSelChanged(boolean hasSel, float x, float yTop, float yBottom) {
                View pop = popupRef[0];
                if (pop == null) return;
                if (!hasSel) {
                    pop.setVisibility(View.GONE);
                    return;
                }
                pop.setVisibility(View.VISIBLE);
                pop.measure(
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                int pw = pop.getMeasuredWidth();
                int ph = pop.getMeasuredHeight();
                int left = (int) Math.max(dp(8), Math.min(x - pw / 2f, sw - pw - dp(8)));
                int top = (int) (yTop - ph - dp(10));
                if (top < dp(16)) {
                    int below = (int) (yBottom + dp(10));
                    top = below + ph <= sh - dp(16) ? below : dp(16);
                }
                pop.setX(left);
                pop.setY(top);
            }
        };
        root.addView(layer, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // 底部白色胶囊工具条：复制 / 全选 / 翻译
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER);
        bar.setBackground(makeBgStroke(0xFF766161, 26, 0xFFF4AAAA, 1));
        bar.setPadding(dp(6), dp(4), dp(6), dp(4));

        ocrEngTag = new TextView(this);
        ocrEngTag.setTextSize(11);
        ocrEngTag.setTextColor(0xFFF4AAAA);
        ocrEngTag.setPadding(dp(4), 0, dp(4), 0);
        ocrEngTag.setVisibility(View.GONE);
        bar.addView(ocrEngTag);
        ocrTransBtn = ocrBarButton("翻译", 0xFFFFF9F7, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (ocrLayer == null) return;
                if (ocrLayer.showingDst) {
                    // 译文状态点「原文」：关掉浮层，回到真实手机界面（能点能滑），并显示悬浮「翻译」按钮
                    dismissOcrOverlay();
                    showOcrButton();
                } else {
                    startOcrTranslate();
                }
            }
        });
        Button moreBtn = ocrBarButton("⋮", 0xFFFFF9F7, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                View opt = optRef[0];
                if (opt == null) return;
                if (opt.getVisibility() == View.VISIBLE) {
                    opt.setVisibility(View.GONE);
                } else {
                    refreshOcrOptPanel();
                    int bm = (ocrBarLp != null ? ocrBarLp.bottomMargin : dp(56)) + dp(62);
                    FrameLayout.LayoutParams olp = (FrameLayout.LayoutParams) opt.getLayoutParams();
                    olp.bottomMargin = bm;
                    opt.setLayoutParams(olp);
                    opt.setVisibility(View.VISIBLE);
                }
            }
        });
        Button closeBtn = ocrBarButton("×", 0xFFFFF9F7, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                dismissOcrOverlay();
            }
        });
        bar.addView(ocrTransBtn);
        bar.addView(moreBtn);
        bar.addView(closeBtn);
        barRef[0] = bar;
        ocrBarView = bar;
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        barLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        // 底栏位置只在本次识屏内有效，每次重新识屏都回到默认底部居中
        barLp.bottomMargin = dp(56);
        ocrBarLp = barLp;
        root.addView(bar, barLp);
        attachBarDrag(bar);
        attachBarDrag(ocrEngTag);
        attachBarDrag(ocrTransBtn);
        attachBarDrag(moreBtn);
        attachBarDrag(closeBtn);

        // 「⋮」选项面板：翻译引擎 + 翻译方向
        LinearLayout optPanel = new LinearLayout(this);
        optPanel.setOrientation(LinearLayout.VERTICAL);
        optPanel.setBackground(makeBgStroke(0xFF766161, 18, 0xFFF4AAAA, 1));
        optPanel.setPadding(dp(10), dp(8), dp(10), dp(8));
        TextView engTitle = new TextView(this);
        engTitle.setText("翻译引擎");
        engTitle.setTextSize(13);
        engTitle.setTextColor(0xFFE6D0D0);
        optPanel.addView(engTitle);
        LinearLayout engRow = new LinearLayout(this);
        engRow.setOrientation(LinearLayout.VERTICAL);
        String[] engNames = {"微软", "小牛", "百度"};
        ocrOptEngBtns = new TextView[engNames.length];
        for (int k = 0; k < engNames.length; k++) {
            final int val = k;
            TextView b = optRowButton(engNames[k]);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    java.util.List<Integer> ord = ocrEngineOrder();
                    if (ord.contains(val)) {
                        if (ord.size() > 1) ord.remove(Integer.valueOf(val));
                    } else {
                        ord.add(val);
                    }
                    if (sp != null) {
                        StringBuilder sb = new StringBuilder();
                        for (int q = 0; q < ord.size(); q++) {
                            if (q > 0) sb.append(',');
                            sb.append(ord.get(q));
                        }
                        sp.edit().putString("trans_order", sb.toString())
                                .putInt("trans_engine", ord.get(0)).apply();
                    }
                    refreshOcrOptPanel();
                }
            });
            ocrOptEngBtns[k] = b;
            engRow.addView(b, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        optPanel.addView(engRow);
        TextView dirTitle = new TextView(this);
        dirTitle.setText("翻译方向");
        dirTitle.setTextSize(13);
        dirTitle.setTextColor(0xFFE6D0D0);
        dirTitle.setPadding(0, dp(6), 0, 0);
        optPanel.addView(dirTitle);
        LinearLayout dirRow = new LinearLayout(this);
        dirRow.setOrientation(LinearLayout.HORIZONTAL);
        String[] dirNames = {"自动", "英译中", "中译英"};
        ocrOptDirBtns = new TextView[dirNames.length];
        for (int k = 0; k < dirNames.length; k++) {
            final int val = k;
            TextView b = optRowButton(dirNames[k]);
            b.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (sp != null) sp.edit().putInt("trans_dir", val).apply();
                    refreshOcrOptPanel();
                }
            });
            ocrOptDirBtns[k] = b;
            dirRow.addView(b);
        }
        optPanel.addView(dirRow);
        optPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams optLp = new FrameLayout.LayoutParams(
                Math.min(dp(250), sw - dp(32)), FrameLayout.LayoutParams.WRAP_CONTENT);
        optLp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        optLp.bottomMargin = dp(112);
        root.addView(optPanel, optLp);
        optRef[0] = optPanel;
        // 底栏始终压在面板上层，保证再点「⋮」能收到点击
        root.bringChildToFront(bar);
        // 调试/错误信息框：右上角可最小化成小按钮，点小按钮再展开；小按钮可拖动
        LinearLayout dbgBox = new LinearLayout(this);
        dbgBox.setOrientation(LinearLayout.VERTICAL);
        dbgBox.setBackground(makeBgStroke(0xCC1A1A1A, 12, 0x88F4AAAA, 1));
        dbgBox.setVisibility(View.GONE);
        LinearLayout dbgHead = new LinearLayout(this);
        dbgHead.setOrientation(LinearLayout.HORIZONTAL);
        dbgHead.setGravity(Gravity.CENTER_VERTICAL);
        dbgHead.setPadding(dp(10), dp(4), dp(6), 0);
        TextView dbgTitle = new TextView(this);
        dbgTitle.setText("调试信息");
        dbgTitle.setTextSize(12);
        dbgTitle.setTextColor(0xFFF4AAAA);
        dbgHead.addView(dbgTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView dbgMinBtn = new TextView(this);
        dbgMinBtn.setText("— 最小化");
        dbgMinBtn.setTextSize(12);
        dbgMinBtn.setTextColor(0xFFFFE7C2);
        dbgMinBtn.setPadding(dp(10), dp(6), dp(10), dp(6));
        dbgMinBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                ocrDebugMin = true;
                if (sp != null) sp.edit().putBoolean("ocr_debug_min", true).apply();
                if (ocrDebugBox != null) ocrDebugBox.setVisibility(View.GONE);
                if (ocrDebugMini != null) ocrDebugMini.setVisibility(View.VISIBLE);
            }
        });
        dbgHead.addView(dbgMinBtn);
        dbgBox.addView(dbgHead, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        ocrDebugView = new TextView(this);
        ocrDebugView.setTextSize(14);
        ocrDebugView.setTextColor(0xFFEAE1E1);
        ocrDebugView.setPadding(dp(10), 0, dp(10), dp(8));
        ocrDebugScroll = new android.widget.ScrollView(this);
        ocrDebugScroll.addView(ocrDebugView, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT, android.widget.FrameLayout.LayoutParams.WRAP_CONTENT));
        dbgBox.addView(ocrDebugScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        ocrDebugBox = dbgBox;
        FrameLayout.LayoutParams dbgLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        dbgLp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        dbgLp.leftMargin = dp(10);
        dbgLp.rightMargin = dp(10);
        dbgLp.topMargin = dp(36);
        root.addView(dbgBox, dbgLp);

        ocrDebugMini = new TextView(this);
        ocrDebugMini.setText("调试");
        ocrDebugMini.setTextSize(13);
        ocrDebugMini.setTextColor(0xFFFFE7C2);
        ocrDebugMini.setPadding(dp(12), dp(8), dp(12), dp(8));
        ocrDebugMini.setBackground(makeBgStroke(0xDD1A1A1A, 20, 0xFFF4AAAA, 1));
        ocrDebugMini.setVisibility(View.GONE);
        FrameLayout.LayoutParams miniLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        miniLp.gravity = Gravity.TOP | Gravity.START;
        miniLp.leftMargin = Math.max(dp(10), getResources().getDisplayMetrics().widthPixels - dp(90));
        miniLp.topMargin = dp(90);
        ocrDebugMiniLp = miniLp;
        root.addView(ocrDebugMini, miniLp);
        attachDebugMiniDrag(root);
        root.bringChildToFront(dbgBox);
        root.bringChildToFront(ocrDebugMini);
        if (!debugInfo) ocrDbgLines.clear();
        else if (!ocrDbgLines.isEmpty()) renderDebugUi();

        // 选中后弹出小工具条：复制 / 全选
        LinearLayout selPop = new LinearLayout(this);
        selPop.setOrientation(LinearLayout.HORIZONTAL);
        selPop.setGravity(Gravity.CENTER);
        selPop.setBackground(makeBgStroke(0xFF766161, 22, 0xFFF4AAAA, 1));
        selPop.setPadding(dp(4), dp(2), dp(4), dp(2));
        Button popCopy = ocrBarButton("复制", 0xFFEAE1E1, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                copyOcrText();
            }
        });
        Button popAll = ocrBarButton("全选", 0xFFEAE1E1, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (ocrLayer != null) ocrLayer.selectAll();
            }
        });
        Button popSearch = ocrBarButton("搜索", 0xFFEAE1E1, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                searchOcrText();
            }
        });
        selPop.addView(popCopy);
        selPop.addView(popAll);
        selPop.addView(popSearch);
        selPop.setVisibility(View.GONE);
        FrameLayout.LayoutParams popLp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        popLp.gravity = Gravity.TOP | Gravity.START;
        root.addView(selPop, popLp);
        popupRef[0] = selPop;
        ocrSelPopup = selPop;

        ocrOverlay = root;
        ocrOverlayParams = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                overlayType(),
                0,
                PixelFormat.TRANSLUCENT);
        try {
            wm.addView(ocrOverlay, ocrOverlayParams);
            root.requestFocus();
        } catch (Exception e) {
            ocrOverlay = null;
        }
        if (ocrOverlay != null && ocrAutoTransAfter) {
            ocrAutoTransAfter = false;
            handler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (ocrOverlay != null && ocrLayer != null && !ocrTranslating) startOcrTranslate();
                }
            }, 200);
        }
    }

    /** 把点击穿透给下层 App：先让浮层不接收触摸并等窗口生效，再注入点击，点完 1 秒自动重刷 */
    private void forwardTapToBelow(final float rawX, final float rawY) {
        if (ocrOverlay == null || ocrOverlayParams == null) return;
        final boolean wasDst = ocrLayer != null && ocrLayer.showingDst;
        try {
            ocrOverlayParams.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            wm.updateViewLayout(ocrOverlay, ocrOverlayParams);
        } catch (Exception e) {
            return;
        }
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                try {
                    android.graphics.Path path = new android.graphics.Path();
                    path.moveTo(rawX, rawY);
                    GestureDescription.StrokeDescription st =
                            new GestureDescription.StrokeDescription(path, 0, 120);
                    GestureDescription gd = new GestureDescription.Builder().addStroke(st).build();
                    dispatchGesture(gd, null, null);
                } catch (Throwable t) {
                }
            }
        }, 160);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (ocrOverlay == null || ocrOverlayParams == null) return;
                ocrOverlayParams.flags &= ~WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
                try {
                    wm.updateViewLayout(ocrOverlay, ocrOverlayParams);
                } catch (Exception e) {
                }
            }
        }, 480);
    }

    /** 取当前选中的文字；没选区且 allowAll 时返回全部文字 */
    private String collectOcrText(boolean allowAll) {
        if (ocrLayer == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ocrLayer.rects.size(); i++) {
            String t = ocrLayer.textAt(i);
            if (t == null) t = "";
            if (ocrLayer.hasSel || !allowAll) {
                int[] rg = ocrLayer.rangeFor(i);
                if (rg == null) continue;
                int f = Math.max(0, Math.min(rg[0], t.length()));
                int e = Math.max(0, Math.min(rg[1], t.length()));
                if (f >= e) continue;
                if (sb.length() > 0) sb.append("\n");
                sb.append(t.substring(f, e));
            } else {
                if (sb.length() > 0) sb.append("\n");
                sb.append(t);
            }
        }
        return sb.toString();
    }

    private void copyOcrText() {
        if (ocrLayer == null) return;
        boolean any = ocrLayer.hasSel;
        String out = collectOcrText(true);
        if (out.length() == 0) {
            toast("没有选中的文字");
            return;
        }
        try {
            android.content.ClipboardManager cm =
                    (android.content.ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("识屏文字", out));
            toast(any ? "已复制选中的文字" : "已复制全部文字");
        } catch (Throwable t) {
            toast("复制失败：" + t);
            return;
        }
        // 复制完收起选区和弹窗；再点字会重新弹出
        if (any) ocrLayer.clearSelection();
    }

    /** 用选中的文字去浏览器搜索，搜索前关掉识屏层 */
    private void searchOcrText() {
        if (ocrLayer == null) return;
        String q = collectOcrText(false);
        if (q == null) q = "";
        q = q.replace("\n", " ").trim();
        if (q.length() == 0) {
            toast("没有选中的文字");
            return;
        }
        try {
            String url = "https://www.baidu.com/s?wd=" + java.net.URLEncoder.encode(q, "UTF-8");
            android.content.Intent it = new android.content.Intent(
                    android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url));
            it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            dismissOcrOverlay();
            startActivity(it);
        } catch (Throwable t) {
            toast("打开浏览器失败：" + t);
        }
    }

    private static class TransResult {
        java.util.List<String> out;
        String err;
        String engine;
    }

    private static int countCjk(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= '\u4e00' && c <= '\u9fff') n++;
        }
        return n;
    }

    private static int countLatin(String s) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')) n++;
        }
        return n;
    }

    private void startOcrTranslate() {
        if (ocrTranslating || ocrOverlay == null || ocrLayer == null) return;
        final java.util.List<Integer> idxs = new java.util.ArrayList<Integer>();
        final java.util.List<String> texts = new java.util.ArrayList<String>();
        StringBuilder all = new StringBuilder();
        for (int i = 0; i < ocrLayer.rects.size(); i++) {
            String s = ocrLayer.textAt(i);
            if (s == null) s = "";
            if (ocrLayer.hasSel) {
                int[] rg = ocrLayer.rangeFor(i);
                if (rg == null) continue;
                int f = Math.max(0, Math.min(rg[0], s.length()));
                int e = Math.max(0, Math.min(rg[1], s.length()));
                if (f >= e) continue;
                s = s.substring(f, e);
            }
            if (s.trim().length() == 0) continue;
            idxs.add(i);
            texts.add(s);
            all.append(s);
            all.append('\n');
        }
        if (idxs.isEmpty()) {
            toast("没有可翻译的文字");
            return;
        }
        String allStr = all.toString();
        int dir = sp != null ? sp.getInt("trans_dir", 0) : 0;
        boolean toEnglish;
        if (dir == 1) {
            toEnglish = false;       // 英译中
        } else if (dir == 2) {
            toEnglish = true;        // 中译英
        } else {
            int cj = countCjk(allStr);
            int la = countLatin(allStr);
            toEnglish = cj > la;     // 自动：中文多就译成英文，否则译成中文
        }
        final String from = toEnglish ? "zh-Hans" : "en";
        final String to = toEnglish ? "en" : "zh-Hans";
        ocrTranslating = true;
        final int myGen = ocrTransGen;
        if (ocrTransBtn != null) ocrTransBtn.setText("翻译中…");
        if (ocrEngTag != null) ocrEngTag.setVisibility(View.GONE);
        if (!ocrDbgLines.isEmpty()) ocrDbgLines.add("──── 新一轮 ────");
        pushOcrMsg("开始翻译，共 " + idxs.size() + " 段", false);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (myGen != ocrTransGen || !ocrTranslating || ocrOverlay == null) return;
                ocrTranslating = false;
                if (ocrTransBtn != null) ocrTransBtn.setText("翻译");
                pushOcrMsg("翻译超时（30秒），已取消", true);
            }
        }, 30000);
        new Thread(new Runnable() {
            @Override
            public void run() {
                TransResult trTmp = null;
                try {
                    trTmp = translateBlocksWithFallback(texts, from, to);
                } catch (Throwable t) {
                    trTmp = new TransResult();
                    trTmp.err = String.valueOf(t);
                }
                final TransResult tr = trTmp;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (myGen != ocrTransGen) return; // 旧浮层的回调，丢弃
                        ocrTranslating = false;
                        if (ocrOverlay == null || ocrTransBtn == null || ocrLayer == null) return;
                        if (tr == null || tr.out == null || tr.out.size() != idxs.size()) {
                            ocrTransBtn.setText("翻译");
                            String msg = tr != null && tr.err != null && tr.err.length() > 0 ? tr.err : "没有结果";
                            if (msg.length() > 70) msg = msg.substring(0, 70);
                            pushOcrMsg("翻译失败：" + msg, true);
                            toast("翻译失败：" + msg);
                            return;
                        }
                        for (int k = 0; k < idxs.size(); k++) {
                            ocrLayer.dst.set(idxs.get(k), tr.out.get(k));
                        }
                        ocrLayer.setShowingDst(true);
                        ocrTransBtn.setText("原文");
                        if (ocrEngTag != null) {
                            ocrEngTag.setText((tr.engine != null ? tr.engine : "已") + "翻译");
                            ocrEngTag.setVisibility(View.VISIBLE);
                        }
                    }
                });
            }
        }).start();
    }

    private TextView optRowButton(String label) {
        TextView b = new TextView(this);
        b.setText(label);
        b.setTextSize(15);
        b.setPadding(dp(10), dp(8), dp(10), dp(8));
        return b;
    }

    private void styleOptBtn(TextView b, boolean sel) {
        if (b == null) return;
        b.setTextColor(sel ? 0xFF0E8A78 : 0xFF44504C);
        b.setTypeface(null, sel ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
    }

    private int ocrEnginePref() {
        if (sp == null) return 0;
        if (sp.contains("trans_engine")) return sp.getInt("trans_engine", 0);
        return sp.getBoolean("trans_primary_ms", true) ? 0 : 1;
    }

    /** 当前引擎顺序：第一个首选，后面依次备选；没配置过就默认首选+其余兜底 */
    private java.util.List<Integer> ocrEngineOrder() {
        java.util.ArrayList<Integer> ord = new java.util.ArrayList<Integer>();
        String s = sp != null ? sp.getString("trans_order", "") : "";
        if (s != null && s.length() > 0) {
            for (String part : s.split(",")) {
                try {
                    int v = Integer.parseInt(part.trim());
                    if (v >= 0 && v <= 2 && !ord.contains(v)) ord.add(v);
                } catch (Exception e) {
                }
            }
        }
        if (ord.isEmpty()) {
            ord.add(ocrEnginePref());
        }
        for (int k = 0; k < 3; k++) if (!ord.contains(k)) ord.add(k);
        return ord;
    }

    private void refreshOcrOptPanel() {
        java.util.List<Integer> ord = ocrEngineOrder();
        String[] engNames = {"微软", "小牛", "百度"};
        String niuKey = sp != null ? sp.getString("niu_key", "").trim() : "";
        String bdAppid = sp != null ? sp.getString("baidu_appid", "").trim() : "";
        String bdKey = sp != null ? sp.getString("baidu_key", "").trim() : "";
        boolean[] ready = new boolean[3];
        ready[0] = true;
        ready[1] = niuKey.length() > 0;
        ready[2] = bdAppid.length() > 0 && bdKey.length() > 0;
        if (ocrOptEngBtns != null) {
            for (int i = 0; i < ocrOptEngBtns.length; i++) {
                TextView b = ocrOptEngBtns[i];
                if (b == null) continue;
                int pos = ord.indexOf(i);
                String pre = pos == 0 ? "首选 " : (pos > 0 ? "备选 " : "");
                String suffix = !ready[i] ? "（缺key）" : "";
                b.setText(pre + engNames[i] + suffix);
                if (pos == 0) {
                    b.setTextColor(ready[i] ? 0xFFFFE7C2 : 0xFFD99A9A);
                    b.setTypeface(null, android.graphics.Typeface.BOLD);
                } else if (pos > 0) {
                    b.setTextColor(ready[i] ? 0xFFF4AAAA : 0xFFB98A8A);
                    b.setTypeface(null, android.graphics.Typeface.NORMAL);
                } else {
                    b.setTextColor(0xFF9E8A8A);
                    b.setTypeface(null, android.graphics.Typeface.NORMAL);
                }
            }
        }
        int d = sp != null ? sp.getInt("trans_dir", 0) : 0;
        if (ocrOptDirBtns != null) {
            for (int i = 0; i < ocrOptDirBtns.length; i++) {
                TextView b = ocrOptDirBtns[i];
                if (b == null) continue;
                boolean sel = i == d;
                b.setTextColor(sel ? 0xFFFFE7C2 : 0xFFCBB5B5);
                b.setTypeface(null, sel ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
            }
        }
    }

    /** 把已积累的调试记录显示到调试框里（最小化状态则只显示小按钮） */
    private void renderDebugUi() {
        if (ocrDebugView == null) return;
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, ocrDbgLines.size() - 40);
        for (int i = from; i < ocrDbgLines.size(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(ocrDbgLines.get(i));
        }
        ocrDebugView.setText(sb.toString());
        if (ocrDebugBox != null) {
            if (ocrDebugMin) {
                ocrDebugBox.setVisibility(View.GONE);
                if (ocrDebugMini != null) ocrDebugMini.setVisibility(View.VISIBLE);
            } else {
                ocrDebugBox.setVisibility(View.VISIBLE);
                if (ocrDebugMini != null) ocrDebugMini.setVisibility(View.GONE);
            }
        }
        fitDebugScroll();
    }

    /** 调试框最多占屏幕约三分之一高度，超出可在框内滑动查看 */
    private void fitDebugScroll() {
        if (ocrDebugScroll == null || ocrDebugView == null) return;
        try {
            int w = getResources().getDisplayMetrics().widthPixels - dp(36);
            ocrDebugView.measure(
                    View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int h = ocrDebugView.getMeasuredHeight();
            int maxH = dp(340);
            android.view.ViewGroup.LayoutParams lp = ocrDebugScroll.getLayoutParams();
            lp.height = Math.min(h + dp(4), maxH);
            ocrDebugScroll.setLayoutParams(lp);
        } catch (Throwable t) {
        }
    }

    /** 原文退出后悬浮的“翻译 / ×”胶囊：可上下左右拖动，位置只在本次有效，重开识屏回默认底部居中 */
    private void attachOcrFloatDrag(final View v) {
        if (v == null) return;
        v.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int downX, downY;
            boolean moved;

            @Override
            public boolean onTouch(View view, MotionEvent ev) {
                if (ocrBtnParams == null) return false;
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = ev.getRawX();
                        downRawY = ev.getRawY();
                        downX = ocrBtnParams.x;
                        downY = ocrBtnParams.y;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = ev.getRawX() - downRawX;
                        float dy = ev.getRawY() - downRawY;
                        if (!moved && (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8))) moved = true;
                        if (moved && ocrFloatBar != null) {
                            int sw = getResources().getDisplayMetrics().widthPixels;
                            int sh = getResources().getDisplayMetrics().heightPixels;
                            ocrBtnParams.x = Math.max(-sw / 2 + dp(40), Math.min(sw / 2 - dp(40), downX + Math.round(dx)));
                            ocrBtnParams.y = Math.max(dp(10), Math.min(sh - dp(140), downY - Math.round(dy)));
                            try {
                                wm.updateViewLayout(ocrFloatBar, ocrBtnParams);
                            } catch (Exception e) {
                            }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        if (!moved) view.performClick();
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                }
                return false;
            }
        });
    }

    /** 底栏「翻译 / ⋮ / ×」上下拖动：松手固定在该高度，轻点仍执行原来的点击；每次重新识屏复位 */
    private void attachBarDrag(final View v) {
        if (v == null) return;
        v.setOnTouchListener(new View.OnTouchListener() {
            float downRawY;
            int downBottom;
            boolean moved;

            @Override
            public boolean onTouch(View view, MotionEvent ev) {
                if (ocrBarLp == null) return false;
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawY = ev.getRawY();
                        downBottom = ocrBarLp.bottomMargin;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dy = ev.getRawY() - downRawY;
                        if (!moved && Math.abs(dy) > dp(8)) moved = true;
                        if (moved && ocrBarView != null) {
                            int nb = downBottom + Math.round(-dy);
                            int screenH = getResources().getDisplayMetrics().heightPixels;
                            int maxB = Math.max(dp(140), screenH - dp(150));
                            nb = Math.max(dp(10), Math.min(maxB, nb));
                            ocrBarLp.bottomMargin = nb;
                            ocrBarView.setLayoutParams(ocrBarLp);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            view.performClick();
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                }
                return false;
            }
        });
    }

    /** 最小化后的「调试」小按钮：可拖动，轻点恢复最大化的调试框 */
    private void attachDebugMiniDrag(final FrameLayout root) {
        if (ocrDebugMini == null) return;
        ocrDebugMini.setOnTouchListener(new View.OnTouchListener() {
            float downRawX, downRawY;
            int downLeft, downTop;
            boolean moved;

            @Override
            public boolean onTouch(View view, MotionEvent ev) {
                if (ocrDebugMiniLp == null) return false;
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downRawX = ev.getRawX();
                        downRawY = ev.getRawY();
                        downLeft = ocrDebugMiniLp.leftMargin;
                        downTop = ocrDebugMiniLp.topMargin;
                        moved = false;
                        return true;
                    case MotionEvent.ACTION_MOVE: {
                        float dx = ev.getRawX() - downRawX;
                        float dy = ev.getRawY() - downRawY;
                        if (!moved && (Math.abs(dx) > dp(8) || Math.abs(dy) > dp(8))) moved = true;
                        if (moved && ocrDebugMini != null) {
                            int w = ocrDebugMini.getWidth() > 0 ? ocrDebugMini.getWidth() : dp(64);
                            int sw = getResources().getDisplayMetrics().widthPixels;
                            int sh = getResources().getDisplayMetrics().heightPixels;
                            int nl = Math.max(0, Math.min(sw - w, downLeft + Math.round(dx)));
                            int nt = Math.max(0, Math.min(sh - dp(80), downTop + Math.round(dy)));
                            ocrDebugMiniLp.leftMargin = nl;
                            ocrDebugMiniLp.topMargin = nt;
                            ocrDebugMini.setLayoutParams(ocrDebugMiniLp);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP:
                        if (!moved) {
                            ocrDebugMin = false;
                            if (sp != null) sp.edit().putBoolean("ocr_debug_min", false).apply();
                            if (ocrDebugMini != null) ocrDebugMini.setVisibility(View.GONE);
                            if (ocrDebugBox != null) ocrDebugBox.setVisibility(View.VISIBLE);
                        }
                        return true;
                    case MotionEvent.ACTION_CANCEL:
                        return true;
                }
                return false;
            }
        });
    }

    /** 调试/错误条：调试开关打开时显示每次翻译的详细过程；出错时不管开没开都显示 */
    private void pushOcrMsg(final String line, final boolean forceShow) {
        android.util.Log.d("TapReadTrans", line == null ? "" : line);
        handler.post(new Runnable() {
            @Override
            public void run() {
                if (line == null) return;
                ocrDbgLines.add(line);
                while (ocrDbgLines.size() > 60) ocrDbgLines.remove(0);
                if (ocrDebugView == null) return;
                if (!debugInfo && !forceShow) return;
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < ocrDbgLines.size(); i++) {
                    if (i > 0) sb.append('\n');
                    sb.append(ocrDbgLines.get(i));
                }
                renderDebugUi();
            }
        });
    }

    /** 主翻译入口：按顺序依次尝试所选引擎，每个引擎只查自己的缓存，避免换引擎拿到别家的错误缓存 */
    private TransResult translateBlocksWithFallback(java.util.List<String> texts, String from, String to) {
        return translateMissWithFallback(texts, from, to);
    }

    private TransResult translateMissWithFallback(java.util.List<String> texts, String from, String to) {
        String niuKey = sp != null ? sp.getString("niu_key", "").trim() : "";
        String bdAppid = sp != null ? sp.getString("baidu_appid", "").trim() : "";
        String bdKey = sp != null ? sp.getString("baidu_key", "").trim() : "";
        String zpKey = sp != null ? sp.getString("zhipu_key", "").trim() : "";
        String[] engNames = {"微软", "小牛", "百度"};
        StringBuilder errs = new StringBuilder();
        java.util.List<Integer> order = ocrEngineOrder();
        StringBuilder orderSb = new StringBuilder();
        for (int i = 0; i < order.size(); i++) {
            if (i > 0) orderSb.append(" > ");
            orderSb.append(engNames[order.get(i)]);
        }
        pushOcrMsg("翻译顺序：" + orderSb + "  " + from + "→" + to, false);
        int tn = texts.size();
        for (int oi = 0; oi < order.size(); oi++) {
            int eng = order.get(oi);
            String en = engNames[eng];
            if (eng == 1 && niuKey.length() == 0) { addErr(errs, "小牛:缺key"); pushOcrMsg("小牛：缺key 跳过", false); continue; }
            if (eng == 2 && (bdAppid.length() == 0 || bdKey.length() == 0)) { addErr(errs, "百度:缺key"); pushOcrMsg("百度：缺key 跳过", false); continue; }
            String[] out = new String[tn];
            java.util.List<String> miss = new java.util.ArrayList<String>();
            java.util.List<Integer> midx = new java.util.ArrayList<Integer>();
            for (int i = 0; i < tn; i++) {
                String tx = texts.get(i);
                String ck = eng + "|" + from + "|" + to + "|" + tx;
                String hit;
                synchronized (TRANS_CACHE) {
                    hit = TRANS_CACHE.get(ck);
                }
                if (hit != null && hit.length() > 0) out[i] = hit;
                else { miss.add(tx); midx.add(i); }
            }
            pushOcrMsg(en + "：缓存命中 " + (tn - miss.size()) + "/" + tn, false);
            boolean failed = false;
            if (!miss.isEmpty()) {
                long t0 = System.currentTimeMillis();
                TransResult r;
                if (eng == 0) r = tryEdge(miss, from, to, errs);
                else if (eng == 1) r = tryNiu(miss, from, to, niuKey, errs);
                else r = tryBaidu(miss, from, to, bdAppid, bdKey, errs);
                long cost = System.currentTimeMillis() - t0;
                if (r == null || r.out == null || r.out.size() != miss.size()) {
                    failed = true;
                    int before = errs.length();
                    pushOcrMsg(en + "：请求失败（" + cost + "ms）" + (errs.length() > 0 ? " " + errs.substring(Math.max(0, before - 80)) : ""), false);
                } else {
                    for (int k = 0; k < miss.size(); k++) {
                        int i = midx.get(k);
                        String v = r.out.get(k);
                        out[i] = v;
                        if (v != null && v.length() > 0) {
                            String ck = eng + "|" + from + "|" + to + "|" + miss.get(k);
                            synchronized (TRANS_CACHE) {
                                TRANS_CACHE.put(ck, v);
                            }
                        }
                    }
                    pushOcrMsg(en + "：新翻 " + miss.size() + " 条（" + cost + "ms）", false);
                }
            }
            if (!failed) {
                TransResult ok = new TransResult();
                ok.out = new java.util.ArrayList<String>();
                for (int i = 0; i < tn; i++) ok.out.add(out[i] == null ? "" : out[i]);
                ok.engine = en;
                return ok;
            }
        }
        TransResult fail = new TransResult();
        fail.err = errs.toString();
        if (fail.err == null || fail.err.length() == 0) {
            fail.err = "所选引擎均未配置密钥，请先填写 key";
        }
        return fail;
    }

    /** 智谱 GLM：免费模型偶尔提示“访问量过大”，先自动稍等重试两次，再换下一家引擎 */
    private TransResult tryZhipu(java.util.List<String> texts, String from, String to,
                                 String key, StringBuilder errs) {
        Throwable last = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                String content = zhipuRequest(texts, to, key);
                String clean = content.trim();
                if (clean.startsWith("```")) {
                    int nl = clean.indexOf('\n');
                    if (nl > 0) clean = clean.substring(nl + 1);
                    int endF = clean.lastIndexOf("```");
                    if (endF >= 0) clean = clean.substring(0, endF);
                    clean = clean.trim();
                }
                int a = clean.indexOf('[');
                int b = clean.lastIndexOf(']');
                if (a < 0 || b <= a) throw new Exception("返回格式不对");
                org.json.JSONArray arr = new org.json.JSONArray(clean.substring(a, b + 1));
                if (arr.length() != texts.size()) throw new Exception("返回条数不对 " + arr.length() + "/" + texts.size());
                java.util.List<String> out = new java.util.ArrayList<String>();
                for (int i = 0; i < arr.length(); i++) out.add(arr.optString(i, ""));
                if (!looksTranslated(texts, out)) {
                    addErr(errs, "智谱:没返回译文");
                    return null;
                }
                TransResult r = new TransResult();
                r.out = out;
                return r;
            } catch (Throwable t) {
                last = t;
                String m = t.getMessage() != null ? t.getMessage() : t.toString();
                boolean busy = m.contains("访问量过大") || m.contains("稍后再试") || m.contains("繁忙")
                        || m.contains("rate") || m.contains("429") || m.contains("overload");
                pushOcrMsg("智谱：第" + (attempt + 1) + "次失败 " + m, false);
                if (!busy || attempt >= 2) break;
                try { Thread.sleep(900L * (attempt + 1)); } catch (InterruptedException ie) {}
            }
        }
        String m = last != null && last.getMessage() != null ? last.getMessage() : (last != null ? last.toString() : "未知错误");
        addErr(errs, "智谱:" + m);
        return null;
    }

    /** 智谱一次请求，返回模型回复的原始文本 */
    private String zhipuRequest(java.util.List<String> texts, String to, String key) throws Exception {
        String lang = to.startsWith("zh") ? "简体中文" : "英文";
        org.json.JSONArray src = new org.json.JSONArray();
        for (int i = 0; i < texts.size(); i++) src.put(texts.get(i) == null ? "" : texts.get(i));
        org.json.JSONArray msgs = new org.json.JSONArray();
        org.json.JSONObject sys = new org.json.JSONObject();
        sys.put("role", "system");
        sys.put("content", "你是屏幕文字翻译。把用户发来的 JSON 字符串数组中的每一段翻译成" + lang
                + "。只输出一个同样长度、同样顺序的 JSON 字符串数组，不要解释，不要加代码块标记。"
                + "代码、类名、方法名、包名、文件路径、扩展名、数字、符号和已经是目标语言的文字保持原样。");
        msgs.put(sys);
        org.json.JSONObject usr = new org.json.JSONObject();
        usr.put("role", "user");
        usr.put("content", src.toString());
        msgs.put(usr);
        org.json.JSONObject body = new org.json.JSONObject();
        body.put("model", "glm-4.7-flash");
        body.put("messages", msgs);
        body.put("temperature", 0.2);
        body.put("stream", false);
        byte[] data = body.toString().getBytes("UTF-8");
        java.net.URL u = new java.net.URL("https://open.bigmodel.cn/api/paas/v4/chat/completions");
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) u.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(20000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Authorization", "Bearer " + key);
        java.io.OutputStream os = conn.getOutputStream();
        os.write(data);
        os.flush();
        os.close();
        int code = conn.getResponseCode();
        java.io.InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String resp = readAll(is);
        conn.disconnect();
        org.json.JSONObject o = new org.json.JSONObject(resp);
        if (code != 200) {
            String em = o.optString("message", "");
            if (em.length() == 0) {
                org.json.JSONObject eo = o.optJSONObject("error");
                if (eo != null) em = eo.optString("message", "");
            }
            throw new Exception(em.length() > 0 ? em : ("HTTP " + code));
        }
        org.json.JSONArray choices = o.optJSONArray("choices");
        if (choices == null || choices.length() == 0) throw new Exception("没返回内容");
        org.json.JSONObject msg = choices.optJSONObject(0).optJSONObject("message");
        String content = msg != null ? msg.optString("content", "") : "";
        if (content == null || content.trim().length() == 0) throw new Exception("没返回内容");
        return content;
    }

    private TransResult tryBaidu(java.util.List<String> texts, String from, String to,
                                 String appid, String key, StringBuilder errs) {
        try {
            String fFrom = from.startsWith("zh") ? "zh" : "en";
            String fTo = to.startsWith("zh") ? "zh" : "en";
            java.util.List<String> out = new java.util.ArrayList<String>();
            for (int i = 0; i < texts.size(); i++) {
                String s = texts.get(i);
                if (s != null && s.trim().length() > 0) {
                    if (i > 0) { try { Thread.sleep(250); } catch (InterruptedException ie) {} }
                    out.add(baiduTranslateChunk(s, fFrom, fTo, appid, key));
                } else {
                    out.add("");
                }
            }
            if (!looksTranslated(texts, out)) {
                addErr(errs, "百度:没返回译文");
                return null;
            }
            TransResult r = new TransResult();
            r.out = out;
            return r;
        } catch (Throwable t) {
            addErr(errs, "百度:" + (t.getMessage() != null ? t.getMessage() : t.toString()));
            return null;
        }
    }

    private static String md5Hex(String s) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("MD5");
            byte[] d = md.digest(s.getBytes("UTF-8"));
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b & 0xff));
            return sb.toString();
        } catch (Exception e) {
            return "";
        }
    }

    /** 百度翻译通用文本接口（需要设置里填 APPID 和密钥） */
    private String baiduTranslateChunk(String text, String from, String to,
                                       String appid, String key) throws Exception {
        String salt = String.valueOf(System.currentTimeMillis());
        String sign = md5Hex(appid + text + salt + key);
        java.net.URL u = new java.net.URL("https://fanyi-api.baidu.com/api/trans/vip/translate");
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) u.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(15000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
        String form = "q=" + java.net.URLEncoder.encode(text, "UTF-8")
                + "&from=" + from
                + "&to=" + to
                + "&appid=" + java.net.URLEncoder.encode(appid, "UTF-8")
                + "&salt=" + salt
                + "&sign=" + sign;
        java.io.OutputStream os = conn.getOutputStream();
        os.write(form.getBytes("UTF-8"));
        os.flush();
        os.close();
        int code = conn.getResponseCode();
        java.io.InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String resp = readAll(is);
        conn.disconnect();
        if (code != 200) throw new Exception("HTTP " + code);
        org.json.JSONObject o = new org.json.JSONObject(resp);
        String ec = o.optString("error_code", "");
        if (ec.length() > 0 && !"52000".equals(ec)) {
            throw new Exception(o.optString("error_msg", "错误码 " + ec));
        }
        org.json.JSONArray arr = o.optJSONArray("trans_result");
        if (arr == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject it = arr.optJSONObject(i);
            if (it == null) continue;
            if (sb.length() > 0) sb.append("\n");
            sb.append(it.optString("dst", ""));
        }
        return sb.toString();
    }

    private static void addErr(StringBuilder errs, String msg) {
        if (msg == null) return;
        if (errs.length() > 0) errs.append("；");
        errs.append(msg);
    }

    /** 只要非空原文拿到了非空结果就算成功；译文和原文相同（如 A、数字）也合法 */
    private static boolean looksTranslated(java.util.List<String> src, java.util.List<String> out) {
        if (out == null || out.size() != src.size()) return false;
        int got = 0;
        for (int i = 0; i < src.size(); i++) {
            String a = src.get(i) == null ? "" : src.get(i).trim();
            String b = out.get(i) == null ? "" : out.get(i).trim();
            if (a.length() == 0) continue;
            if (b.length() > 0) got++;
        }
        return got > 0;
    }

    private static String headOf(String s) {
        if (s == null) return "";
        s = s.replace('\n', ' ').replace('\r', ' ');
        return s.length() > 80 ? s.substring(0, 80) : s;
    }

    private TransResult tryEdge(java.util.List<String> texts, String from, String to, StringBuilder errs) {
        String lastErr = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                java.util.List<String> out = edgeTranslateBlocks(texts, from, to);
                if (!looksTranslated(texts, out)) {
                    lastErr = "没返回译文";
                } else {
                    TransResult r = new TransResult();
                    r.out = out;
                    return r;
                }
            } catch (Throwable t) {
                lastErr = t.getMessage() != null ? t.getMessage() : t.toString();
            }
        }
        addErr(errs, "微软:" + lastErr);
        return null;
    }

    private TransResult tryNiu(java.util.List<String> texts, String from, String to, String key, StringBuilder errs) {
        try {
            String fFrom = from.startsWith("zh") ? "zh" : "en";
            String fTo = to.startsWith("zh") ? "zh" : "en";
            java.util.List<String> out = new java.util.ArrayList<String>();
            for (int i = 0; i < texts.size(); i++) {
                String s = texts.get(i);
                if (s != null && s.trim().length() > 0) {
                    if (i > 0) { try { Thread.sleep(300); } catch (InterruptedException ie) {} }
                    out.add(niuTranslateChunk(s, fFrom, fTo, key));
                } else {
                    out.add("");
                }
            }
            if (!looksTranslated(texts, out)) {
                addErr(errs, "小牛:没返回译文");
                return null;
            }
            TransResult r = new TransResult();
            r.out = out;
            return r;
        } catch (Throwable t) {
            addErr(errs, "小牛:" + (t.getMessage() != null ? t.getMessage() : t.toString()));
            return null;
        }
    }

    private static String readAll(java.io.InputStream is) throws Exception {
        if (is == null) return "";
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
        is.close();
        return new String(bos.toByteArray(), "UTF-8");
    }

    /** 微软 Edge 翻译接口（和 Via 浏览器同一个，免 key）：一次可以送多条 */
    private java.util.List<String> edgeTranslateBlocks(java.util.List<String> texts, String from, String to) throws Exception {
        java.util.List<String> out = new java.util.ArrayList<String>();
        int i = 0;
        while (i < texts.size()) {
            java.util.List<String> batch = new java.util.ArrayList<String>();
            int len = 0;
            while (i < texts.size()) {
                String t = texts.get(i);
                if (batch.size() > 0 && len + t.length() > 800) break;
                batch.add(t);
                len += t.length();
                i++;
            }
            java.util.List<String> part = edgeTranslateBatch(batch, from, to);
            if (part == null || part.size() != batch.size()) throw new Exception("返回数量不对");
            out.addAll(part);
        }
        return out;
    }

    private java.util.List<String> edgeTranslateBatch(java.util.List<String> batch, String from, String to) throws Exception {
        java.net.URL u = new java.net.URL("https://edge.microsoft.com/translate/translatetext?from=" + from
                + "&to=" + to + "&isEnterpriseClient=false");
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) u.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(15000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
        conn.setRequestProperty("Accept", "application/json, text/plain, */*");
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 15) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/128.0.0.0 Mobile Safari/537.36 EdgA/128.0.0.0");
        org.json.JSONArray arr = new org.json.JSONArray();
        for (int i = 0; i < batch.size(); i++) {
            String s = batch.get(i);
            arr.put(s == null ? "" : s);
        }
        byte[] body = arr.toString().getBytes("UTF-8");
        java.io.OutputStream os = conn.getOutputStream();
        os.write(body);
        os.flush();
        os.close();
        int code = conn.getResponseCode();
        java.io.InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String resp = readAll(is);
        conn.disconnect();
        if (code != 200) throw new Exception("HTTP " + code + " " + headOf(resp));
        org.json.JSONArray ja;
        try {
            ja = new org.json.JSONArray(resp);
        } catch (Exception e) {
            throw new Exception("返回不是JSON " + headOf(resp));
        }
        java.util.List<String> out = new java.util.ArrayList<String>();
        for (int i = 0; i < ja.length(); i++) {
            org.json.JSONObject o = ja.optJSONObject(i);
            StringBuilder sb = new StringBuilder();
            if (o != null) {
                org.json.JSONArray ts = o.optJSONArray("translations");
                if (ts != null) {
                    for (int j = 0; j < ts.length(); j++) {
                        org.json.JSONObject t = ts.optJSONObject(j);
                        if (t != null) sb.append(t.optString("text", ""));
                    }
                }
            }
            out.add(sb.toString());
        }
        return out;
    }

    /** 小牛翻译接口（需要设置里填 apikey） */
    private String niuTranslateChunk(String text, String from, String to, String key) throws Exception {
        java.net.URL u = new java.net.URL("https://api.niutrans.com/NiuTransServer/translation");
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection) u.openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(15000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=utf-8");
        String form = "from=" + java.net.URLEncoder.encode(from, "UTF-8")
                + "&to=" + java.net.URLEncoder.encode(to, "UTF-8")
                + "&apikey=" + java.net.URLEncoder.encode(key, "UTF-8")
                + "&src_text=" + java.net.URLEncoder.encode(text, "UTF-8");
        java.io.OutputStream os = conn.getOutputStream();
        os.write(form.getBytes("UTF-8"));
        os.flush();
        os.close();
        int code = conn.getResponseCode();
        java.io.InputStream is = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
        String resp = readAll(is);
        conn.disconnect();
        if (code != 200) throw new Exception("HTTP " + code);
        org.json.JSONObject o = new org.json.JSONObject(resp);
        if (o.has("error_code") && o.optString("error_code", "").length() > 0) {
            throw new Exception(o.optString("error_msg", "错误码 " + o.optString("error_code")));
        }
        Object tg = o.opt("tgt_text");
        if (tg instanceof String) return (String) tg;
        if (tg instanceof org.json.JSONArray) {
            org.json.JSONArray ta = (org.json.JSONArray) tg;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < ta.length(); i++) {
                Object it = ta.opt(i);
                if (it instanceof String) sb.append((String) it);
                else if (it instanceof org.json.JSONObject) sb.append(((org.json.JSONObject) it).optString("text", ""));
            }
            return sb.toString();
        }
        return "";
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        instance = null;
        handler.removeCallbacks(imeOverlayTask);
        if (screenReceiver != null) {
            try {
                unregisterReceiver(screenReceiver);
            } catch (Exception e) {
            }
            screenReceiver = null;
        }
        if (sp != null && prefListener != null) {
            sp.unregisterOnSharedPreferenceChangeListener(prefListener);
        }
        if (overlay != null && wm != null) {
            try {
                wm.removeView(overlay);
            } catch (Exception e) {
            }
            overlay = null;
        }
        if (floatBtn != null && wm != null) {
            try {
                wm.removeView(floatBtn);
            } catch (Exception e) {
            }
        }
        dismissOcrOverlay();
        hideOcrButton();
        if (tts != null) {
            try {
                tts.stop();
                tts.shutdown();
            } catch (Exception e) {
            }
        }
    }
}
