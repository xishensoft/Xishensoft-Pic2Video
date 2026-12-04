package com.xishensoft.duocut.probe;

import android.app.Activity;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.Typeface;
import android.hardware.display.DisplayManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * M0 探针。七项都在这一屏上出数：
 * 1 屏幕枚举  2 副屏建窗  3 两窗同 vsync  4 副屏触摸  5 上屏播放 + 下屏操作  6 副屏 IME  7 30 分钟压测
 */
public class MainActivity extends Activity
        implements FrameProbe.Listener, ProbePresentation.Sink, SurfaceHolder.Callback {

    private static final String TAG = "DuoProbeM0";
    private static final int MATCH = FrameLayout.LayoutParams.MATCH_PARENT;
    private static final int WRAP = FrameLayout.LayoutParams.WRAP_CONTENT;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final StringBuilder logBuf = new StringBuilder();

    private FrameProbe probe;
    private Soak soak;

    private TextView reportView;
    private TextView logView;
    private SurfaceView videoSurface;
    private SurfaceHolder holder;
    private StatusOverlay overlay;
    private Button secondaryButton;

    private ProbePresentation presentation;
    private Display secondaryDisplay;
    private String secondaryGeometry = "（副屏窗口未建立）";
    private boolean secondaryImeVisible;

    private MediaPlayer player;
    private boolean playing;
    private boolean surfaceReady;
    private String videoInfo = "未播放";
    private String lastTouchMain = "（主屏未触摸）";
    private String lastTouchSecondary = "（副屏未触摸）";

    private final Runnable refresh = new Runnable() {
        @Override
        public void run() {
            if (reportView != null) {
                reportView.setText(buildReport());
            }
            ui.postDelayed(this, 800L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        probe = FrameProbe.get();
        soak = new Soak(this, probe);

        setContentView(buildUi());
        probe.addListener(this);
        probe.start();

        log("探针启动 pid=" + android.os.Process.myPid()
                + " " + Build.MANUFACTURER + " " + Build.MODEL
                + " Android " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")");
        log("ABI=" + (Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "?"));
        openSecondary();
        ui.postDelayed(refresh, 300L);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (presentation == null && secondaryDisplay != null) {
            openSecondary();
        }
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        probe.stop();
        if (player != null) {
            player.release();
            player = null;
        }
        if (soak != null) {
            soak.stop("Activity 销毁");
        }
    }

    @Override
    public void onFrame() {
        if (overlay != null) {
            overlay.invalidate();
        }
        if (presentation != null) {
            presentation.invalidatePattern();
        }
    }

    // ---------- UI ----------

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.rgb(12, 14, 18));

        HorizontalScrollView bar = new HorizontalScrollView(this);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(8, 8, 8, 8);
        buttons.addView(button("刷新设备", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                log("手动刷新：见第 1 节");
            }
        }));
        secondaryButton = button("副屏开/关", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSecondary();
            }
        });
        buttons.addView(secondaryButton);
        buttons.addView(button("副屏弹键盘", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                requestSecondaryIme();
            }
        }));
        buttons.addView(button("播放 1080p30", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                togglePlayback();
            }
        }));
        buttons.addView(button("30 分钟压测", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleSoak();
            }
        }));
        buttons.addView(button("导出报告", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                exportReport();
            }
        }));
        bar.addView(buttons);

        FrameLayout videoBox = new FrameLayout(this);
        videoSurface = new SurfaceView(this);
        holder = videoSurface.getHolder();
        holder.addCallback(this);
        videoBox.addView(videoSurface, new FrameLayout.LayoutParams(MATCH, MATCH));
        overlay = new StatusOverlay(this);
        overlay.setOnTouchListener(new View.OnTouchListener() {
            @Override
            public boolean onTouch(View v, MotionEvent e) {
                int a = e.getActionMasked();
                if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE) {
                    lastTouchMain = String.format(Locale.US, "主屏 touch dev=%d (%.0f,%.0f) src=0x%x",
                            e.getDeviceId(), e.getX(), e.getY(), e.getSource());
                }
                return true;
            }
        });
        videoBox.addView(overlay, new FrameLayout.LayoutParams(MATCH, MATCH));

        ScrollView scroll = new ScrollView(this);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        reportView = new TextView(this);
        reportView.setTextSize(11f);
        reportView.setTextColor(Color.rgb(220, 230, 240));
        reportView.setTypeface(Typeface.MONOSPACE);
        reportView.setPadding(16, 16, 16, 8);
        col.addView(reportView);
        logView = new TextView(this);
        logView.setTextSize(10f);
        logView.setTextColor(Color.rgb(150, 200, 150));
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(16, 0, 16, 32);
        col.addView(logView);
        scroll.addView(col);

        root.addView(bar, new LinearLayout.LayoutParams(MATCH, WRAP));
        root.addView(videoBox, new LinearLayout.LayoutParams(MATCH, 0, 3f));
        root.addView(scroll, new LinearLayout.LayoutParams(MATCH, 0, 6f));
        return root;
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        return b;
    }

    private final class StatusOverlay extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        StatusOverlay(Context c) {
            super(c);
            p.setTypeface(Typeface.MONOSPACE);
            p.setColor(Color.WHITE);
            p.setTextSize(26f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            FrameProbe.get().markMainDraw();
            canvas.drawColor(0x55000000);
            FrameProbe.Stats s = FrameProbe.get().stats();
            long ticks = FrameProbe.get().ticks();
            double pct = ticks == 0 ? 0.0 : 100.0 * FrameProbe.get().bothTicks() / ticks;
            int y = 44;
            canvas.drawText("主屏 draw=" + FrameProbe.get().mainDraws(), 20, y, p);
            y += 34;
            canvas.drawText("副屏 draw=" + FrameProbe.get().secondaryDraws(), 20, y, p);
            y += 34;
            canvas.drawText(String.format(Locale.US, "vsync %.1fms p95 %.1fms", s.avgMs, s.p95Ms),
                    20, y, p);
            y += 34;
            canvas.drawText(String.format(Locale.US, "双窗同帧 %.1f%%", pct), 20, y, p);
            y += 34;
            canvas.drawText(lastTouchMain, 20, y, p);
        }
    }

    // ---------- 1 屏幕枚举 + 2 副屏 ----------

    private void openSecondary() {
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        Display[] all = dm == null ? new Display[0] : dm.getDisplays();
        Display target = null;
        for (Display d : all) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                target = d;
                break;
            }
        }
        if (target == null) {
            log("没有第二块屏：getDisplays() 只返回主屏");
            return;
        }
        secondaryDisplay = target;
        if (presentation != null) {
            presentation.dismiss();
            presentation = null;
        }
        try {
            presentation = new ProbePresentation(this, target, this);
            presentation.setOnShowListener(new android.content.DialogInterface.OnShowListener() {
                @Override
                public void onShow(android.content.DialogInterface dialog) {
                    log("副屏 Presentation 已显示 displayId=" + secondaryDisplay.getDisplayId());
                }
            });
            presentation.show();
            log("对 displayId=" + target.getDisplayId() + "（" + target.getName() + "）建立 Presentation");
        } catch (Exception e) {
            presentation = null;
            log("Presentation 建立失败: " + e);
        }
    }

    private void toggleSecondary() {
        if (presentation != null) {
            presentation.dismiss();
            presentation = null;
            secondaryGeometry = "（副屏窗口已关闭）";
            log("关闭副屏 Presentation");
        } else {
            openSecondary();
        }
    }

    private void requestSecondaryIme() {
        if (presentation == null) {
            log("副屏窗口没开，无法试输入法");
            return;
        }
        presentation.requestIme();
        log("已请求副屏输入框聚焦并弹键盘");
    }

    @Override
    public void onSecondaryTouch(String text) {
        lastTouchSecondary = text;
    }

    @Override
    public void onSecondaryShown(String geometry) {
        secondaryGeometry = geometry;
        Log.i(TAG, "副屏可画区 " + geometry);
    }

    @Override
    public void onSecondaryIme(boolean visible) {
        secondaryImeVisible = visible;
        log("副屏输入框 IME visible=" + visible);
    }

    // ---------- 5 播放 ----------

    private void togglePlayback() {
        if (player != null) {
            player.release();
            player = null;
            playing = false;
            videoInfo = "已停止";
            log("停止播放");
            return;
        }
        if (!surfaceReady) {
            log("Surface 还没就绪，稍后再点");
            return;
        }
        try {
            AssetFileDescriptor afd = getAssets().openFd("sample-1080p30.mp4");
            MediaPlayer mp = new MediaPlayer();
            mp.setDataSource(afd.getFileDescriptor(), afd.getStartOffset(), afd.getLength());
            mp.setSurface(holder.getSurface());
            mp.setLooping(true);
            mp.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override
                public void onPrepared(MediaPlayer m) {
                    m.start();
                    playing = true;
                    videoInfo = "播放中 " + m.getVideoWidth() + "x" + m.getVideoHeight()
                            + " " + m.getDuration() + "ms";
                    log("样片开始播放 " + videoInfo);
                }
            });
            mp.setOnErrorListener(new MediaPlayer.OnErrorListener() {
                @Override
                public boolean onError(MediaPlayer m, int what, int extra) {
                    log("MediaPlayer 错误 what=" + what + " extra=" + extra);
                    return false;
                }
            });
            player = mp;
            videoInfo = "准备中…";
            mp.prepareAsync();
            log("开始准备 1080p30 样片");
        } catch (IOException e) {
            log("样片打开失败: " + e);
        }
    }

    @Override
    public void surfaceCreated(SurfaceHolder h) {
        surfaceReady = true;
        log("Surface 就绪");
    }

    @Override
    public void surfaceChanged(SurfaceHolder h, int format, int width, int height) {
        Log.i(TAG, "Surface changed " + width + "x" + height);
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder h) {
        surfaceReady = false;
    }

    // ---------- 7 压测 / 导出 ----------

    private void toggleSoak() {
        if (soak.isRunning()) {
            soak.stop("手动停止");
            log("压测停止");
        } else {
            soak.start(30);
            log("压测开始，30 分钟，CSV=" + soak.csvPath());
        }
    }

    private void exportReport() {
        File dir = getExternalFilesDir(null);
        if (dir == null) {
            dir = getFilesDir();
        }
        String stamp = new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
        File f = new File(dir, "m0-report-" + stamp + ".txt");
        try {
            OutputStreamWriter w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8");
            w.write(buildReport());
            w.write("\n\n--- 事件日志 ---\n");
            w.write(logBuf.toString());
            w.close();
            toast("报告已写: " + f.getAbsolutePath());
            log("导出报告: " + f.getAbsolutePath());
        } catch (IOException e) {
            toast("导出失败: " + e);
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    private void log(String line) {
        Log.i(TAG, line);
        logBuf.append(line).append('\n');
        if (logBuf.length() > 20000) {
            logBuf.delete(0, logBuf.length() - 16000);
        }
        String[] lines = logBuf.toString().split("\n");
        int from = Math.max(0, lines.length - 40);
        StringBuilder tail = new StringBuilder();
        for (int i = from; i < lines.length; i++) {
            tail.append(lines[i]).append('\n');
        }
        if (logView != null) {
            logView.setText(tail.toString());
        }
    }

    // ---------- 报告 ----------

    private String buildReport() {
        StringBuilder b = new StringBuilder(6000);

        b.append("=== 0 设备 ===\n");
        b.append("  ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append("  Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        b.append("  ABI=").append(Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "?")
                .append("  pid=").append(android.os.Process.myPid()).append('\n');

        b.append("\n=== 1 屏幕枚举 ===\n");
        b.append(describeDisplays());

        b.append("\n=== 2 副屏窗口 ===\n");
        b.append("  Presentation: ").append(presentation == null ? "未建立" : "已建立")
                .append("  displayId=")
                .append(secondaryDisplay == null ? "-" : String.valueOf(secondaryDisplay.getDisplayId()))
                .append('\n');
        b.append("  副屏可画区: ").append(secondaryGeometry).append('\n');
        if (presentation != null) {
            b.append(presentation.insetText());
        }

        b.append("\n=== 3 两窗同 vsync ===\n");
        FrameProbe.Stats s = probe.stats();
        b.append(String.format(Locale.US,
                "  帧回调 %d 帧  avg=%.2fms p95=%.2fms max=%.2fms (~%.1ffps)  超额帧=%d%n",
                probe.totalFrames(), s.avgMs, s.p95Ms, s.maxMs, s.fps, s.droppedTicks));
        b.append("  主屏绘制 ").append(probe.mainDraws()).append(" 次，副屏绘制 ")
                .append(probe.secondaryDraws()).append(" 次\n");
        long ticks = probe.ticks();
        double pct = ProbeFormat.bothVsyncPercent(probe.bothTicks(), ticks);
        b.append(String.format(Locale.US, "  同一 vsync 内两窗都提交: %d/%d (%.1f%%)%n",
                probe.bothTicks(), ticks, pct));

        b.append("\n=== 4 触摸 ===\n");
        b.append("  触屏输入设备:\n").append(describeInputDevices());
        b.append("  最近主屏: ").append(lastTouchMain).append('\n');
        b.append("  最近副屏: ").append(lastTouchSecondary).append('\n');

        b.append("\n=== 5 上屏播放 + 下屏操作 ===\n");
        b.append("  surface=").append(surfaceReady ? "就绪" : "未就绪")
                .append("  状态=").append(videoInfo).append('\n');

        b.append("\n=== 6 副屏 IME ===\n");
        b.append("  副屏输入框 IME visible=").append(secondaryImeVisible).append('\n');
        b.append("  主屏窗口 IME visible=").append(mainImeVisible()).append('\n');

        b.append("\n=== 7 30 分钟压测 ===\n");
        b.append("  ").append(soak.summary());
        return b.toString();
    }

    private boolean mainImeVisible() {
        WindowInsets wi = reportView == null ? null : reportView.getRootWindowInsets();
        return wi != null && wi.isVisible(WindowInsets.Type.ime());
    }

    private String describeDisplays() {
        DisplayManager dm = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);
        Display[] ds = dm == null ? new Display[0] : dm.getDisplays();
        StringBuilder b = new StringBuilder();
        b.append("  getDisplays() 共 ").append(ds.length).append(" 块\n");
        for (Display d : ds) {
            DisplayMetrics m = new DisplayMetrics();
            d.getMetrics(m);
            Point real = new Point();
            d.getRealSize(real);
            Point size = new Point();
            d.getSize(size);
            Display.Mode mode = d.getMode();
            b.append("  id=").append(d.getDisplayId()).append("  name=").append(d.getName());
            if (d.getDisplayId() == Display.DEFAULT_DISPLAY) {
                b.append("  [DEFAULT]");
            }
            b.append('\n');
            b.append("     real=").append(real.x).append('x').append(real.y)
                    .append("  app=").append(size.x).append('x').append(size.y)
                    .append("  density=").append(m.densityDpi).append("dpi")
                    .append("  rotation=").append(d.getRotation()).append('\n');
            b.append("     refresh=").append(String.format(Locale.US, "%.2fHz", d.getRefreshRate()));
            if (mode != null) {
                b.append("  mode=").append(mode.getPhysicalWidth()).append('x')
                        .append(mode.getPhysicalHeight()).append('@')
                        .append(String.format(Locale.US, "%.2f", mode.getRefreshRate()));
            }
            b.append("  state=").append(d.getState()).append('\n');
        }
        android.graphics.Rect bounds = getWindowManager().getCurrentWindowMetrics().getBounds();
        b.append("  本窗口 bounds=").append(bounds.width()).append('x').append(bounds.height()).append('\n');
        return b.toString();
    }

    private String describeInputDevices() {
        StringBuilder b = new StringBuilder();
        int found = 0;
        for (int id : InputDevice.getDeviceIds()) {
            InputDevice d = InputDevice.getDevice(id);
            if (d == null) {
                continue;
            }
            int sources = d.getSources();
            if ((sources & InputDevice.SOURCE_TOUCHSCREEN) == 0) {
                continue;
            }
            found++;
            b.append("    id=").append(id).append("  name=").append(d.getName())
                    .append(String.format(Locale.US, "  vendor=%04x product=%04x", d.getVendorId(),
                            d.getProductId()))
                    .append("  src=0x").append(Integer.toHexString(sources)).append('\n');
        }
        if (found == 0) {
            b.append("    （没有 TOUCHSCREEN 设备，可能被 vendor 隐藏）\n");
        }
        return b.toString();
    }
}
