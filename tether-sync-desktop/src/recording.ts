/**
 * Data model of a connectivity recording, and the calculations done on it.
 *
 * A recording is a list of timestamped events. Raw measurements are kept, so that
 * positions and dropouts can be worked out later from the complete list.
 */

/** 'unknown' means the phone was not reachable, so the mobile connection could not be judged. */
export type Quality = 'good' | 'slow' | 'down' | 'unknown';

// All `t` values are Unix timestamps in milliseconds.
export type RecordingEvent =
  | { type: 'start'; version: 1; t: number; name: string }
  | { type: 'sample'; t: number; quality: Quality; pingMs: number | null }
  | { type: 'speed'; t: number; kbps: number }
  | { type: 'fix'; t: number; lat: number; lon: number; acc: number | null }
  | { type: 'signal'; t: number; dbm: number; status: string; network: string }
  | { type: 'end'; t: number };

export interface Position {
  lat: number;
  lon: number;
}

export interface Segment {
  quality: Quality;
  start: number;
  end: number;
  from: Position | null;
  to: Position | null;
}

export interface RecordingSummary {
  name: string;
  start: number;
  end: number;
  /** Total time spent in each state, in milliseconds. */
  totals: Record<Quality, number>;
  dropouts: Segment[];
  fixCount: number;
}

/** A stretch of the route with the same quality, as a line that can be drawn on a map. */
export interface RouteStretch {
  quality: Quality;
  start: number;
  end: number;
  points: Position[];
}

export const SLOW_PING_MS = 500;
export const SLOW_KBPS = 1000;
/** Samples further apart than this mean that the laptop was asleep. */
const MAX_SAMPLE_GAP_MS = 15_000;
/** GPS can be missing for a while in a tunnel, so join the fixes on both sides of it. */
const MAX_INTERPOLATION_GAP_MS = 10 * 60_000;
const MAX_NEAREST_FIX_MS = 60_000;
/** Fixes less accurate than this come from cell towers, and would make the route zigzag. */
const MAX_FIX_ERROR_M = 500;

export function classify(pingMs: number | null, recentKbps: number | null): Quality {
  if (pingMs === null) return 'down';
  if (pingMs > SLOW_PING_MS) return 'slow';
  if (recentKbps !== null && recentKbps < SLOW_KBPS) return 'slow';
  return 'good';
}

/** Parses the contents of a recording file. Skips lines cut short by a crash. */
export function parseRecording(contents: string): RecordingEvent[] {
  const events: RecordingEvent[] = [];
  for (const line of contents.split('\n')) {
    if (!line.trim()) continue;
    try {
      events.push(JSON.parse(line));
    } catch {
      // Incomplete line
    }
  }
  return events;
}

type Fix = Extract<RecordingEvent, { type: 'fix' }>;

function usableFixes(events: RecordingEvent[]): Fix[] {
  return events
    .filter((e): e is Fix => e.type === 'fix' && (e.acc === null || e.acc <= MAX_FIX_ERROR_M))
    .sort((a, b) => a.t - b.t);
}

/** Estimates the position at a time. `fixes` must be sorted by time. */
export function positionAt(fixes: Fix[], t: number): Position | null {
  const nextIndex = fixes.findIndex(fix => fix.t >= t);
  const next = nextIndex === -1 ? undefined : fixes[nextIndex];
  const previous = nextIndex === -1 ? fixes[fixes.length - 1] : fixes[nextIndex - 1];

  if (previous && next && next.t - previous.t <= MAX_INTERPOLATION_GAP_MS) {
    const ratio = (t - previous.t) / (next.t - previous.t);
    return {
      lat: previous.lat + (next.lat - previous.lat) * ratio,
      lon: previous.lon + (next.lon - previous.lon) * ratio
    };
  }

  const nearest = [previous, next]
    .filter((fix): fix is Fix => fix !== undefined && Math.abs(fix.t - t) <= MAX_NEAREST_FIX_MS)
    .sort((a, b) => Math.abs(a.t - t) - Math.abs(b.t - t))[0];
  return nearest ? { lat: nearest.lat, lon: nearest.lon } : null;
}

/** Joins consecutive samples of the same quality into stretches with a position at each end. */
export function toSegments(events: RecordingEvent[]): Segment[] {
  const samples = events.filter((e): e is Extract<RecordingEvent, { type: 'sample' }> => e.type === 'sample');
  const fixes = usableFixes(events);
  const endEvent = events.find(e => e.type === 'end');

  const spans: { quality: Quality; start: number; end: number }[] = [];
  const add = (quality: Quality, start: number, end: number) => {
    if (end <= start) return;
    const last = spans[spans.length - 1];
    if (last && last.quality === quality) {
      last.end = end;
    } else {
      spans.push({ quality, start, end });
    }
  };

  samples.forEach((sample, i) => {
    const until = samples[i + 1]?.t ?? endEvent?.t ?? sample.t;
    add(until - sample.t > MAX_SAMPLE_GAP_MS ? 'unknown' : sample.quality, sample.t, until);
  });

  return spans.map(span => ({
    ...span,
    from: positionAt(fixes, span.start),
    to: positionAt(fixes, span.end)
  }));
}

/** Works out the travelled route. Leaves out stretches where the position isn't known. */
export function toRoute(events: RecordingEvent[]): RouteStretch[] {
  const fixes = usableFixes(events);
  const route: RouteStretch[] = [];

  for (const { quality, start, end, from, to } of toSegments(events)) {
    const timed: { t: number; position: Position }[] = fixes
      .filter(fix => fix.t > start && fix.t < end)
      .map(({ t, lat, lon }) => ({ t, position: { lat, lon } }));
    if (from) timed.unshift({ t: start, position: from });
    if (to) timed.push({ t: end, position: to });

    // Don't draw a straight line across a long time without a position
    let stretch: RouteStretch | null = null;
    let previousTime = 0;
    for (const { t, position } of timed) {
      if (!stretch || t - previousTime > MAX_INTERPOLATION_GAP_MS) {
        stretch = { quality, start, end, points: [] };
        route.push(stretch);
      }
      stretch.points.push(position);
      previousTime = t;
    }
  }
  return route;
}

export function summarize(events: RecordingEvent[]): RecordingSummary | null {
  const startEvent = events.find((e): e is Extract<RecordingEvent, { type: 'start' }> => e.type === 'start');
  if (!startEvent) return null;

  const segments = toSegments(events);
  const totals: Record<Quality, number> = { good: 0, slow: 0, down: 0, unknown: 0 };
  for (const segment of segments) {
    totals[segment.quality] += segment.end - segment.start;
  }

  const endEvent = events.find(e => e.type === 'end');
  return {
    name: startEvent.name,
    start: startEvent.t,
    end: endEvent?.t ?? segments[segments.length - 1]?.end ?? startEvent.t,
    totals,
    dropouts: segments.filter(segment => segment.quality === 'down'),
    fixCount: events.filter(e => e.type === 'fix').length
  };
}
