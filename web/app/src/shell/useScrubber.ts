import { useEffect, useRef, useState } from 'react';
import { getAudio as localAudio, getMixBeat, getPlayhead, isRemote, usePlayer } from '@/state/player';

/** This computer's audio, or none while a phone is the one playing (BitChord Connect): then the playhead and length are the phone's. */
const getAudio = () => (isRemote() ? null : localAudio());

export function clock(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds < 0) return '0:00';
  const s = Math.floor(seconds);
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`;
}

// ---- The Automix pulse (the phone's MixPulse, ThinSlider.kt) -------------------------------

/** How long the fill takes to glide out to full width, and back, around a blend. */
const COVER_SEC = 0.7;
/** How long the beat pulse takes to swell in as a blend starts and settle as it ends. */
const PULSE_FADE_SEC = 0.9;
/** Opacity between beats, as a share of the fill's own: low enough to read, never gone. */
const PULSE_REST = 0.1;
/** Share of the remaining phase error corrected each frame; small enough to be invisible. */
const PHASE_PULL = 0.06;
/** Breathing period when the mix's tempo isn't known. */
const BREATH_SEC = 1.8;

/** The FastOutSlowIn-like ease the phone's tweens use, over a linear 0..1. */
const ease = (x: number) => x * x * (3 - 2 * x);
/** A breath on each beat: a raised cosine squared, peaking on the beat. */
const beatShape = (phase: number) => {
  const c = 0.5 + 0.5 * Math.cos(2 * Math.PI * phase);
  return c * c;
};

interface Pulse {
  cover: number;
  depth: number;
  phase: number;
  locked: boolean;
  last: number;
}

/**
 * One frame of the pulse: the fill claims the whole bar while a blend runs
 * (through the outgoing song and the incoming one) and its brightness
 * breathes on the blend's beat. The phase runs free at the beat and only
 * leans toward the mix's clock, so the clock's wobble never shows as a lurch.
 */
function stepPulse(p: Pulse, now: number, beat: { phase: number | null } | null, paused: boolean) {
  const dt = Math.min(0.1, Math.max(0, (now - p.last) / 1000));
  p.last = now;
  p.cover = Math.min(1, Math.max(0, p.cover + (beat ? dt : -dt) / COVER_SEC));
  p.depth = Math.min(1, Math.max(0, p.depth + (beat && !paused ? dt : -dt) / PULSE_FADE_SEC));
  if (beat?.phase != null) {
    const error = ((((beat.phase - p.phase) % 1) + 1.5) % 1) - 0.5;
    p.phase += p.locked ? error * PHASE_PULL : error;
    p.locked = true;
  } else {
    p.phase += dt / BREATH_SEC;
    if (beat) p.locked = false;
  }
  p.phase -= Math.floor(p.phase);
  const cover = ease(p.cover);
  const depth = ease(p.depth);
  const pulsed = PULSE_REST + (1 - PULSE_REST) * beatShape(p.phase);
  return { cover, alpha: 1 + (pulsed - 1) * depth, active: p.cover > 0 || p.depth > 0 };
}

/**
 * A seek line drawn from the media clock each frame while playing, scaling the
 * fill bar directly and updating the time spans once per second: no React state
 * per frame. Shared by the LCD and the full-screen player.
 */
export function useScrubber(pausedByHost = false) {
  const bar = useRef<HTMLDivElement>(null);
  const elapsed = useRef<HTMLSpanElement>(null);
  const remaining = useRef<HTMLSpanElement>(null);
  /** "Mixing", in the times' place while an Automix blend runs (the phone's MixingLabel). */
  const mixLabel = useRef<HTMLSpanElement>(null);
  const pulse = useRef<Pulse>({ cover: 0, depth: 0, phase: 0, locked: false, last: performance.now() });
  const status = usePlayer((s) => s.status);
  const deck = usePlayer((s) => s.deck);
  const mixing = usePlayer((s) => s.mixing);
  const exclusiveActive = usePlayer((s) => Boolean(s.exclusiveState?.active));
  const nowPlaying = usePlayer((s) => s.nowPlaying);
  const seek = usePlayer((s) => s.seek);
  const [dragging, setDragging] = useState<number | null>(null);

  useEffect(() => {
    const audio = getAudio();
    const element = bar.current;
    if (!element || (!audio && !nowPlaying)) return;
    let frame = 0;
    let lastElapsed = '';
    let lastRemaining = '';
    let lastMixActive = false;
    const draw = () => {
      const duration =
        audio && Number.isFinite(audio.duration) && audio.duration > 0 ? audio.duration : (nowPlaying?.durationSec ?? 0);
      // during a loop mix the element is paused under the decks: the mix's own playhead
      const head = getPlayhead();
      const paused = head?.paused ?? audio?.paused ?? true;
      const time = dragging !== null && duration > 0 ? dragging * duration : (head?.sec ?? audio?.currentTime ?? 0);
      const base = Math.min(1, Math.max(0, duration > 0 ? time / duration : 0));
      const beat = dragging === null ? getMixBeat() : null;
      const mix = stepPulse(pulse.current, performance.now(), beat, paused);
      const progress = base + (1 - base) * mix.cover;
      element.style.transform = `scaleX(${progress})`;
      if (mix.active || lastMixActive) {
        element.style.opacity = mix.active ? String(mix.alpha) : '';
        if (mixLabel.current) {
          for (const span of [elapsed.current, remaining.current]) {
            if (span) span.style.opacity = mix.active ? String(1 - mix.cover) : '';
          }
          mixLabel.current.style.opacity = mix.active ? String(mix.cover * (0.35 + 0.65 * mix.alpha)) : '0';
        }
        lastMixActive = mix.active;
      }
      const nextElapsed = clock(time);
      if (elapsed.current && nextElapsed !== lastElapsed) {
        lastElapsed = nextElapsed;
        elapsed.current.textContent = nextElapsed;
      }
      const nextRemaining = `-${clock((duration || 0) - time)}`;
      if (remaining.current && nextRemaining !== lastRemaining) {
        lastRemaining = nextRemaining;
        remaining.current.textContent = nextRemaining;
      }
      if (!pausedByHost && (audio || isRemote()) && (!paused || dragging !== null || mix.active || beat)) {
        frame = requestAnimationFrame(draw);
      }
    };
    draw();
    const resetMixStyles = () => {
      element.style.opacity = '';
      if (mixLabel.current) {
        for (const span of [elapsed.current, remaining.current]) {
          if (span) span.style.opacity = '';
        }
        mixLabel.current.style.opacity = '0';
      }
    };
    if (pausedByHost || !audio) {
      return () => {
        cancelAnimationFrame(frame);
        resetMixStyles();
      };
    }
    const onSeeked = () => {
      cancelAnimationFrame(frame);
      draw();
    };
    audio.addEventListener('seeked', onSeeked);
    return () => {
      cancelAnimationFrame(frame);
      audio.removeEventListener('seeked', onSeeked);
      resetMixStyles();
    };
  }, [status, deck, dragging, mixing, exclusiveActive, pausedByHost, nowPlaying?.videoId, nowPlaying?.durationSec]);

  const fractionAt = (event: React.PointerEvent<HTMLElement>) => {
    const rect = event.currentTarget.getBoundingClientRect();
    return Math.min(1, Math.max(0, (event.clientX - rect.left) / rect.width));
  };

  const handlers = {
    onPointerDown: (e: React.PointerEvent<HTMLElement>) => {
      if (!getAudio() && !usePlayer.getState().nowPlaying?.durationSec) return;
      e.currentTarget.setPointerCapture(e.pointerId);
      setDragging(fractionAt(e));
    },
    onPointerMove: (e: React.PointerEvent<HTMLElement>) => {
      if (dragging !== null) setDragging(fractionAt(e));
    },
    onPointerUp: (e: React.PointerEvent<HTMLElement>) => {
      if (dragging === null) return;
      const audio = getAudio();
      const duration =
        audio && Number.isFinite(audio.duration) && audio.duration > 0
          ? audio.duration
          : (usePlayer.getState().nowPlaying?.durationSec ?? 0);
      if (duration > 0) seek(fractionAt(e) * duration);
      setDragging(null);
    },
    onPointerCancel: () => setDragging(null),
  };

  return { bar, elapsed, remaining, mixLabel, dragging: dragging !== null, handlers };
}
