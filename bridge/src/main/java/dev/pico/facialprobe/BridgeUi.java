package dev.pico.facialprobe;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Warm-dark visual tokens and the small set of building blocks used by the dashboard. */
final class BridgeUi {
    static final int BG = 0xFF1A1917, BG_DEEP = 0xFF161513, SURFACE = 0xFF252421, BORDER = 0xFF36342F;
    static final int INSET = 0xFF1E1D1B, INSET_STROKE = 0xFF2F2D29, RAISED = 0xFF302E2A, RAISED_STROKE = 0xFF45423C;
    static final int HOVER_STROKE = 0xFF5A554D, DIVIDER = 0xFF2E2C28;
    static final int TEXT = 0xFFF0ECE4, MUTED = 0xFFA69F93, FAINT = 0xFF787268;
    static final int ACCENT = 0xFFD97757, ACCENT_PRESSED = 0xFFC6613F, ACCENT_TINT = 0x22D97757, ACCENT_SOFT = 0x16D97757;
    static final int ON_ACCENT = 0xFFFFF8F3;
    static final int SAGE = 0xFF6FA07A, AMBER = 0xFFD9A05B, RED = 0xFFD96B5B;
    static final Typeface SERIF = Typeface.SERIF, MONO = Typeface.MONOSPACE;
    static final Typeface SANS = Typeface.SANS_SERIF, MEDIUM = Typeface.create(Typeface.SANS_SERIF, 500, false);
    private final Context context;

    BridgeUi(Context context) { this.context = context; }
    int dp(float value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
    static int alpha(int color, int alpha) { return (color & 0x00FFFFFF) | (alpha << 24); }
    GradientDrawable shape(int color, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color); drawable.setCornerRadius(dp(radius));
        if (stroke != 0) drawable.setStroke(Math.max(1, dp(1)), stroke);
        return drawable;
    }
    /** Hairline that warms on hover or focus, deeper fill on press: what a VR ray needs to feel precise. */
    Drawable interactive(int fill, int pressed, int stroke, int hover, int ripple, int radius) {
        StateListDrawable states = new StateListDrawable();
        states.setEnterFadeDuration(120); states.setExitFadeDuration(180);
        GradientDrawable warm = shape(fill, hover, radius); warm.setStroke(dp(1.5f), hover);
        GradientDrawable down = shape(pressed, hover, radius);
        states.addState(new int[]{-android.R.attr.state_enabled}, shape(fill, stroke, radius));
        states.addState(new int[]{android.R.attr.state_pressed}, down);
        states.addState(new int[]{android.R.attr.state_hovered}, warm);
        states.addState(new int[]{android.R.attr.state_focused}, warm);
        states.addState(new int[0], shape(fill, stroke, radius));
        return new RippleDrawable(ColorStateList.valueOf(ripple), states, shape(0xFFFFFFFF, 0, radius));
    }
    /** Warm charcoal canvas with a whisper-soft terracotta paper light in the upper corner. */
    Drawable ambient() {
        GradientDrawable base = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{BG, BG_DEEP});
        GradientDrawable glow = new GradientDrawable();
        glow.setGradientType(GradientDrawable.RADIAL_GRADIENT); glow.setGradientCenter(0.82f, 0f);
        glow.setGradientRadius(dp(560)); glow.setColors(new int[]{alpha(ACCENT, 0x14), alpha(ACCENT, 0x06), 0});
        return new LayerDrawable(new Drawable[]{base, glow});
    }
    LinearLayout column() {
        LinearLayout view = new LinearLayout(context); view.setOrientation(LinearLayout.VERTICAL); return view;
    }
    LinearLayout row() {
        LinearLayout view = new LinearLayout(context); view.setGravity(Gravity.CENTER_VERTICAL); return view;
    }
    TextView text(LinearLayout parent, String value, int size, int color) {
        TextView view = new TextView(context); view.setText(value); view.setTextSize(size);
        view.setTextColor(color); view.setTypeface(SANS); view.setFontFeatureSettings("tnum");
        view.setLineSpacing(dp(3), 1); view.setIncludeFontPadding(false);
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2)); return view;
    }
    TextView title(LinearLayout parent, String value) {
        TextView view = text(parent, value, 19, TEXT); view.setTypeface(SERIF); return view;
    }
    TextView dialogTitle(String value) {
        TextView view = new TextView(context); view.setText(value); view.setTextSize(20);
        view.setTextColor(TEXT); view.setTypeface(SERIF);
        view.setPadding(dp(24), dp(22), dp(24), dp(6)); return view;
    }
    LinearLayout card(LinearLayout parent) {
        LinearLayout view = column(); view.setPadding(dp(22), dp(20), dp(22), dp(22));
        view.setBackground(shape(SURFACE, BORDER, 18));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.bottomMargin = dp(14); parent.addView(view, params); return view;
    }
    /** Inset track that hosts segmented tabs. */
    LinearLayout track(LinearLayout parent) {
        LinearLayout view = row(); view.setPadding(dp(4), dp(4), dp(4), dp(4));
        view.setBackground(shape(INSET, INSET_STROKE, 16)); parent.addView(view); return view;
    }
    Button button(LinearLayout parent, String text, Runnable action) {
        Button view = new Button(context); view.setText(text); view.setAllCaps(false);
        view.setTextSize(15); view.setTypeface(MEDIUM);
        view.setMinWidth(0); view.setMinimumWidth(0); view.setMinHeight(dp(48)); view.setMinimumHeight(dp(48));
        view.setPadding(dp(16), dp(10), dp(16), dp(10)); view.setElevation(0); view.setStateListAnimator(null);
        view.setBackgroundTintList(null);
        view.setOnClickListener(v -> action.run()); styleButton(view, false);
        parent.addView(view, new LinearLayout.LayoutParams(-1, -2)); return view;
    }
    /** Filled terracotta for the primary or current choice, warm raised surface otherwise. */
    void styleButton(Button view, boolean selected) {
        view.setTextColor(selected ? ON_ACCENT : TEXT);
        view.setBackground(selected
                ? interactive(ACCENT, ACCENT_PRESSED, ACCENT, 0xFFEBB9A5, 0x33FFFFFF, 14)
                : interactive(RAISED, INSET, RAISED_STROKE, HOVER_STROKE, ACCENT_TINT, 14));
    }
    /** Segment inside a {@link #track}: the selected one is raised with a terracotta underline. */
    void styleTab(Button view, boolean selected) {
        view.setTextColor(selected ? TEXT : MUTED);
        if (selected) {
            GradientDrawable mark = shape(ACCENT, 0, 2);
            LayerDrawable raised = new LayerDrawable(new Drawable[]{
                    interactive(RAISED, INSET, RAISED_STROKE, HOVER_STROKE, ACCENT_TINT, 12), mark});
            raised.setLayerGravity(1, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            raised.setLayerSize(1, dp(18), dp(3)); raised.setLayerInsetBottom(1, dp(5));
            view.setBackground(raised);
        } else {
            view.setBackground(interactive(0x00000000, ACCENT_SOFT, 0x00000000, HOVER_STROKE, ACCENT_TINT, 12));
        }
    }
    /** Calm status dot: solid core with a soft halo in the same tone. */
    void dot(View view, int color) {
        GradientDrawable drawable = new GradientDrawable(); drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color); drawable.setStroke(dp(4), alpha(color, 0x33)); view.setBackground(drawable);
    }
    /** Capsule label; neutral when tone is 0. */
    void pill(TextView view, int tone) {
        boolean neutral = tone == 0;
        view.setTextColor(neutral ? MUTED : tone);
        view.setBackground(shape(neutral ? INSET : alpha(tone, 0x14), neutral ? INSET_STROKE : alpha(tone, 0x3A), 16));
    }
    void gap(LinearLayout parent, int height) { parent.addView(new View(context), new LinearLayout.LayoutParams(1, dp(height))); }
    void equally(View view, int margin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, -2, 1);
        params.setMargins(dp(margin), 0, dp(margin), 0); view.setLayoutParams(params);
    }
    TextView field(LinearLayout parent, String label, int id, boolean monospace) {
        View divider = new View(context); divider.setBackgroundColor(DIVIDER);
        LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        dividerParams.topMargin = dp(12); parent.addView(divider, dividerParams);
        LinearLayout line = row();
        LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(-1, -2);
        lineParams.topMargin = dp(12); parent.addView(line, lineParams);
        TextView caption = text(line, label, 14, MUTED); equally(caption, 0);
        TextView value = text(line, "—", 15, TEXT); value.setId(id); equally(value, 0);
        value.setGravity(Gravity.END); value.setTextIsSelectable(true);
        if (monospace) value.setTypeface(MONO);
        return value;
    }
}
