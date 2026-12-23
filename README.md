# SexyDataIcons Radio 4.9.18 — fix « vraie connexion »

Patch du module LSPosed/Xposed **SexyDataIcons Radio 4.9.18** pour que l'icône réseau de la barre d'état
reflète la connexion réelle, de façon fiable et instantanée.

| Situation réelle | Icône affichée |
|---|---|
| ≥ 2 porteuses LTE agrégées | **4G+ / LTE+** (icône stock, jamais 5G E) |
| LTE + 5G NSA **CONNECTED** + porteuse NR présente (n28, n1, n78…) | **5G E** |
| 5G **SA** sur **n78** | **5G+ / UC / UW** (artwork « avancée » choisi dans l'app) |
| 5G SA hors n78, LTE simple, autre | icône normale |

## Ce qui a été corrigé par rapport à 4.9.18
- L'état radio n'est plus **effacé** à chaque handover / changement d'état data (cause n°1 des icônes qui restaient « normales » après un passage SA/NSA : le PCC n'est envoyé qu'une fois par changement).
- Ajout de la source **TelephonyDisplayInfo** (celle qu'utilise Android pour 5G / 5G+ / 4G+), en plus de ServiceState et PhysicalChannelConfig.
- **Double SIM / eSIM** : on suit la SIM de données active (avant : suivi coupé s'il y avait 2 SIM actives).
- **Plus d'arrêt définitif** sur la première exception : journalisation + réabonnement automatique.
- NSA sur **n'importe quelle bande** (n1 était ignoré) ; agrégation LTE même intra-bande ; n78 reconnu par bande, NR-ARFCN, fréquence, ou largeur de bande si le modem masque tout.
- Plus de dépendance au PLMN Free / à l'option `freePccRange`.
- Transition vers SA : l'icône courante est conservée 1,5 s max le temps que le PCC NR arrive.

## Structure
```
base/                          APK d'origine (non modifié)
patch/src/.../LinkClassifier   logique de décision pure (testée)
patch/src/.../N78Monitor       remplace N78Monitor d'origine (mêmes méthodes package-private)
patch/src/.../N78Drawable     remplace N78Drawable (4e artwork 4G+, fit() corrigé)
patch/test/                    tests unitaires (20 cas)
tools/repack.py                injecte le dex du patch en classes.dex
.github/workflows/build.yml    build + signature
```
Le patch est **injecté en tête** de l'APK : ART prend la première définition d'une classe, donc
`N78Monitor` patché masque l'original. Hook, N78Drawable, catalogues d'icônes… restent ceux d'origine.

## Utilisation
1. Crée un dépôt GitHub, pousse tout ce dossier (l'APK d'origine dans `base/`).
2. **Clé de signature permanente** (recommandé, sinon chaque build a une signature différente) :
   ```bash
   keytool -genkeypair -keystore release.jks -alias sexydataicons -keyalg RSA -keysize 2048 -validity 10000
   base64 -w0 release.jks     # macOS : base64 -i release.jks
   ```
   Dépôt → Settings → Secrets and variables → Actions : `KEYSTORE_BASE64`, `KEYSTORE_PASSWORD` (identique pour le store et la clé), `KEY_ALIAS` (`sexydataicons`).
3. Lance le workflow (onglet Actions → *Run workflow*) ou pousse un tag `v1.0` pour une Release. L'APK est dans les *Artifacts*.
4. **Désinstalle l'ancien module** (signature différente de l'original), installe l'APK, active-le dans LSPosed pour **SystemUI**.
5. Dans l'app : active le mode dynamique/« intelligent » (smartN78), choisis un profil ≠ *original* et un artwork **5G+** et **5G E**. Sans artwork choisi, l'icône reste normale.
6. Redémarre SystemUI (ou le téléphone) : la config n'est lue qu'au démarrage.

## Diagnostic
Active `radioDiagnostics` et filtre les logs LSPosed sur `[SexyN78]` : chaque changement affiche décision, RAT, NR_STATE, DisplayInfo et la liste des porteuses (rôle, bande, canal, largeur).
