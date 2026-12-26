import type { PointFieldProp } from '@glandais/vcyclist-engine';
import type { BikeDto, CyclistDto, ElevationSource, TunnelScope } from '@glandais/vcyclist-engine';

export interface DemoFieldDefinition {
    prop: PointFieldProp;
    unit: string;
    shortDescription: string;
    categoryId: string;
    categoryName: string;
    notSelectable: boolean;
    anglesInRadians: boolean;
    /** Multiplies the engine's value so that what is drawn is in {@link unit}. */
    displayScale: number;
    color: string;
}

export interface CategoryConfig {
    name: string;
    axis: string;
    unit: string;
    fields: Partial<Record<PointFieldProp, DemoFieldDefinition>>;
}

export interface WindDemo {
    windSpeed: number;
    windDirection: number;
}

export enum PowerSourceType {
    constant = 'constant',
    // Replaced 'constant_tiring' (ledger R17): the elapsed-time decay was removed from the
    // engine outright, in favour of a fade driven by work accumulated above CP.
    durability = 'durability',
    // Ledger R16: spends a W′ reserve, then settles asymptotically at CP.
    critical_power = 'critical-power',
    // Renamed from 'source' for parity with the Kotlin/JS PowerProviderDto type.
    from_data = 'from_data',
}

export interface PowerParams {
    type: PowerSourceType;
    power: number;
    useHarmonics: boolean;
    // Critical power (W). The durability model fades power with the work accumulated above it;
    // the critical-power model tapers toward it as the reserve empties.
    criticalPower: number;
    // W′ (J) — the reserve spendable above CP. Stored in joules, shown in kJ.
    wPrime: number;
    // R19 — ride harder uphill and into headwind, easier downhill.
    pacing: boolean;
    // R18 — limit how fast power may change. The engine takes a rate in W/s; the demo offers the
    // on/off choice only and sends SLEW_W_PER_S, because that magnitude is Zignoli & Biral's
    // modelling bound rather than a measured rider property, and a slider would imply otherwise.
    slew: boolean;
}

/** The rate applied when {@link PowerParams.slew} is on. */
export const SLEW_W_PER_S = 50;

/**
 * An `ElevationSource` id, the DEM `fixElevation` and the elevation explorer read. The union is
 * generated from the Kotlin catalogue, so a new source reaches this type without an edit here.
 */
export type DemSource = ElevationSource;

export const DEM_SOURCES: { value: DemSource; label: string; description: string }[] = [
    {
        value: 'mapterhorn',
        label: 'Mapterhorn',
        description: 'Worldwide terrain tiles, ~13.5 m per pixel at 45°N.',
    },
    {
        value: 'ign-lidar-hd',
        label: 'IGN LiDAR HD',
        description:
            'France only, ~3.4 m per pixel from a 1 m LiDAR terrain model. Falls back to Mapterhorn abroad and at sea. Bridge decks are ridden from IGN’s surface model at zoom 15.',
    },
];

export interface DemoEnhanceOptions {
    fixElevation: boolean;
    demSource: DemSource;
    computeMaxSpeeds: boolean;
    virtualizeTrack: boolean;
    computeOnePointPerSecond: boolean;
    simplifyPath: {
        enable: boolean;
        tolerance: number;
        zExaggeration: number;
    };
    // R15 — the W′ balance annotation pass. Its CP/W′ are deliberately separate from the power
    // model's (see WPrimeBalanceOptions): this pass reports effort against a physiology, and the
    // two need not describe the same rider. `linkToPowerModel` keeps them equal by default,
    // because two silently divergent CPs is the surprising case, not the useful one.
    wPrimeBalance: {
        enabled: boolean;
        linkToPowerModel: boolean;
        criticalPower: number;
        wPrime: number;
    };
    // R23 — curvature by heading regression. On by default: it corrects `radius` and `speedMax`,
    // so turning it off restores the older windowed estimate rather than saving anything.
    curvature: {
        enabled: boolean;
    };
    // R24 — the optimal trajectory. Off by default, and it must stay that way: it rewrites every
    // coordinate, so a user who loads a file would otherwise get back a route that is not theirs.
    racingLine: {
        enabled: boolean;
        corridor: CorridorMode;
        roadWidthM: number;
    };
    // R27 — how the reported climbing is measured. The preset decides how the summary reads and
    // nothing else; it carries its own smoothing scale, because a threshold without a scale is
    // not an answer. See docs/guides/elevation.md.
    elevationGain: {
        enabled: boolean;
        preset: ElevationGainPreset;
    };
    // R28 — the PIPELINE's elevation kernel, deliberately not inside `elevationGain`: it decides
    // the gradients the simulation rides, and the reported climbing is measured before it runs.
    // The catalog lists `elevationGain.smoothWindowM` as core-only for exactly this reason, and
    // nesting this one under the same name would read as that field.
    elevationSmoothWindowM: number;
    // E7 — the elevation corrections after a DEM lookup. Permissions, not promises: bridge decks
    // run only on IGN LiDAR HD (the one source with a surface model); what each step actually did
    // comes back from `pathElevationCorrections`.
    elevationCorrections: {
        bridgeDecks: boolean;
        tunnels: boolean;
        // Where tunnels may be flattened: only on measured terrain (IGN, Mapterhorn in France), or
        // everywhere. The engine's `TunnelScope` ids.
        tunnelScope: TunnelScope;
    };
}

/** Scale the reported climbing is measured at. Mirrors the engine's `ElevationGainPreset` ids. */
export type ElevationGainPreset = 'raw' | 'barometric' | 'dem' | 'gps';

/** Where the line is allowed to go. Mirrors the engine's `CorridorMode` wire names. */
export type CorridorMode = 'lane' | 'lane-left' | 'full-road';

export interface Config {
    selectedFields: Set<PointFieldProp>;
    bike: BikeDto;
    cyclist: CyclistDto;
    wind: WindDemo;
    enhance: DemoEnhanceOptions;
    power: PowerParams;
}

export interface Preset {
    bike: BikeDto;
    cyclist: CyclistDto;
    power: number;
    // Critical power (W), used by the durability and critical-power models. Set at ~90 % of the
    // preset's target power so the fade has something to bite on; the engine default is 250 W.
    criticalPower: number;
    // W′ (J). Engine default 20 kJ; scaled with the rider, as the literature does.
    wPrime: number;
}

export const PRESETS: Record<'beginner' | 'recreational' | 'pro', Preset> = {
    beginner: {
        bike: {
            crr: 0.005,
            inertiaFront: 0.06,
            inertiaRear: 0.08,
            wheelRadiusM: 0.35,
            efficiency: 0.96,
            maxPedalingLeanAngleDeg: 20,
        },
        cyclist: {
            massKg: 90,
            maxLeanAngleDeg: 35,
            maxBrakeG: 0.35,
            cd: 0.8,
            frontalAreaM2: 0.53,
            maxSpeedKmH: 60,
        },
        power: 180,
        criticalPower: 160,
        wPrime: 15000,
    },
    recreational: {
        bike: {
            crr: 0.004,
            inertiaFront: 0.05,
            inertiaRear: 0.07,
            wheelRadiusM: 0.35,
            efficiency: 0.976,
            maxPedalingLeanAngleDeg: 20,
        },
        cyclist: {
            massKg: 80,
            maxBrakeG: 0.4,
            cd: 0.7,
            frontalAreaM2: 0.45,
            maxLeanAngleDeg: 42,
            maxSpeedKmH: 80,
        },
        power: 230,
        criticalPower: 210,
        wPrime: 20000,
    },
    pro: {
        bike: {
            crr: 0.003,
            inertiaFront: 0.04,
            inertiaRear: 0.06,
            wheelRadiusM: 0.35,
            efficiency: 0.985,
            maxPedalingLeanAngleDeg: 20,
        },
        cyclist: {
            massKg: 73,
            maxBrakeG: 0.5,
            cd: 0.6,
            frontalAreaM2: 0.39,
            maxLeanAngleDeg: 50,
            maxSpeedKmH: 120,
        },
        power: 340,
        criticalPower: 310,
        wPrime: 25000,
    },
};

export const DEFAULT_CONFIG: Config = {
    selectedFields: new Set<PointFieldProp>(['elevation', 'speed']),
    bike: PRESETS.recreational.bike,
    // Road condition is a property of today's ride, not of the rider, so it lives here rather
    // than in the presets — applying a preset must not silently dry the road.
    cyclist: { ...PRESETS.recreational.cyclist, roadCondition: 'dry' },
    wind: { windSpeed: 0, windDirection: 0 },
    enhance: {
        fixElevation: true,
        // ElevationSource.DEFAULT, not a demo-local guess.
        demSource: 'ign-lidar-hd',
        computeMaxSpeeds: true,
        virtualizeTrack: true,
        computeOnePointPerSecond: true,
        simplifyPath: {
            enable: false,
            tolerance: 10,
            zExaggeration: 3,
        },
        wPrimeBalance: {
            enabled: true,
            linkToPowerModel: true,
            criticalPower: PRESETS.recreational.criticalPower,
            wPrime: PRESETS.recreational.wPrime,
        },
        curvature: { enabled: true },
        // 6 m is RacingLineOptions.defaultRoadWidthM — two 3 m lanes. Not a demo-local guess.
        racingLine: { enabled: false, corridor: 'lane', roadWidthM: 6 },
        // 'dem' is EngineConstants.DEFAULT_ELEVATION_GAIN_PRESET and 150 is
        // ElevationStep.DEFAULT_SMOOTH_WINDOW_M. Neither is a demo-local guess.
        elevationGain: { enabled: true, preset: 'dem' },
        elevationSmoothWindowM: 150,
        // ElevationCorrectionOptions.DEFAULT, not a demo-local guess.
        elevationCorrections: { bridgeDecks: true, tunnels: true, tunnelScope: 'measured-terrain' },
    },
    power: {
        type: PowerSourceType.constant,
        power: PRESETS.recreational.power,
        useHarmonics: false,
        criticalPower: PRESETS.recreational.criticalPower,
        wPrime: PRESETS.recreational.wPrime,
        pacing: false,
        slew: false,
    },
};
