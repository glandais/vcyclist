# Couverture des surfaces : cœur / CLI / JS / WASI / JVM / démo / HTTP

vcyclist expose le même moteur par **sept portes**, et une capacité ajoutée au cœur n'en franchit
aucune toute seule :

| Surface | Où | Vérifie ses entrées ? |
|---|---|---|
| **Cœur** | `:engine` `commonMain` | — |
| **CLI** | `cli/…/mixin/*.kt` | picocli refuse une option inconnue |
| **JS** | `engine/src/jsMain/…/EngineJsApi.kt` | oui depuis `43` (`requireOnlyKeys`) |
| **WASI** | `engine/src/wasmWasiMain/…/WasiOptions.kt` | oui (`requireOnly`) |
| **JVM/Java** | `*/src/jvmMain/…/*Jvm.kt` | le compilateur Java |
| **Démo** | un contrôle dans l'UI de `demo/src` | oui, par le type (`index.d.ts` engendré) |
| **HTTP** | `api/src/main/…/dto/*.kt` + les lecteurs de `api/…/mapping/` | oui (`StrictJson` : 400 `unknown-key`, un pointeur JSON par clé) |

La colonne **JVM/Java** est neuve (audit d'août 2026) et c'était l'angle mort structurel du tableau :
une capacité peut être ✅ sur les quatre portes fil et rester **inatteignable depuis Java**, parce
que `copy()`, les paramètres nommés et les valeurs par défaut sont réservés à Kotlin. C'est le cas
aujourd'hui de `CyclistPowerSpec` — la classe unique dans laquelle le CLI, JS et WASI parsent tous
les trois — qui n'a aucune fabrique dans `EngineModelJvm`.

`DemoReachabilityTest` (S9) vérifie ce qu'un scan de texte peut honnêtement vérifier : que chaque
`@JsExport` est soit **appelé** quelque part dans `demo/src`, soit nommé dans
`demo/src/engine-coverage.md` — dans les deux sens, pour que la liste reste vraie. Ce qu'il ne peut
pas vérifier, c'est l'existence d'un **contrôle** : « atteignable par un humain » est une
affirmation sur l'UI, qu'aucune analyse statique ne fait. C'est pourquoi les cellules Démo de ce
tableau restent écrites à la main.

La **démo** consomme les deux paquets npm tels qu'ils sont publiés, `@glandais/vcyclist-engine` et
`@glandais/vcyclist-elevation`, aliasés sur la sortie Gradle. Leur `index.d.ts` est **engendré** depuis l'`external interface` par
`:codegen:generateTsFacade`, et `TsFacadeTest` échoue si la copie committée dérive. Ce qui était la
faiblesse de cette surface — « il n'y a rien à importer ni à comparer », le `.d.ts` du compilateur
référençant `EnhanceOptionsDto` sans jamais le déclarer — est donc clos, et l'ancien contrôle de
parité TypeScript de `DoorKeyParityTest` a été **supprimé** : engendrer rend l'écart impossible, et
un test qui ne peut plus échouer est exactement le vert-aveugle que cette suite combat. Le tour de
force reste que l'`external interface` est obligatoire côté Kotlin — une interface `@JsExport`
porte une marque `__doNotUseOrImplementIt` qu'aucun littéral d'objet ne satisfait, donc
`{ massKg: 75 }` cesserait de compiler.

**La colonne Démo veut dire « atteignable par un humain dans l'UI », pas « exporté par le
paquet ».** La distinction n'était pas théorique : `writeGpx` était réexporté depuis `g29` et
**aucun composant ne l'appelait**. Sous l'autre lecture, la ligne aurait affiché ✅ pendant tout ce
temps. Le piège est plus vif depuis que l'export est gratuit : `detectClimbsWithOptions` est
importable et n'est appelé nulle part.

Depuis que la démo autonome de `:elevation` a été repliée dans `demo/` (route `#/elevation`), la
démo consomme **deux** façades. Elle charge `@glandais/vcyclist-elevation` séparément plutôt que par
le bundle `:engine` qui le contient aussi : cela coûte 54 Kio gzip de stdlib Kotlin dupliquée, et
cela achète la seule chose qui exerce ce paquet tel qu'il est publié. `:elevation` n'a ni porte CLI
ni porte WASI pour ces trois fonctions (`newElevationProvider`, `getElevation`,
`getElevationsAlong`) — le tableau d'état ci-dessous ne concerne que les capacités du cœur
`:engine`.

**Toutes les portes JS contrôlent désormais leurs clés.** `ElevationJsApi` n'avait *aucun*
`requireOnlyKeys` jusqu'à S7 : un `step` mal orthographié dans un `GetElevationsAlongOptionsDto`
était **silencieusement ignoré**, alors que la même faute était une erreur dure sur chaque DTO gardé
d'`EngineJsApi` et sur chaque lecteur WASI — WASI validait même la config de fournisseur d'élévation
que cette façade ne validait pas. Les quatre DTO d'élévation et le `WaypointDto` du moteur, dernier
DTO d'entrée sans garde, sont couverts.

La validation de `getElevationsAlong` se fait **hors** du `GlobalScope.promise` : une clé mal
orthographiée est une erreur de programmation au site d'appel, et lever là est ce sur quoi un
appelant peut agir. À l'intérieur, elle serait devenue une promesse rejetée qu'un appelant sans
`await` laisse tomber en rejet non géré.

## Pourquoi ce tableau existe

Trois fois de suite, une capacité a atterri dans le cœur et le CLI sans atteindre les autres :

| Constat | Fiche | Portée |
|---|---|---|
| g23, g24, g25 livrées sans toucher `EngineJsApi` | `g29` | 3 tâches |
| g26, g27 (partiel) | `g31`, `g33` | 2 tâches |
| R9, R15, R16, R18, R19 livrées sans toucher JS **ni** WASI | `41`, `43` | 5 entrées du ledger |
| La démo **cassée** par le renommage R17 | `40` | 9 entrées de retard |
| 23 défauts d'alignement sur six portes, dont un export WASI qui parse deux clés et les jette | audit 08/2026 | voir [État](#état) |

Le ✅ du ledger voulait dire « livré dans le cœur et le CLI » et se lisait « livré ».

## État

Légende : ✅ atteignable · ⚠️ partiel (la note dit en quoi) · ❌ absent · — sans objet.

| Capacité | Cœur | CLI | JS | WASI | JVM/Java | Démo | HTTP |
|---|---|---|---|---|---|---|---|
| Puissance constante | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| R17 durabilité (fade sur travail > CP) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| R16 critical-power (réserve W′) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Rejeu `from_data` | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| R19 allure terrain | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| R18 limite de pente de puissance | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| R9 condition de route sèche/mouillée | ✅ | ✅ [^prec] | ✅ [^prec] | ✅ [^prec] | ✅ | ✅ | ✅ [^prec] |
| R10 angle de garde au sol des pédales | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| R15 CP/W′ du champ W′bal | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| R12 `pBrake` (champ de sortie) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| R24 ligne de course (`racingLine*`, opt-in) | ✅ | ✅ [^rl] | ✅ [^rl] | ✅ [^rl] | ✅ [^rl] | ✅ [^rl] | ✅ [^rl] |
| R26 largeur de route (`racingLineRoadWidthM`, OSM `highway`) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Rapport de ligne de course (`analyzeRacingLine`) | ✅ | ⚠️ table texte, pas de JSON | ✅ | ✅ | ✅ | ⚠️ 4 champs sur 13 [^conv] | ✅ 13 sur 13 |
| Export GPX (`writeGpx`, `writeGpxAt`) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Export FIT (`pathToFit`, `pathsToFit`) | ✅ | ⚠️ pas d'`interPathGap` | ✅ | ✅ | ✅ | ⚠️ mono-trace (`pathsToFit` non câblé) | ✅ [^http] |
| Points de parcours FIT (`coursePoints`) | ✅ | ❌ | ❌ | ❌ | ✅ | ❌ | ❌ [^cpt] |
| Horloge de parcours FIT (`withCourseClock`) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ [^clock] |
| `--gpx-power-source` (input / computed / computed-or-input) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| `trackName` (mono-trace `writeGpx` / `writeGpxAt`) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| `trackName` + heure de départ absolue (multi-traces) | ✅ | ✅ | ✅ [^multi] | ✅ [^multi] | ✅ | ✅ | ✅ |
| Lecture multi-traces (`parseGpxTracks`) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ [^pick] | ✅ |
| `tracksAsPaths(kinds)` (traces / itinéraires) | ✅ | ❌ | ✅ | ✅ | ✅ | ❌ | ✅ |
| Réordonner les `<trkseg>` d'une trace (`orderedSegments`, `withOrderedSegments`, `orderSegments`, `planSegmentOrder`) | ✅ | ❌ | ❌ | ❌ | ✅ `GpxSegmentOrderJvm` | ❌ | ❌ |
| Waypoints GPX (`<wpt>`) | ✅ | ✅ | ✅ (`writeGpxTracks`) | ❌ refus documenté | ✅ | ✅ [^wpt] | ✅ |
| `repairOnFailure` du parseur GPX + `GpxXmlRepair` | ✅ | ❌ | ❌ | ❌ | ✅ | ❌ | ✅ |
| Détection de cols (`ClimbDetector` / `ClimbOptions`) | ✅ | ❌ aucune option | ✅ 7 sur 7 | ✅ 7 sur 7 | ✅ | ✅ 6 réglages sur 7 [^climbui] | ✅ 7 sur 7 |
| Export CSV (`CsvOptions`) | ✅ | ⚠️ aucune option | ✅ 4 de 5 [^fields] | ✅ 4 de 5 [^fields] | ✅ | ⚠️ défauts seulement | ✅ 5 de 5 [^fields] |
| Export JSON (`JsonOptions`) | ✅ | ⚠️ aucune option | ✅ 3 de 4 [^fields] | ✅ 3 de 4 [^fields] | ✅ | ⚠️ défauts seulement | ✅ 4 de 4 [^fields] |
| Configuration DEM (`ElevationProviderConfig`) | ✅ | ❌ | ✅ | ⚠️ sans `tileUrlTemplate` | ✅ | ❌ | ⚠️ [^http] |
| `getElevationsAlong` (échantillonnage DEM le long d'un tracé) | ✅ | ❌ | ✅ | ❌ | ✅ [^bridge] | ✅ | ✅ |
| `nanDefault` dans le catalogue de champs publié | ✅ | — | ❌ | ❌ | ✅ | ❌ | ❌ |
| R27 D+/D− à seuil (`elevationGainPreset`, `elevationGainThresholdM`, `elevationGainEnabled`) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| R28 fenêtre de lissage d'altitude (`elevationSmoothWindowM`) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| R30 zoom du MNT pour le pipeline (`--dem-zoom`, `demZoom`, `vcSetElevationConfig`) | ✅ | ✅ | ✅ | ✅ | ⚠️ [^demzoom] | ❌ [^demzoom] | ✅ |
| Source du MNT, IGN LiDAR HD (`ElevationSource` : `--dem-source`, `demSource`, `source`) | ✅ | ✅ | ✅ | ⚠️ [^demsource] | ✅ [^demsource] | ✅ [^demsource] | ✅ |
| R31 tabliers de pont (`bridgeDecksEnabled`, `--bridge-decks`) | ✅ | ✅ | ✅ | ❌ [^decks] | ✅ | ✅ | ✅ |
| R32 tunnels (`tunnelsEnabled`, `--tunnels`) | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ | ✅ |
| Rapport des corrections d'altitude (`elevationCorrections` : statut, comptes, avertissements, provenance du terrain `terrain`) | ✅ | ✅ stderr + ligne d'état | ✅ `pathElevationCorrections` | ✅ `vcPathElevationCorrectionsJson` | ✅ `getElevationCorrections()` | ✅ | ⚠️ [^corr] |

[^prec]: **Refermé en S8, avec un changement de comportement du CLI.** Les trois portes résolvaient
    le préréglage elles-mêmes et ne s'accordaient pas : l'explicite gagnait au CLI, le préréglage
    gagnait sur JS et WASI, donc `maxLeanAngleDeg = 42` avec `roadCondition = "wet"` donnait 42° d'un
    côté et 15,6° de l'autre — la même configuration, deux physiques de virage.

    **Règle retenue : le préréglage a le dernier mot**, partout. Décidée, pas héritée. C'est celle
    autour de laquelle l'UI de la démo est construite et qu'elle affiche en toutes lettres, elle
    garde les deux limites solidaires — ce qui est tout l'objet de R9 — et c'est la seule que
    **toutes** les portes savent exprimer : les champs de `CyclistDto` ne sont pas nullables, donc un
    appelant JS fournit toujours les six et la façade ne peut pas distinguer « absent » de « fourni ».

    La règle vit une seule fois, dans `RoadCondition.applyTo` (`commonMain`), avec le catalogue fil
    `wireName` / `fromWire` / `wireNames` / `DEFAULT` sur le modèle de `GpxPowerSource`.

    Le prix est payé par le CLI : `--cyclist-max-angle 42 --road-condition wet` ne donne plus 42°.
    Un drapeau qui perd en silence contre un préréglage étant contraire aux usages en ligne de
    commande, `enhance` **avertit** sur `stderr` quand les deux sont passés. Et `--road-condition`
    est devenu **nullable** : `null` veut dire « aucun préréglage demandé », ce qui n'est pas la même
    chose que demander `dry` — avec `DRY` comme valeur par défaut, le préréglage sec écrasait un
    `--cyclist-max-angle 40` sur une ligne de commande qui ne parlait pas de route. C'est ce qu'a
    fait la première version, et le cas 05 de `MixinParsingTest` l'a attrapée.
[^rl]: Les portes n'exposent que trois des vingt-trois champs de `RacingLineOptions` — `enabled`,
    `corridor` et `defaultRoadWidthM`. Les vingt autres, dont la `CurvatureOptions` **imbriquée**
    (distincte d'`EnhanceOptions.curvature`, que vise le `curvatureEnabled` des portes) et
    `simplifyToleranceCapM`, restent Kotlin : ils ont été réglés par la mesure, et l'arité est
    épinglée à 3 par `EngineModelJvmCoverageTest.kt:77` pour que l'élargir reste une décision et non
    un accident. Voir `EngineModelJvm.kt:97-104` et [`racing-line.md`](../guides/racing-line.md).
[^multi]: **Refermé en S1.** `toWriteGpxOptions()` parsait `trackName` et `startTimeEpochMs`,
    `requireOnly(WRITE_GPX_KEYS)` les acceptait, et `vcWriteGpxTracks` ne transmettait que
    `powerSource` et `writeExtensions` : l'hôte recevait un compte d'octets positif et un document
    aux traces sans nom et aux temps relatifs. Le corps vit désormais dans un
    `internal fun writeGpxTracksText` avec un `wasmWasiTest` dessous. Les formes diffèrent
    volontairement : JS prend un tableau `trackNames` positionnel, WASI une seule chaîne appliquée à
    **toutes** les traces — des noms par trace seraient un ajout au format fil, pas un correctif.
[^pick]: **Refermé en S2.** La démo appelait `parseGpx`, c'est-à-dire `firstTrackAsPath` : un
    fichier à deux traces perdait la seconde au chargement, sans un mot. Elle parse désormais avec
    `parseGpxTracks` et un sélecteur « 🛤️ Track n/N » apparaît dans la barre d'outils dès qu'il y a
    plus d'une trace. Changer de trace repart de la version parsée : l'amélioration avait été
    calculée pour une autre route.
[^wpt]: **Refermé en S2.** `parseGpx` ne porte pas les waypoints et `writeGpxAt` n'a pas de
    paramètre `waypoints`, donc un aller-retour chargement → simulation → téléchargement détruisait
    chaque `<wpt>` du fichier source. La démo les garde à côté du `Path` et exporte par
    `writeGpxTracks` — le seul écrivain qui les prend, et qui n'était utilisable ici que depuis S1,
    quand il a gagné `trackNames` et `startTimeEpochMs`. Vérifié dans le navigateur sur
    `demo/public/gpx/two-tracks.gpx`, le seul échantillon livré qui ait plus d'une trace ou le
    moindre waypoint — ce qui explique que personne ne l'ait vu.
[^fields]: `CsvOptions.fields` / `JsonOptions.fields` sélectionnent les colonnes. Ce sont des
    `List<PointField>` ; **seule la porte HTTP** sait les épeler sur le fil : une liste de noms
    (`"speed"`, `"elevation"`…), relue par `PointField.byProp`, chaque nom inconnu étant une 400 avec
    son propre pointeur (`/output/csv/fields/2`). JS et WASI n'ont toujours aucun moyen de relire un
    nom — `fieldDefinitions()` les publie, rien ne les relit : c'est l'écart, écrit dans le
    catalogue (`Opt("fields", doors = setOf(Door.HTTP))`) et rendu dans la table par option.
[^conv]: **Refermé en partie en S11.** La démo lit désormais `converged` et `newtonIterations` et
    affiche un avertissement sur la carte quand le solveur a atteint son plafond d'itérations — une
    résolution non convergée n'est plus tracée comme une ligne finie. Les neuf champs restants
    (`corners`, les courbures, `lateralOffsetM`, `relativeGradient`, `activeConstraints`) ne sont
    toujours lus par aucun composant.
[^climbui]: **Refermé en S11.** Le panneau Cols pilote `detectClimbsWithOptions` avec six contrôles,
    aux défauts du moteur, repliés par défaut. Le septième champ, `maxAnalysisPoints`, reste au
    défaut à dessein : un contrôle d'UI pour un garde-fou de performance inviterait l'utilisateur à
    faire geler son onglet.
[^demzoom]: Le zoom du MNT que le *pipeline* utilise. `EnhanceOptions` ne le porte pas — il
    configure le fournisseur, pas le pipeline — donc chaque porte le lit là où elle construit son
    `ElevationProvider` : `--dem-zoom`, la clé `demZoom` du DTO JS, `vcSetElevationConfig` côté WASI.
    Java a déjà `ElevationProviderJvm.elevationProviderConfig(zoomLevel)` mais rien ne relaie ce
    fournisseur jusqu'à `enhanceCourse` : ⚠️, pas ✅. La démo n'a pas de contrôle, et **une
    ré-exportation n'est pas une traversée** : le paquet expose `zoomLevel` depuis
    toujours pour l'explorateur d'altitude, mais rien dans l'UI d'analyse GPX ne le règle. R30 est
    mesuré et rejeté (zoom 12 = résolution native), donc la case reste ❌ sans être une dette.

[^demsource]: Le MNT lui-même, pas son zoom. Un catalogue `ElevationSource` dans `:elevation`
    (`mapterhorn`, `ign-lidar-hd`) que chaque porte nomme par son id ; la source IGN retombe sur
    Mapterhorn là où elle n'a pas de donnée. **WASI ⚠️** : l'hôte sert les tuiles et `fetch_tile` ne
    porte que `z/x/y`, donc la source se fixe une fois par `vcSetElevationConfig` (`source`,
    `tileFormat: "bil32"`, `urlTemplate` rendu par `vcTileGeometryJson`), la clé `demSource` par
    appel est *vérifiée* contre elle et non appliquée, et il n'y a **pas de repli** — un échantillon
    IGN `-9999` y lit 0 m. Java : `ElevationProviderJvm.newElevationProvider(ElevationSource)`,
    puis `EnhancerJvm.enhanceCourseDefaultAsync(path, provider)`. Démo : la source sous « Fix
    Elevation » dans l'onglet d'enrichissement, et un sélecteur dans l'explorateur d'altitude,
    attribution affichée (`elevationAttribution`). **Tabliers de pont** (`elevation-bridge-decks`,
    E3) : `ign-lidar-hd` au zoom 15 porte le MNS comme `surfaceModel`, et le pipeline y remplace
    chaque tablier détecté — sur toutes les portes sauf WASI, dont l'hôte ne sert qu'une couche
    (ligne propre R31 ci-dessus, avec son option depuis E7).
    **Tunnels** (E4) : sur toutes les portes, WASI comprise, et toute source — l'étape ne lit que
    le MNT ; option et rapport depuis E7 (ligne R32).

[^decks]: La clé `bridgeDecksEnabled` est **acceptée** par le lecteur WASI et transmise au cœur
    (d'où ✅ WASI dans la table par option ci-dessous) : les deux portes filaires acceptent les mêmes
    clés, et un hôte qui partage un objet d'options entre JS et WASI ne doit pas échouer sur WASI.
    Mais la capacité est ❌ : `fetch_tile` ne nomme pas de couche, le fournisseur WASI n'a donc
    jamais de `surfaceModel`, et le rapport dit `unavailable` dès que l'étape est permise
    (`not-run` si `false` ou sans `fixElevation`) — décision du 2026-10-13, pas de changement
    d'ABI. Rien ne peut y être mal appliqué, à la différence de `demSource` : `true` est une
    permission, `false` est trivialement honoré. Voir `wasm-wasi-abi.md`.

[^corr]: Le rapport est stampé une fois sur le `Path` final (`Path.elevationCorrections`), et
    chaque porte le lit par un seul accesseur ; les textes d'avertissement n'existent que dans
    `ElevationCorrectionReport`, les portes ne font que les préfixer (fichier et trace pour le CLI,
    `track <n> (<nom>)` pour HTTP). **HTTP ⚠️** : seul le format `summary` porte le rapport
    (`TrackResult.elevationCorrections`) et ses avertissements (`EnhanceResponse.warnings`) ; les
    formats fichier (GPX, FIT, CSV, JSON en colonnes) n'ont pas de canal d'avertissement, comme
    pour tous les autres avertissements de cette porte. Sur **toutes** les portes, les tronçons
    corrigés eux-mêmes ne sont pas exposés — seulement les comptes, et le km des tabliers laissés
    au fond de la vallée : leurs distances sont sur l'axe densifié de l'étape 3, que la ligne de
    course, le 1 Hz et la simplification décalent de quelques mètres — assez peu pour un km à
    0,1 près, trop pour une superposition point par point, qui demanderait un `PointField` de
    provenance (changement de format filaire ; différé, voir `elevation-bridge-decks.md`, Notes).

[^http]: Ce que la porte HTTP ne fait **pas** passer, par décision : aucune
    `tileUrlTemplate`, `tileSize` ni `cacheSize` client (MNT comme carte) — ce serait une SSRF, le
    serveur choisit ses sources parmi `ElevationSource` et sa source de tuiles par configuration ;
    pas de cache disque du MNT (`diskCachedElevationProvider` est `internal` à `:cli`). Le `sport`
    du FIT reste `CYCLING` (aucune porte ne l'expose). Les fenêtres de réglage de la courbure, les
    vingt champs de réglage de la ligne de course et `elevationGain.smoothWindowM` restent Kotlin,
    comme sur toutes les portes (entrées `CoreOnly` du catalogue). Et l'accès interactif point par
    point d'un `Path` (`EnginePath` côté JS) n'a pas d'équivalent : l'API est sans état, on en sort
    par `?points=true` ou par l'export JSON en colonnes.

[^cpt]: **Écart assumé : un seul consommateur, Pédalons, sur la JVM** (`PathToFitJvm.toFitBytes(paths,
    name, startEpochMs, points)`). Exposer les points sur les autres portes coûterait sept surfaces :
    un catalogue filaire des 53 types (`wireName`/`fromWire`, comme `RoadCondition`), une
    `external interface` JS, un lecteur WASI (`requireOnly` et un test comportemental
    `wasmWasiTest`, règle w03), un contrôle dans la démo, un DTO et un lecteur HTTP puis
    `:api:generateOpenApi`, et les options du CLI. Les exports FIT de ces portes sont positionnels,
    sans objet d'options. Suite naturelle : convertir les `<wpt>` GPX (`<type>`/`<sym>`) en
    points de parcours dans `export --fit` et `pathsToFit`.

[^clock]: Automatique à l'export FIT sur toutes les portes (`withCourseClockIfMissing`) : un tracé dont
    tous les points sont au même instant est parcouru à 25 km/h, sinon un Garmin Edge trace une droite
    du départ à l'arrivée. Le CLI le signale sur stderr ; HTTP, JS et WASI le documentent, faute de
    canal d'avertissement. Un temps qui recule reste refusé sur ces portes, parce que c'est un
    enregistrement : seule la bibliothèque le remplace, à la demande (`withCourseClock`, et
    `CourseClockJvm` depuis Java). La vitesse n'est réglable que là.

[^bridge]: **Refermé en S5.** `ElevationProvider` a trois membres `suspend` et seuls deux avaient
    des ponts `Blocking`/`Async` ; celui qui manquait était justement le seul à cinq paramètres par
    défaut, donc littéralement inappelable depuis Java sans écrire une `Continuation` à la main, et
    ses deux types d'options n'avaient pas de fabrique non plus. `getElevationsAlongBlocking` /
    `…Async`, `smoothingOptions` et `filterOptions` existent désormais, épinglés depuis Java.
    (La ligne reste ❌ côté CLI et WASI : ces portes n'exposent pas la fonction.)

R23 (courbure par régression de cap) n'a pas de ligne : c'est un changement d'estimateur, sans
option d'entrée, donc rien à relayer.

R29 (recalage latéral du MNT) n'a pas de ligne : mesuré, rejeté, rien livré. Voir le ledger.

Les deux champs de sortie (R12, R15) traversent sans travail de façade : `fieldDefinitions()` les
publie et la démo reconstruit sa liste à l'exécution. **Les champs de sortie ne dérivent pas ; les
options d'entrée, si.** Nuance apportée par l'audit : ce qui ne dérive pas, c'est la *liste* des
champs, pas leurs *attributs*. `PointField` a sept propriétés de constructeur, six franchissent les
deux portes fil, et `nanDefault` — la seule qui distingue « NaN par conception » d'un NaN accidentel
— ne les franchit pas. La démo code donc cette connaissance en dur pour `sourceLatitude` /
`sourceLongitude` dans `useMap.ts`.

L'**export FIT** a longtemps été la seule ligne incomplète, et le premier cas d'une *fonction de
sortie* plutôt que d'une option d'entrée : `pathToFit` / `pathsToFit` existaient dans le cœur
(`:fit`), dans le CLI (`--fit`, qui exige `--start-time`), sur JS (`EngineJsApi`) et sur WASI
(`vcPathToFit`, `vcPathsToFit`), mais la démo n'offrait aucun téléchargement. Livré en `g10`,
jamais relayé jusqu'à la cinquième surface — exactement la dérive que ce tableau existe pour
attraper, et restée invisible parce que FIT n'y figurait pas.

**Refermé** : la démo télécharge désormais GPX et FIT depuis la vue `#/`. En le câblant, deux
choses sont apparues, et elles valent plus que la ligne elle-même :

1. **Un export n'est pas une traversée de surface.** `writeGpx` attendait, exporté depuis `g29`
   et appelé par personne — d'où la définition explicite de la colonne Démo plus haut, et la ligne
   « Export GPX » qui manquait au tableau. La règle a durci depuis que `index.d.ts` est engendré :
   exporter ne coûte plus rien, donc n'atteste plus de rien.
2. **`--gpx-power-source` n'avait jamais franchi la porte JS.** Le CLI choisit quelle puissance
   part dans le `<power>` du GPX écrit ; `writeGpx` / `writeGpxAt` étaient figés sur le défaut
   `INPUT`. Conséquence concrète : le GPX exporté par la démo ne contenait **pas** la puissance
   simulée — un fichier issu d'un simulateur de physique sans sa physique. Le FIT, lui, lit
   `pComputedPower` et la portait déjà. Trouvé en câblant la ligne précédente, **refermé dans la
   foulée** : `powerSource` (et `trackName`, que WASI acceptait déjà et pas JS) sont désormais des
   paramètres de `writeGpx` / `writeGpxAt` / `writeGpxTracks` et des clés de `WriteGpxOptions`, la
   démo exporte en `computed-or-input`, et les trois orthographes vivent une seule fois dans
   `GpxPowerSource.fromWire` — le CLI y passe aussi, à la place de son `when` privé.

   Le défaut, lui, **ne bouge pas** : `INPUT` sur toutes les portes. Écrire du simulé dans un
   format que l'écosystème lit comme un enregistrement reste une décision d'appelant. Une
   orthographe inconnue lève, elle ne retombe pas sur le défaut : la même règle que
   `requireOnlyKeys`, pour la même raison.

   Une seule exception assumée : `export --gpx` n'a pas l'option, ses chemins ne sont jamais
   simulés, donc `computed` y serait toujours vide.

## Porte HTTP

La septième porte est le module `:api` (Ktor, JVM seul, sans état) : 17 opérations sous
`/api/v1`, documentées par [`api/README.md`](../../api/README.md) et par le contrat OpenAPI
engendré `api/contract/openapi.yaml`. Ses DTO portent **les mêmes noms de clés** que les DTO JS et
les lecteurs WASI, et ses défauts sont ceux de JS/WASI, lus dans un seul objet, `HttpDefaults`.
Quatre contrôles la tiennent alignée, tous dans `api/src/test` :

- **`HttpDoorParityTest`** — pour chaque groupe d'`OptionCatalog`, les `elementNames` du descripteur
  du DTO nommé par `httpDto` == `wireNames(Door.HTTP)` ; registre `@SerialName → KSerializer` avec
  contrôle de taille contre `OptionCatalog.groups`, et HTTP ⊇ JS ∪ WASI. Par réflexion : `:api` lit
  le catalogue en `testImplementation(project(":codegen"))`, `:codegen` ne voyant pas `:api`.
- **`HttpForwardingTest`** — *une clé acceptée est une clé utilisée* : chaque option HTTP, envoyée
  seule avec une sentinelle, décodée strictement et passée au lecteur de la porte, doit déplacer le
  `path` catalogué sur l'objet du cœur ; les clés sans champ (`demZoom`, `demSource`,
  `roadCondition`) ont chacune une assertion comportementale.
- **`HttpDefaultsTest`** — `{}` donne `HttpDefaults` pour chaque groupe ; `HttpDefaults` ne diffère
  du cœur que sur les trois champs nommés (`fixElevation`, `computeOnePointPerSecond`,
  `simplifyEnabled`) ; `GET /defaults` relu puis remappé == ce qui est appliqué.
- **`OpenApiContractTest`** — le contrat committé est le rendu du routage, chaque opération a son
  `operationId`, et le contrat servi est le committé.

Le tableau d'État ci-dessus a sa colonne HTTP écrite à la main, comme les autres ; la table par
option ci-dessous a la sienne engendrée depuis le catalogue.

## Options par porte

<!-- BEGIN GENERATED: options-par-porte -->
<!-- Engendré par `./gradlew :codegen:generateSurfaceLedger` depuis OptionCatalog. -->
<!-- Ne pas éditer à la main : `SurfaceLedgerTest` compare cette section à ce que le catalogue rend. -->

Une ligne par **option d'entrée** cataloguée, une colonne par porte fil. C'est la moitié
dérivable du tableau ci-dessus : chaque cellule vient d'`OptionCatalog` et est vérifiée contre
les sources par `DoorParityTest` et `CliSurfaceTest`, et côté HTTP par `HttpDoorParityTest` et
`HttpForwardingTest` (dans `:api`, qui lit ce catalogue par réflexion). Les colonnes JVM/Java et
Démo n'y sont pas — elles ne se dérivent pas, et restent écrites à la main dans l'État.

### `ClimbOptions`

> CLI : The CLI has no climb command at all — `grep -ri climb cli/src/main` is empty.

| Option (nom fil) | Champ du cœur | CLI | JS | WASI | HTTP |
|---|---|---|---|---|---|
| `booster` | `booster` | ❌ | ✅ | ✅ | ✅ |
| `maxAnalysisPoints` | `maxAnalysisPoints` | ❌ | ✅ | ✅ | ✅ |
| `maxDiffRealGrade` | `maxDiffRealGradeRatio` | ❌ | ✅ | ✅ | ✅ |
| `maxMinClimbElevationM` | `maxMinClimbElevationM` | ❌ | ✅ | ✅ | ✅ |
| `minClimbElevationRatio` | `minClimbElevationRatio` | ❌ | ✅ | ✅ | ✅ |
| `minGradePercent` | `minGradePercent` | ❌ | ✅ | ✅ | ✅ |
| `minMinClimbElevationM` | `minMinClimbElevationM` | ❌ | ✅ | ✅ | ✅ |

### `CsvOptions`

> CLI : `enhance --csv` and `export --csv` pass no CsvOptions at all.

| Option (nom fil) | Champ du cœur | CLI | JS | WASI | HTTP |
|---|---|---|---|---|---|
| `decimals` | `decimals` | ❌ | ✅ | ✅ | ✅ |
| `fields` | `fields` | ❌ | ❌ | ❌ | ✅ |
| `lineSeparator` | `lineSeparator` | ❌ | ✅ | ✅ | ✅ |
| `separator` | `separator` | ❌ | ✅ | ✅ | ✅ |
| `unitsInHeader` | `unitsInHeader` | ❌ | ✅ | ✅ | ✅ |

Sans porte CLI, avec la raison :

- `fields` — Column selection is a List<PointField>. The HTTP door spells it as a list of PointField names resolved through PointField.byProp (an unknown name is a 400 with its own pointer); the JS and WASI readers still have no way to parse a name back — a gap, recorded. The CLI passes no writer options at all.
- `lineSeparator` — Neither --csv command passes CsvOptions; a gap, recorded.

### `EnhanceOptions`

> CLI : Checked from S9 on; the CLI spells these as --simplify, --no-fix-elevation, etc.

| Option (nom fil) | Champ du cœur | CLI | JS | WASI | HTTP |
|---|---|---|---|---|---|
| `bridgeDecksEnabled` | `elevationCorrections.bridgeDecks` | ✅ `--bridge-decks` | ✅ | ✅ | ✅ |
| `computeMaxSpeeds` | `computeMaxSpeeds` | ❌ | ✅ | ✅ | ✅ |
| `computeOnePointPerSecond` | `computeOnePointPerSecond` | ✅ `--one-point-per-second` | ✅ | ✅ | ✅ |
| `curvatureEnabled` | `curvature.enabled` | ✅ `--curvature` | ✅ | ✅ | ✅ |
| `elevationGainEnabled` | `elevationGain.enabled` | ❌ | ✅ | ✅ | ✅ |
| `elevationGainPreset` | `elevationGain.preset` | ✅ `--elevation-gain-preset` | ✅ | ✅ | ✅ |
| `elevationGainThresholdM` | `elevationGain.thresholdM` | ✅ `--elevation-gain-threshold` | ✅ | ✅ | ✅ |
| `elevationSmoothWindowM` | `elevationSmoothWindowM` | ✅ `--elevation-smooth-window` | ✅ | ✅ | ✅ |
| `fixElevation` | `fixElevation` | ✅ `--fix-elevation` | ✅ | ✅ | ✅ |
| `racingLineCorridor` | `racingLine.corridor` | ✅ `--corridor` | ✅ | ✅ | ✅ |
| `racingLineEnabled` | `racingLine.enabled` | ✅ `--racing-line` | ✅ | ✅ | ✅ |
| `racingLineRoadWidthM` | `racingLine.defaultRoadWidthM` | ✅ `--road-width` | ✅ | ✅ | ✅ |
| `simplifyEnabled` | `simplifyPath.enabled` | ✅ `--simplify` | ✅ | ✅ | ✅ |
| `simplifyToleranceM` | `simplifyPath.toleranceM` | ✅ `--simplify-tolerance` | ✅ | ✅ | ✅ |
| `simplifyZExaggeration` | `simplifyPath.zExaggeration` | ❌ | ✅ | ✅ | ✅ |
| `tunnelScope` | `elevationCorrections.tunnelScope` | ✅ `--tunnel-scope` | ✅ | ✅ | ✅ |
| `tunnelsEnabled` | `elevationCorrections.tunnels` | ✅ `--tunnels` | ✅ | ✅ | ✅ |
| `virtualizeTrack` | `virtualizeTrack` | ✅ `--virtualize` | ✅ | ✅ | ✅ |
| `wPrimeBalanceCriticalPower` | `wPrimeBalance.criticalPowerW` | ❌ | ✅ | ✅ | ✅ |
| `wPrimeBalanceEnabled` | `wPrimeBalance.enabled` | ❌ | ✅ | ✅ | ✅ |
| `wPrimeBalanceWPrime` | `wPrimeBalance.wPrimeJ` | ❌ | ✅ | ✅ | ✅ |
| `demSource` | *(préréglage, aucun champ)* | ✅ | ✅ | ✅ | ✅ |
| `demZoom` | *(préréglage, aucun champ)* | ✅ | ✅ | ✅ | ✅ |

Sans porte CLI, avec la raison :

- `computeMaxSpeeds` — EnhanceCommand.pipelineOptions() hardcodes it to true; turning the speed ceiling off from a CLI has no use case anybody has asked for.
- `elevationGainEnabled` — The CLI turns the stage off by asking for the `raw` preset, which reports the same unfiltered sum the stage would otherwise be skipped for. A second spelling of one outcome is worth less than the flag it costs.
- `simplifyZExaggeration` — The CLI exposes --simplify-tolerance and not the z exaggeration. A gap, not a decision — recorded so it is visible.
- `wPrimeBalanceCriticalPower` — As wPrimeBalanceEnabled. Note --cyclist-cp configures the POWER MODEL, not this output field.
- `wPrimeBalanceEnabled` — The CLI has no W-prime-balance flags at all; the field is written with the engine defaults. A gap, recorded.
- `wPrimeBalanceWPrime` — As wPrimeBalanceEnabled. Note --cyclist-wprime configures the power model, not this output field.

**Cœur seulement** (25 champs) : `curvature.curvatureSmoothWindowM`, `curvature.curvatureWindowsM`, `curvature.geometrySmoothWindowM`, `curvature.headingNoiseRad`, `elevationGain.smoothWindowM`, `racingLine.boundEpsilonM`, `racingLine.centeringLengthM`, `racingLine.cornerEnterRadiusM`, `racingLine.cornerExitRadiusM`, `racingLine.curvature`, `racingLine.edgeMarginM`, `racingLine.gentleRadiusM`, `racingLine.gradientTolerance`, `racingLine.hairpinTurnDeg`, `racingLine.maxNewtonIterations`, `racingLine.minCornerLengthM`, `racingLine.minCornerTurnDeg`, `racingLine.objectiveRadiusM`, `racingLine.regularityFactor`, `racingLine.selfProximityGapM`, `racingLine.simplifyToleranceCapM`, `racingLine.steeringLengthM`, `racingLine.straightRadiusM`, `racingLine.straightRunM`, `racingLine.widthSmoothWindowM`. The curvature estimator's tuning. Only `enabled` crosses; the four windows were measured (ledger R23) and no door names them.

### `Cyclist`

> CLI : Checked from S9 on; --cyclist-weight, --cyclist-cd and friends.

| Option (nom fil) | Champ du cœur | CLI | JS | WASI | HTTP |
|---|---|---|---|---|---|
| `cd` | `cd` | ✅ `--cyclist-cd` | ✅ | ✅ | ✅ |
| `frontalAreaM2` | `frontalAreaM2` | ✅ `--cyclist-a` | ✅ | ✅ | ✅ |
| `massKg` | `massKg` | ✅ `--cyclist-weight` | ✅ | ✅ | ✅ |
| `maxBrakeG` | `maxBrakeG` | ✅ `--cyclist-max-brake` | ✅ | ✅ | ✅ |
| `maxLeanAngleDeg` | `maxLeanAngleDeg` | ✅ `--cyclist-max-angle` | ✅ | ✅ | ✅ |
| `maxSpeedKmH` | `maxSpeedKmH` | ✅ `--cyclist-max-speed` | ✅ | ✅ | ✅ |
| `roadCondition` | *(préréglage, aucun champ)* | ✅ | ✅ | ✅ | ✅ |

### `Bike`

> CLI : Checked from S9 on; --bike-crr and friends.

| Option (nom fil) | Champ du cœur | CLI | JS | WASI | HTTP |
|---|---|---|---|---|---|
| `crr` | `crr` | ✅ `--bike-crr` | ✅ | ✅ | ✅ |
| `efficiency` | `efficiency` | ✅ `--bike-efficiency` | ✅ | ✅ | ✅ |
| `inertiaFront` | `inertiaFront` | ✅ `--bike-inertia-front` | ✅ | ✅ | ✅ |
| `inertiaRear` | `inertiaRear` | ✅ `--bike-inertia-rear` | ✅ | ✅ | ✅ |
| `maxPedalingLeanAngleDeg` | `maxPedalingLeanAngleDeg` | ✅ `--bike-max-pedal-angle` | ✅ | ✅ | ✅ |
| `wheelRadiusM` | `wheelRadiusM` | ✅ `--bike-wheel-radius` | ✅ | ✅ | ✅ |

### `CyclistPowerSpec`

> CLI : Checked from S9 on; --cyclist-model, --cyclist-power and friends.

| Option (nom fil) | Champ du cœur | CLI | JS | WASI | HTTP |
|---|---|---|---|---|---|
| `criticalPower` | `criticalPowerW` | ✅ `--cyclist-cp` | ✅ | ✅ | ✅ |
| `maxSlewWPerS` | `maxSlewWPerS` | ✅ `--cyclist-slew` | ✅ | ✅ | ✅ |
| `pacing` | `pacing` | ✅ `--cyclist-pacing` | ✅ | ✅ | ✅ |
| `power` | `powerW` | ✅ `--cyclist-power` | ✅ | ✅ | ✅ |
| `type` | `model` | ✅ `--cyclist-model` | ✅ | ✅ | ✅ |
| `useHarmonics` | `useHarmonics` | ✅ `--cyclist-harmonics` | ✅ | ✅ | ✅ |
| `wPrime` | `wPrimeJ` | ✅ `--cyclist-wprime` | ✅ | ✅ | ✅ |

### `JsonOptions`

> CLI : `--json` passes no JsonOptions at all.

| Option (nom fil) | Champ du cœur | CLI | JS | WASI | HTTP |
|---|---|---|---|---|---|
| `decimals` | `decimals` | ❌ | ✅ | ✅ | ✅ |
| `fields` | `fields` | ❌ | ❌ | ❌ | ✅ |
| `includeMeta` | `includeMeta` | ❌ | ✅ | ✅ | ✅ |
| `pretty` | `pretty` | ❌ | ✅ | ✅ | ✅ |

Sans porte CLI, avec la raison :

- `fields` — Column selection is a List<PointField>. The HTTP door spells it as a list of PointField names resolved through PointField.byProp (an unknown name is a 400 with its own pointer); the JS and WASI readers still have no way to parse a name back — a gap, recorded. The CLI passes no writer options at all.

<!-- END GENERATED: options-par-porte -->

## Ce qui empêche la prochaine dérive

- **Le catalogue partagé** — `PowerModel` + `CyclistPowerSpec` dans `commonMain`. Le `when` qui
  fait modèle → provider, l'ordre de composition `base → pacing → slew` et les défauts existent
  **une fois**. Ajouter un modèle casse la compilation de `commonMain` tant qu'il n'est pas
  traité, donc sur les trois cibles à la fois, avant tout test.
- **Le contrôle strict des clés** — JS et WASI refusent une clé qu'ils ne lisent pas. C'est ce qui
  transforme un `tiringDuration` oublié en erreur plutôt qu'en réglage silencieusement ignoré.
- **La couverture de la porte Java** (S5) — `EngineModelJvmCoverageTest` ne couvrait que
  `EngineModelJvm` et ne comparait que des **arités**. Il couvre maintenant chaque fabrique de
  chaque `*Jvm.kt` — `ClimbDetectorJvm`, `TabularWritersJvm`, `ElevationProviderJvm` n'avaient
  aucune garde — et ajoute la comparaison de **valeurs** `fabrique() == ClasseDeDonnées()`, que
  l'arité ne peut pas voir : une fabrique qui réécrit `10.0` là où la classe dit désormais `12.0`
  a la bonne arité et la mauvaise réponse.

  Une subtilité de conception est apparue en écrivant les tests Java : `@JvmOverloads` tronque
  **par la droite**, donc l'**ordre** des paramètres décide de ce qu'un appelant Java peut omettre.
  `coursePhysics` réordonne délibérément — mettre `cyclistPowerProvider` en dernier, comme la
  classe de données, aurait rendu le seul fournisseur que l'on surcharge accessible seulement en
  nommant les trois auxquels personne ne touche. Le test vérifie l'arité, pas l'ordre, exactement
  pour qu'une façade puisse faire ce choix.

- **Le catalogue d'options** (S4) — `codegen/…/surface/OptionCatalog.kt`. Une déclaration unique
  qui tient des `KClass` et des **chemins d'accès** dans les vraies classes, jamais des chaînes :
  `defaultOf` résout chaque chemin par réflexion sur une instance par défaut, donc une propriété
  renommée fait lever le catalogue en la nommant. Surtout, **la complétude est dérivée** —
  `primaryConstructor.parameters` énumère le vrai jeu de champs et chacun doit apparaître comme
  `Opt` ou comme `CoreOnly(reason)`. Un champ ajouté à `CsvOptions` sans entrée casse le build ;
  il ne peut pas être discrètement laissé hors des portes. C'est exactement ce que
  `GeneratePath.FIELDS` ne fait pas, et la raison pour laquelle le catalogue ne recopie pas de noms.

  `DoorParityTest` et `DoorDefaultsTest` le comparent aux portes. Le premier a trouvé, du premier
  coup, les cinq écarts que l'audit avait prédits : `maxAnalysisPoints` absent de JS **et** de WASI,
  `decimals` absent de `pathToCsv`, `decimals` et `includeMeta` absents de `pathToJson`,
  `lineSeparator` absent de `CSV_KEYS`. Tous refermés dans la foulée. Le second vérifie qu'un
  lecteur WASI lie bien `val d = <Options>()` et retombe sur `d.<champ>` au lieu de réécrire le
  nombre — la classe de dérive « 250 W contre 280 W ».

  **Étendu en S9** à `EnhanceOptions`, `Cyclist`, `Bike` et `CyclistPowerSpec`, et la complétude
  est devenue **récursive** : à chaque niveau de l'arbre des chemins, les paramètres du constructeur
  doivent égaler ce que le catalogue déclare en dessous. C'est ce qui transforme « les portes
  exposent 3 des 23 champs de `RacingLineOptions` » d'une phrase de ledger en vingt entrées
  `CoreOnly` que le build exige — dont `racingLine.curvature`, la `CurvatureOptions` **imbriquée**
  que le `curvatureEnabled` des portes ne vise pas.

  La porte CLI est **vérifiée depuis S9** (`CliSurfaceTest`). Les noms de drapeaux sont déclarés et
  non dérivés — `simplifyEnabled` est `--simplify`, `type` est `--cyclist-model` : toute règle qui
  produirait ceux-là serait une table de correspondance déguisée. Le test vérifie que le drapeau
  déclaré **existe** (c'est la moitié qui dérive, un renommage n'atterrissant que dans le mixin) et
  qu'une option sans porte CLI porte une **raison écrite**. Quatre options d'`EnhanceOptions` sont
  dans ce cas et aucune n'était consignée nulle part : `computeMaxSpeeds` est câblé en dur à `true`,
  `simplifyZExaggeration` et les trois `wPrimeBalance*` n'ont aucun drapeau. Deux décisions, deux
  manques ; les raisons disent lesquels.

  Une troisième catégorie a dû apparaître : `WireOnly`. `roadCondition` **n'est pas un champ** de
  `Cyclist`, c'est un préréglage qui se résout en deux champs. En faire un `Opt` aurait demandé
  d'inventer un chemin inexistant ; l'omettre faisait passer le lecteur WASI pour acceptant une clé
  que rien ne lit — exactement l'alarme que ce catalogue doit lever pour une vraie clé morte.

- **Les tests de parité de portes** (S3) — `DoorKeyParityTest` compare, pour les cinq DTO partagés,
  les propriétés de l'`external interface` Kotlin, `ENHANCE_OPTIONS_KEYS`, `ENHANCE_KEYS` et le
  miroir TypeScript de la démo. C'est la seule mécanique du dépôt qui voie deux source sets à la
  fois — un `external interface` n'a pas de corps engendré, les deux `Set<String>` sont `private`
  dans leur propre source set, et rien sur la JVM ne réfléchit sur du JS ni du wasm. L'idiome vient
  de `WasiParityTableTest` : un test JVM qui lit le dépôt **comme du texte**.

  Deux obligations vont avec, et elles ne sont pas décoratives. **Un auto-contrôle de taille par
  extracteur**, sinon une regex cassée transforme le test en `assertEquals(vide, vide)` qui passe
  pour toujours. Et **chaque fichier lu doit être un `inputs.files` de la tâche de test** : la
  première version de la liste (S0) oubliait `WasiOptions.kt` et le miroir TypeScript de la démo, et
  `DoorKeyParityTest` n'a donc pas vu une clé supprimée du lecteur WASI — la garde était bonne, la
  tâche n'a simplement jamais été relancée. Vérifié en cassant les quatre portes une par une.

  **Le piège a resservi une quatrième fois**, en engendrant la façade TypeScript : `TsFacadeTest`
  s'annonçait vert alors qu'`index.d.ts` avait été cassé à la main, parce que les `inputs` de
  `:codegen` ne nommaient ni les répertoires de façade ni les répertoires engendrés. Un générateur
  n'échappe pas à la règle — son test de régénération-et-comparaison lit du texte comme les autres.
  Corrigé en déclarant les **répertoires** (`inputs.dir`), puis revérifié en cassant chacune des
  quatre gardes une par une.

Aucun des deux ne couvre une capacité qui **n'est pas** un modèle de puissance : R9 vit sur
`Cyclist`, R15 sur `EnhanceOptions`. Et surtout, aucun des deux ne couvre une **fonction de
sortie** : `pathToFit` et `writeGpxAt` ne prennent pas d'objet d'options, donc `requireOnlyKeys`
ne se déclenche jamais dessus. Les deux dérives ci-dessus (FIT jamais câblé, `--gpx-power-source`
jamais exporté) sont passées exactement par ce trou.

- **Le catalogue `RoadCondition`** (S8) — `wireName`, `fromWire`, `wireNames`, `DEFAULT`, **et la
  règle de préséance** dans `applyTo`. C'était le dernier enum inter-portes sans catalogue, et le
  seul endroit où deux portes donnaient des réponses différentes à la même question. Épinglé par
  `RoadConditionWireTest` en `commonTest`, donc sur les quatre cibles : la règle ne peut pas tenir
  sur l'une et pas sur l'autre.
- **Le catalogue `GpxPowerSource`** — depuis, les trois orthographes et le défaut vivent dans
  `commonMain` (`wireName`, `fromWire`, `DEFAULT`), et les trois portes parsent à travers. Ajouter
  une constante casse le `when` de `wireName` dans `commonMain`, donc sur les trois cibles d'un
  coup. C'est la garde « catalogue partagé » appliquée à une fonction de sortie.

### Les trois trous que l'audit a nommés

- **Une clé acceptée n'est pas une clé utilisée.** `requireOnly` / `requireOnlyKeys` prouvent qu'un
  *lecteur* accepte la clé, jamais qu'un *export* la transmet. `vcWriteGpxTracks` avait la bonne
  liste de clés, le bon parseur, et un corps d'export qui en jetait deux. **Aucune** vérification
  statique ne voit ça : il faut un test de comportement sous l'export. Refermé en S1 pour cet
  export ; la règle vaut pour tous les autres, et vit dans `CLAUDE.md`.
- **L'allowlist JS n'est couplée à rien.** `ENHANCE_OPTIONS_KEYS` est un `Set<String>` écrit à la
  main, sans lien compilateur avec `EnhanceOptionsDto`. Ajouter une propriété à l'`external
  interface` sans toucher au set compile proprement et produit une façade qui refuse sa propre
  option documentée — le commentaire du fichier lui-même enregistre que c'est déjà arrivé, à la
  fusion des fiches `43`/`44`. **Couvert depuis S3** par `DoorKeyParityTest` : le lien reste absent
  du compilateur, mais le build échoue désormais.
- **Les défauts réécrits en littéraux — refermé (S5, S6).** `EngineJsApi` réécrivait `10.0` /
  `3.0` / `true` au lieu de lire `SimplifyPathOptions()` / `CurvatureOptions()`, et pire, il avait
  **deux sites de défauts** — `toEnhanceOptions` et `defaultJsOptions()` — qui les épelaient
  séparément, donc un défaut changé dans l'un n'atteignait pas `enhance(path, null)`. Il n'y en a
  plus qu'un, et `EngineJsApiDefaultsTest` l'épingle de l'extérieur : passez un DTO partiel, les
  champs non nommés doivent valoir ceux du moteur. WASI avait cet épinglage depuis `w09`, JS non —
  c'est exactement par là que la dérive est passée. `ClimbDetectorJvm` et `EngineModelJvm` sont
  partis avec S5, et les défauts d'échantillonnage DEM vivent maintenant dans
  `ElevationDefaults` (`commonMain`) au lieu d'être écrits dans la signature **et** dans la façade.

Le plan pour refermer tout ça est [`docs/tasks/surface-alignment.md`](../tasks/surface-alignment.md).

## À faire en ajoutant une capacité

1. **Cœur** — `commonMain`, avec ses tests.
2. **CLI** — une option dans le mixin, dont le défaut vient d'`EngineConstants` pour la physique et
   de l'objet d'options de l'étape pour le pipeline (`SimplifyPathOptions()`,
   `CurvatureOptions.DEFAULT`, `RacingLineOptions.DEFAULT`, `ClimbOptions.DEFAULT`) — jamais un
   littéral : c'est ainsi que JS et WASI ont défendu 250 W pendant que le CLI défendait 280 W.
3. **JS** — le champ sur le DTO **et** dans l'allowlist de `requireOnlyKeys` **et** dans
   `defaultJsOptions()` : un défaut posé au seul `toEnhanceOptions` ne s'applique pas à
   `enhance(path, null)`.
4. **WASI** — le champ, sa clé dans `requireOnly`, **le corps de l'export qui la transmet vraiment**,
   plus [`wasm-wasi-abi.md`](../guides/wasm-wasi-abi.md).
5. **JVM/Java** — une fabrique dans le `*Jvm.kt` du module, et un test Java dans `src/jvmTest/java/`
   qui épingle la forme courte. Rien d'autre ne prouve qu'un appelant Java y arrive.
6. **Démo** — **un contrôle dans l'UI**. Le type TypeScript suit tout seul (`index.d.ts` est
   engendré), et c'est précisément pourquoi la disponibilité ne compte pas : seul l'appel compte.
7. **Ledger** — la ligne `Surfaces` de l'entrée, si c'en est une, et la ligne de ce tableau.

Un modèle de puissance saute les étapes 2 à 4 : le catalogue les fait.
