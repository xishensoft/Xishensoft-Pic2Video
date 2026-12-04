package com.xishensoft.duocut.probe;

import java.util.Locale;

/**
 * 探针里不依赖 Android 的那部分计算：CSV 行、温度换算、同 vsync 占比。
 *
 * <p>单独成类不是为了好看，是为了能被桌面 JVM 直接编译测试（verify/OfflineChecks.java）。
 * 这里不许出现 android.* 与 java.io，否则 verify.ps1 就得伪造半个框架。
 */
public final class ProbeFormat {

    private ProbeFormat() {
    }

    public static String csvHeader() {
        return "elapsed_s,frames,draw_main,draw_secondary,avg_ms,p95_ms,dropped,"
                + "java_heap_mb,native_heap_mb,temp_c,thermal_zone\n";
    }

    public static String csvRow(double elapsedSec, long frames, long drawMain, long drawSecondary,
            double avgMs, double p95Ms, int dropped, long javaHeapBytes, long nativeHeapBytes,
            double celsius, String zone) {
        return String.format(Locale.US, "%.0f,%d,%d,%d,%.2f,%.2f,%d,%.1f,%.1f,%.1f,%s%n",
                elapsedSec, frames, drawMain, drawSecondary, avgMs, p95Ms, dropped,
                javaHeapBytes / 1048576.0, nativeHeapBytes / 1048576.0, celsius,
                zone == null ? "-" : zone);
    }

    /** sysfs 的 temp 有两种常见写法：毫摄氏度（42000）与摄氏度（42）；读不出来的给 -1。 */
    public static double parseTempCelsius(String raw) {
        if (raw == null) {
            return -1.0;
        }
        String s = raw.trim();
        if (s.isEmpty()) {
            return -1.0;
        }
        try {
            double v = Double.parseDouble(s);
            return v > 1000 ? v / 1000.0 : v;
        } catch (NumberFormatException e) {
            return -1.0;
        }
    }

    /** 第 3 项探针的判据：同一个 vsync 里两窗都提交的比例。ticks 为 0 时给 0。 */
    public static double bothVsyncPercent(long bothTicks, long ticks) {
        return ticks == 0 ? 0.0 : 100.0 * bothTicks / ticks;
    }
}
