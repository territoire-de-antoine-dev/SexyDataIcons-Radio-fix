package com.demo.boldneticons;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.telephony.NetworkRegistrationInfo;
import android.telephony.PhysicalChannelConfig;
import android.telephony.ServiceState;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyCallback;
import android.telephony.TelephonyDisplayInfo;
import android.telephony.TelephonyManager;
import android.util.Log;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.WeakHashMap;

/**
 * Remplace le N78Monitor d'origine (modes : 0 normal, 1 5G+, 2 5G E NSA, 3 4G+ LTE agrégée) (4.9.18).
 * Même API package-private pour Hook / N78Drawable / RadioReport, mais :
 *  - état persistant : un PCC / ServiceState reçu n'est JAMAIS effacé par un autre événement ;
 *  - source supplémentaire : TelephonyDisplayInfo (ce que l'OS utilise pour 5G / 5G+ / 4G+) ;
 *  - double SIM supportée : on suit la SIM de données active ;
 *  - jamais d'arrêt définitif : en cas d'erreur, journalisation + réabonnement automatique.
 */
public final class N78Monitor {
    private static final String TAG = "[SexyN78] ";
    private static final long UNDECIDED_HOLD_MS = 1500;
    private static final long REBIND_DELAY_MS = 5000;
    private static final int MAX_AUTO_REBINDS = 30;

    private final Context context;
    private final boolean allowFree;   // conservé pour compatibilité (plus utilisé)
    private final boolean diagnostics;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final WeakHashMap<Drawable, Boolean> views = new WeakHashMap<>();

    private final Method registrationNrState = getter(NetworkRegistrationInfo.class, "getNrState");
    private final Method frequencyRange = getter(PhysicalChannelConfig.class, "getFrequencyRange");
    private final Method downlinkFrequency = getter(PhysicalChannelConfig.class, "getDownlinkFrequencyKhz");

    private TelephonyManager base;
    private TelephonyManager pinned;
    private SubscriptionManager subscriptions;
    private ActiveDataCb activeDataCb;
    private RadioCb radioCb;
    private PccCb pccCb;
    private SubscriptionManager.OnSubscriptionsChangedListener subsListener;
    private int sub = -1;
    private int errors = 0;
    private boolean started = false;

    private volatile int mode = LinkClassifier.NORMAL;
    private volatile int painted = -1;
    private long undecidedSince = 0;
    private String state = "initialisation";
    private String lastDecision = "";
    private String lastSnapshot = "";

    private final LinkClassifier.Snapshot snap = new LinkClassifier.Snapshot();
    private long pccAt = 0;

    N78Monitor(Context context, boolean allowFree, boolean diagnostics) {
        this.context = context;
        this.allowFree = allowFree;
        this.diagnostics = diagnostics;
    }

    // ------------------------------------------------------------------ API utilisée par Hook / N78Drawable / RadioReport

    int currentMode() { return mode; }

    void painted(int actual) { painted = actual; }

    void track(Drawable drawable) {
        synchronized (views) { views.put(drawable, Boolean.TRUE); }
    }

    /** Avant : arrêtait tout le suivi. Maintenant : simple journal, l'icône normale prend le relais. */
    void renderFailure() {
        log("Échec de rendu d'un drawable dynamique (ignoré, suivi conservé)");
    }

    void start() {
        main.post(() -> guard("initialisation", this::init));
    }

    String report() {
        StringBuilder sb = new StringBuilder();
        sb.append(state).append(" · SIM data ").append(sub);
        sb.append("\nDécision ").append(label(mode)).append(" · ").append(lastDecision);
        sb.append("\nDernier dessin ").append(painted < 0 ? "non observé" : label(painted));
        sb.append("\n").append(lastSnapshot);
        if (pccAt != 0) {
            sb.append("\nDernier PCC il y a ").append((SystemClock.elapsedRealtime() - pccAt) / 1000).append(" s");
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ initialisation / liaison

    private void init() {
        if (started) return;
        base = context.getSystemService(TelephonyManager.class);
        subscriptions = context.getSystemService(SubscriptionManager.class);
        if (base == null || subscriptions == null) {
            state = "services téléphoniques indisponibles (nouvel essai)";
            scheduleRebind();
            return;
        }
        started = true;
        activeDataCb = new ActiveDataCb();
        base.registerTelephonyCallback(context.getMainExecutor(), activeDataCb);
        subsListener = new SubscriptionManager.OnSubscriptionsChangedListener() {
            @Override public void onSubscriptionsChanged() { guard("abonnements", N78Monitor.this::bind); }
        };
        subscriptions.addOnSubscriptionsChangedListener(context.getMainExecutor(), subsListener);
        bind();
    }

    /** (Re)lie les callbacks à la SIM de données active — fonctionne en simple comme en double SIM. */
    private void bind() {
        int id = SubscriptionManager.getActiveDataSubscriptionId();
        if (id < 0) {
            id = SubscriptionManager.getDefaultDataSubscriptionId();
        }
        if (id < 0) {
            unbind();
            state = "SIM data inconnue (en attente)";
            return;
        }
        if (id == sub && radioCb != null) return;
        unbind();
        sub = id;
        pinned = base.createForSubscriptionId(id);
        radioCb = new RadioCb();
        pinned.registerTelephonyCallback(context.getMainExecutor(), radioCb);
        state = "Suivi actif";
        try {
            pccCb = new PccCb();
            pinned.registerTelephonyCallback(context.getMainExecutor(), pccCb);
        } catch (LinkageError | RuntimeException denied) {
            pccCb = null;
            state = "Suivi actif (PCC indisponible : " + denied.getClass().getSimpleName() + ")";
        }
        log("Suivi SIM data " + id + " · " + state);
        recompute("liaison");
    }

    private void unbind() {
        unregister(pinned, radioCb);
        unregister(pinned, pccCb);
        radioCb = null;
        pccCb = null;
        pinned = null;
        sub = -1;
        // nouvelle SIM / nouveau suivi : on repart d'un état propre
        snap.registered = true;
        snap.dataRat = -1;
        snap.nrState = -1;
        snap.displayNetwork = -1;
        snap.displayOverride = -1;
        snap.pccKnown = false;
        snap.cells = new ArrayList<>();
        setMode(LinkClassifier.NORMAL);
    }

    private void unregister(TelephonyManager manager, TelephonyCallback cb) {
        if (manager == null || cb == null) return;
        try { manager.unregisterTelephonyCallback(cb); } catch (RuntimeException ignored) { }
    }

    // ------------------------------------------------------------------ callbacks

    private final class ActiveDataCb extends TelephonyCallback
            implements TelephonyCallback.ActiveDataSubscriptionIdListener {
        @Override public void onActiveDataSubscriptionIdChanged(int subId) {
            guard("SIM data", N78Monitor.this::bind);
        }
    }

    private final class RadioCb extends TelephonyCallback
            implements TelephonyCallback.ServiceStateListener, TelephonyCallback.DisplayInfoListener {
        @Override public void onServiceStateChanged(ServiceState serviceState) {
            guard("service", () -> {
                if (radioCb != this) return;
                readServiceState(serviceState);
                recompute("ServiceState");
            });
        }

        @Override public void onDisplayInfoChanged(TelephonyDisplayInfo info) {
            guard("affichage", () -> {
                if (radioCb != this) return;
                snap.displayNetwork = info.getNetworkType();
                snap.displayOverride = info.getOverrideNetworkType();
                recompute("DisplayInfo");
            });
        }
    }

    private final class PccCb extends TelephonyCallback
            implements TelephonyCallback.PhysicalChannelConfigListener {
        @Override public void onPhysicalChannelConfigChanged(List<PhysicalChannelConfig> configs) {
            guard("PCC", () -> {
                if (pccCb != this) return;
                List<LinkClassifier.Cell> cells = new ArrayList<>();
                if (configs != null) {
                    for (PhysicalChannelConfig c : configs) cells.add(flatten(c));
                }
                snap.cells = cells;
                snap.pccKnown = true;
                pccAt = SystemClock.elapsedRealtime();
                recompute("PCC");
            });
        }
    }

    private void readServiceState(ServiceState ss) {
        int rat = -1;
        int nr = -1;
        boolean registered = false;
        List<NetworkRegistrationInfo> list = ss.getNetworkRegistrationInfoList();
        if (list != null) {
            for (NetworkRegistrationInfo nri : list) {
                if (nri.getDomain() != NetworkRegistrationInfo.DOMAIN_PS) continue;
                if (nri.getTransportType() != android.telephony.AccessNetworkConstants.TRANSPORT_TYPE_WWAN) continue;
                if (nri.isRegistered()) {
                    registered = true;
                    rat = nri.getAccessNetworkTechnology();
                    nr = readInt(registrationNrState, nri);
                }
            }
        }
        snap.registered = registered;
        snap.dataRat = registered ? rat : -1;
        snap.nrState = registered ? nr : -1;
    }

    private LinkClassifier.Cell flatten(PhysicalChannelConfig c) {
        int rat = c.getNetworkType();
        int freqKhz = readInt(downlinkFrequency, c);
        return new LinkClassifier.Cell(
                rat == LinkClassifier.RAT_LTE_CA ? LinkClassifier.RAT_LTE : rat,
                c.getConnectionStatus(),
                c.getBand(),
                c.getDownlinkChannelNumber(),
                c.getPhysicalCellId(),
                c.getCellBandwidthDownlinkKhz(),
                readInt(frequencyRange, c),
                freqKhz);
    }

    // ------------------------------------------------------------------ décision

    private final Runnable reevaluate = () -> guard("réévaluation", () -> recompute("délai"));

    private void recompute(String cause) {
        LinkClassifier.Decision d = LinkClassifier.decide(snap);
        int target = d.mode;
        if (d.mode == LinkClassifier.UNDECIDED) {
            long now = SystemClock.elapsedRealtime();
            if (undecidedSince == 0) undecidedSince = now;
            if (now - undecidedSince < UNDECIDED_HOLD_MS) {
                target = mode;                         // on garde l'icône en cours pendant la transition
                main.removeCallbacks(reevaluate);
                main.postDelayed(reevaluate, UNDECIDED_HOLD_MS - (now - undecidedSince) + 50);
            } else {
                target = LinkClassifier.NORMAL;
            }
        } else {
            undecidedSince = 0;
            main.removeCallbacks(reevaluate);
        }
        lastDecision = d.reason + " [" + cause + "]";
        lastSnapshot = "RAT=" + snap.dataRat + " NR_STATE=" + snap.nrState
                + " affichage=" + snap.displayNetwork + "/" + snap.displayOverride
                + " cellules=" + describeCells();
        setMode(target);
    }

    private String describeCells() {
        StringBuilder sb = new StringBuilder();
        for (LinkClassifier.Cell c : snap.cells) {
            sb.append(c.rat == LinkClassifier.RAT_NR ? "NR" : "LTE")
              .append(" r").append(c.role)
              .append(" b").append(c.band)
              .append(" ch").append(c.channel)
              .append(" ").append(c.bandwidthKhz / 1000).append("MHz; ");
        }
        return sb.length() == 0 ? "aucune" : sb.toString();
    }

    private void setMode(int next) {
        if (mode == next) return;
        mode = next;
        ArrayList<Drawable> targets;
        synchronized (views) { targets = new ArrayList<>(views.keySet()); }
        for (Drawable d : targets) {
            if (d instanceof N78Drawable) {
                try { ((N78Drawable) d).refresh(next); } catch (RuntimeException ignored) { }
            }
        }
        if (diagnostics) log("Affichage : " + label(next) + " · " + lastDecision + " · " + lastSnapshot);
    }

    static String label(int m) {
        return m == LinkClassifier.ADVANCED ? "5G+ (n78 SA)" : m == LinkClassifier.EVOLUTION ? "5G E (NSA)"
                : m == LinkClassifier.LTE_PLUS ? "4G+ (LTE agrégée)" : "normal";
    }

    // ------------------------------------------------------------------ robustesse

    /** Exécute et ne s'arrête jamais : en cas d'erreur, on journalise puis on se réabonne. */
    private void guard(String source, Runnable work) {
        try {
            work.run();
        } catch (Throwable failure) {
            errors++;
            log("Erreur dans « " + source + " » : " + failure + " (#" + errors + ")");
            state = "Erreur " + source + " : " + failure.getClass().getSimpleName() + " — réessai";
            scheduleRebind();
        }
    }

    private void scheduleRebind() {
        if (errors > MAX_AUTO_REBINDS) {
            state = "Trop d'erreurs, suivi suspendu";
            return;
        }
        main.removeCallbacks(rebind);
        main.postDelayed(rebind, REBIND_DELAY_MS);
    }

    private final Runnable rebind = () -> {
        try {
            if (!started) {
                init();
            } else {
                int old = sub;
                sub = -1;           // force la re-création des callbacks
                bind();
                log("Réabonnement (ancienne SIM " + old + ")");
            }
        } catch (Throwable t) {
            errors++;
            log("Réabonnement impossible : " + t);
            scheduleRebind();
        }
    };

    // ------------------------------------------------------------------ utilitaires

    private static Method getter(Class<?> owner, String name) {
        try {
            Method m = owner.getMethod(name);
            return m.getReturnType() == Integer.TYPE ? m : null;
        } catch (ReflectiveOperationException | SecurityException e) {
            return null;
        }
    }

    private static int readInt(Method method, Object target) {
        if (method == null) return -1;
        try { return (Integer) method.invoke(target); }
        catch (ReflectiveOperationException | RuntimeException e) { return -1; }
    }

    static void log(String message) {
        try {
            Class<?> bridge = Class.forName("de.robv.android.xposed.XposedBridge");
            bridge.getMethod("log", String.class).invoke(null, TAG + message);
        } catch (Throwable t) {
            Log.i("SexyN78", message);
        }
    }
}
