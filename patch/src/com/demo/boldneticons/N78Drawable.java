package com.demo.boldneticons;

import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.BlendMode;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.os.Build;
import android.widget.ImageView;

/**
 * Remplace N78Drawable d'origine. Même API pour Hook (State + refresh), mais :
 *  - 4e artwork « plus » = icône stock 4G+/LTE+ (mode 3, LTE agrégée) ;
 *  - fit() en division flottante (l'original utilisait une division entière : icône réduite à 1 px si les bornes < taille intrinsèque).
 * Modes : 0 normal, 1 5G+ (n78 SA), 2 5G E (NSA), 3 4G+/LTE+ (CA).
 */
public final class N78Drawable extends Drawable implements Drawable.Callback {
    private static final ThreadLocal<Boolean> RESOLVING = new ThreadLocal<>();
    private static final String[] PLUS_NAMES = {
            "stat_sys_data_connected_lte_plus", "stat_sys_data_connected_4g_plus",
            "stat_sys_data_connected_lte_plus_kt", "stat_sys_data_connected_4g_lte_plus_ltn",
            "stat_sys_data_connected_4g_plus_chn"};

    private final State state;
    private final Drawable[] art;   // [0] normal [1] avancé [2] évolution [3] plus
    private final int allocatedMode;
    private int showingMode;
    private boolean failed;

    private int alpha = 255;
    private ColorFilter filter; private boolean filterSet;
    private ColorStateList tint; private boolean tintSet;
    private PorterDuff.Mode tintMode; private boolean modeSet;
    private BlendMode blend; private boolean blendSet;

    public static final class State extends Drawable.ConstantState {
        final Resources resources;
        final Drawable.ConstantState normal, advanced, evolution;
        final N78Monitor monitor;
        private volatile Drawable.ConstantState plusState;

        public State(Resources r, Drawable.ConstantState n, Drawable.ConstantState a,
                     Drawable.ConstantState e, N78Monitor m) {
            this.resources = r; this.normal = n; this.advanced = a; this.evolution = e; this.monitor = m;
        }

        @Override public Drawable newDrawable() { return newDrawable(resources); }

        @Override public Drawable newDrawable(Resources r) {
            Resources use = r == null ? resources : r;
            Drawable n = normal.newDrawable(use).mutate();
            try {
                Drawable a = advanced.newDrawable(use).mutate();
                Drawable e = evolution.newDrawable(use).mutate();
                Drawable p = plus(use);
                return new N78Drawable(this, new Drawable[]{n, a, e, p}, monitor.currentMode());
            } catch (Throwable t) {
                monitor.renderFailure();
                return n;
            }
        }

        /** Icône 4G+/LTE+ de SystemUI (déjà stylée par le module si le groupe est remplacé). */
        private Drawable plus(Resources use) {
            if (Boolean.TRUE.equals(RESOLVING.get())) return normal.newDrawable(use).mutate();
            RESOLVING.set(Boolean.TRUE);
            try {
                Drawable.ConstantState cs = plusState;
                if (cs == null) {
                    for (String name : PLUS_NAMES) {
                        int id = use.getIdentifier(name, "drawable", "com.android.systemui");
                        if (id == 0) continue;
                        Drawable d = use.getDrawable(id, null);
                        if (d == null) continue;
                        Drawable.ConstantState c = d.getConstantState();
                        if (c == null) return d.mutate();
                        if (c == this) continue;           // on est déjà le groupe plus
                        plusState = cs = c;
                        break;
                    }
                }
                if (cs != null) return cs.newDrawable(use).mutate();
            } catch (Throwable ignored) {
            } finally {
                RESOLVING.set(Boolean.FALSE);
            }
            return normal.newDrawable(use).mutate();
        }

        @Override public int getChangingConfigurations() {
            return normal.getChangingConfigurations() | advanced.getChangingConfigurations()
                    | evolution.getChangingConfigurations();
        }
    }

    private N78Drawable(State state, Drawable[] art, int mode) {
        this.state = state;
        this.art = art;
        this.showingMode = mode;
        this.allocatedMode = mode;
        for (Drawable d : art) d.setCallback(this);
        state.monitor.track(this);
    }

    public boolean refresh(int next) {
        if (failed || showingMode == next) return false;
        showingMode = next;
        Drawable.Callback cb = getCallback();
        if (cb instanceof ImageView) {
            ImageView view = (ImageView) cb;
            if (view.getDrawable() == this) {
                try {
                    Drawable fresh = state.newDrawable(view.getResources());
                    if (fresh instanceof N78Drawable) {
                        copyPresentation((N78Drawable) fresh);
                        view.setImageDrawable(fresh);
                        if (view.getDrawable() == fresh) {
                            invalidateSelf();
                            return true;
                        }
                    }
                } catch (Throwable ignored) { }
            }
        }
        updateChildBounds(getBounds());
        invalidateSelf();
        return false;
    }

    private void copyPresentation(N78Drawable dst) {
        if (tintSet) dst.setTintList(tint);
        if (modeSet) dst.setTintMode(tintMode);
        if (blendSet && Build.VERSION.SDK_INT >= 29) dst.setTintBlendMode(blend);
        if (filterSet) dst.setColorFilter(filter);
        dst.setAlpha(alpha);
        dst.setState(getState());
        dst.setLevel(getLevel());
        dst.setLayoutDirection(getLayoutDirection());
        dst.setVisible(isVisible(), false);
    }

    private static void fit(Drawable d, Rect bounds) {
        int w = d.getIntrinsicWidth();
        int h = d.getIntrinsicHeight();
        if (w <= 0 || h <= 0 || bounds.isEmpty() || (w == bounds.width() && h == bounds.height())) {
            d.setBounds(bounds);
            return;
        }
        float scale = Math.min(bounds.width() / (float) w, bounds.height() / (float) h);
        int dw = Math.max(1, Math.min(bounds.width(), Math.round(w * scale)));
        int dh = Math.max(1, Math.min(bounds.height(), Math.round(h * scale)));
        int left = bounds.left + (bounds.width() - dw) / 2;
        int top = bounds.top + (bounds.height() - dh) / 2;
        d.setBounds(left, top, left + dw, top + dh);
    }

    private void updateChildBounds(Rect b) { for (Drawable d : art) fit(d, b); }

    private Drawable artwork(int mode) { return mode >= 1 && mode <= 3 ? art[mode] : art[0]; }

    @Override public void draw(Canvas c) {
        int mode = state.monitor.currentMode();
        if (!failed && mode != 0) {
            try {
                artwork(mode).draw(c);
                boolean missing = mode == 1 && state.advanced == state.normal;
                state.monitor.painted(missing ? 0 : mode);
                return;
            } catch (RuntimeException e) {
                failed = true;
                state.monitor.renderFailure();
            }
        }
        art[0].draw(c);
        state.monitor.painted(0);
    }

    @Override public void invalidateDrawable(Drawable who) { invalidateSelf(); }
    @Override public void scheduleDrawable(Drawable who, Runnable what, long when) { scheduleSelf(what, when); }
    @Override public void unscheduleDrawable(Drawable who, Runnable what) { unscheduleSelf(what); }
    @Override protected void onBoundsChange(Rect b) { updateChildBounds(b); }

    @Override public int getIntrinsicWidth() { return artwork(allocatedMode).getIntrinsicWidth(); }
    @Override public int getIntrinsicHeight() { return artwork(allocatedMode).getIntrinsicHeight(); }

    @Override public void setAlpha(int a) { alpha = a; for (Drawable d : art) d.setAlpha(a); invalidateSelf(); }
    @Override public int getAlpha() { return alpha; }
    @Override public void setColorFilter(ColorFilter f) {
        filter = f; filterSet = true; for (Drawable d : art) d.setColorFilter(f); invalidateSelf();
    }
    @Override public ColorFilter getColorFilter() { return art[0].getColorFilter(); }
    @Override public void setTint(int value) { setTintList(ColorStateList.valueOf(value)); }
    @Override public void setTintList(ColorStateList value) {
        tint = value; tintSet = true; for (Drawable d : art) d.setTintList(value); invalidateSelf();
    }
    @Override public void setTintMode(PorterDuff.Mode value) {
        tintMode = value; modeSet = true; blendSet = false; for (Drawable d : art) d.setTintMode(value); invalidateSelf();
    }
    @Override public void setTintBlendMode(BlendMode value) {
        if (Build.VERSION.SDK_INT >= 29) {
            blend = value; blendSet = true; modeSet = false;
            for (Drawable d : art) d.setTintBlendMode(value);
            invalidateSelf();
        }
    }
    @Override public boolean isStateful() {
        for (Drawable d : art) if (d.isStateful()) return true;
        return false;
    }
    @Override protected boolean onStateChange(int[] s) {
        boolean changed = false;
        for (Drawable d : art) changed |= d.setState(s);
        if (changed) invalidateSelf();
        return changed;
    }
    @Override protected boolean onLevelChange(int level) {
        boolean changed = false;
        for (Drawable d : art) changed |= d.setLevel(level);
        if (changed) invalidateSelf();
        return changed;
    }
    @Override public int getOpacity() { return android.graphics.PixelFormat.TRANSLUCENT; }
    @Override public Drawable.ConstantState getConstantState() { return state; }
}
