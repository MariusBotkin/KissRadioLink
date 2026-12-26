package com.kisslink.plugin.atak;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.InsetDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;

/** Style commun du panneau et des fenetres : couleurs, cartes, boutons, champs. */
final class Ui {
    static final int BG = 0xFF101418;
    static final int CARD = 0xFF1B2128;
    static final int RAISED = 0xFF28313B;
    static final int LINE = 0xFF3A4652;
    static final int TEXT = 0xFFF2F5F7;
    static final int MUTED = 0xFFA9B5C0;
    static final int ACCENT = 0xFF6CB6FF;
    static final int ON_ACCENT = 0xFF06223D;
    static final int GOOD = 0xFF6FD08C;
    static final int WARN = 0xFFFFC266;
    static final int BAD = 0xFFFF9384;

    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int FULL = ViewGroup.LayoutParams.MATCH_PARENT;

    /** Contexte d'ATAK, pour les fenetres. */
    final Context context;
    /** Contexte du plugin, pour ses icones. */
    private final Context resources;

    Ui(Context context, Context resources) {
        this.context = context;
        this.resources = resources;
    }

    int dp(float v) {
        return Math.round(v * context.getResources().getDisplayMetrics().density);
    }

    // --- formes ---

    GradientDrawable shape(int fill, int stroke, float radius) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(fill);
        g.setCornerRadius(dp(radius));
        if (stroke != 0) {
            g.setStroke(dp(1), stroke);
        }
        return g;
    }

    private Drawable pressable(int fill, int stroke, float radius) {
        return new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF),
                shape(fill, stroke, radius), shape(Color.WHITE, 0, radius));
    }

    ImageView icon(int id, int color, float size) {
        ImageView v = new ImageView(context);
        v.setImageDrawable(resources.getResources().getDrawable(id, null).mutate());
        v.setColorFilter(color);
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(size), dp(size)));
        v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return v;
    }

    // --- textes ---

    TextView text(CharSequence s, float sp, int color) {
        TextView t = new TextView(context);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        return t;
    }

    TextView bold(CharSequence s, float sp, int color) {
        TextView t = text(s, sp, color);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    TextView section(String s) {
        TextView t = bold(s, 14, MUTED);
        t.setPadding(dp(4), dp(20), 0, dp(8));
        return t;
    }

    // --- conteneurs ---

    LinearLayout column() {
        LinearLayout l = new LinearLayout(context);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row() {
        LinearLayout l = new LinearLayout(context);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    LinearLayout card() {
        LinearLayout l = column();
        l.setBackground(shape(CARD, 0, 16));
        l.setPadding(dp(16), dp(16), dp(16), dp(16));
        return l;
    }

    View divider() {
        View v = new View(context);
        v.setBackgroundColor(RAISED);
        v.setLayoutParams(new LinearLayout.LayoutParams(FULL, dp(1)));
        return v;
    }

    /** Partage la largeur a parts egales, avec un espace a gauche. */
    LinearLayout.LayoutParams share(float left) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, FULL, 1);
        p.leftMargin = dp(left);
        return p;
    }

    LinearLayout.LayoutParams below(float top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(FULL, WRAP);
        p.topMargin = dp(top);
        return p;
    }

    // --- boutons ---

    TextView button(String label, boolean primary, View.OnClickListener click) {
        TextView b = bold(label, 16, 0);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(52));
        b.setPadding(dp(16), dp(8), dp(16), dp(8));
        paint(b, primary);
        b.setOnClickListener(click);
        asButton(b);
        return b;
    }

    void paint(TextView b, boolean primary) {
        // Redessiner a chaque rafraichissement couperait l'effet de l'appui
        if (Boolean.valueOf(primary).equals(b.getTag())) {
            return;
        }
        b.setTag(primary);
        b.setTextColor(primary ? ON_ACCENT : TEXT);
        b.setBackground(primary ? pressable(ACCENT, 0, 12) : pressable(CARD, LINE, 12));
    }

    /** Petit bouton de texte, dans un titre. */
    TextView link(String label, View.OnClickListener click) {
        TextView b = bold(label, 14, ACCENT);
        b.setGravity(Gravity.CENTER);
        b.setMinHeight(dp(48));
        b.setPadding(dp(12), 0, dp(12), 0);
        b.setBackground(pressable(Color.TRANSPARENT, 0, 12));
        b.setOnClickListener(click);
        asButton(b);
        return b;
    }

    /** Grosse touche : une icone au-dessus d'un mot. */
    LinearLayout tile(int icon, String label, View.OnClickListener click) {
        LinearLayout l = column();
        l.setBackground(pressable(CARD, 0, 16));
        l.setPadding(dp(14), dp(14), dp(14), dp(14));
        l.setMinimumHeight(dp(88));
        l.addView(icon(icon, ACCENT, 26));
        TextView t = bold(label, 15, TEXT);
        t.setPadding(0, dp(10), 0, 0);
        l.addView(t);
        l.setOnClickListener(click);
        l.setContentDescription(label);
        asButton(l);
        return l;
    }

    /** Ligne a toucher : icone, titre, explication. */
    LinearLayout item(int icon, String title, String hint, View.OnClickListener click) {
        LinearLayout l = row();
        l.setBackground(pressable(RAISED, 0, 12));
        l.setPadding(dp(14), dp(10), dp(14), dp(10));
        l.setMinimumHeight(dp(60));
        l.addView(icon(icon, ACCENT, 24));
        LinearLayout words = column();
        words.setPadding(dp(14), 0, 0, 0);
        words.addView(bold(title, 16, TEXT));
        if (hint != null) {
            words.addView(text(hint, 14, MUTED));
        }
        l.addView(words, new LinearLayout.LayoutParams(0, WRAP, 1));
        l.setOnClickListener(click);
        asButton(l);
        return l;
    }

    private static void asButton(View v) {
        v.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override
            public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
    }

    interface OnToggle {
        void set(boolean on);
    }

    /** Toute la ligne bascule l'interrupteur. */
    LinearLayout toggle(String title, String hint, boolean on, OnToggle action) {
        LinearLayout l = row();
        l.setMinimumHeight(dp(60));
        l.setPadding(0, dp(8), 0, dp(8));
        LinearLayout words = column();
        words.addView(bold(title, 16, TEXT));
        if (hint != null) {
            words.addView(text(hint, 14, MUTED));
        }
        l.addView(words, new LinearLayout.LayoutParams(0, WRAP, 1));
        Switch s = new Switch(context);
        int[][] states = {
                {
                        android.R.attr.state_checked
                }, {}
        };
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            s.setThumbTintList(new ColorStateList(states, new int[] {
                    ACCENT, MUTED
            }));
            s.setTrackTintList(new ColorStateList(states, new int[] {
                    0xFF2F5F8C, LINE
            }));
        }
        s.setChecked(on);
        s.setContentDescription(title);
        s.setPadding(dp(12), 0, 0, 0);
        s.setOnCheckedChangeListener((v, checked) -> action.set(checked));
        l.addView(s);
        l.setOnClickListener(v -> s.toggle());
        return l;
    }

    // --- champs ---

    /** Etiquette au-dessus, aide en dessous : elles restent lisibles pendant la saisie. */
    void field(LinearLayout box, String label, View input, String hint) {
        TextView l = bold(label, 15, TEXT);
        box.addView(l, below(16));
        if (input instanceof EditText) {
            l.setLabelFor(id(input));
        }
        box.addView(input, below(6));
        if (hint != null) {
            TextView h = text(hint, 14, MUTED);
            box.addView(h, below(4));
        }
    }

    private static int id(View v) {
        if (v.getId() == View.NO_ID) {
            v.setId(View.generateViewId());
        }
        return v.getId();
    }

    EditText edit(String value, int inputType) {
        EditText e = new EditText(context);
        e.setSingleLine(true);
        e.setInputType(inputType);
        e.setText(value);
        e.setTextSize(16);
        e.setTextColor(TEXT);
        e.setHintTextColor(MUTED);
        e.setMinHeight(dp(50));
        e.setPadding(dp(14), dp(10), dp(14), dp(10));
        GradientDrawable idle = shape(BG, LINE, 10);
        GradientDrawable active = shape(BG, ACCENT, 10);
        active.setStroke(dp(2), ACCENT);
        e.setBackground(idle);
        e.setOnFocusChangeListener((v, focus) -> {
            v.setBackground(focus ? active : idle);
            v.setPadding(dp(14), dp(10), dp(14), dp(10));
        });
        return e;
    }

    Spinner spinner(Object[] values, int selected) {
        Spinner s = new Spinner(context);
        s.setAdapter(new ArrayAdapter<Object>(context, android.R.layout.simple_spinner_item,
                values) {
            @Override
            public View getView(int i, View old, ViewGroup parent) {
                return line(i, false);
            }

            @Override
            public View getDropDownView(int i, View old, ViewGroup parent) {
                return line(i, true);
            }

            private View line(int i, boolean list) {
                TextView t = text(String.valueOf(getItem(i)) + (list ? "" : "  ▾"), 16, TEXT);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setMinHeight(dp(50));
                t.setPadding(dp(14), 0, dp(14), 0);
                return t;
            }
        });
        s.setPopupBackgroundDrawable(shape(RAISED, LINE, 10));
        s.setBackground(shape(BG, LINE, 10));
        s.setPadding(0, 0, 0, 0);
        s.setSelection(selected);
        return s;
    }

    // --- fenetres ---

    /** ok nul : fenetre sans bouton de validation. */
    AlertDialog dialog(String title, LinearLayout content, String ok) {
        LinearLayout all = column();
        TextView head = bold(title, 20, TEXT);
        head.setPadding(dp(20), dp(20), dp(20), 0);
        all.addView(head);
        content.setPadding(dp(20), dp(4), dp(20), dp(12));
        ScrollView scroll = new ScrollView(context);
        scroll.addView(content);
        all.addView(scroll);
        AlertDialog.Builder b = new AlertDialog.Builder(context).setView(all)
                .setNegativeButton("Annuler", null);
        if (ok != null) {
            b.setPositiveButton(ok, null);
        }
        AlertDialog d = b.create();
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new InsetDrawable(shape(CARD, LINE, 20), dp(12)));
        }
        d.show();
        for (int which : new int[] {
                AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE
        }) {
            TextView button = d.getButton(which);
            if (button != null) {
                button.setAllCaps(false);
                button.setTextSize(16);
                button.setTextColor(which == AlertDialog.BUTTON_POSITIVE ? ACCENT : MUTED);
            }
        }
        return d;
    }

    static void oneLine(TextView t) {
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
    }
}
