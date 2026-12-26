import { fieldDefinitions, type PointFieldProp } from '@glandais/vcyclist-engine';
import type { Ref } from 'vue';
import { onUnmounted, watch } from 'vue';
import { type Config, DEFAULT_CONFIG, PowerSourceType } from '~/types';
import { mergeWithDefaults } from '~/utils/config';

const STORAGE_KEY = 'vcyclist-demo-config';
const DEBOUNCE_MS = 1000;

// Serializable version of Config with Set converted to Array.
type SerializableConfig = Omit<Config, 'selectedFields'> & {
    selectedFields: string[];
};

/**
 * Convert Config to a JSON-serializable format.
 */
const serializeConfig = (config: Config): SerializableConfig => {
    return {
        ...config,
        selectedFields: Array.from(config.selectedFields),
    };
};

/** `wheelRadiusM` as the first builds saved it: the diameter of a 700c wheel. */
const LEGACY_WHEEL_DIAMETER_M = 0.7;

/**
 * Bring a config saved by an older build, or damaged, up to the current shape.
 *
 * Whatever the saved build did not know about takes its default (see `mergeWithDefaults`). Only a
 * value that changed *meaning* needs a line of its own:
 *
 * - `power.type === 'constant_tiring'`: the engine dropped the elapsed-time fatigue provider in
 *   ledger R17 and now throws on it. Mapped onto the durability model that replaced it. The old
 *   `tiringDuration` has no equivalent — fatigue is driven by supra-CP work, not by a duration —
 *   so it is dropped and CP falls back to the default.
 * - `bike.wheelRadiusM === 0.7`: the old default, a diameter stored as a radius.
 */
const deserializeConfig = (data: unknown): Config => {
    const { selectedFields, ...defaults } = DEFAULT_CONFIG;
    const stored = (data ?? {}) as Partial<SerializableConfig>;
    const config = mergeWithDefaults(defaults, stored);

    if ((config.power.type as string) === 'constant_tiring') {
        config.power.type = PowerSourceType.durability;
    }
    if (config.bike.wheelRadiusM === LEGACY_WHEEL_DIAMETER_M) {
        config.bike = { ...config.bike, wheelRadiusM: LEGACY_WHEEL_DIAMETER_M / 2 };
    }

    return {
        ...config,
        selectedFields: new Set<PointFieldProp>(
            Array.isArray(stored.selectedFields)
                ? selectableFields(stored.selectedFields)
                : selectedFields
        ),
    };
};

/**
 * Keep only the stored names the engine still has a field for.
 *
 * `selectedFields` is now typed as `PointFieldProp`, the closed set generated from `PointField`,
 * and localStorage is the one place a name arrives from outside the type system — a config saved
 * before a field was renamed would otherwise reach `getField`, which throws on an unknown prop.
 * Same reason `deserializeConfig` maps `power.type`.
 */
const selectableFields = (stored: string[]): PointFieldProp[] => {
    const known = new Set<string>(fieldDefinitions().map(d => d.prop));
    return stored.filter((name): name is PointFieldProp => known.has(name));
};

/**
 * Load config from localStorage, falling back to a deep-cloned `DEFAULT_CONFIG`.
 */
export const loadConfig = (): Config => {
    try {
        const saved = window.localStorage.getItem(STORAGE_KEY);
        if (saved) {
            return deserializeConfig(JSON.parse(saved));
        }
    } catch (error) {
        console.warn('Failed to load config from localStorage:', error);
    }
    return structuredClone(DEFAULT_CONFIG);
};

/**
 * Save config to localStorage.
 */
export const saveConfig = (config: Config): void => {
    try {
        const serialized = serializeConfig(config);
        window.localStorage.setItem(STORAGE_KEY, JSON.stringify(serialized));
    } catch (error) {
        console.warn('Failed to save config to localStorage:', error);
    }
};

/**
 * Set up auto-save with debouncing. Clears the pending timer on component unmount.
 */
export const useConfigPersistence = (config: Ref<Config>): void => {
    let timeoutId: number | undefined;

    watch(
        config,
        newConfig => {
            if (timeoutId !== undefined) {
                window.clearTimeout(timeoutId);
            }
            timeoutId = window.setTimeout(() => {
                saveConfig(newConfig);
            }, DEBOUNCE_MS);
        },
        { deep: true }
    );

    onUnmounted(() => {
        if (timeoutId !== undefined) {
            window.clearTimeout(timeoutId);
        }
    });
};
