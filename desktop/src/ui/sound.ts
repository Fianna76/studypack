// Background noise and the focus timer's chime, made in the webview with Web Audio: nothing is downloaded.

import type { FocusSound } from '../engine/focus.ts';

let context: AudioContext | null = null;
const audio = () => (context ??= new AudioContext());

const LOOP_SECONDS = 12;
const FADE_SECONDS = 1.5;
const buffers = new Map<FocusSound, AudioBuffer>();

/** A loop of noise: white (flat), pink (Paul Kellet's filter) or brown (leaky integrated white), crossfaded at the seam. */
function noiseBuffer(kind: FocusSound): AudioBuffer {
    const cached = buffers.get(kind);
    if (cached) return cached;
    const ctx = audio();
    const rate = ctx.sampleRate;
    const n = Math.floor(rate * LOOP_SECONDS);
    const fade = Math.floor(rate * 0.5);
    const raw = new Float32Array(n + fade);
    let b0 = 0, b1 = 0, b2 = 0, b3 = 0, b4 = 0, b5 = 0, b6 = 0, last = 0;
    for (let i = 0; i < raw.length; i++) {
        const white = Math.random() * 2 - 1;
        if (kind === 'pink') {
            b0 = 0.99886 * b0 + white * 0.0555179;
            b1 = 0.99332 * b1 + white * 0.0750759;
            b2 = 0.969 * b2 + white * 0.153852;
            b3 = 0.8665 * b3 + white * 0.3104856;
            b4 = 0.55 * b4 + white * 0.5329522;
            b5 = -0.7616 * b5 - white * 0.016898;
            raw[i] = (b0 + b1 + b2 + b3 + b4 + b5 + b6 + white * 0.5362) * 0.11;
            b6 = white * 0.115926;
        } else if (kind === 'brown') {
            last = (last + 0.02 * white) / 1.02;
            raw[i] = last * 3.5;
        } else {
            raw[i] = white * 0.5;
        }
    }
    const buffer = ctx.createBuffer(1, n, rate);
    const data = buffer.getChannelData(0);
    data.set(raw.subarray(0, n));
    // The extra tail fades into the start, so the loop has no click.
    for (let i = 0; i < fade; i++) {
        const t = i / fade;
        data[i] = data[i] * t + raw[n + i] * (1 - t);
    }
    let peak = 0;
    for (let i = 0; i < n; i++) peak = Math.max(peak, Math.abs(data[i]));
    if (peak > 0) for (let i = 0; i < n; i++) data[i] /= peak;
    buffers.set(kind, buffer);
    return buffer;
}

let playing: { kind: FocusSound; source: AudioBufferSourceNode; gain: GainNode } | null = null;

/** Plays `kind` at `volume` (0 to 1), fading in; silence (or null) fades out whatever is playing. */
export function playNoise(kind: FocusSound | null, volume: number) {
    const ctx = audio();
    if (playing && playing.kind === kind) {
        playing.gain.gain.setTargetAtTime(volume, ctx.currentTime, 0.2);
        return;
    }
    stopNoise();
    if (!kind || kind === 'silence' || volume <= 0) return;
    void ctx.resume();
    const source = ctx.createBufferSource();
    source.buffer = noiseBuffer(kind);
    source.loop = true;
    const gain = ctx.createGain();
    gain.gain.setValueAtTime(0, ctx.currentTime);
    gain.gain.linearRampToValueAtTime(volume, ctx.currentTime + FADE_SECONDS);
    source.connect(gain).connect(ctx.destination);
    source.start();
    playing = { kind, source, gain };
}

export function stopNoise() {
    if (!playing) return;
    const ctx = audio();
    const { source, gain } = playing;
    gain.gain.cancelScheduledValues(ctx.currentTime);
    gain.gain.setValueAtTime(gain.gain.value, ctx.currentTime);
    gain.gain.linearRampToValueAtTime(0, ctx.currentTime + FADE_SECONDS);
    source.stop(ctx.currentTime + FADE_SECONDS + 0.05);
    playing = null;
}

/** A soft two-note chime; `soft` is a single quiet note (for check-ins). */
export function chime(soft = false) {
    const ctx = audio();
    void ctx.resume();
    const notes = soft ? [660] : [660, 880];
    notes.forEach((freq, i) => {
        const osc = ctx.createOscillator();
        const gain = ctx.createGain();
        osc.type = 'sine';
        osc.frequency.value = freq;
        const t = ctx.currentTime + i * 0.25;
        gain.gain.setValueAtTime(0, t);
        gain.gain.linearRampToValueAtTime(soft ? 0.08 : 0.2, t + 0.02);
        gain.gain.exponentialRampToValueAtTime(0.0001, t + 0.9);
        osc.connect(gain).connect(ctx.destination);
        osc.start(t);
        osc.stop(t + 1);
    });
}
