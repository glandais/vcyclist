import assert from 'node:assert/strict';
import { test } from 'node:test';
import { mergeWithDefaults } from '../src/utils/config.ts';

const defaults = {
    wind: { windSpeed: 0, windDirection: 0 },
    bike: { crr: 0.004 },
    enhance: { fixElevation: true, simplifyPath: { enable: false, tolerance: 10 } },
};

test('a number missing from a saved config comes back as its default', () => {
    const merged = mergeWithDefaults(defaults, { wind: { windDirection: 90 } });
    assert.deepEqual(merged.wind, { windSpeed: 0, windDirection: 90 });
    assert.deepEqual(merged.enhance, defaults.enhance);
});

test('null, NaN and a value of the wrong type fall back', () => {
    const merged = mergeWithDefaults(defaults, {
        wind: { windSpeed: null, windDirection: NaN },
        bike: 'steel',
        enhance: { fixElevation: 'yes', simplifyPath: null },
    });
    assert.deepEqual(merged, defaults);
});

test('stored values win at every depth, including false and 0', () => {
    const stored = {
        wind: { windSpeed: 3, windDirection: 0 },
        bike: { crr: 0 },
        enhance: { fixElevation: false, simplifyPath: { enable: true, tolerance: 4 } },
    };
    assert.deepEqual(mergeWithDefaults(defaults, stored), stored);
});

test('unknown keys are dropped and the defaults are not shared', () => {
    const merged = mergeWithDefaults(defaults, { bike: { crr: 0.005, tiringDuration: 7200 } });
    assert.deepEqual(merged.bike, { crr: 0.005 });
    merged.wind.windSpeed = 9;
    assert.equal(defaults.wind.windSpeed, 0);
    assert.deepEqual(mergeWithDefaults(defaults, null), defaults);
});
