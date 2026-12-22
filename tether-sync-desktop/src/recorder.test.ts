import assert from 'node:assert/strict';
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { test } from 'node:test';
import { Recorder } from './recorder';

test('keeps each recording separately and leaves out time without the phone', async t => {
  const directory = fs.mkdtempSync(path.join(os.tmpdir(), 'recorder-'));
  t.after(() => fs.rmSync(directory, { recursive: true }));

  let phone = true;
  let ping: number | null = 40;
  const recorder = new Recorder({
    directory,
    pingPhone: async () => phone,
    pingInternet: async () => ping,
    measureSpeed: async () => 5000,
    sampleIntervalMs: 10
  });
  const nextQuality = (quality: string) => new Promise<void>(resolve => {
    recorder.on('state', function listener(state) {
      if (state.quality !== quality) return;
      recorder.off('state', listener);
      resolve();
    });
  });

  recorder.start('First');
  recorder.handleStatusUpdate({ evt: 'LOC', t: 0, location: { lat: 0, lon: 0, acc: null } });
  const location = { lat: 50, lon: 14, acc: 5, timestamp: new Date().toISOString() };
  recorder.handleStatusUpdate({ evt: 'LOC', t: 0, location });
  recorder.handleStatusUpdate({ evt: 'LOC', t: 0, location });
  await nextQuality('good');
  ping = null;
  await nextQuality('down');
  phone = false;
  await nextQuality('unknown');
  recorder.stop();
  assert.equal(recorder.isRecording, false);

  recorder.start('Second');
  recorder.stop();

  const recordings = recorder.list();
  assert.deepEqual(recordings.map(r => r.name), ['Second', 'First']);
  assert.equal(recordings[1].dropouts.length, 1);
  assert.equal(recordings[1].fixCount, 1);
});
