import assert from 'node:assert/strict';
import { test } from 'node:test';
import { classify, parseRecording, positionAt, RecordingEvent, summarize, toRoute, toSegments } from './recording';

const T = 1_700_000_000_000;
const sample = (s: number, quality: 'good' | 'slow' | 'down' | 'unknown'): RecordingEvent =>
  ({ type: 'sample', t: T + s * 1000, quality, pingMs: quality === 'down' ? null : 50 });
const fix = (s: number, lat: number, lon: number) =>
  ({ type: 'fix' as const, t: T + s * 1000, lat, lon, acc: 10 });

test('classifies by response time and recent speed', () => {
  assert.equal(classify(50, null), 'good');
  assert.equal(classify(50, 5000), 'good');
  assert.equal(classify(900, null), 'slow');
  assert.equal(classify(50, 200), 'slow');
  assert.equal(classify(null, 5000), 'down');
});

test('summarizes a dropout with its duration and positions', () => {
  const summary = summarize([
    { type: 'start', version: 1, t: T, name: 'Trip' },
    fix(0, 50, 14),
    sample(0, 'good'), sample(3, 'good'), sample(6, 'down'), sample(9, 'down'), sample(12, 'good'),
    fix(20, 52, 14),
    { type: 'end', t: T + 15_000 }
  ]);

  assert.ok(summary);
  assert.equal(summary.totals.down, 6000);
  assert.equal(summary.totals.good, 9000);
  assert.equal(summary.dropouts.length, 1);
  assert.ok(Math.abs(summary.dropouts[0].from!.lat - 50.6) < 1e-9);
  assert.ok(Math.abs(summary.dropouts[0].to!.lat - 51.2) < 1e-9);
});

test('does not count time asleep as a dropout', () => {
  const segments = toSegments([sample(0, 'down'), sample(3, 'down'), sample(3600, 'good'), sample(3603, 'good')]);
  assert.deepEqual(segments.map(s => [s.quality, s.end - s.start]), [
    ['down', 3000], ['unknown', 3_597_000], ['good', 3000]
  ]);
});

test('has no position when no fix is near', () => {
  assert.equal(positionAt([], T), null);
  assert.equal(positionAt([fix(0, 50, 14)], T + 3_600_000), null);
  assert.deepEqual(positionAt([fix(0, 50, 14)], T + 30_000), { lat: 50, lon: 14 });
});

test('reads a recording that was cut short', () => {
  const events = parseRecording(`${JSON.stringify(sample(0, 'good'))}\n{"type":"sam`);
  assert.equal(events.length, 1);
});

test('builds a route that joins up between stretches', () => {
  const route = toRoute([
    fix(0, 50, 14), sample(0, 'good'), fix(2, 50.2, 14), sample(4, 'down'), sample(7, 'good'),
    { ...fix(5, 10, 10), acc: 2000 }, fix(8, 50.8, 14), sample(10, 'good')
  ]);
  assert.deepEqual(route.map(s => [s.quality, s.points.map(p => Number(p.lat.toFixed(3)))]), [
    ['good', [50, 50.2, 50.4]],
    ['down', [50.4, 50.7]],
    ['good', [50.7, 50.8, 50.8]]
  ]);
});

test('leaves a gap in the route when the position was unknown for long', () => {
  const samples = Array.from({ length: 400 }, (_, i) => sample(i * 3, 'good'));
  const route = toRoute([fix(0, 50, 14), fix(3, 50.1, 14), ...samples, fix(1100, 51, 14), fix(1103, 51.1, 14)]);
  assert.deepEqual(route.map(s => s.points[0].lat), [50, 51]);
});
