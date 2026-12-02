package com.xishensoft.duocut.probe;

import android.view.Choreographer;

import java.util.ArrayList;
import java.util.List;

/**
 * 进程内唯一的帧回调。它跑在 UI 线程的 Choreographer 上，两扇窗都由它驱动，
 * 因此能回答「同一个 vsync 里能不能把上下两屏一起提交」。
 */
public final class FrameProbe implements Choreographer.FrameCallback {

    public interface Listener {
        void onFrame();
    }

    private static final int RING = 240;

    private static FrameProbe instance;

    public static synchronized FrameProbe get() {
        if (instance == null) {
            instance = new FrameProbe();
        }
        return instance;
    }

    private final Choreographer choreographer = Choreographer.getInstance();
    private final long[] deltas = new long[RING];
    private final List<Listener> listeners = new ArrayList<>();

    private int count;
    private int head;
    private long lastFrameNanos;
    private long totalFrames;

    private volatile long mainDraws;
    private volatile long secondaryDraws;

    private long prevMainDraws;
    private long prevSecondaryDraws;
    private long bothTicks;
    private long mainOnlyTicks;
    private long secondaryOnlyTicks;
    private long idleTicks;

    private boolean running;

    private FrameProbe() {
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public void start() {
        if (running) {
            return;
        }
        running = true;
        lastFrameNanos = 0L;
        choreographer.removeFrameCallback(this);
        choreographer.postFrameCallback(this);
    }

    public void stop() {
        running = false;
        choreographer.removeFrameCallback(this);
    }

    @Override
    public void doFrame(long frameTimeNanos) {
        if (!running) {
            return;
        }
        totalFrames++;
        if (lastFrameNanos != 0L) {
            long delta = frameTimeNanos - lastFrameNanos;
            if (delta > 0 && delta < 1000000000L) {
                deltas[head] = delta;
                head = (head + 1) % RING;
                if (count < RING) {
                    count++;
                }
            }
        }
        lastFrameNanos = frameTimeNanos;

        long main = mainDraws;
        long secondary = secondaryDraws;
        boolean mainDrew = main != prevMainDraws;
        boolean secondaryDrew = secondary != prevSecondaryDraws;
        if (mainDrew && secondaryDrew) {
            bothTicks++;
        } else if (mainDrew) {
            mainOnlyTicks++;
        } else if (secondaryDrew) {
            secondaryOnlyTicks++;
        } else {
            idleTicks++;
        }
        prevMainDraws = main;
        prevSecondaryDraws = secondary;

        for (int i = listeners.size() - 1; i >= 0; i--) {
            listeners.get(i).onFrame();
        }
        choreographer.postFrameCallback(this);
    }

    public void markMainDraw() {
        mainDraws++;
    }

    public void markSecondaryDraw() {
        secondaryDraws++;
    }

    public long totalFrames() {
        return totalFrames;
    }

    public long mainDraws() {
        return mainDraws;
    }

    public long secondaryDraws() {
        return secondaryDraws;
    }

    public long bothTicks() {
        return bothTicks;
    }

    public long ticks() {
        return bothTicks + mainOnlyTicks + secondaryOnlyTicks + idleTicks;
    }

    public Stats stats() {
        Stats s = new Stats();
        if (count == 0) {
            return s;
        }
        long[] copy = new long[count];
        for (int i = 0; i < count; i++) {
            int idx = (head - count + i) % RING;
            if (idx < 0) {
                idx += RING;
            }
            copy[i] = deltas[idx];
        }
        long sum = 0L;
        long min = Long.MAX_VALUE;
        long max = 0L;
        for (long v : copy) {
            sum += v;
            if (v < min) {
                min = v;
            }
            if (v > max) {
                max = v;
            }
        }
        java.util.Arrays.sort(copy);
        s.avgMs = sum / (double) count / 1000000.0;
        s.minMs = min / 1000000.0;
        s.maxMs = max / 1000000.0;
        s.p95Ms = copy[Math.min(count - 1, (int) (count * 0.95))] / 1000000.0;
        s.fps = s.avgMs > 0 ? 1000.0 / s.avgMs : 0.0;
        double median = copy[count / 2] / 1000000.0;
        int dropped = 0;
        for (long v : copy) {
            if (v / 1000000.0 > median * 1.5) {
                dropped++;
            }
        }
        s.droppedTicks = dropped;
        return s;
    }

    public static final class Stats {
        public double avgMs;
        public double minMs;
        public double maxMs;
        public double p95Ms;
        public double fps;
        public int droppedTicks;
    }
}
