/** A plain `{…}`: the only thing the merge descends into. */
const isPlainObject = (value: unknown): value is Record<string, unknown> =>
    typeof value === 'object' && value !== null && !Array.isArray(value);

/**
 * `stored` laid over `defaults`, at every depth, keeping only what `defaults` has a place for.
 *
 * A stored value is taken when it has the default's type; a missing key, a `null` or a non-finite
 * number falls back to the default. So a config saved before an option existed, or with a number
 * missing, comes back complete, and a key an older build wrote is dropped.
 */
export function mergeWithDefaults<T>(defaults: T, stored: unknown): T {
    if (isPlainObject(defaults)) {
        const source = isPlainObject(stored) ? stored : {};
        return Object.fromEntries(
            Object.entries(defaults).map(([key, value]) => [
                key,
                mergeWithDefaults(value, source[key]),
            ])
        ) as T;
    }
    if (typeof stored !== typeof defaults) {
        return defaults;
    }
    if (typeof stored === 'number' && !Number.isFinite(stored)) {
        return defaults;
    }
    return stored as T;
}
