package com.xishensoft.duocut.probe;

import android.content.Context;
import android.os.Debug;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.util.Locale;

/** 30 分钟稳定性压测：每 10 秒落一条 CSV，记帧、抽屉、Java 堆、native 堆与温度。 */
public final class Soak {

    private static final long SAMPLE_MS = 10000L;

    private final Context context;
    private final FrameProbe probe;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private OutputStreamWriter writer;
    private long startedAt;
    private long durationMs;
    private int samples;
    private boolean running;
    private String lastLine = "（未开始）";
    private String path = "（未开始）";

    private final Runnable sampler = new Runnable() {
        @Override
        public void run() {
            sample();
        }
    };

    public Soak(Context context, FrameProbe probe) {
        this.context = context;
        this.probe = probe;
    }

    public boolean isRunning() {
        return running;
    }

    public String csvPath() {
        return path;
    }

    public void start(int minutes) {
        if (running) {
            return;
        }
        durationMs = minutes * 60000L;
        startedAt = SystemClock.elapsedRealtime();
        samples = 0;
        running = true;

        File dir = context.getExternalFilesDir(null);
        if (dir == null) {
            dir = context.getFilesDir();
        }
        String stamp = new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
                .format(new java.util.Date());
        File f = new File(dir, "m0-soak-" + stamp + ".csv");
        path = f.getAbsolutePath();
        try {
            writer = new OutputStreamWriter(new FileOutputStream(f, false), "UTF-8");
            writer.write("elapsed_s,frames,draw_main,draw_secondary,avg_ms,p95_ms,dropped,"
                    + "java_heap_mb,native_heap_mb,temp_c,thermal_zone\n");
            writer.flush();
        } catch (IOException e) {
            writer = null;
            lastLine = "CSV 打不开: " + e;
        }
        handler.postDelayed(sampler, SAMPLE_MS);
    }

    public void stop(String reason) {
        if (!running) {
            return;
        }
        running = false;
        handler.removeCallbacks(sampler);
        closeWriter();
        lastLine = "已停止（" + reason + "），共 " + samples + " 条采样";
    }

    public String summary() {
        StringBuilder b = new StringBuilder();
        if (running) {
            long elapsed = SystemClock.elapsedRealtime() - startedAt;
            b.append(String.format(Locale.US, "状态=运行中  已跑 %.1f/%.0f 分钟  采样 %d 条%n",
                    elapsed / 60000.0, durationMs / 60000.0, samples));
        } else {
            b.append("状态=未运行  上次: ").append(lastLine).append('\n');
        }
        b.append("CSV: ").append(path).append('\n');
        return b.toString();
    }

    private void sample() {
        if (!running) {
            return;
        }
        long elapsed = SystemClock.elapsedRealtime() - startedAt;
        FrameProbe.Stats s = probe.stats();
        Runtime rt = Runtime.getRuntime();
        long javaHeap = rt.totalMemory() - rt.freeMemory();
        long nativeHeap = Debug.getNativeHeapAllocatedSize();
        Thermal t = readThermal();
        String line = String.format(Locale.US,
                "%.0f,%d,%d,%d,%.2f,%.2f,%d,%.1f,%.1f,%.1f,%s%n",
                elapsed / 1000.0, probe.totalFrames(), probe.mainDraws(), probe.secondaryDraws(),
                s.avgMs, s.p95Ms, s.droppedTicks,
                javaHeap / 1048576.0, nativeHeap / 1048576.0, t.celsius, t.zone);
        if (writer != null) {
            try {
                writer.write(line);
                writer.flush();
            } catch (IOException e) {
                lastLine = "写 CSV 失败: " + e;
            }
        }
        samples++;
        lastLine = String.format(Locale.US, "%.0fs java=%.0fMB native=%.0fMB 最高温=%.1fC(%s)",
                elapsed / 1000.0, javaHeap / 1048576.0, nativeHeap / 1048576.0, t.celsius, t.zone);

        if (elapsed >= durationMs) {
            stop("跑满 " + (durationMs / 60000L) + " 分钟");
            return;
        }
        handler.postDelayed(sampler, SAMPLE_MS);
    }

    private void closeWriter() {
        if (writer != null) {
            try {
                writer.close();
            } catch (IOException ignored) {
                // 关掉就好
            }
            writer = null;
        }
    }

    private static final class Thermal {
        double celsius = -1.0;
        String zone = "-";
    }

    /** 温度不是公开 API；能读 /sys 就读，读不到就记 -1。 */
    private static Thermal readThermal() {
        Thermal t = new Thermal();
        File base = new File("/sys/class/thermal");
        File[] zones = base.listFiles();
        if (zones == null) {
            return t;
        }
        double best = -1.0;
        String bestName = "-";
        for (File z : zones) {
            String name = z.getName();
            if (!name.startsWith("thermal_zone")) {
                continue;
            }
            String type = readOne(new File(z, "type"));
            String raw = readOne(new File(z, "temp"));
            if (raw == null || raw.isEmpty()) {
                continue;
            }
            try {
                double v = Double.parseDouble(raw.trim());
                if (v > 1000) {
                    v = v / 1000.0;
                }
                if (v > best) {
                    best = v;
                    bestName = type == null ? name : type.trim();
                }
            } catch (NumberFormatException ignored) {
                // 有些 zone 不是数字
            }
        }
        t.celsius = best;
        t.zone = bestName;
        return t;
    }

    private static String readOne(File f) {
        if (!f.isFile() || !f.canRead()) {
            return null;
        }
        try {
            java.io.BufferedReader r = new java.io.BufferedReader(
                    new java.io.InputStreamReader(new java.io.FileInputStream(f), "UTF-8"));
            try {
                return r.readLine();
            } finally {
                r.close();
            }
        } catch (IOException e) {
            return null;
        }
    }
}
