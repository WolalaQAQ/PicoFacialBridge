package dev.pico.facialprobe;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.os.SystemClock;
import android.content.pm.PackageManager;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.util.concurrent.atomic.AtomicBoolean;

public final class MainActivity extends Activity {
    private static final int BG = 0xFF1A1917, TEXT = 0xFFF0ECE4, MUTED = 0xFFA69F93, ACCENT = 0xFFD97757;
    private static final int INSET = 0xFF1E1D1B, INSET_STROKE = 0xFF2F2D29;
    private final AtomicBoolean running = new AtomicBoolean();
    private final AtomicBoolean stop = new AtomicBoolean();
    private TextView output;
    private LinearLayout layout;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG); getWindow().setNavigationBarColor(BG);
        layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setBackgroundColor(BG);
        layout.setPadding(dp(28), dp(24), dp(28), dp(20));
        LinearLayout header = new LinearLayout(this); header.setGravity(Gravity.CENTER_VERTICAL);
        View mark = new View(this);
        GradientDrawable dot = new GradientDrawable(); dot.setShape(GradientDrawable.OVAL);
        dot.setColor(ACCENT); dot.setStroke(dp(5), 0x33D97757); mark.setBackground(dot);
        header.addView(mark, new LinearLayout.LayoutParams(dp(22), dp(22)));
        LinearLayout titles = new LinearLayout(this); titles.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(0, -2, 1); titleParams.leftMargin = dp(14);
        header.addView(titles, titleParams);
        titles.addView(text("Binder Probe", 26, TEXT, Typeface.SERIF));
        titles.addView(text("PicoFacialBridge · diagnostic", 13, MUTED, Typeface.SANS_SERIF));
        Button start = button("Run Binder Probe (60 seconds)", true);
        Button halt = button("Stop Probe", false);
        LinearLayout actions = new LinearLayout(this);
        actions.addView(start, weighted(0)); actions.addView(halt, weighted(dp(10)));
        output = text("", 13, 0xFFD8D2C7, Typeface.MONOSPACE); output.setTextIsSelectable(true);
        output.setLineSpacing(dp(2), 1);
        ScrollView scroll = new ScrollView(this); scroll.addView(output);
        scroll.setPadding(dp(16), dp(12), dp(16), dp(12));
        scroll.setBackground(shape(INSET, INSET_STROKE, 14));
        layout.addView(header);
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(-1, -2); actionParams.topMargin = dp(22);
        layout.addView(actions, actionParams);
        LinearLayout.LayoutParams scrollParams = new LinearLayout.LayoutParams(-1, 0, 1); scrollParams.topMargin = dp(16);
        layout.addView(scroll, scrollParams);
        setContentView(layout);
        start.setOnClickListener(v -> requestOrRun());
        halt.setOnClickListener(v -> stop.set(true));
        if (getIntent().getBooleanExtra("stim", false)) {
            // Luminance stimulus mode: full-screen white/black alternation, for pupil
            // validation. The probe still runs; each phase change is logged as a
            // "STIM phase=..." line on the same log tag, so the phases can be aligned
            // with the EYE/EYEGATE samples by logcat timestamp.
            header.setVisibility(View.GONE);
            actions.setVisibility(View.GONE);
            scroll.setVisibility(View.GONE);
            runStimulus();
        } else if (getIntent().getBooleanExtra("autorun", false)) {
            requestOrRun();
        }
    }

    private int dp(float value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private TextView text(String value, int size, int color, Typeface face) {
        TextView view = new TextView(this); view.setText(value); view.setTextSize(size);
        view.setTextColor(color); view.setTypeface(face); return view;
    }

    private GradientDrawable shape(int fill, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable(); drawable.setColor(fill);
        drawable.setCornerRadius(dp(radius)); drawable.setStroke(Math.max(1, dp(1)), stroke); return drawable;
    }

    private Button button(String label, boolean primary) {
        Button view = new Button(this); view.setText(label); view.setAllCaps(false); view.setTextSize(15);
        view.setTypeface(Typeface.create(Typeface.SANS_SERIF, 500, false));
        view.setTextColor(primary ? 0xFFFFF8F3 : TEXT);
        view.setMinHeight(dp(50)); view.setMinimumHeight(dp(50)); view.setPadding(dp(18), dp(10), dp(18), dp(10));
        view.setStateListAnimator(null); view.setElevation(0);
        int fill = primary ? ACCENT : 0xFF302E2A, stroke = primary ? ACCENT : 0xFF45423C;
        StateListDrawable states = new StateListDrawable();
        states.setEnterFadeDuration(120); states.setExitFadeDuration(180);
        GradientDrawable warm = shape(fill, primary ? 0xFFEBB9A5 : 0xFF5A554D, 14); warm.setStroke(dp(1.5f), primary ? 0xFFEBB9A5 : 0xFF5A554D);
        states.addState(new int[]{android.R.attr.state_pressed}, shape(primary ? 0xFFC6613F : INSET, primary ? 0xFFC6613F : 0xFF5A554D, 14));
        states.addState(new int[]{android.R.attr.state_hovered}, warm);
        states.addState(new int[]{android.R.attr.state_focused}, warm);
        states.addState(new int[0], shape(fill, stroke, 14));
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x33FFFFFF : 0x22D97757), states, null));
        return view;
    }

    private LinearLayout.LayoutParams weighted(int leftMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1); params.leftMargin = leftMargin; return params;
    }

    private void runStimulus() {
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final int total = Math.max(10, Math.min(300, getIntent().getIntExtra("seconds", 45)));
        final int phaseMs = Math.max(1000, getIntent().getIntExtra("phaseMs", 4000));
        new Thread(() -> {
            long end = SystemClock.elapsedRealtime() + total * 1000L;
            boolean white = false;   // start dark so the first transition is dilate -> constrict
            while (!stop.get() && SystemClock.elapsedRealtime() < end) {
                final int color = white ? Color.WHITE : Color.BLACK;
                report("STIM phase=" + (white ? "WHITE" : "BLACK") + " phaseMs=" + phaseMs);
                runOnUiThread(() -> layout.setBackgroundColor(color));
                SystemClock.sleep(phaseMs);
                white = !white;
            }
            report("STIM done");
        }, "PicoStimulus").start();
        requestOrRun();
    }

    private void requestOrRun() {
        try {
            String[] declared = getPackageManager().getPackageInfo(getPackageName(), PackageManager.GET_PERMISSIONS).requestedPermissions;
            if (declared != null && declared.length > 0
                    && (checkSelfPermission("com.picovr.permission.EYE_TRACKING") != PackageManager.PERMISSION_GRANTED
                    || checkSelfPermission("com.picovr.permission.FACE_TRACKING") != PackageManager.PERMISSION_GRANTED)) {
                report("USER_PERMISSION_REQUEST eye + face");
                requestPermissions(new String[]{"com.picovr.permission.EYE_TRACKING", "com.picovr.permission.FACE_TRACKING"}, 10);
                return;
            }
        } catch (PackageManager.NameNotFoundException e) { report(e.toString()); return; }
        runProbe();
    }

    @Override public void onRequestPermissionsResult(int code, String[] names, int[] grants) {
        super.onRequestPermissionsResult(code, names, grants);
        for (int i = 0; i < names.length; i++) report("USER_PERMISSION_RESULT " + names[i] + "=" + grants[i]);
        if (code == 10) runProbe();
    }

    private void runProbe() {
        if (!running.compareAndSet(false, true)) return;
        stop.set(false); output.setText("");
        new Thread(() -> {
            try {
                new BinderProbe(this, this::report).run(stop,
                        Math.max(5, Math.min(300, getIntent().getIntExtra("seconds", 60))));
            } catch (Exception e) { report("UNEXPECTED " + Log.getStackTraceString(e)); }
            finally { running.set(false); }
        }, "PicoBinderProbe").start();
    }

    private void report(String line) {
        Log.i("PicoBinderProbe", line);
        runOnUiThread(() -> {
            if (output.length() > 24000) output.setText(output.getText().subSequence(output.length() - 12000, output.length()));
            output.append(line + "\n");
        });
    }

    @Override public void onDestroy() { stop.set(true); super.onDestroy(); }
}
