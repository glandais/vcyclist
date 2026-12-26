import assert from 'node:assert/strict';
import { test } from 'node:test';
import { nearestPointIndex } from '../src/utils/geo.ts';

const M_PER_DEG = 111_195;

test('a point outside the radius is not picked', () => {
    const points = [{ lat: 45, lon: 5 }];
    assert.equal(nearestPointIndex(points, 45 + 90 / M_PER_DEG, 5, 100), 0);
    assert.equal(nearestPointIndex(points, 45 + 110 / M_PER_DEG, 5, 100), null);
    // 2 km away: what the squared-degrees threshold used to accept.
    assert.equal(nearestPointIndex(points, 45 + 2000 / M_PER_DEG, 5, 100), null);
});

test('nearest on the ground, not in degrees', () => {
    // At 60° N a degree of longitude is half a degree of latitude: the second point is 1.5 times
    // farther in degrees and closer in metres.
    const points = [
        { lat: 60.001, lon: 5 },
        { lat: 60, lon: 5.0015 },
    ];
    assert.equal(nearestPointIndex(points, 60, 5, 500), 1);
});

test('no points', () => {
    assert.equal(nearestPointIndex([], 45, 5, 100), null);
});
