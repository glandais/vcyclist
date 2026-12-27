# Ledger d'audit

Une ligne par bug, simplification ou feature sorti de l'audit complet du 2026-12-26, mené par neuf
teammates sur `develop` @ `f96180b` (6.16.0). Les entrées en double ont été fusionnées. Sauf
statut ✅, la colonne « correctif » est une proposition, ni appliquée ni testée.

Les améliorations issues de la recherche (`RNN`) restent dans
[`improvements-ledger.md`](improvements-ledger.md).

## Comment lire

**Statut** : 🔵 ouvert · ✅ corrigé ou livré (citer le commit) · ⚪ différé · ❌ rejeté (dire pourquoi).
Source « consommateur JVM » : retour d'un projet Java qui utilise la bibliothèque en 6.16.0, après l'audit.
Un ID ne change jamais ; une entrée close garde sa ligne.

**Preuve** des bugs :

| | Signification |
|---|---|
| ✔✔ | Reproduit par un teammate, puis rejoué séparément avec le jar CLI pendant la consolidation |
| ✔ | Reproduit par un teammate (test ou commande exécuté) ; une partie seulement lue est signalée |
| L | Établi en lisant tout le chemin de code, puis relu à la consolidation ; non exécuté |

Les fichiers sont cités par leur nom, avec le chemin s'il est ambigu (`README.md` seul est celui de la racine) ; les lignes sont celles de
`f96180b`. Les mesures viennent de la JVM sauf mention. Effort : S, M ou L.

## En bref

| | Nombre |
|---|---|
| Bugs de sévérité haute | 13 |
| Bugs de sévérité moyenne | 28 |
| Bugs de sévérité basse | 31 |
| Simplifications | 32 |
| Features | 26 |

Bugs : 69 corrigés, 1 différé (AB43), 2 ouverts (AB71, AB72), trouvés pendant les corrections.

Suite conseillée :

1. **AB43**, à décider : il modifie légèrement presque toutes les durées.
2. **AF23 et AF22** avant d'exposer l'API HTTP publiquement : un calcul abandonné garde son permis, et la file d'attente n'est pas bornée.
3. **AF01, AF02, AF12**, que la correction du vent (AB01, AB02) débloque.

## Bugs

### Sévérité haute

| ID | Sév. | Preuve | Où | Constat | Correctif proposé | Source | Statut |
|---|---|---|---|---|---|---|---|
| AB01 | Haute | ✔✔ | `AeroPowerProvider.kt:73`, `Path.kt:350` | **Le vent est appliqué en miroir est-ouest, sur toutes les portes.** L'effet dépend de (vent + cap) au lieu de (vent − cap). CLI, 5 km plats, vent 5 m/s (488 s sans vent) : cap nord, pire direction 180 (670 s) ; cap est, pire direction **90** (670 s), alors que 270 donne 375 s. L'angle signifie donc « vers » au nord et « vient de » à l'est. La conclusion de g31 et la KDoc sont fausses : `PathWindAzimuthTest` ne simule que le plein nord. `dominantHeadwindAzimuthDeg` rend un vent arrière pour un parcours plein est. L'allure terrain lit le même `windAlpha` | `directionRad + π/2` à la place de `π/2 − directionRad` (convention « vers »), sans toucher à `computeBearing`. Test simulé sur 4 ou 8 caps ; `AeroPowerProviderTest` fige l'ancien calcul à l'est. Change toute simulation avec un vent qui n'est pas purement nord-sud | produit, physique | ✅ `180b26c` |
| AB02 | Haute | ✔✔ | `WindMixin.kt:26`, `WindTab.vue:44`, `useGPXDemo.ts:121` | **Le CLI et la démo annoncent « vient de » et transmettent l'angle brut**, que JS, WASI et HTTP documentent « vers ». Cap nord, `--wind-direction 0` (« from the north ») accélère : 375 s contre 488 | **Avec AB01, jamais seul** : ajouter 180° à la frontière CLI et démo. L'inversion seule, proposée par deux rapports, laisserait l'est et l'ouest faux | physique, facades, demo | ✅ `180b26c` |
| AB03 | Haute | ✔✔ | `PowerProviderFromData.kt:15`, `PowerComputer.kt:62` | **Rejouer la puissance d'un GPX qui en manque fait rouler à la vitesse plafond.** Le NaN fait tendre `dt` vers 0. CLI `--gpx-power`, 5 km à 6 % : 1339 s complet, 1269 s avec un point manquant, **187 s sans aucune puissance**, code 0, aucun avertissement. Avec l'allure terrain, un seul trou contamine tout le reste (602 s). La démo promet un repli sur une puissance constante qui n'existe pas (`PowerTab.vue:206`) | Refuser `from_data` si aucun point n'a de puissance ; règle documentée pour les trous, posée dans le provider ; rejeter un bilan non fini dans `PowerComputer` | physique, facades, demo | ✅ `7a776c2` |
| AB04 | Haute | ✔✔ | `Enhancer.kt:203`, `PointPerSecond.kt:42` | **`--no-virtualize` sur un tracé sans `<time>` livre un GPX d'un seul point.** 250 points et 4980 m deviennent 1 point et 0 m, code 0. Le 1 Hz est actif par défaut dans le cœur, le CLI et la démo | Sauter l'étape 8 sans horloge exploitable (`hasUsableClock`, à descendre de `:fit` vers `:gpx`) et le signaler | geometrie, physique | ✅ `ba39474` (JS et WASI le sautent sans message) |
| AB05 | Haute | ✔✔ | `PointPerSecond.kt:75`, `GpxToPath.kt:170` | **Un seul point sans `<time>` épuise la mémoire.** Le temps absent vaut 0, donc le plan à 1 Hz compte environ 1,7 milliard d'entrées. CLI `--no-virtualize` : `Java heap space`, code 70. HTTP : 500 et OOM avec 3 points ; `checkSimulatedPoints` borne la longueur, jamais la durée. Variante HTTP : `maxSpeedKmH: 0.00001` et 1 Hz | Borner la taille du plan dans `PointPerSecond`, 413 côté HTTP, et AB06 | geometrie, api | ✅ `ba39474` |
| AB06 | Haute | ✔ | `GpxToPath.kt:170`, `GpxFromPath.kt:101`, `PathToFit.kt:245` | **Un tracé partiellement horodaté s'exporte en 2078 ou en 1970.** Premier point sans heure, `export --start-time 2024-05-01…` : les points suivants sont datés 2078-08-30, en GPX comme en FIT, code 0. `hasUsableClock` répond `true`, donc `withCourseClock` ne répare pas | Interpoler les trous et extrapoler les extrémités à la conversion ; garder 0 partout si aucun point n'a d'heure | gpxfit | ✅ `90ffc98` |
| AB07 | Haute | ✔ | `CsvNumberFormat.kt:59`, `CsvNumberFormat.kt:75` | **CSV et JSON écrivent `9223372.036854775807` à la place de temps valides.** Au-delà de 2^53, la relecture échoue d'un ULP, la boucle va jusqu'à 12 décimales et le `Long` sature. Sortie de 4 h 34, sans 1 Hz ni simplification (profil par défaut HTTP et JS) : 107 points faux sur 90 936. Déterministe avec `decimals=12` au-delà de 2 h 34 | Partir des chiffres de la plateforme, comme `GpxDecimal` (AS09) | gpxfit | ✅ `9d473e6` |
| AB08 | Haute | ✔ | `GpxParser.kt` (`parseOnce`) | **Entités XML internes développées sans limite.** Un GPX de 2,3 ko donne une réponse de 10 Mo ; deux niveaux de plus, 15 s puis un OOM. Parseur commun à toutes les portes, testé sur JVM seulement. L'entité externe `file://` est bien refusée | Refuser `<!DOCTYPE` | api | ✅ `dc17d5e` (refusé avant l'analyse) |
| AB09 | Haute | ✔ | `Climb.kt:120`, `EnhanceOptions.kt:130` | **Deux options rendent le calcul quadratique, sans borne.** `maxAnalysisPoints` : 0,39 s → 11,7 s sur 30 000 points. `elevationSmoothWindowM` : 0,66 s → 4,67 s sur 44 km. Le calcul garde son permis après le départ du client (requête suivante : 10,9 s d'attente) | Bornes dans `ApiConfig`, publiées dans `limits`, 400 `invalid-option` | api | ✅ `9d969d6` (le calcul garde son permis après le départ du client (AF23)) |
| AB10 | Haute | ✔ | `TileManager.kt:43`, `TileFetcher.js.kt:79` | **JS : une panne réseau d'IGN, source par défaut, ne déclenche jamais le repli Mapterhorn.** `fetch` rejette avec un `TypeError` natif, un `Throwable` mais pas une `Exception`. HTTP 500 : repli lu ; connexion refusée : échec. Reproduit sous Node, lu pour le navigateur | Convertir tout rejet en `IllegalStateException` dans `TileFetcher.js.kt`, et jsTest sur port fermé | elevation | ✅ `9a53f77` |
| AB11 | Haute | ✔ | `TileFetcher.jvm.kt:34`, `map/…/TileFetcher.kt:52` | **JVM : un corps de tuile qui se fige bloque pour toujours**, le timeout ne couvrant pas le corps. Délai de 30 s, appel vivant après 50 s, annulation sans effet. Sur l'API (lecture), chaque blocage garde un permis de `ComputeGate` jusqu'au redémarrage | `sendAsync` avec délai total et annulation du futur | elevation | ✅ `9cef24f` |
| AB12 | Haute | ✔ | `SliderInput.vue:18`, `WindTab.vue:100`, `useConfigPersistence.ts:33` | **Démo : vider un champ numérique casse l'onglet Wind, y compris après rechargement**, et fausse la simulation (8,35 min au lieu de 18,6 sans `windSpeed`). La migration ne complète pas `wind`, `bike` ni `cyclist`, et conserve un ancien `wheelRadiusM: 0.7` | Ignorer `undefined` et NaN à la saisie ; fusion profonde avec `DEFAULT_CONFIG` au chargement (AS27) | demo | ✅ `042f5d3` |
| AB13 | Haute | ✔ | `README.md:183` | **L'exemple JavaScript du README ne marche pas**, et il est recopié sur les deux pages npm : `TypeError: Cannot read properties of undefined (reading 'github')`. Le README dit que les imports nommés échouent ; c'est l'inverse depuis la façade générée | Imports nommés, comme dans `using-from-javascript.md` ; garde-fou : AF26 | transversal | ✅ `73bc361` |

### Sévérité moyenne

| ID | Sév. | Preuve | Où | Constat | Correctif proposé | Source | Statut |
|---|---|---|---|---|---|---|---|
| AB14 | Moy. | ✔ | `ElevationStep.kt:38`, `ElevationStep.kt:63`, `ElevationGain.kt:80` | Corriger l'altitude d'un chemin déjà lissé rapporte le D+ d'avant : `sourceElevation` n'est pas effacé. Colline de 80 m : 79 m en un passage, **0 m** en deux. Touche les bibliothèques JVM et JS | Remettre `sourceElevation` à NaN dans `fixElevation*` | geometrie | ✅ `3cea5ea` |
| AB15 | Moy. | ✔ | `Corridor.kt:193` | La racing line est nulle dès qu'un circuit est parcouru deux fois : le tour suivant est pris pour une autre route. `FULL_ROAD` : corridor 5 m et −3,4 % sur 1 tour, **0 m** sur 2 et 3, avec `converged = true`. Option désactivée par défaut | Ignorer un voisin de même cap à moins d'une demi-largeur de route | geometrie | ✅ `7d4965f` |
| AB16 | Moy. | ✔ | `ClimbDetector.kt:81`, `ClimbDetector.kt:210` | Une montée valide située avant une plus forte est perdue. 3 km à 3,3 %, 2,5 km de plat, 10 km à 10 % : un seul col rendu. Réel : `sample.gpx` perd km 70,0-71,4 (+64 m, 4,6 %) | Relancer la recherche dans les intervalles restants. **À annoncer** : un consommateur JVM stocke les cols et devra les recalculer | physique, consommateur JVM | ✅ `7173577` |
| AB17 | Moy. | ✔ | `Path.kt:368`, `RhoProvider.kt:35`, `GpxFromPath.kt:69` | `Path.fromCoordinates` simule un air à 0 °C (densité +5,5 %, durée +1,7 % à plat) et exporte puissance, FC, cadence et température à 0. Deux KDoc affirment à tort que tout champ naît NaN. Appelants Kotlin et Java | `nanDefault = true` sur ces 4 champs puis `:codegen:run`, ou NaN dans `fromCoordinates` | physique, gpxfit | ✅ `535d779` |
| AB18 | Moy. | ✔ | `CoursePhysics.kt:23` | `CoursePhysics(...)` prend une densité d'air constante, le pipeline par défaut l'estime par altitude et température : +1,1 à +1,5 % de durée selon la trace, sans le dire à l'appelant | `RhoProviderEstimate` par défaut ; `CoursePhysicsTest.kt:25` fige l'actuel. À annoncer | transversal | ✅ `08ff821` |
| AB19 | Moy. | ✔ | `Cyclist`, `Bike`, `Wind` (`:engine`) | Paramètres physiques absurdes acceptés. HTTP `maxSpeedKmH: -3` : 200 et durée négative. CLI : poids NaN 184 s sur 5 km, Crr −1 186 s, `--cyclist-max-speed 0` OOM. JS `{windSpeed: 5}` sans direction : 18,3 s au lieu de 48,8 | `require` dans les `init`, pour toutes les portes d'un coup. À annoncer | api, facades | ✅ `4cffda2` |
| AB20 | Moy. | ✔ | `GpxParser.kt:484` | `<time>` sans fuseau (`2024-05-01T10:00:00`, légal en `xsd:dateTime`), `+0200` ou secondes absentes : toute l'horloge est perdue sans avertissement | Réessayer avec `Z` sans fuseau ; normaliser `+hhmm` | gpxfit | ✅ `5e225dd` |
| AB21 | Moy. | ✔ | `ExportCommand.kt:249`, `Exporter.kt:113` | `export --fit` d'une route sans horloge : tous les records au même instant, ce qu'un Garmin Edge trace en ligne droite selon `CourseClock.kt:33` (non testé sur appareil). La note `[^clock]` de `surface-coverage.md` justifie l'écart par une prémisse fausse | `withCourseClock()` quand `!hasUsableClock`, avec avertissement | gpxfit | ✅ `6e79c1d` (une horloge qui recule reste refusée) |
| AB22 | Moy. | ✔ | `GpxParser.kt:37`, `GpxWriter.kt:291` | Un caractère de contrôle dans un nom passe la lecture puis fait échouer l'écriture, après toute la simulation. U+0000 produit un XML invalide sans erreur | Filtrer dans `writeSimpleText` | gpxfit, consommateur JVM | ✅ `c7b2915` |
| AB23 | Moy. | ✔ | `FitEncoder.kt`, `PathToFit.kt` | Date de départ FIT hors plage : fichier faux sans erreur. 1970 relu 2106, 2200 relu 2063. `startTimeEpochMs: 0` y mène | `require` sur le premier et le dernier instant ; 400 côté HTTP | gpxfit, api | ✅ `576e70f` |
| AB24 | Moy. | ✔ | `ExportMapping.kt` (`toFit`), `Exporter.kt` | Un nom FIT de plus de 254 octets UTF-8 lève `FitFieldException` : 500 en HTTP, et tout l'import échoue chez un consommateur JVM | Couper à 254 octets UTF-8 sans casser un caractère, dans `:fit` ; un 400 HTTP seul ne couvrirait pas la bibliothèque | api, consommateur JVM | ✅ `d7d07f0` |
| AB25 | Moy. | ✔ | `MapService.kt` (`checkTileFrame`), `MapMapping.kt` | `margin` contourne `maxMapPixels` : limite 512, PNG de 3683 px ; marge 1e6 : 500. `/map/terrain` : lecture seulement | Contrôler les dimensions du cadre pour tous les cadrages (AS23) | api | ✅ `384eadb` |
| AB26 | Moy. | ✔ | `ElevationGateway.kt` | Un cache d'altitude par zoom demandé, jamais libéré : environ 200 Mio par zoom, mesuré sur deux | `cacheSize` réglable, repli partagé, nombre de fournisseurs borné | api | ✅ `2b96488` |
| AB27 | Moy. | ✔ | `map/…/TileFetcher.kt:56`, `StatusPagesConfig.kt` | Avec un gabarit de tuiles mal formé (`{r}`), le 400 renvoie au client l'URL complète, **clé d'API comprise** | Valider le gabarit au démarrage ; 500 sans message pour une exception levée pendant le calcul | api | ✅ `882cfe0` |
| AB28 | Moy. | ✔ | `GpxParser.kt:239`, `Summaries.kt` | Valeurs GPX non finies ou hors bornes acceptées. HTTP `lat="NaN"` : 400 `invalid-body` après calcul, message interne de kotlinx ; `lat="999"` : 200 et 14 010 km. `<ele>NaN` change la durée (480 s contre 521) ; `<hr>NaN` devient 0 ; `GpxWriter` réécrit NaN | Refuser lat/lon invalides à la lecture ; traiter le reste comme absent | api, gpxfit | ✅ `757a36f` |
| AB29 | Moy. | ✔ | `EnhanceCommand.kt:748` | CLI : deux entrées de même nom s'écrasent. `enhance in/a in/b --gpx multi` annonce deux écritures, il reste un fichier. `export --map m --elevation-map m` perd la carte | Calculer les cibles avant de traiter et refuser les doublons (64) | facades | ✅ `4ade5b8` |
| AB30 | Moy. | ✔ | `EnhanceCommand.kt:393`, `ExportCommand.kt:155` | CLI : une entrée inexistante parmi des valides est ignorée sans un mot, code 0 (`export` : lecture) | Toujours le dire sur stderr ; décider du code de sortie | facades | ✅ `4ade5b8` |
| AB31 | Moy. | ✔ | `cli/…/Main.kt:11`, `EnhanceCommand.kt:401` | Codes de sortie contraires au README du CLI, qui promet 64 : 2 pour une option inconnue, 1 avec trace Java pour `--corridor nope` ou `--dem-zoom 99` | `exitCodeOnInvalidInput = 64` et `IExecutionExceptionHandler` | facades | ✅ `79ced75` |
| AB32 | Moy. | ✔ | `FilesMixin.kt:15`, `ExportCommand.kt:213`, `EnhanceCommand.kt:707` | Options CLI sans effet : `-o/--output` n'écrit rien (code 0) ; `export --map --height 300` seul rend 75 × 816 ; `--gpx-power` écarte modèle, puissance, allure et lissage sans avertir | Retirer ou brancher `-o` ; exiger la paire largeur/hauteur ; avertir | facades, transversal | ✅ `529574e` |
| AB33 | Moy. | ✔ | `ElevationJsApi.kt:87` | JS : `newElevationProvider({ tileUrlTemplate })` sans `source` garde le décodage BIL32 d'IGN ; un serveur Terrarium est refusé tuile par tuile et Mapterhorn répond à sa place, sans signe (configuration reproduite, suite lue) | Partir de Mapterhorn si un gabarit est donné sans source ; exposer `encoding` | elevation, facades | ✅ `e3b0eb0` |
| AB34 | Moy. | ✔ | `TileMapProducer.kt:209` | Carte : des tuiles de 512 px (@2x) sont dessinées sur une grille de 256, le fond ne correspond plus à la trace, sans avertissement | `drawImage` à `tileSize`, interpolation bilinéaire | elevation | ✅ `3fe75c2` |
| AB35 | Moy. | ✔ | `PointField.kt:86`, `useChart.ts:486` | Démo : la pente est étiquetée « % » mais tracée en fraction (0,13 pour 12,6 %). L'unité vient du catalogue du moteur, donc de `fieldDefinitions()` | Convertir à l'affichage | demo | ✅ `f553e18` |
| AB36 | Moy. | ✔ | `useElevationExplorer.ts:129` | Démo : un chargement lent écrase le plus récent, le sélecteur indique une autre trace que celle affichée | Identifiant de requête pris avant le `fetch` | demo | ✅ `09fcd6e` |
| AB37 | Moy. | ✔ | `GpxAnalysisView.vue:318`, `FieldsSidebar.vue:55` | Démo : le tiroir « Chart Fields », ouvert par défaut sur 48 % de la largeur, cache presque toute la carte à 1440 px | Fermé par défaut, ou largeur fixe | demo | ✅ `dbb85cf` |
| AB38 | Moy. | L | `useElevationChart.ts:54` | Démo : axe x catégoriel dans l'explorateur. Après filtrage, un segment de 25 m et un de 2 km ont la même largeur : pentes visibles fausses | Axe `linear` avec des points `{x, y}` | demo | ✅ `8560cce` |
| AB39 | Moy. | L | `demo/build.gradle.kts:39` | `:demo:npmBuild` ne déclare ni le bundle moteur ni `DEPLOY_TARGET` en entrée : un `dist` périmé est possible en local. Le site publié n'est pas concerné | `inputs.dir` et `inputs.property` | demo | ✅ `fae4388` |
| AB69 | Moy. | ✔ | `GpxToPath.kt:169` | Un `<ele>` absent vaut 0 m (choix documenté, à revoir). Un seul point manquant sur 100 à 1000 m d'altitude, sans correction DEM : D+ de 728 m au lieu de 0, durée 739 s au lieu de 521 | Interpoler les trous quand d'autres points ont une altitude, avec AB06 | gpxfit, consommateur JVM | ✅ `90ffc98` |
| AB70 | Moy. | ✔ | `GpxParser.kt`, `GpxXmlRepair.kt` | Un préfixe non déclaré (`gpxtpx:hr` sans `xmlns`) fait refuser le fichier entier (« undefined prefix ») | Ajouter la déclaration manquante à la réparation | gpxfit, consommateur JVM | ✅ `b64addd`, `95cc0fa`, `6be39ab` |

### Sévérité basse

| ID | Sév. | Preuve | Où | Constat | Correctif proposé | Source | Statut |
|---|---|---|---|---|---|---|---|
| AB40 | Basse | ✔ | `Path.kt:210` | `withoutTime()` perd le D+ filtré (231 m puis 373 m), qui part dans le FIT | Le restaurer comme `withCourseClock` | geometrie | ✅ `56ca46c` |
| AB41 | Basse | ✔ | `PointPerSecond.kt:57`, `PointPerSecond.kt:75` | L'arrivée est perdue si les deux derniers temps sont égaux ; une horloge qui recule écrase des secondes (saut de 510 m) | Toujours écrire le dernier point ; signaler une horloge non monotone | geometrie | ✅ `ba39474` |
| AB42 | Basse | ✔ | `BridgeDeckStep.kt:70` | Station aberrante à l'antiméridien (8 trajets sur 200). Aucune altitude livrée ne change avec la portée de tunnels par défaut | `FieldInterpolation` | geometrie | ✅ `9c2b59f` |
| AB43 | Basse | ✔ | `PowerComputer.kt:56` | Intégrateur instable à très basse vitesse : 200 W à 20 %, +6,3 % sur la vitesse, oscillation de 0,56 à 2,09 m/s | Gravité et roulement traités comme des forces sur `dx` | physique | ⚪ Mesuré sur 22 traces : ≤ 0,04 % de durée à 280 W sur 20 d'entre elles (1,7 % au pire), jusqu'à 13,9 % à 150 W sur forte pente. Le corriger change aussi `pComputedPower` et presque toutes les durées : chantier à part |
| AB44 | Basse | ✔ | `PowerProviderDurability.kt:101` | Sous l'allure terrain, le travail au-dessus de CP est sous-compté (180 kJ roulés, 152 comptés) | Implémenter `onDelivered` (AS16) | physique | ✅ `3d50fd7` |
| AB45 | Basse | ✔ | `AeroPowerProvider.kt:88` | NaN dans `pAero` et `pComputedPower` si le vent arrière égale exactement la vitesse (0/0) | Rendre 0 si `l3 <= 0` | physique | ✅ `6e553fe` |
| AB46 | Basse | ✔ | `GpxWriter.kt:253` | `highway` est perdu à la réécriture du GPX | L'écrire | gpxfit | ✅ `086c8eb` |
| AB47 | Basse | ✔ | `FitEncoder.kt:148` | Débordements FIT : FC 300 → 44, cadence 260 → 4, température 200 → −56 | Omettre hors plage | gpxfit | ✅ `5b1992d` |
| AB48 | Basse | ✔ | `TileManager.kt:36`, `TileRequestPacing.kt:63` | Un point en haute mer (404 Mapterhorn) fait échouer tout le fichier au lieu de valoir 0 m | 404 et 410 = sans donnée, pour les sources du catalogue | elevation | ✅ `6fe767f` (au-delà du zoom 12, un 404 reste une erreur) |
| AB49 | Basse | ✔ | `TileRequestPacing.kt:64` | `Retry-After` sans plafond : 2 h d'attente alors qu'un repli existe | Abandonner au-delà de 30 s environ | elevation | ✅ `4c06922` |
| AB50 | Basse | ✔ | `map/…/TileFetcher.kt:46`, `MapFactoriesJvm.kt:30` | `HttpTileFetcher` ne suit pas les redirections : carte grise | `Redirect.NORMAL` | elevation | ✅ `b92ef60` |
| AB51 | Basse | ✔ | `SrtmMapProducer.kt:75` | Carte d'altitude : mer et absence de donnée ne sont jamais grises, contrairement à la KDoc | `setElevationsWithOrigin`, NaN pour `TerrainOrigin.NONE` | elevation | ✅ `cb5e27c` |
| AB52 | Basse | ✔ | `MapImage.kt:309`, `TileMapProducer.kt:192`, `MapSpace.kt:63` | Trace près de la longitude −180° : exception, ou tuile d'indice −1 | Borner à l'ouest | elevation | ✅ `27ddfd2` |
| AB53 | Basse | ✔ | `ElevationCalculator.kt:77` | Une annulation ressort en `IllegalStateException`, contre la KDoc | AS11 | elevation | ✅ `6004da2` |
| AB54 | Basse | ✔ | `TileManager.kt:33` | Tuile servie d'une autre taille que `tileSize` : altitudes d'un autre endroit, en silence | Vérifier `raw.width == tileSize` | elevation | ✅ `f1a2723` |
| AB55 | Basse | L | `ElevationJsApi.kt:97` | JS : le filtre de couverture IGN est contourné, une requête inutile par tuile hors de France | Appliquer `ignCoverageFiltered` | elevation | ✅ `9342310` |
| AB56 | Basse | L | `DiskCachedElevation.kt:79` | CLI : un cache non inscriptible jette une tuile déjà décodée et met le fichier en erreur | Tolérer l'échec d'écriture, comme `TileStore` | elevation | ✅ `e684b0f` |
| AB57 | Basse | ✔ | `ContentNegotiation` (`:api`) | `?format=summary` avec `Accept: text/csv` : 406 après la simulation, alors que `format` doit gagner. 406 non déclaré pour `/gpx/parse` et `/health` | `respondText`, ou vérifier et déclarer avant le calcul | api | ✅ `58169ed` |
| AB58 | Basse | ✔ | `GpxInput.kt` (`receiveGpxMultipart`) | Multipart chunked : 3 Mo de parts inconnues passent une limite de 100 ko | Échouer à la première part inconnue | api | ✅ `e9d292f` |
| AB59 | Basse | ✔ | `GpxInput.kt`, `EnhanceCommand.kt:602`, `ExportCommand.kt:184` | GPX déclaré ISO-8859-1 décodé en UTF-8 : accents perdus sans avertissement (CLI et HTTP) | AF17 | api, gpxfit | ✅ `1e07fbc` (CLI, HTTP et WASI ; la porte JS reçoit un texte déjà décodé) |
| AB60 | Basse | L | `EngineWasiApi.kt:357` | WASI : les dénivelés négatifs se confondent avec les codes d'erreur, contre la KDoc et l'ABI (« non-negative ») | Documenter `vcLastError` ; NaN = ABI v2 | facades | ✅ `77395a3` (documenté, l'ABI ne change pas) |
| AB61 | Basse | ✔ | `MiniJson.kt` | WASI : 20 000 niveaux d'imbrication tuent l'instance. `1e999`, `01` et `1.` sont acceptés | Compteur de profondeur, `isFinite` | facades | ✅ `cbd4412` |
| AB62 | Basse | ✔ | `useElevationExplorer.ts:130` | Démo : statut bloqué sur « Loading GPX… » après un échec | `setStatus(…, 'error')` | demo | ✅ `09fcd6e` |
| AB63 | Basse | ✔ | `GpxAnalysisView.vue:446` | Démo : l'échec du calcul automatique au démarrage est muet | Passer par `onEnhancePath` | demo | ✅ `c40d28c` |
| AB64 | Basse | L | `useGPXDemo.ts:305` | Démo : le rapport de racing line relit la config de fin de calcul, pas celle utilisée | Utiliser `options` et `source` | demo | ✅ `46b2780` |
| AB65 | Basse | L | `useMap.ts:517` | Démo : seuil de survol comparé à un carré de degrés, soit 3,5 km au lieu de 100 m | Distance en mètres ou pixels | demo | ✅ `bf7d355` |
| AB66 | Basse | ✔✔ | `EnhanceCommand.kt:225` | `enhance --help` affiche trois `[picocli WARN]` (« 17.6% » non échappé) | `%%`, et `enhance --help` en fumée CI | transversal, facades | ✅ `7f152fc` |
| AB67 | Basse | L | `ElevationGainMeasurementTest.kt:120`, `engine/…/FullPipelineSmokeTest.kt:25` | Deux tests lisent des GPX non déclarés en entrées Gradle et passent si le fichier manque | `inputs.dir`, et échouer au lieu de `return` | transversal | ✅ `800277c` |
| AB68 | Basse | L | tableau ci-dessous | Documentation et KDoc qui contredisent le code. Les deux premières lignes partent dans les types npm | Corriger ; étendre `DocumentedFieldCountTest` aux KDoc | transversal, facades, elevation, api, physique, geometrie, gpxfit | ✅ `8a01945`, `4ab6130`, `0ff155d`, `831a918` |
| AB71 | Basse | ✔✔ | `CyclistPowerSpec`, `--cyclist-power` | Une puissance constante négative est acceptée : `--cyclist-power=-100` roule 5 km plats à 2 km/h (8964 s), code 0 | Borner à 0 dans `commonMain`, comme AB19 | physique, corrections | 🔵 |
| AB72 | Basse | ✔ | explorateur d'altitude de la démo | Les libellés de l'axe des distances sont rognés en bas du graphique à 1440×900 | Réserver la hauteur de l'axe | demo, corrections | 🔵 |

Détail d'AB68 :

| Où | Dit | Réel |
|---|---|---|
| `EngineJsApi.kt:254`, `engine/…/index.d.ts` | le CLI fait l'emporter `--cyclist-max-angle` sur `--road-condition` | le préréglage a le dernier mot partout (S8) |
| `EngineJsApi.kt:265`, `engine/…/index.d.ts` | rayon de roue 0,7 m | 0,35 m |
| `EngineJsApi.kt:335`, 788, 997, 1030 ; `EngineWasiApi.kt:418` ; `PathToFit.kt:38` ; `wasm-wasi-abi.md:616` | 36 ou 43 champs | 44 |
| `ElevationSource.kt:22`, `using-from-javascript.md:138` et 358 | Mapterhorn par défaut | `ign-lidar-hd`, repli Mapterhorn |
| `using-from-javascript.md:59` | waypoints en `latitude`/`longitude` | `latitudeDeg`/`longitudeDeg` |
| `using-from-javascript.md:257`, `wasm-wasi-abi.md:615` | `lineSeparator` inaccessible ou rejeté | accepté |
| `CyclistMixin.kt:220` | renvoie vers `--gpx-power-source` | `--gpx-power` |
| `README.md:57` | quatre portes | HTTP manque |
| `README.md:95`, 96, 106 | version 4.2.1 | 6.16.0 |
| `README.md:127` | module WASI non publié | publié (release GitHub, Maven Central) |
| `CONTRIBUTING.md:18`, 79 | cinq modules publiés, six surfaces | `:bom` en plus, sept surfaces |
| `publishing.md:336` | dépendance npm `@js-joda/core` | `@jsquash/webp` seul |
| `CLAUDE.md:328` | Ktor 3.6.0 | 3.6.3 |
| `map/build.gradle.kts:12` | `:elevation` inutilisé | utilisé par `SrtmMapProducer` |
| `docs/guides/elevation.md:478` | un fournisseur sert une requête à la fois (HTTP) | partagé, concurrent |
| `api/README.md` | exemple `elevationCorrections` | `tunnelsOutOfScope` manque |
| `MaxSpeedComputer.kt:29`, `Course.kt:8`, `LocalFrame.kt:166`, `RacingLine.kt:25`, KDoc de `FitCourse`, `CsvWriter`, `JsonWriter` | états antérieurs du code (point fixe, lissages identiques, 38 champs…) | voir le code |

## Simplifications

Les gains en lignes sont des estimations, sauf AS01, AS04 et AS32.

| ID | Quoi | Ce qui disparaît | Risque | Effort | Source | Statut |
|---|---|---|---|---|---|---|
| AS01 | Supprimer `tools/wasi-component` (spike à conclusion négative, hors build et CI) | 3 869 lignes, 2 builds Gradle | Quasi nul ; remplacer 3 liens de docs par le hash git | S | transversal | 🔵 |
| AS02 | Retirer `xmlutil.serialization` de `:gpx` (`gpx/build.gradle.kts:44`) | Une dépendance publiée de 631 Ko. Jar CLI amputé : GPX et FIT identiques à l'octet | Faible ; compilation JS et WASI à valider | S | transversal | 🔵 |
| AS03 | Retirer les binaires JS inutiles de `:fit` et `:engine` | 2 bundles webpack et leurs contournements | Non essayé ; garder ce qui produit le `.wasm` | S | transversal | 🔵 |
| AS04 | Supprimer `OffsetCurvature.kt` (`internal`, aucun appelant) | 86 lignes | Nul | S | geometrie | 🔵 |
| AS05 | Retirer `outputFolderFor` et `-o`, `regeneratePath`, `commitlint.config.js` (jamais exécuté), `RoadSnapProbeTest` (R29, rejeté) | Environ 200 lignes | Faible ; un script passant `-o` aura une erreur | S | transversal, facades | 🔵 `outputFolderFor` retiré et `-o` refusé (`529574e`) ; le reste est ouvert |
| AS06 | Un seul `Path.copyPointFrom` pour six boucles de copie | Environ 50 lignes | Faible | S | geometrie | 🔵 |
| AS07 | `fixElevation` appelle `fixElevationWithOrigins` | 15 lignes ; un seul site pour AB14 | Faible | S | geometrie | 🔵 |
| AS08 | `smoothElevation` via `smoothProfile` | Deux listes d'objets, un recalcul | Garder le rejet d'une fenêtre ≤ 0 | S | geometrie | 🔵 |
| AS09 | Un seul formateur décimal (`CsvNumberFormat` sur `GpxDecimal`) | Boucle à 13 essais ; corrige AB07 | Jusqu'à 17 chiffres : fichiers plus gros | S/M | gpxfit | 🔵 |
| AS10 | `forEachChild` pour les 7 boucles de `GpxParser` | Environ 100 lignes | Faible sur JVM, non vérifié sur JS | S | gpxfit | 🔵 |
| AS11 | Laisser passer `CancellationException` dans `readOwn` | 2 `ensureActive()` ; corrige AB53 | `TileFailureTest:94` à adapter | S | elevation | 🔵 |
| AS12 | CLI sur `TileStore` au lieu de `DiskCachedElevation` | 60 à 150 lignes ; corrige AB56 | Arborescence du cache changée, tests hors catalogue | M | transversal, facades, elevation | 🔵 |
| AS13 | Un moteur de lot commun à `enhance` et `export` | Environ 100 lignes ; AB29 à AB31 corrigés une fois | Faible, `:cli` non publié | M | facades | 🔵 |
| AS14 | Un lecteur d'options partagé pour JS, WASI et HTTP (`OptionSource` en `commonMain`) | Un mapping au lieu de trois. Ce n'est pas la génération écartée par S10 | Moyen ; taille wasm à surveiller | L | transversal | 🔵 |
| AS15 | Valider dans `commonMain` plutôt que par porte (AB19) | Une règle au lieu de quatre | Rupture possible | S | facades | 🔵 |
| AS16 | Horloge commune aux quatre providers à état | 40 lignes ; corrige AB44 | Faible | M | physique | 🔵 |
| AS17 | Appeler `Bike.equivalentMass`, `Cyclist.aerodynamicDragArea`, `Bike.wheelPower` au lieu de les recalculer | Trois formules en double | Dernier bit | S | physique | 🔵 |
| AS18 | Bancs de mesure hors de `:engine:jvmTest` | Environ 4 900 lignes déplacées | Des tests sans variable d'environnement doivent rester dans `check` | M | transversal | 🔵 |
| AS19 | Factoriser les scripts Gradle (`:cli`/`:api`, tâches npm) et `jvmFuture` par module | Environ 120 lignes | Faible | M | transversal, elevation | 🔵 |
| AS20 | Passer les coordonnées de tuile au fetcher au lieu de les relire dans l'URL | `TileUrls.kt`, une regex | Moyen, fonctions publiques | M | elevation | 🔵 |
| AS21 | Doublons d'`:elevation` : ARGB vers RGBA, `addPixels` | Environ 35 lignes avec `jvmFuture` | Faible | S | elevation | 🔵 |
| AS22 | `TerrainOrigin.of` calculé une fois par fournisseur, `noDataTile` partagée | 256 Kio alloués par tuile hors de France | Faible | S | elevation | 🔵 |
| AS23 | Un seul `checkFrame` pour les deux cartes HTTP | Un concept ; corrige AB25 | Faible | S | api | ✅ `384eadb` |
| AS24 | Retirer `ProblemKind.BUSY`, jamais levé, ou livrer AF22 | Un slug mort | Faible | S | api | 🔵 |
| AS25 | Retirer `ApiDependencies.production(config)`, qui ignore son paramètre | 6 lignes | Faible | S | api | ✅ `2b96488` (le paramètre sert maintenant) |
| AS26 | Démo : `shallowRef` pour les `Path` | Lectures 3 à 10 fois plus rapides | Passer les deux refs ensemble | S | demo | 🔵 |
| AS27 | Démo : `migrateConfig` par fusion générique | 35 lignes ; corrige une part d'AB12 | Faible | S | demo | ✅ `042f5d3` |
| AS28 | Démo : un `updateNested` pour cinq fonctions | 40 lignes | Faible | S | demo | 🔵 |
| AS29 | Démo : `watch` vide, champs de `useClimbs` non lus | Code mort ; afficher `error` plutôt que le retirer | Faible | S | demo | 🔵 |
| AS30 | Archiver `surface-alignment.md`, livré sauf S10 | 480 lignes hors des tâches ouvertes | Garder le raisonnement S10 accessible | S | transversal | 🔵 |
| AS31 | Déprécier le public sans appelant : `getRealOptimalPower`, `DeckDetector.surfaceWindows`, `GpxTrack.highway`, inverses de `FitUnits`, `convertBatch`, `pointToSegment3D`, `RGBColor`, `Path.subPath`, `PointField.byCategory` | Environ 100 lignes ou plus à la prochaine majeure | **Rupture d'API** : `@Deprecated` d'abord. Un consommateur JVM appelle le constructeur `GpxTrack` à 6 arguments (lu) | S | physique, geometrie, gpxfit, transversal | 🔵 |
| AS32 | Racing line : décider de la garder. Gains mesurés −0,54 %, −0,81 %, +0,07 % | 1 593 lignes de main sur sept surfaces | **Rupture d'API**. Arbitrage, pas une recommandation | L | transversal | 🔵 |

### À ne pas simplifier

L'audit les a examinés et les juge justifiés :

- `OptionCatalog` et les tests de parité par lecture de texte : seul moyen de voir `jsMain` et `wasmWasiMain` ensemble.
- La génération des lecteurs WASI (S10) : l'argument de `surface-alignment.md` tient toujours.
- Les fabriques `*Jvm` sans appelant Kotlin : elles existent pour Java.
- `LocalFrame.smooth` et `ElevationSmoother` : ils ne pondèrent plus de la même façon.
- `LocalFrame`, `PlanarFrame`, `CurvatureEstimator` et `PathCurvature` servent sans la racing line.
- `TileCacheKey` et `cachePathFor` : règles différentes.

## Features

Ce sont des propositions : leur faisabilité a été lue dans le code, mais aucune n'est prototypée, sauf AF05
(sur données simulées). Ce qui touche aux services et formats tiers vient de résumés de recherche et reste à vérifier.

| ID | Quoi | Pour qui | Appui et réserves | Effort | Source | Statut |
|---|---|---|---|---|---|---|
| AF01 | **Feuille de route horaire** : heure de passage aux cols, ravitaillements et arrivée, pauses comprises | Organisateurs, cyclosportifs | Temps simulé, cols, waypoints et D+ par point existent. Risque : waypoint sur un aller-retour | S/M | produit | 🔵 |
| AF02 | **Vent et température datés** le long du parcours | Toute sortie à date connue | `WindProvider` reçoit déjà l'heure simulée. 3 m/s coûtent +0,3 à +3,0 % sur `sample.gpx`. Après AB01. Pas de réseau dans le cœur ; envoi du parcours à un tiers : opt-in | M | produit, physique | 🔵 |
| AF03 | **Puissance pour un temps visé**, puis plan ZWO, ERG, MRC, workout FIT | Cyclosportive, home-trainer | Relation monotone (150 à 300 W : 31 296 à 18 605 s). Bissection sur la seule étape 7. Pas un optimiseur, R22 respecté | M | produit, physique | 🔵 |
| AF04 | Lire les FIT d'activité | Tout compteur GPS | `FitDecoder` est déjà embarqué. Prérequis d'AF05 et AF08 | S/M | produit | 🔵 |
| AF05 | Caler CdA (et Crr) sur une sortie réelle | Capteur de puissance | Prototype sur sortie **simulée** : 0,403 pour 0,400 ; 2 m/s de vent ignoré déplacent le CdA de 8 %. Après AB01, AB03, AF02 | M/L | produit, physique | 🔵 |
| AF06 | Crr par revêtement (`<surface>`) | Gravel | Crr 0,004 → 0,008 : +4,0 %. Facteurs peu sourcés | M | produit | 🔵 |
| AF07 | Comparer des scénarios, avec fourchette de temps | Cycliste, démo et HTTP | La démo a déjà l'alignement par position | S/M | produit, demo | 🔵 |
| AF08 | Réel contre simulé : où l'écart se crée | Capteur ; validation terrain du projet | Après AF04 et AB03 | M | produit | 🔵 |
| AF09 | Braquet et cadence (« mon 34x30 suffit-il ? ») | Montagne | Rapport pur, sans effet sur la puissance | S | produit | 🔵 |
| AF10 | Home-trainer dans la démo (FTMS) | Entraînement | Chromium seul ; AF03 couvre l'essentiel | L | produit | 🔵 |
| AF11 | Démo : résumé de la sortie (temps, vitesse, D+, W/kg, heure d'arrivée) | Tout visiteur | Le temps calculé n'est affiché nulle part | S | demo | 🔵 |
| AF12 | Temps, VAM et W/kg par montée ; vent le plus défavorable (démo, `--wind-direction worst`) | Tout cycliste | Données présentes. Après AB01 | S | demo, facades | 🔵 |
| AF13 | `vcyclist climbs in.gpx` | Terminal | La détection atteint toutes les portes sauf le CLI | M | facades | 🔵 |
| AF14 | `<wpt>` GPX vers points de parcours FIT | GPS de vélo | Encodeur existant ; « suite naturelle » de `surface-coverage.md`. Partage la projection avec AF01 | M | gpxfit, facades | 🔵 |
| AF15 | Mode « altitudes seulement » sur toutes les portes | Itinéraire sans physique | `fixAndCorrect` existe sur JVM ; contourne AB04 | S/M | geometrie | 🔵 |
| AF16 | `sourceDistance` par point, puis tronçons ponts et tunnels exposés | Superposer original et simulé | Change le format fil ; écarté aujourd'hui par `docs/guides/elevation.md`, à rouvrir | M | geometrie | 🔵 |
| AF17 | `GpxParser.parse(ByteArray)` : encodage déclaré, BOM, repli Latin-1 | Vieux fichiers | Corrige AB59 | M | gpxfit | ✅ `1e07fbc`, sauf la porte JS |
| AF18 | Import plus tolérant : `pwr:PowerInWatts`, nom des GPX 1.0 (préfixe non déclaré : voir AB70) | Fichiers réels | Deux petits ajouts | S | gpxfit | 🔵 |
| AF19 | Reprise sur erreur transitoire des tuiles | Tout le monde | Seuls 429 et 503 sont retentés ; une coupure supprime tous les ponts | S | elevation | 🔵 |
| AF20 | Attribution incrustée sur les cartes PNG | CLI, API, Java | OSM et le MNT exigent un crédit, que `:map` ne signale pas | S/M | elevation | 🔵 |
| AF21 | Tuiles haute définition et `maxZoom` | Cartes imprimées | Après AB34 | M | elevation | 🔵 |
| AF22 | File HTTP bornée, 503 `busy` et `Retry-After` | Exploitants | File illimitée aujourd'hui, chaque requête garde son GPX | S | api | 🔵 |
| AF23 | Annulation coopérative des boucles du moteur | Exploitants | Libérerait vraiment le permis (AB09) | M | api | 🔵 |
| AF24 | Jar HTTP en asset de release avec fumée CI, puis image de conteneur | Auto-hébergeurs | Le jar construit démarre et répond | S/M | api, transversal | 🔵 |
| AF25 | Cache disque de tuiles dans la bibliothèque | Intégrateurs JVM, HTTP | Même travail qu'AS12 | M | transversal | 🔵 |
| AF26 | Exécuter l'exemple du README en CI | Consommateurs npm | Aurait attrapé AB13 | S | transversal | 🔵 |

Écartées : optimiseur d'allure par défaut (R22), glycogène (R21), RPE (R20), CdA selon la posture (R14,
à revoir après AF05), planificateur d'itinéraire, peloton, comptes et stockage dans `:api`.

## Non établi

Signalé par l'audit sans preuve suffisante, donc sans ID :

- Après deux OOM alors qu'un calcul abandonné tournait encore, le port HTTP n'écoutait plus. Vu une fois, non reproduit.
- `vcTileGeometryJson` annonce toujours `"encoding":"terrarium"`, même pour `ign-lidar-hd`. Effet sur un hôte inconnu.

## Non couvert

Hôte WASI réel, navigateurs autres que Chrome headless, appareil Garmin, tuiles IGN et OSM réelles, test de charge,
workflows GitHub et release réels, accessibilité de la démo.
