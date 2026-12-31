package com.tapread.reader;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

/**
 * 只用一次"有焦点的透明页面"把剪贴板读出来。
 * Android 10 以后后台读剪贴板会被系统拦掉（只允许有焦点或默认输入法），
 * 所以必须在前台 Activity 里读，读完立刻 finish，界面上什么都看不到。
 *
 * 关键点：页面刚创建时窗口还没拿到焦点，此时 getPrimaryClip() 返回 null；
 * 必须像"朗读"那个 App 一样轮询重试（每 100 毫秒一次，最多 2 秒），
 * 等系统把焦点给过来才读得到。
 */
public class ClipboardSpeakActivity extends Activity {

    private static final long RETRY_INTERVAL_MS = 100;
    private static final long MAX_WAIT_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private long startAt;
    private boolean done;

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            if (done) return;
            String text = readClipboard();
            if (text != null && text.trim().length() > 0) {
                finishWith(text, false);
                return;
            }
            if (SystemClock.uptimeMillis() - startAt >= MAX_WAIT_MS) {
                finishWith(null, true);
                return;
            }
            handler.postDelayed(poll, RETRY_INTERVAL_MS);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        startAt = SystemClock.uptimeMillis();
        handler.post(poll);
    }

    private String readClipboard() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return null;
            CharSequence cs = clip.getItemAt(0).coerceToText(this);
            return cs == null ? null : cs.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private void finishWith(String text, boolean empty) {
        if (done) return;
        done = true;
        handler.removeCallbacks(poll);
        TapReadService svc = TapReadService.getInstance();
        if (svc != null) {
            if (empty) {
                svc.say("剪贴板是空的");
            } else {
                svc.sayClipboard(text);
            }
        }
        finish();
        overridePendingTransition(0, 0);
    }
}