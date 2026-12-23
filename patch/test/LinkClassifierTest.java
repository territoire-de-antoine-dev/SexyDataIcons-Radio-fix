package com.demo.boldneticons;

import com.demo.boldneticons.LinkClassifier.*;

public class LinkClassifierTest {
    static int fails = 0;
    static void check(String name, int expected, Snapshot s) {
        Decision d = LinkClassifier.decide(s);
        boolean ok = d.mode == expected;
        System.out.println((ok ? "OK   " : "FAIL ") + name + " -> " + d.mode + " (" + d.reason + ")");
        if (!ok) fails++;
    }
    static Cell lte(int role, int ch, int pci) { return new Cell(13, role, 3, ch, pci, 20000, 2, -1); }
    static Cell nr(int role, int band, int ch, int bw, int range) { return new Cell(20, role, band, ch, 1, bw, range, -1); }
    static Snapshot snap(int rat) { Snapshot s = new Snapshot(); s.dataRat = rat; s.pccKnown = true; return s; }

    public static void main(String[] a) {
        Snapshot s = snap(13); s.cells.add(lte(1, 1650, 10));
        check("LTE 1 bande", 0, s);

        s = snap(13); s.cells.add(lte(1, 1650, 10)); s.cells.add(lte(2, 6400, 11));
        check("LTE CA 2 bandes", 2, s);

        s = snap(19); s.cells.add(lte(1, 1650, 10)); s.cells.add(lte(2, 3050, 12)); s.cells.add(lte(2, 6400, 11));
        check("LTE CA 3 bandes", 2, s);

        s = snap(13); s.cells.add(lte(1, 1650, 10)); s.cells.add(lte(2, 1650, 10));
        check("doublon UL/DL même cellule", 0, s);

        s = snap(13); s.nrState = 3; s.cells.add(lte(1, 1650, 10)); s.cells.add(nr(2, 28, 155000, 10000, 1));
        check("LTE + NSA n28", 2, s);

        s = snap(13); s.cells.add(lte(1, 1650, 10)); s.cells.add(nr(2, 1, 428000, 20000, 2));
        check("PCC NR seul, nrState inconnu -> pas de 5G", 0, s);

        s = snap(13); s.nrState = 3; s.cells.add(lte(1, 1650, 10)); s.cells.add(nr(2, 78, 640000, 90000, 2));
        check("LTE + NSA n78 -> 5Ge (pas 5G+)", 2, s);

        s = snap(13); s.displayOverride = 3; s.pccKnown = false;
        check("FLAG SIB2/override seul (4G simple) -> pas de 5G", 0, s);

        s = snap(13); s.displayOverride = 3; s.nrState = 2; s.cells.add(lte(1, 1650, 10));
        check("override NSA mais NOT_RESTRICTED -> pas de 5G", 0, s);

        s = snap(13); s.displayOverride = 3; s.nrState = 3; s.cells.add(lte(1, 1650, 10));
        check("CONNECTED mais aucune porteuse NR -> pas de 5G", 0, s);

        s = snap(13); s.displayOverride = 3; s.cells.add(lte(1, 1650, 10)); s.cells.add(nr(2, 28, 155000, 10000, 1));
        check("nrState illisible + override + NR vu -> 5Ge", 2, s);

        s = snap(13); s.nrState = 3; s.pccKnown = false;
        check("CONNECTED, PCC indisponible -> 5Ge", 2, s);

        s = snap(13); s.nrState = 0; s.cells.add(lte(1, 1650, 10)); s.cells.add(nr(2, 78, 640000, 90000, 2));
        check("PCC NR périmé, nrState=NONE", 0, s);

        s = snap(20); s.cells.add(nr(1, 78, 640000, 90000, 2));
        check("SA n78", 1, s);

        s = snap(20); s.cells.add(nr(1, 28, 155000, 10000, 1));
        check("SA n28", 0, s);

        s = snap(20); s.cells.add(nr(1, 1, 428000, 20000, 2));
        check("SA n1", 0, s);

        s = snap(20); s.cells.add(nr(1, 0, 0, 90000, 2));
        check("SA bande masquée, mid 90 MHz -> n78 inféré", 1, s);

        s = snap(20); s.cells.add(nr(1, 0, 0, 20000, 2));
        check("SA bande masquée, mid 20 MHz -> pas n78", 0, s);

        s = snap(20);
        check("SA sans PCC -> indécis", -1, s);

        s = snap(20); s.cells.add(nr(-1, 78, 640000, 90000, 2));
        check("SA rôle inconnu mais n78", 1, s);

        s = snap(-1); s.displayNetwork = 20; s.cells.add(nr(1, 78, 640000, 90000, 2));
        check("RAT ServiceState inconnu, DisplayInfo NR", 1, s);

        s = snap(13); s.registered = false;
        check("hors service", 0, s);

        s = snap(13); s.pccKnown = false; s.displayOverride = 1;
        check("CA via DisplayInfo (PCC jamais reçu)", 2, s);

        s = snap(13); s.pccKnown = true; s.displayOverride = 1; s.cells.add(lte(1, 1650, 10));
        check("DisplayInfo dit CA mais PCC dit 1 seule bande -> normal", 0, s);

        if (fails > 0) { System.out.println(fails + " test(s) en échec"); System.exit(1); }
        System.out.println("Tous les tests passent");
    }
}
