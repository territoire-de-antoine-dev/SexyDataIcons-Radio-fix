package com.demo.boldneticons;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Logique pure (aucune dépendance Android) : décide quelle icône afficher à partir
 * d'un instantané de l'état radio. Testable sur PC (voir patch/test).
 *
 * Règles voulues :
 *  - LTE_PLUS (4G+/LTE+) : >= 2 porteuses LTE agrégées
 *  - EVOLUTION (5G E) : LTE + 5G NSA réellement connecté (n'importe quelle bande NR)
 *  - ADVANCED (5G+ / UC / UW) : 5G SA connecté sur n78
 *  - NORMAL : tout le reste
 */
final class LinkClassifier {
    static final int UNDECIDED = -1;
    static final int NORMAL = 0;
    static final int ADVANCED = 1;
    static final int EVOLUTION = 2;
    static final int LTE_PLUS = 3;

    static final int RAT_LTE = 13;
    static final int RAT_LTE_CA = 19;
    static final int RAT_NR = 20;

    // TelephonyDisplayInfo.OVERRIDE_NETWORK_TYPE_*
    static final int OVR_LTE_CA = 1;
    static final int OVR_LTE_ADV_PRO = 2;
    static final int OVR_NR_NSA = 3;
    static final int OVR_NR_NSA_MMWAVE = 4;
    static final int OVR_NR_ADVANCED = 5;

    /** Une porteuse physique (PhysicalChannelConfig aplati). */
    static final class Cell {
        int rat = -1;          // 13 = LTE, 20 = NR
        int role = -1;         // 1 = primaire, 2 = secondaire, autre = inconnu
        int band = -1;         // numéro de bande (peut être masqué : <=0 ou MAX_VALUE)
        int channel = -1;      // EARFCN / NR-ARFCN downlink
        int pci = -1;
        int bandwidthKhz = -1;
        int freqRange = -1;    // 1 low, 2 mid, 3 high, 4 mmwave
        int freqKhz = -1;      // fréquence DL si connue

        Cell(int rat, int role, int band, int channel, int pci, int bandwidthKhz, int freqRange, int freqKhz) {
            this.rat = rat; this.role = role; this.band = band; this.channel = channel;
            this.pci = pci; this.bandwidthKhz = bandwidthKhz; this.freqRange = freqRange; this.freqKhz = freqKhz;
        }
    }

    /** Instantané de l'état radio. Les valeurs -1 = inconnu. */
    static final class Snapshot {
        boolean registered = true;
        int dataRat = -1;          // RAT PS du ServiceState
        int nrState = -1;          // NetworkRegistrationInfo.getNrState (3 = connected)
        int displayNetwork = -1;   // TelephonyDisplayInfo.getNetworkType
        int displayOverride = -1;  // TelephonyDisplayInfo.getOverrideNetworkType
        boolean pccKnown = false;  // au moins un callback PCC reçu
        List<Cell> cells = new ArrayList<>();
    }

    static final class Decision {
        final int mode;
        final String reason;
        Decision(int mode, String reason) { this.mode = mode; this.reason = reason; }
    }

    static boolean validBand(int b) { return b > 0 && b != Integer.MAX_VALUE; }

    static boolean isLte(int rat) { return rat == RAT_LTE || rat == RAT_LTE_CA; }

    static boolean isN78(Cell c) {
        if (c.rat != RAT_NR) return false;
        if (c.band == 78) return true;
        if (c.channel >= 620000 && c.channel <= 653333) return true;          // NR-ARFCN n78
        if (c.freqKhz >= 3300000 && c.freqKhz <= 3800000) return true;
        boolean bandMasked = c.band <= 0 || c.band == Integer.MAX_VALUE;
        boolean channelMasked = c.channel <= 0 || c.channel == Integer.MAX_VALUE;
        // Dernier recours (modem qui masque tout) : porteuse mid-band large = TDD n78
        return bandMasked && channelMasked && c.freqRange == 2 && c.bandwidthKhz >= 40000;
    }

    /** Porteuses d'une techno qui servent réellement (primaire/secondaire). */
    static List<Cell> serving(List<Cell> all, int rat) {
        List<Cell> ofRat = new ArrayList<>();
        List<Cell> withRole = new ArrayList<>();
        for (Cell c : all) {
            if (c.rat != rat) continue;
            ofRat.add(c);
            if (c.role == 1 || c.role == 2) withRole.add(c);
        }
        return withRole.isEmpty() ? ofRat : withRole;
    }

    static int distinctCount(List<Cell> cells) {
        Set<String> keys = new HashSet<>();
        int anonymous = 0;
        for (Cell c : cells) {
            if (c.channel > 0 && c.channel != Integer.MAX_VALUE) keys.add(c.channel + ":" + c.pci);
            else anonymous++;
        }
        return keys.size() + anonymous;
    }

    static Decision decide(Snapshot s) {
        if (!s.registered) return new Decision(NORMAL, "hors service");

        List<Cell> lte = serving(s.cells, RAT_LTE);
        List<Cell> nr = serving(s.cells, RAT_NR);

        boolean lteAnchor = isLte(s.dataRat) || (s.dataRat < 0 && isLte(s.displayNetwork))
                || (s.dataRat < 0 && s.displayNetwork < 0 && !lte.isEmpty());
        boolean sa = s.dataRat == RAT_NR || (s.dataRat < 0 && s.displayNetwork == RAT_NR)
                || (s.dataRat < 0 && s.displayNetwork < 0 && !nr.isEmpty() && lte.isEmpty());

        // ---- 5G SA ----
        if (sa && !lteAnchor) {
            if (nr.isEmpty()) {
                return new Decision(UNDECIDED, "SA : PCC NR pas encore reçu");
            }
            for (Cell c : nr) {
                if (isN78(c)) return new Decision(ADVANCED, "SA sur n78");
            }
            return new Decision(NORMAL, "SA hors n78");
        }

        // ---- LTE ancre ----
        if (lteAnchor) {
            // NSA réel = état modem CONNECTED (3) ET porteuse NR effectivement présente.
            // Le flag SIB2 / override d'affichage seul ne suffit JAMAIS (faux positifs en 4G simple).
            boolean displayNsa = s.displayOverride == OVR_NR_NSA || s.displayOverride == OVR_NR_NSA_MMWAVE
                    || s.displayOverride == OVR_NR_ADVANCED;
            boolean realNr = false;
            for (Cell c : nr) {
                if (validBand(c.band) || (c.channel > 0 && c.channel != Integer.MAX_VALUE) || c.bandwidthKhz > 0) {
                    realNr = true;
                    break;
                }
            }
            boolean nsa;
            if (s.nrState >= 0) {
                // NOT_RESTRICTED (2) / RESTRICTED (1) / NONE (0) => pas de NR actif
                nsa = s.nrState == 3 && (realNr || !s.pccKnown);
            } else {
                // nrState illisible : on exige l'indice d'affichage ET une porteuse NR vue
                nsa = displayNsa && realNr;
            }
            if (nsa) {
                return new Decision(EVOLUTION, "LTE + 5G NSA connecté");
            }
            int carriers = distinctCount(lte);
            if (carriers >= 2) {
                return new Decision(LTE_PLUS, "LTE agrégée x" + carriers);
            }
            if (!s.pccKnown && (s.displayOverride == OVR_LTE_CA || s.displayOverride == OVR_LTE_ADV_PRO)) {
                return new Decision(LTE_PLUS, "LTE CA (indice d'affichage, PCC absent)");
            }
            return new Decision(NORMAL, "LTE simple");
        }

        return new Decision(NORMAL, "autre techno");
    }
}
