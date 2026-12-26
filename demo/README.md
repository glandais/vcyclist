# vcyclist — Vue/Vite Demo

Interactive Vue 3 + Vite frontend that consumes the Kotlin/JS build of
`:engine` to demonstrate the physics-aware GPX virtualization pipeline.

Deployed at **<https://glandais.github.io/vcyclist>** by
[`.github/workflows/gh-pages.yml`](../.github/workflows/gh-pages.yml).

## Two views

Hash-routed (GitHub Pages serves a static `index.html`, so a path-based deep link would 404):

| Route | View | What it does |
|---|---|---|
| `#/` | `src/views/GpxAnalysisView.vue` | Upload a GPX, run the physics pipeline, inspect all 44 fields on a synchronized chart + map, with climb detection and the racing line, and export the result. |
| `#/elevation` | `src/views/ElevationExplorerView.vue` | Query DEM tiles at a point or along a path, with smoothing, Douglas-Peucker simplification and hillshade/slope relief. Folded in from the standalone `:elevation` demo. |

Both are lazy-imported and wrapped in `<KeepAlive>`: the GPX view parses and enhances
`stelvio.gpx` on mount and the elevation view holds a clicked path, so a plain `RouterView` would
throw both away on every tab switch. The price is that each view must re-measure its Leaflet map
(`invalidateSize`) and Chart.js canvas in `onActivated` — a map laid out while hidden renders grey
tiles otherwise.

## Quick start

```bash
# from vcyclist/ root
./gradlew :engine:jsBrowserProductionLibraryDistribution  # build the bundle
cd demo
npm install
npm run dev                                                 # http://localhost:3000
```

The `predev`/`prebuild` npm scripts automatically run the Gradle distribution
task, so subsequent runs only need `npm run dev`.

## Build a static site via Gradle

```bash
# from vcyclist/ root
./gradlew :demo:assemble
# → demo/dist/ ready to serve with any static host
python -m http.server -d demo/dist 8000
```

## Architecture

The Vue 3 app imports `@glandais/vcyclist-engine` via a Vite `resolve.alias` onto the
Gradle output (`../engine/build/dist/js/productionLibrary/`), mirrored by a `paths` entry
in `tsconfig.json`. It is deliberately **not** an npm `file:` dependency: that made
Dependabot fail the whole directory with "couldn't fetch all your path-based
dependencies", so the demo's own dependencies were never updated. The engine is the
Kotlin/JS compiled output of the `:engine` module — same physics, same GPX
parser, same DEM-fix pipeline as the JVM CLI (see [`../README.md`](../README.md)).

- The engine and elevation façades are imported straight from `@glandais/vcyclist-engine` and
  `@glandais/vcyclist-elevation`, which `vite.config.ts` aliases onto the Gradle build output. Their
  `index.d.ts` is generated from the Kotlin `external interface` by
  `./gradlew :codegen:generateTsFacade`, so a rename on the Kotlin side is now a compile error here
  rather than a runtime surprise.
- `src/engine-coverage.md` — the exports no UI control reaches, with a reason each.
  `DemoReachabilityTest` parses it and fails if it stops being true in either direction. An export
  is free now that the package is generated, so availability means nothing and only a call counts.
- `src/composables/useGPXDemo.ts` — `parse → enhance → render` orchestration.
- `src/composables/useChart.ts` — Chart.js wrapper (zoom, crosshair, all 44 fields).
- `src/composables/useMap.ts` — Leaflet wrapper + hover sync.
- `src/composables/useElevation*.ts` — the elevation view's provider (a module-level singleton, so
  its DEM tile cache survives remounts), map, chart and state machine.
- `src/utils/*.ts` — pure helpers, unit-tested by `test/*.test.mjs` (`npm test`, part of `:demo:check`).
- `src/components/*.vue` — Nuxt UI v4 (tabs, sidebar, modals).

`leaflet-relief` is the only third-party Leaflet plugin, used for the hillshade/slope overlay. It
ships its own type definitions, so no module declaration is needed. GPX parsing goes through the
engine's own `parseGpx`, never a separate JS GPX library.

## Chart

Drag a rectangle to zoom on distance, wheel or pinch to zoom, Shift+drag (or a finger) to pan,
double-click to get the whole ride back. Every y axis re-fits to the visible window, so a 30 m
bridge is not a flat line on an axis sized for the whole ride. The strip under the chart is the
whole profile with the window drawn on it: drag inside it to move the window, elsewhere to draw a
new one. The map highlights the window's stretch of route in orange and fits to it.

## Bridges & tunnels validation tracks

The picker's *Ponts & tunnels (validation)* group holds the routes the bridge-deck and tunnel
corrections were measured on (`docs/archive/tasks/elevation-bridge-decks.md`): the four Strava
routes (Saint-Nazaire, Nantes, Mauves, Vercors) and a few OSM controls — decks that must be
corrected (Millau, Normandie, Cheviré), tunnels (Lioran, Galibier) and negatives that must not move
(under the Millau viaduct, under Cheviré, the Galibier col, the Alpe d'Huez hairpins). They live in
`public/gpx/validation/`, with a `<id>.ref.json` beside each, both written by
`docs/deck-strava-data/analysis/export_demo.py` from the bench's frozen truth — regenerate, never
edit by hand.

Loading one turns *Fix Elevation Data* on with IGN LiDAR HD (with a toast: both are saved to the
config) and enhances it. The chart then shows:

- coloured bands for the bench's structures (deck, tunnel, balcony road, structure overhead);
- on the Strava routes, the *estimated roadway* the bench scores against, as a dashed line
  (NGF-IGN69). It is not an independent measurement: it is built from the same IGN data — the
  surface model (MNS, 25 m median) on decks, a straight line between OSM tunnel portals, Strava
  minus its offset on balcony roads, the terrain model (MNT) elsewhere — so on decks it agrees with
  the correction by construction. It is drawn as the bench froze it, so where the ground model is not the road it shows that too: at
  the Saint-Nazaire dock lock (about 8.8 km) it drops to −8 m for a few stations;
- in orange, the same ride enhanced again with both corrections off — a second `enhanceWithCourse`
  run, started after the first and only when a correction was applied; a stale one is dropped.

The reference and the second run are matched to the chart by **position**, not by cumulative
distance: the enhanced path, the reference's 5 m grid and the second ride each measure distance
their own way and drift apart by tens of metres over 111 km. The search is monotone, so a hairpin
or an out-and-back never snaps onto the other leg (`useValidationReference.ts`).

## Export

The `⬇️ Download` menu writes the current path as **GPX** (`writeGpxAt`) or as a **Garmin FIT
course** (`pathToFit`), through `src/utils/download.ts`.

**Start time.** FIT has no relative clock, and after `enhance` the path's own clock is relative
(`VirtualizeService` pins `time(0) = 0`). So the absolute instant is taken from the *source* file's
first timestamp, and falls back to "now" when the GPX carried no `<time>` — the same decision
`GpxDocument.startTime` records on the Kotlin side (task `g05`). Several bundled samples,
`stelvio.gpx` included, have no timestamps, so their exports are stamped with today's date.

**Power.** The GPX is written with `powerSource: 'computed-or-input'` — the simulated power,
falling back to the file's recorded one wherever the simulation produced none. The engine default
is `'input'` (write back only what the source said, never invent), which is right for a library
and wrong for this app: it would hand back a physics simulation with the physics removed. The FIT
export reads `pComputedPower` and needs no such flag. The track is named after the source file
rather than the writers' default `virtualized`.

Exporting before pressing `🚀 Enhance` is allowed, and warns: a merely-parsed path has no computed
power, and a timestamp-less one yields a zero-duration course.

## Rider models

The Power tab offers the engine's four `CyclistPowerProvider` strategies — constant, durability
(fades with work above CP), critical-power (spends a W′ reserve, then settles at CP) and replay
from the GPX file — plus two decorators that compose over any of them: terrain pacing and a
50 W/s slew limit. The Cyclist tab carries the dry/wet road preset, and the Bike tab the
pedal-strike clearance angle.

Each is one entry of [`../docs/ledgers/improvements-ledger.md`](../docs/ledgers/improvements-ledger.md),
which records what it is worth and what it is not: several of these change the *power trace*
without moving the finish time, and the ledger says which.

## License

Apache 2.0, same as the parent vcyclist project.
