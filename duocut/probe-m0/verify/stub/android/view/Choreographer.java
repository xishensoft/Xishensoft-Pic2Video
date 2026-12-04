package android.view;

/**
 * 桌面 JVM 上的替身：只够 FrameProbe 编译与手动驱动。
 * 真机上 Choreographer.postFrameCallback 由系统 vsync 回调；这里什么都不排，
 * 测试自己调 doFrame(frameTimeNanos) 喂时间戳。
 */
public final class Choreographer {

    private static final Choreographer INSTANCE = new Choreographer();

    public interface FrameCallback {
        void doFrame(long frameTimeNanos);
    }

    private Choreographer() {
    }

    public static Choreographer getInstance() {
        return INSTANCE;
    }

    public void postFrameCallback(FrameCallback callback) {
    }

    public void removeFrameCallback(FrameCallback callback) {
    }
}
