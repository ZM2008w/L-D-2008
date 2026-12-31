package com.tapread.reader;

import android.app.Activity;
import android.os.Bundle;
import android.widget.Toast;

/**
 * 提供给外部（如“手势”App）直接调用的识屏入口：
 * 一启动就让“点按朗读”的无障碍服务做一次截屏 + 文字识别，自身没有界面，马上关闭。
 */
public class ScreenOcrActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TapReadService svc = TapReadService.getInstance();
        if (svc != null) {
            svc.startScreenOcr();
        } else {
            Toast.makeText(this, "请先在系统无障碍里开启“点按朗读”", Toast.LENGTH_SHORT).show();
        }
        finish();
        overridePendingTransition(0, 0);
    }
}