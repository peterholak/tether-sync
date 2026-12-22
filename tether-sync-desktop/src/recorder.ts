import { EventEmitter } from 'events';
import fs from 'fs';
import path from 'path';
import { measureSpeed, pingInternet } from './connection-probe';
import { classify, parseRecording, Quality, RecordingEvent, RecordingSummary, RouteStretch, summarize, toRoute } from './recording';
import { StatusUpdate } from './status-server';

const SAMPLE_INTERVAL_MS = 3000;
const SPEED_INTERVAL_MS = 30_000;
/** How long a speed measurement still says something about the current connection. */
const SPEED_VALID_MS = 45_000;

export interface RecorderState {
  recording: boolean;
  startedAt: number | null;
  quality: Quality | null;
  pingMs: number | null;
  kbps: number | null;
}

export interface RecordingListItem extends RecordingSummary {
  file: string;
}

export interface RecorderOptions {
  directory: string;
  /** Resolves to false if the phone itself does not respond over the hotspot. */
  pingPhone: () => Promise<boolean>;
  pingInternet?: () => Promise<number | null>;
  measureSpeed?: () => Promise<number | null>;
  sampleIntervalMs?: number;
}

/**
 * Records the quality of the internet connection along with the phone's location and signal.
 * Each recording is a separate file with one JSON event per line, written as it happens.
 * Emits 'state' whenever the state changes.
 */
export class Recorder extends EventEmitter {
  private readonly options: Required<RecorderOptions>;
  private file: string | null = null;
  private startedAt: number | null = null;
  private timer: NodeJS.Timeout | null = null;
  private lastSample: { quality: Quality; pingMs: number | null } | null = null;
  private lastSpeed: { t: number; kbps: number } | null = null;
  private lastSpeedAttempt = 0;
  private lastFixTime = 0;

  constructor(options: RecorderOptions) {
    super();
    this.options = {
      pingInternet: () => pingInternet(),
      measureSpeed: () => measureSpeed(),
      sampleIntervalMs: SAMPLE_INTERVAL_MS,
      ...options
    };
  }

  get isRecording(): boolean {
    return this.file !== null;
  }

  getState(): RecorderState {
    return {
      recording: this.isRecording,
      startedAt: this.startedAt,
      quality: this.lastSample?.quality ?? null,
      pingMs: this.lastSample?.pingMs ?? null,
      kbps: this.recentKbps()
    };
  }

  start(name: string): void {
    if (this.isRecording) return;

    const now = Date.now();
    fs.mkdirSync(this.options.directory, { recursive: true });
    const file = path.join(this.options.directory, `${new Date(now).toISOString().replace(/[:.]/g, '-')}.jsonl`);
    const startEvent: RecordingEvent = { type: 'start', version: 1, t: now, name: name.trim() };
    // 'wx' fails instead of overwriting an existing recording
    fs.writeFileSync(file, JSON.stringify(startEvent) + '\n', { flag: 'wx' });

    this.file = file;
    this.startedAt = now;
    this.lastSample = null;
    this.lastSpeed = null;
    this.lastSpeedAttempt = 0;
    this.lastFixTime = 0;
    this.emitState();
    void this.sample(file);
  }

  stop(): void {
    if (!this.isRecording) return;
    try {
      this.append({ type: 'end', t: Date.now() });
    } finally {
      this.reset();
    }
  }

  /** Adds location and signal updates from the phone to the current recording. */
  handleStatusUpdate(update: StatusUpdate): void {
    if (!this.isRecording) return;

    if (update.evt === 'LOC') {
      const { lat, lon, acc, timestamp } = update.location;
      // The phone sends no timestamp when it has no location. It also repeats old locations.
      const t = timestamp ? Date.parse(timestamp) : NaN;
      if (Number.isNaN(t) || t <= this.lastFixTime) return;
      this.lastFixTime = t;
      this.tryAppend({ type: 'fix', t, lat, lon, acc: acc ?? null });
    } else if (update.evt === 'SIGNAL') {
      const { dbm, status, type } = update.signal;
      this.tryAppend({ type: 'signal', t: Date.now(), dbm, status, network: type });
    }
  }

  /** Lists all recordings, newest first. */
  list(): RecordingListItem[] {
    if (!fs.existsSync(this.options.directory)) return [];
    return fs.readdirSync(this.options.directory)
      .filter(file => file.endsWith('.jsonl'))
      .flatMap(file => {
        const contents = fs.readFileSync(path.join(this.options.directory, file), 'utf8');
        const summary = summarize(parseRecording(contents));
        return summary ? [{ file, ...summary }] : [];
      })
      .sort((a, b) => b.start - a.start);
  }

  getRoute(file: string): RouteStretch[] {
    if (path.basename(file) !== file || !file.endsWith('.jsonl')) {
      throw new Error(`Not a recording: ${file}`);
    }
    return toRoute(parseRecording(fs.readFileSync(path.join(this.options.directory, file), 'utf8')));
  }

  // `file` ties the loop to one recording, in case that one is stopped during a check
  private async sample(file: string): Promise<void> {
    const t = Date.now();
    const [phoneResponds, pingMs] = await Promise.all([this.options.pingPhone(), this.options.pingInternet()]);
    if (this.file !== file) return;

    const quality = phoneResponds ? classify(pingMs, this.recentKbps()) : 'unknown';
    this.lastSample = { quality, pingMs: phoneResponds ? pingMs : null };
    if (!this.tryAppend({ type: 'sample', t, ...this.lastSample })) return;
    this.emitState();

    if (phoneResponds && pingMs !== null && t - this.lastSpeedAttempt >= SPEED_INTERVAL_MS) {
      this.lastSpeedAttempt = t;
      void this.sampleSpeed(file);
    }

    this.timer = setTimeout(() => void this.sample(file), Math.max(0, this.options.sampleIntervalMs - (Date.now() - t)));
  }

  private async sampleSpeed(file: string): Promise<void> {
    const kbps = await this.options.measureSpeed();
    if (this.file !== file || kbps === null) return;
    this.lastSpeed = { t: Date.now(), kbps };
    this.tryAppend({ type: 'speed', ...this.lastSpeed });
  }

  private recentKbps(): number | null {
    return this.lastSpeed && Date.now() - this.lastSpeed.t <= SPEED_VALID_MS ? this.lastSpeed.kbps : null;
  }

  private append(event: RecordingEvent): void {
    fs.appendFileSync(this.file!, JSON.stringify(event) + '\n');
  }

  /** Ends the recording if it can't be written, for example because the disk is full. */
  private tryAppend(event: RecordingEvent): boolean {
    try {
      this.append(event);
      return true;
    } catch (error) {
      console.error('[Recorder] Could not write to the recording, stopping it:', error);
      this.reset();
      this.emit('writeError', error);
      return false;
    }
  }

  private reset(): void {
    if (this.timer) clearTimeout(this.timer);
    this.timer = null;
    this.file = null;
    this.startedAt = null;
    this.lastSample = null;
    this.lastSpeed = null;
    this.emitState();
  }

  private emitState(): void {
    this.emit('state', this.getState());
  }
}
