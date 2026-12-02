package com.xishensoft.duocut.probe;

import android.app.Presentation;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.TextView;

import java.util.Locale;

/** 下屏窗口：棋盘格测试图案 + 触摸回显 + 一个用来试输入法的输入框。 */
public class ProbePresentation extends Presentation {

    public interface Sink {
        void onSecondaryTouch(String text);

        void onSecondaryShown(String geometry);

        void onSecondaryIme(boolean visible);
    }

    private static final String TAG = "DuoProbeM0";

    private final Sink sink;

    private PatternView pattern;
    private EditText edit;
    private TextView geometry;

    public ProbePresentation(Context outerContext, Display display, Sink sink) {
        super(outerContext, display);
        this.sink = sink;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        FrameLayout root = new FrameLayout(getContext());
        pattern = new PatternView(getContext());
        root.addView(pattern, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        geometry = new TextView(getContext());
        geometry.setTextColor(Color.WHITE);
        geometry.setTextSize(14f);
        geometry.setBackgroundColor(0x99000000);
        geometry.setPadding(16, 8, 16, 8);
        FrameLayout.LayoutParams gp = new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
        gp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        gp.topMargin = 16;
        root.addView(geometry, gp);

        edit = new EditText(getContext());
        edit.setHint("点这里，看键盘落在哪块屏");
        edit.setInputType(InputType.TYPE_CLASS_TEXT);
        edit.setTextColor(Color.WHITE);
        edit.setHintTextColor(0xFFAAAAAA);
        FrameLayout.LayoutParams ep = new FrameLayout.LayoutParams(640,
                FrameLayout.LayoutParams.WRAP_CONTENT);
        ep.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        ep.bottomMargin = 32;
        root.addView(edit, ep);

        edit.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                Log.i(TAG, "副屏输入框 focus=" + hasFocus);
                if (hasFocus) {
                    postImeState();
                }
            }
        });

        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (pattern != null) {
            pattern.post(new Runnable() {
                @Override
                public void run() {
                    reportGeometry();
                }
            });
        }
    }

    /** 由主 Activity 每帧调用，让下屏也连续出帧。 */
    public void invalidatePattern() {
        if (pattern != null) {
            pattern.invalidate();
        }
    }

    public void requestIme() {
        if (edit == null) {
            return;
        }
        edit.requestFocus();
        InputMethodManager imm = (InputMethodManager) getContext()
                .getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT);
        }
        edit.postDelayed(new Runnable() {
            @Override
            public void run() {
                postImeState();
            }
        }, 800);
    }

    public String insetText() {
        if (pattern == null) {
            return "  副屏视图未建立\n";
        }
        WindowInsets insets = pattern.getRootWindowInsets();
        if (insets == null) {
            return "  insets=null\n";
        }
        return "  systemBars=" + insets.getInsets(WindowInsets.Type.systemBars())
                + "  cutout=" + insets.getInsets(WindowInsets.Type.displayCutout())
                + "\n";
    }

    private void reportGeometry() {
        if (pattern == null) {
            return;
        }
        int w = pattern.getWidth();
        int h = pattern.getHeight();
        String ins = insetText();
        if (geometry != null) {
            geometry.setText("副屏 draw 区 " + w + "x" + h + " px\n" + ins);
        }
        sink.onSecondaryShown(w + "x" + h);
        Log.i(TAG, "副屏可画区 " + w + "x" + h + " " + ins);
    }

    private void postImeState() {
        WindowInsets wi = edit == null ? null : edit.getRootWindowInsets();
        boolean visible = wi != null && wi.isVisible(WindowInsets.Type.ime());
        sink.onSecondaryIme(visible);
    }

    private final class PatternView extends View {

        private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint marker = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint text = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String lastTouch = "（未触摸）";

        PatternView(Context context) {
            super(context);
            setBackgroundColor(Color.rgb(18, 22, 30));
            grid.setColor(0x5533AAFF);
            grid.setStyle(Paint.Style.STROKE);
            grid.setStrokeWidth(1f);
            marker.setColor(Color.rgb(255, 200, 0));
            marker.setStyle(Paint.Style.STROKE);
            text.setColor(Color.WHITE);
            text.setTextSize(26f);
            text.setTypeface(Typeface.MONOSPACE);
            setKeepScreenOn(true);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            FrameProbe.get().markSecondaryDraw();
            int w = getWidth();
            int h = getHeight();
            for (int x = 0; x <= w; x += 100) {
                canvas.drawLine(x, 0, x, h, grid);
            }
            for (int y = 0; y <= h; y += 100) {
                canvas.drawLine(0, y, w, y, grid);
            }
            marker.setStrokeWidth(4f);
            canvas.drawRect(2, 2, w - 2, h - 2, marker);
            canvas.drawLine(w / 2f - 40, h / 2f, w / 2f + 40, h / 2f, marker);
            canvas.drawLine(w / 2f, h / 2f - 40, w / 2f, h / 2f + 40, marker);

            canvas.drawText("下屏 " + w + "x" + h + " px", 24, 72, text);
            canvas.drawText("draw=" + FrameProbe.get().secondaryDraws(), 24, 112, text);
            canvas.drawText(lastTouch, 24, h - 120, text);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            int action = event.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_MOVE) {
                lastTouch = String.format(Locale.US,
                        "touch dev=%d (%.0f,%.0f) src=0x%x tool=%d",
                        event.getDeviceId(), event.getX(), event.getY(),
                        event.getSource(), event.getToolType(0));
                if (action == MotionEvent.ACTION_DOWN) {
                    sink.onSecondaryTouch(lastTouch);
                    Log.i(TAG, "副屏 " + lastTouch);
                }
            }
            invalidate();
            return true;
        }
    }
}
