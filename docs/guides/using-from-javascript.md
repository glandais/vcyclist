# Using vcyclist from JavaScript / TypeScript

Two npm packages carry the Kotlin/JS build, and both run **in the browser and in Node.js / Bun**:

```bash
npm install @glandais/vcyclist-engine      # physics, GPX, FIT, CSV/JSON, climbs, racing line
npm install @glandais/vcyclist-elevation   # DEM tile lookups on their own
```

`:engine` declares `api(project(":elevation"))`, so `@glandais/vcyclist-engine` already carries the
elevation façade — install the second package only if you want DEM lookups *without* the physics.

Both packages ship a full TypeScript surface: `index.d.ts`, with every DTO declared and every
option that is a closed set typed as a union of its literal spellings.

## Getting at the exports

Named imports, in both module systems:

```ts
import { parseGpx, enhanceWithCourse, type CyclistDto } from '@glandais/vcyclist-engine';
const { getElevation } = require('@glandais/vcyclist-elevation');
```

Every snippet below assumes that shape.

### What is actually in the package

Kotlin/JS emits a **UMD bundle that preserves the package namespace**, so the compiled module has
exactly one top-level export, `io`, and named imports off it do not work. The packages therefore
ship a small generated facade — `index.mjs` / `index.cjs` — that unwraps
`io.github.glandais.engine` once and re-exports it flat; `main`, `module`, `types` and `exports`
all point at it. The raw bundle is still there beside it and is unchanged.

The same generation produces `index.d.ts`, and that half is not cosmetic. Kotlin/JS emits **no
body** for an `external interface`, so the compiler's own `vcyclist-engine.d.ts` names
`EnhanceOptionsDto`, `PointDto` and sixteen more without ever declaring them — 18 `TS2304`s under
`skipLibCheck: false` — and writes `any` for every `Path`. `index.d.ts` declares all of them, and
gives `Path` an opaque branded type instead of `any`, so `path.length` is a compile error rather
than silently `undefined`.

Both files are generated from the Kotlin façade by `./gradlew :codegen:generateTsFacade` and
committed under `<module>/src/jsMain/typescript/`; `TsFacadeTest` fails the build if what is
committed drifts from the façade.

## Parsing

```js
import { parseGpx, parseGpxTracks, parseGpxSegments, parseGpxWaypoints } from '@glandais/vcyclist-engine';

const path = parseGpx(gpxXml);          // the FIRST track — what most files contain
```

For documents with several `<trk>` or several `<trkseg>`:

```js
const tracks   = parseGpxTracks(gpxXml);     // one path per <trk> *and* per <rte>
const segments = parseGpxSegments(gpxXml);   // one path per <trkseg>, always continuous
const points   = parseGpxWaypoints(gpxXml);  // <wpt> elements as {latitudeDeg, longitudeDeg, …}
```

Concatenating segments folds the pause between them into `totalDistance` — a `<trkseg>` boundary
is a physical discontinuity. Use `parseGpxSegments` when that artefact matters.

`parseGpxTracks` also returns `<rte>` routes, which many planners emit and which used to be
dropped silently. `parseGpxTracksOnly` and `parseGpxRoutesOnly` select one container or the other.

## Metrics and fields

```js
import { pathSize, pathTotalDistance, pathDurationMs, pathElevationGain, pathElevationLoss,
        pathElevationGainFiltered, pathElevationLossFiltered,
        pathReportedElevationGain, pathReportedElevationLoss,
        pathLatitudeDeg, pathLongitudeDeg, pointAt, getField, fieldDefinitions } from '@glandais/vcyclist-engine';

pathSize(path);                     // number of points
pathTotalDistance(path);            // metres
pathDurationMs(path);               // milliseconds — `time` is the only ms field in the engine
pathElevationGain(path);            // metres; pathElevationLoss is NEGATIVE by convention
                                    // -- the UNFILTERED sum, which over-reports on a noisy trace
pathReportedElevationGain(path);    // what to show a human: dead-banded when measured, raw otherwise
pathElevationGainFiltered(path);    // the dead-banded figure alone, or NaN if the stage did not run

pointAt(path, 0);                   // one point as an object
getField(path, 0, 'speed');         // one field by camelCase name; throws if unknown
fieldDefinitions();                 // the 44-field catalog: prop, unit, description, category
```

The four elevation accessors are three different questions, not redundancy: `pathElevationGain` is
the plain sum of positive deltas over the current profile and grows without bound as sampling gets
finer; `pathElevationGainFiltered` is the same terrain measured at a stated scale with a dead band,
or `NaN` when the pipeline's `elevationGain` stage did not run; `pathReportedElevationGain` is the
second falling back to the first. See [`elevation.md`](elevation.md).

`fieldDefinitions()` is what lets a UI build a generic field picker instead of hard-coding the
list — it is how the demo's chart offers every field without knowing them.

## Running the physics

### `enhance` — the quick door

```js
import { enhance, writeGpx } from '@glandais/vcyclist-engine';

const out = await enhance(path, null);                    // physics only, no HTTP
const xml = writeGpx(out);
```

With elevation correction (Node.js / Bun, or a browser that can reach the tile host):

```js
const out = await enhance(path, { fixElevation: true });  // fetches DEM tiles, decodes WebP
```

`{ fixElevation: true }` auto-instantiates a default `ElevationProvider` (`ign-lidar-hd`: IGN LiDAR
HD in France, Mapterhorn elsewhere; `demSource: 'mapterhorn'` for the lighter worldwide tiles) and
runs the full pipeline: densify → fix elevation → smooth → max speeds → virtualize →
resample → elevation gain → simplify (the simplified path keeps the D+ measured on the
full-resolution trace).

The options object (`EnhanceOptionsDto`) is entirely optional, field by field:

| Key | Default | What it does |
|---|---|---|
| `fixElevation` | `false` | replace elevations from DEM tiles (network) |
| `computeMaxSpeeds` | `true` | cornering + braking speed limits |
| `virtualizeTrack` | `true` | the time-stepping simulation itself |
| `computeOnePointPerSecond` | `false` | resample the output to 1 Hz; skipped when `virtualizeTrack` is `false` and the path has no usable recorded times |
| `simplifyEnabled` / `simplifyToleranceM` / `simplifyZExaggeration` | `false` / 10 m / 3 | Douglas-Peucker 3D |
| `wPrimeBalanceEnabled` / `wPrimeBalanceCriticalPower` / `wPrimeBalanceWPrime` | `true` / 250 W / 20 kJ | the `wPrimeBalance` **output** field |
| `curvatureEnabled` | `true` | heading-regression curvature; off restores the older windowed estimate |
| `racingLineEnabled` / `racingLineCorridor` / `racingLineRoadWidthM` | `false` / `"lane"` / 6 m | optimal line through corners |
| `elevationGainEnabled` / `elevationGainPreset` / `elevationGainThresholdM` | `true` / `"dem"` / preset's | how the reported climbing is measured — `"raw"`, `"barometric"`, `"dem"`, `"gps"` |
| `elevationSmoothWindowM` | 150 m | elevation-smoother half-width; decides the gradients ridden, and so the duration (the reported climbing is measured before it) |
| `bridgeDecksEnabled` | `true` | **allow** riding bridge decks read from IGN's surface model after `fixElevation`; effective only with `demSource: "ign-lidar-hd"` at its default zoom, `"unavailable"` otherwise. `false` saves the surface-model fetches |
| `tunnelsEnabled` | `true` | allow flattening detected tunnels between their portals; turn off on trails with steep real knolls |
| `tunnelScope` | `"measured-terrain"` | where a tunnel may be flattened: only on measured terrain (IGN LiDAR HD, Mapterhorn in France), or `"everywhere"` |
| `demZoom` | the source's (12, or 15 for IGN) | Web-Mercator zoom for the DEM lookup, only used with `fixElevation` |
| `demSource` | `"ign-lidar-hd"` | DEM `fixElevation` reads: `"ign-lidar-hd"` (France, Mapterhorn elsewhere) or `"mapterhorn"` (worldwide, far fewer bytes) |

Three of those defaults — no DEM fetch, no 1 Hz resample, no simplify — are the **JavaScript
façade's**, not the engine's. Ask for them explicitly if you want the full pipeline.

Invalid input **throws synchronously**, at the call, not as a rejected promise: an unknown options
key, an unknown `demSource` or an out-of-range `demZoom` (with `fixElevation`), and for
`enhanceWithCourse` an invalid cyclist, bike, wind or power DTO too. A `.catch(...)` alone does
not see these; wrap the call in `try`, or `await` it inside one. Only the run itself — a tile the
server refuses, say — rejects the promise.

`racingLineEnabled` **moves every coordinate** of the result; the originals stay in
`sourceLatitude` / `sourceLongitude`. Corridor modes are `"lane"`, `"lane-left"` and
`"full-road"` — the last is for closed roads and time trials only. Read
[`racing-line.md`](racing-line.md) before turning it on: it is off by default because the measured
benefit is small.

### What the elevation corrections did

`pathElevationCorrections(out)` returns a plain object once `out` went through `enhance` or
`enhanceWithCourse` (`null` on a path that never did):

```js
import { pathElevationCorrections } from '@glandais/vcyclist-engine';

const report = pathElevationCorrections(out);
// { bridgeDecks: 'applied', bridgeDecksApplied: 2, bridgeDecksDropped: 0,
//   tunnels: 'none-found', tunnelsApplied: 0, tunnelsDropped: 0, warnings: [],
//   terrain: { ignLidarHdKm: 41.3, mapterhornMeasuredKm: 0.4, mapterhornKm: 0, otherKm: 0,
//              noDataKm: 0, fallbackAfterErrorKm: 0, failedTiles: 0 } }
```

`terrain` (`null` without `fixElevation`) is the route's length read from each terrain model; see
`docs/guides/elevation.md`, *Where the terrain came from*.

Each status is `'not-run'` (option off, or no `fixElevation`), `'unavailable'` (decks only: the
source has no surface model), `'no-coverage'`, `'none-found'`, `'applied'` or `'fetch-failed'` —
`index.d.ts` types them as a closed union. `warnings` holds one sentence per outcome that is
knowingly wrong or depends on the network: a tile that could not be read during the bridge-deck
step, terrain or surface model (the bridges keep the valley floor, and the same call may give
another profile later), a detected deck left on
the valley floor (with its km), a terrain tile lost during the tunnel step. It is empty otherwise;
the enhancement itself never fails over these.

### `enhanceWithCourse` — the configurable door

`enhance` simulates the default rider on the default bike in no wind. `enhanceWithCourse` is the
same pipeline with all five inputs exposed:

```js
const out = await enhanceWithCourse(
  path,
  { massKg: 72, cd: 0.7, frontalAreaM2: 0.5, maxLeanAngleDeg: 35, maxBrakeG: 0.4,
    maxSpeedKmH: 100, roadCondition: 'wet' },
  { crr: 0.004, inertiaFront: 0.05, inertiaRear: 0.07, wheelRadiusM: 0.35,
    efficiency: 0.976, maxPedalingLeanAngleDeg: 20 },
  { windSpeed: 5.0, windDirection: 270 },
  { type: 'critical-power', power: 280, criticalPower: 250, wPrime: 20000,
    pacing: true, maxSlewWPerS: 50 },
  { computeOnePointPerSecond: true },
);
```

Any of the five may be `null` for engine defaults. The parameters, in order:

- **`CyclistDto`** — all six numeric fields are required when the DTO is passed, plus an optional
  `roadCondition` of `"dry"` or `"wet"`. The preset sets cornering grip and braking *together*;
  wet cuts cornering speed by 1.58× and braking to 0.23 g. **The preset wins over `maxLeanAngleDeg`
  and `maxBrakeG`** — omit `roadCondition` to keep your raw values. This door's behaviour has not
  changed, but it is no longer the odd one out: the CLI used to let an explicit flag win, and was
  brought into line in the S8 alignment step. The rule now lives once, in `RoadCondition.applyTo`.
- **`BikeDto`** — `maxPedalingLeanAngleDeg` is the pedal-strike cut-off: past this lean the rider
  stops pedalling and coasts. `90` disables it.
- **`WindDto`** — `windDirection` is in degrees, `0` = north, `90` = east, naming the direction the
  wind blows **toward**. `dominantHeadwindAzimuth(path)` returns a value that goes into this field
  unchanged.
- **`PowerProviderDto`** — `type` is `"constant"`, `"durability"`, `"critical-power"` or
  `"from_data"` (replays the recorded power: a gap holds the last reading, a path without any power
  rejects). `pacing` and `maxSlewWPerS` are **decorators**, not types: they compose over
  whichever `type` you chose, slew outermost. What each model is worth is measured in
  [`cli/README.md`](../../cli/README.md#--cyclist-model) and the
  [improvements ledger](../ledgers/improvements-ledger.md).
- **`EnhanceOptionsDto`** — the table above.

**Passing a key a DTO does not declare is an error.** That is deliberate: a typo in `massKg` must
not silently simulate the default rider.

## Outputs

```js
import { writeGpx, writeGpxAt, writeGpxTracks, pathToCsv, pathToJson, pathToFit, pathsToFit } from '@glandais/vcyclist-engine';

const xml   = writeGpx(out);                    // GPX 1.1, one <trk>
const bare  = writeGpx(out, false);             // no <extensions>: no power, HR, cadence
const power = writeGpx(out, true, 'computed');  // the SIMULATED power in <power>
const named = writeGpx(out, true, null, 'stelvio');   // <trk><name>, default "virtualized"
const multi = writeGpxTracks([a, b]);           // one <trk> per path
const csv   = pathToCsv(out, ',', true);        // separator, units in the header
const json  = pathToJson(out, false);           // column-oriented: one array per field
```

`writeGpx`, `writeGpxAt` and `writeGpxTracks` all take a `writeExtensions` flag (default `true`)
and a `powerSource`. `writeGpx` and `writeGpxAt` also take a `trackName`; `writeGpxAt`
additionally stamps an absolute start time.

`writeGpxTracks` takes two more: `trackNames`, which names the tracks positionally — a shorter
list, or none, leaves the rest unnamed, which is *not* the `"virtualized"` default `writeGpx` puts
on its single track — and `startTimeEpochMs`, which does what `writeGpxAt` does, to every track at
once:

```js
const dated = writeGpxTracks(tracks, [], true, 'computed', ['montee', 'descente'], Date.now());
```

One asymmetry survives: **only `writeGpxTracks` takes waypoints.** `writeGpx` and `writeGpxAt` have
no `waypoints` parameter, so a load → enhance → write round trip through them destroys every `<wpt>`
of the source file. Parse them with `parseGpxWaypoints` and write through `writeGpxTracks` if you
need them to survive.

`pathToCsv(path, separator, unitsInHeader, decimals?, lineSeparator?)` and
`pathToJson(path, pretty, decimals?, includeMeta?)` keep the core writers' default for an omitted
or `null` optional argument. The writers' `fields` option is **unreachable from JavaScript**: every
export writes every field.

### Which power lands in `<power>`

A `Path` carries two: `pInputPower`, read from the source file, and `pComputedPower`, what the
simulation produced. `powerSource` picks — the CLI's `--gpx-power-source`, same three spellings:

| Value | Writes |
|---|---|
| `'input'` | **the default** — what the source file said. Nothing invented. |
| `'computed'` | what the simulation produced. Empty on a path that was never virtualized. |
| `'computed-or-input'` | the simulation where it produced one, the file's value otherwise. |

The default is `'input'` on every door because `<power>` has no provenance field: a round-trip
launders a simulated value into a measured-looking one, and that is the caller's decision to make.
Pass `'computed'` or `'computed-or-input'` explicitly when you want the simulation — the browser
demo's GPX download does. An unrecognised spelling **throws**; it does not fall back.

FIT:

```js
const fit = pathToFit(out, 'My route', Date.parse('2026-08-01T08:00:00Z'));
// Kotlin/JS returns an Int8Array containing the FIT file.

const both = pathsToFit([a, b], 'Two days', Date.parse('2026-08-01T08:00:00Z'), 0);
```

FIT has no relative clock, so the start instant is **mandatory**. The output is a **Course** file
(a route to follow), which is what a virtualized trace should be — not an Activity. `pathsToFit`
encodes several paths into one course, a lap and a timer event pair each; `interPathGapMs` shifts
each path after the first, and is *not* a pause (FIT expresses those with events this port does
not emit).

## Analysis

```js
import { detectClimbs, detectClimbsWithOptions, analyzeRacingLine,
        dominantHeadwindAzimuth, dominantHeadwindAzimuthOfTracks } from '@glandais/vcyclist-engine';

const climbs = detectClimbs(out);
const tuned  = detectClimbsWithOptions(out, 10, 35, 100, 3, 1.3, 1.3);
//   minMinClimbElevationM, maxMinClimbElevationM, minClimbElevationRatio,
//   minGradePercent, maxDiffRealGrade, booster
//   `ClimbOptions` has a seventh, maxAnalysisPoints (3000, the O(n²) guard), optional and last

const report = analyzeRacingLine(out, { racingLineCorridor: 'lane' });  // moves nothing
const worst  = dominantHeadwindAzimuth(out);                            // degrees, or NaN
```

### Defaults for the positional doors

`detectClimbsWithOptions`, `pathToCsv` and `pathToJson` take their options **positionally**, so
changing the last one means naming all the others and there is no field to omit. Their defaults are
published as frozen constants, generated from the same catalogue the CLI and WASI doors resolve
theirs through — so they cannot drift from the engine:

```ts
import { climbDefaults, detectClimbsWithOptions } from '@glandais/vcyclist-engine';

const { minMinClimbElevationM, maxMinClimbElevationM, minClimbElevationRatio,
        minGradePercent, maxDiffRealGrade, booster } = { ...climbDefaults, booster: 2 };

const steeper = detectClimbsWithOptions(out, minMinClimbElevationM, maxMinClimbElevationM,
    minClimbElevationRatio, minGradePercent, maxDiffRealGrade, booster);
```

`csvDefaults` and `jsonDefaults` are the same idea. The DTO-shaped doors deliberately have no such
constant: omitting a field from `EnhanceOptionsDto` already gets you the default, so publishing the
value would only create a second place for it to be wrong.

`analyzeRacingLine` returns the racing-line report **without** applying it — corner spans,
curvature before and after, the corridor, the solver's convergence. It returns `null` when there
is nothing to analyse. A per-point slot that could not be computed is `NaN`.

`dominantHeadwindAzimuth` returns the wind direction that makes a course hardest on average. It
says nothing about wind *speed*. It returns `NaN` when the question has no answer — fewer than
4 points, or a perfectly symmetric loop — and `0` is a valid answer, so check with `Number.isNaN`.

## DEM elevation on its own

> The elevation options are key-checked like every engine DTO: a misspelled `step` throws rather
> than being silently ignored, and the error names the offending key. It throws **synchronously**,
> at the call site, not as a rejected promise — so it does not need an `await` to be seen.

```js
import { newElevationProvider, getElevation, getElevationsAlong } from '@glandais/vcyclist-elevation';

const provider = newElevationProvider({ source: 'mapterhorn', zoomLevel: 12, cacheSize: 100 });

const ele  = await getElevation(provider, 45.0, 6.0, true);   // last arg: bilinear interpolation
const along = await getElevationsAlong(
  provider,
  [{ latitude: 45.0, longitude: 6.0 }, { latitude: 45.1, longitude: 6.1 }],
  { step: 10, minDistance: 1, interpolation: true,
    smoothingOptions: { enabled: true, windowSize: 150 },
    filterOptions:    { enabled: true, tolerance: 10, zExaggeration: 3 } },
);
```

`newElevationProvider(null)` uses the defaults: IGN's LiDAR HD terrain model at zoom 15 — France
only, ~3.4 m per pixel, Mapterhorn wherever IGN has no data or cannot be read — and a 100-tile LRU
cache. Its tiles come from IGN's WMS, which sends CORS headers, so it works in a browser as is. The
provider is an opaque handle — pass it back in, do not reach into it. Reuse one across calls: the
tile cache lives on it.

`newElevationProvider({ source: 'mapterhorn' })` reads Mapterhorn's worldwide Terrarium tiles only,
at zoom 12: ~30 times fewer bytes. The other keys override the source's defaults.

`newElevationProvider({ tileUrlTemplate: 'https://dem.example.com/{z}/{x}/{y}.webp' })` reads your own
server. Without a `source` its tiles are Terrarium images, 512 px at zoom 12 unless `tileSize` and
`zoomLevel` say otherwise, and no other server stands in for them. Name `source: 'ign-lidar-hd'` as
well for a mirror of IGN's BIL tiles. `elevationAttribution(provider)` returns the `{ text, url }` the source requires
you to display.

See [`elevation/README.md`](../../elevation/README.md) for attribution and coverage.

## Node.js / Bun

Both packages run unchanged under Node and Bun. Tile decoding there uses
[`@jsquash/webp`](https://www.npmjs.com/package/@jsquash/webp) — a pure-WASM WebP decoder, ~50 KB,
listed as a runtime `dependency` of both packages. It is loaded lazily via `eval('require')`, so
browser bundlers do not pull it into the browser build, where the platform's own decoder is used
instead.

Requires **Node ≥ 18** (`globalThis.fetch` is built-in since Node 18 / Bun); Node 22+ recommended
for ESM `require()` support.

## See also

- [`kotlin-js-jvm-webp.md`](kotlin-js-jvm-webp.md) — the interop patterns behind these façades
  (`external interface`, `js("({})")` + `unsafeCast`, `GlobalScope.promise`), and WebP per target
- [`wasm-wasi-abi.md`](wasm-wasi-abi.md) — the same surface from a WASI host, with a
  function-by-function parity table in §10
- [`../ledgers/surface-coverage.md`](../ledgers/surface-coverage.md) — which option reaches which
  door (French; internal drift tracking)
- [`../../demo/README.md`](../../demo/README.md) — a Vue app built on exactly this API
