package com.xishensoft.duocut.probe;

import java.lang.reflect.Field;

/**
 * 不接实机就能跑的检查：用桌面 JVM 直接驱动产线上的 FrameProbe 与 ProbeFormat。
 * 由 verify.ps1 编译运行；任何一项 FAIL 都以非 0 退出。
 */
public final class OfflineChecks {

    private static final long NS_PER_MS = 1000000L;
    private static final long TICK_120 = 8333333L;
    private static final long TICK_60 = 16666667L;

    private static int passed;
    private static int failed;

    private OfflineChecks() {
    }

    public static void main(String[] args) throws Exception {
        System.out.println("java=" + System.getProperty("java.version")
                + " os=" + System.getProperty("os.name"));

        frameUniform120Hz();
        frameSpikeCounted();
        frameRingKeepsWindow();
        frameTickAttribution();
        frameFirstFrameSkipped();
        frameDeltaFilter();
        frameSingleSample();

        csvHeaderExact();
        csvRowExact();
        csvRowNullZone();
        tempParsing();
        bothPercent();

        System.out.println("checks=" + (passed + failed) + " passed=" + passed + " failed=" + failed);
        if (failed > 0) {
            System.exit(1);
        }
    }

    // ---------- 第 3 项：帧间隔统计 ----------

    private static void frameUniform120Hz() throws Exception {
        FrameProbe p = freshProbe();
        long t0 = 1000000000L;
        for (int i = 0; i <= 120; i++) {
            p.doFrame(t0 + i * TICK_120);
        }
        FrameProbe.Stats s = p.stats();
        near("uniform120 avg", s.avgMs, 8.3333, 0.001);
        near("uniform120 min", s.minMs, 8.3333, 0.001);
        near("uniform120 max", s.maxMs, 8.3333, 0.001);
        near("uniform120 p95", s.p95Ms, 8.3333, 0.001);
        near("uniform120 fps", s.fps, 120.0, 0.05);
        eq("uniform120 dropped", 0, s.droppedTicks);
        eq("uniform120 totalFrames", 121L, p.totalFrames());
    }

    private static void frameSpikeCounted() throws Exception {
        // 5/120 的尖峰（约 4%）不该把 p95 顶上去。
        FrameProbe p = freshProbe();
        long t = 1000000000L;
        p.doFrame(t);
        for (int i = 1; i <= 120; i++) {
            long step = (i % 24 == 0) ? 20 * NS_PER_MS : TICK_120;
            t += step;
            p.doFrame(t);
        }
        FrameProbe.Stats s = p.stats();
        near("spike avg", s.avgMs, (115 * 8.3333 + 5 * 20.0) / 120.0, 0.02);
        near("spike max", s.maxMs, 20.0, 0.001);
        near("spike p95", s.p95Ms, 8.3333, 0.001);
        eq("spike dropped", 5, s.droppedTicks);

        // 6/120 正好 5%：p95 的取整会把第一个尖峰算进来。这是边界行为，记下来免得以后误判。
        FrameProbe q = freshProbe();
        long u = 1000000000L;
        q.doFrame(u);
        for (int i = 1; i <= 120; i++) {
            long step = (i % 20 == 0) ? 20 * NS_PER_MS : TICK_120;
            u += step;
            q.doFrame(u);
        }
        FrameProbe.Stats b = q.stats();
        near("spike5pct p95 is boundary", b.p95Ms, 20.0, 0.001);
        eq("spike5pct dropped", 6, b.droppedTicks);
    }

    private static void frameRingKeepsWindow() throws Exception {
        FrameProbe p = freshProbe();
        long t = 1000000000L;
        p.doFrame(t);
        for (int i = 0; i < 300; i++) {
            long step = (i < 60) ? 20 * NS_PER_MS : TICK_120;
            t += step;
            p.doFrame(t);
        }
        FrameProbe.Stats s = p.stats();
        eq("ring totalFrames", 301L, p.totalFrames());
        near("ring avg is last 240", s.avgMs, 8.3333, 0.001);
        near("ring max is last 240", s.maxMs, 8.3333, 0.001);
        eq("ring dropped", 0, s.droppedTicks);
    }

    private static void frameTickAttribution() throws Exception {
        FrameProbe p = freshProbe();
        long t = 1000000000L;
        for (int i = 0; i < 10; i++) {
            p.markMainDraw();
            p.markSecondaryDraw();
            t += TICK_120;
            p.doFrame(t);
        }
        for (int i = 0; i < 5; i++) {
            p.markMainDraw();
            t += TICK_120;
            p.doFrame(t);
        }
        for (int i = 0; i < 3; i++) {
            p.markSecondaryDraw();
            t += TICK_120;
            p.doFrame(t);
        }
        for (int i = 0; i < 2; i++) {
            t += TICK_120;
            p.doFrame(t);
        }
        eq("ticks both", 10L, p.bothTicks());
        eq("ticks total", 20L, p.ticks());
        eq("ticks mainDraws", 15L, p.mainDraws());
        eq("ticks secondaryDraws", 13L, p.secondaryDraws());
        near("ticks pct", ProbeFormat.bothVsyncPercent(p.bothTicks(), p.ticks()), 50.0, 1e-9);
    }

    private static void frameFirstFrameSkipped() throws Exception {
        FrameProbe p = freshProbe();
        p.doFrame(1000000000L);
        FrameProbe.Stats s = p.stats();
        eq("firstFrame totalFrames", 1L, p.totalFrames());
        near("firstFrame avg", s.avgMs, 0.0, 1e-12);
        eq("firstFrame dropped", 0, s.droppedTicks);
    }

    private static void frameDeltaFilter() throws Exception {
        FrameProbe p = freshProbe();
        long t0 = 1000000000L;
        p.doFrame(t0);
        p.doFrame(t0);                       // delta = 0
        p.doFrame(t0 + 2000000000L);         // delta = 2s，超过 1s 上限
        p.doFrame(t0 + 2000000000L + TICK_120);
        FrameProbe.Stats s = p.stats();
        near("deltaFilter avg keeps only valid", s.avgMs, 8.3333, 0.001);
        eq("deltaFilter totalFrames", 4L, p.totalFrames());
    }

    private static void frameSingleSample() throws Exception {
        FrameProbe p = freshProbe();
        long t = 1000000000L;
        p.doFrame(t);
        p.doFrame(t + TICK_60);
        FrameProbe.Stats s = p.stats();
        near("single avg", s.avgMs, 16.6667, 0.001);
        near("single p95", s.p95Ms, 16.6667, 0.001);
        near("single fps", s.fps, 60.0, 0.05);
        eq("single dropped", 0, s.droppedTicks);
    }

    // ---------- 第 7 项：CSV 与温度 ----------

    private static void csvHeaderExact() {
        String want = "elapsed_s,frames,draw_main,draw_secondary,avg_ms,p95_ms,dropped,"
                + "java_heap_mb,native_heap_mb,temp_c,thermal_zone\n";
        eq("csvHeader", want, ProbeFormat.csvHeader());
    }

    private static void csvRowExact() {
        String got = ProbeFormat.csvRow(10.0, 1200, 600, 600, 8.3333, 9.1, 0,
                104857600L, 52428800L, 42.5, "cpu-0").replace("\r\n", "\n");
        String want = "10,1200,600,600,8.33,9.10,0,100.0,50.0,42.5,cpu-0\n";
        eq("csvRow", want, got);
    }

    private static void csvRowNullZone() {
        String got = ProbeFormat.csvRow(0.0, 0, 0, 0, 0.0, 0.0, 0, 0L, 0L, -1.0, null)
                .replace("\r\n", "\n");
        eq("csvRowNullZone", "0,0,0,0,0.00,0.00,0,0.0,0.0,-1.0,-\n", got);
    }

    private static void tempParsing() {
        near("temp milli", ProbeFormat.parseTempCelsius("42000"), 42.0, 1e-9);
        near("temp celsius", ProbeFormat.parseTempCelsius("42"), 42.0, 1e-9);
        near("temp padded", ProbeFormat.parseTempCelsius("  38500 \n"), 38.5, 1e-9);
        near("temp text", ProbeFormat.parseTempCelsius("abc"), -1.0, 1e-9);
        near("temp empty", ProbeFormat.parseTempCelsius(""), -1.0, 1e-9);
        near("temp null", ProbeFormat.parseTempCelsius(null), -1.0, 1e-9);
    }

    private static void bothPercent() {
        near("pct 19/20", ProbeFormat.bothVsyncPercent(19, 20), 95.0, 1e-9);
        near("pct 0/0", ProbeFormat.bothVsyncPercent(0, 0), 0.0, 1e-9);
        near("pct 240/240", ProbeFormat.bothVsyncPercent(240, 240), 100.0, 1e-9);
    }

    // ---------- 工具 ----------

    private static FrameProbe freshProbe() throws Exception {
        FrameProbe p = FrameProbe.get();
        for (String name : new String[]{"count", "head", "lastFrameNanos", "totalFrames",
                "mainDraws", "secondaryDraws", "prevMainDraws", "prevSecondaryDraws",
                "bothTicks", "mainOnlyTicks", "secondaryOnlyTicks", "idleTicks"}) {
            zero(field(name), p);
        }
        field("running").setBoolean(p, false);
        p.start();
        return p;
    }

    private static void zero(Field f, FrameProbe p) throws Exception {
        Class<?> t = f.getType();
        if (t == int.class) {
            f.setInt(p, 0);
        } else if (t == long.class) {
            f.setLong(p, 0L);
        } else {
            throw new IllegalStateException("unexpected field type " + t + " for " + f.getName());
        }
    }

    private static Field field(String name) throws Exception {
        Field f = FrameProbe.class.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static void eq(String name, long want, long got) {
        report(name, want == got, "want=" + want + " got=" + got);
    }

    private static void eq(String name, String want, String got) {
        report(name, want.equals(got), "want=[" + want + "] got=[" + got + "]");
    }

    private static void near(String name, double got, double want, double tol) {
        report(name, Math.abs(got - want) <= tol,
                "want=" + want + " got=" + got + " tol=" + tol);
    }

    private static void report(String name, boolean ok, String detail) {
        if (ok) {
            passed++;
            System.out.println("PASS " + name);
        } else {
            failed++;
            System.out.println("FAIL " + name + "  " + detail);
        }
    }
}
