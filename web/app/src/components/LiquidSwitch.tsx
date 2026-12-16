import { useEffect, useRef, useState } from 'react';

const TRACK_W = 62;
const TRACK_H = 28;
const REST_W = 38;
const REST_H = 24;
const GLASS_W = 50;
const GLASS_H = 34;
const REST_PAD = 2;
const REST_TRAVEL = TRACK_W - REST_W - REST_PAD * 2; // 20px

interface LiquidSwitchProps {
  checked: boolean;
  onChange: (on: boolean) => void;
  disabled?: boolean;
}

/** Pill toggle switch that expands into a clear glass lens while pressed or dragged. */
export function LiquidSwitch({ checked, onChange, disabled = false }: LiquidSwitchProps) {
  const [holding, setHolding] = useState(false);
  const [pulsing, setPulsing] = useState(false);
  const [dragRatio, setDragRatio] = useState<number | null>(null);
  const dragRef = useRef<{ startX: number; startRatio: number; moved: boolean } | null>(null);
  const suppressClickRef = useRef(false);
  const pulseTimer = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    return () => {
      if (pulseTimer.current) clearTimeout(pulseTimer.current);
    };
  }, []);

  const triggerPulse = () => {
    if (pulseTimer.current) clearTimeout(pulseTimer.current);
    setPulsing(true);
    pulseTimer.current = setTimeout(() => setPulsing(false), 300);
  };

  const ratio = dragRatio !== null ? dragRatio : checked ? 1 : 0;
  const visualOn = dragRatio !== null ? dragRatio >= 0.5 : checked;
  const glassActive = holding || pulsing;

  // Keep the glass lens centered over the resting pill's position while overhanging the track cleanly.
  const restLeft = REST_PAD + ratio * REST_TRAVEL;
  const thumbW = glassActive ? GLASS_W : REST_W;
  const thumbH = glassActive ? GLASS_H : REST_H;
  const thumbLeft = restLeft - (thumbW - REST_W) / 2;
  const thumbTop = (TRACK_H - thumbH) / 2;

  const glassShadow = visualOn
    ? [
        '0 4px 14px rgba(0, 0, 0, 0.22)',
        '0 0 0 0.75px rgba(255, 255, 255, 0.2)',
        'inset 0 1px 1px rgba(255, 255, 255, 0.28)',
        'inset 0 2px 3px rgba(50, 215, 75, 0.5)',
        'inset 0 -2px 3px rgba(50, 215, 75, 0.55)',
        'inset -2px 0 3px rgba(50, 215, 75, 0.45)',
      ].join(', ')
    : [
        '0 4px 14px rgba(0, 0, 0, 0.26)',
        '0 0 0 0.75px rgba(255, 255, 255, 0.16)',
        'inset 0 1px 1px rgba(255, 255, 255, 0.22)',
        'inset 0 -1px 2px rgba(0, 0, 0, 0.22)',
      ].join(', ');

  return (
    <span
      className="relative inline-flex flex-none touch-none select-none items-center [contain:layout_style]"
      style={{ width: TRACK_W, height: TRACK_H }}
      onPointerDown={(e) => {
        if (disabled || e.button !== 0) return;
        e.currentTarget.setPointerCapture(e.pointerId);
        setHolding(true);
        dragRef.current = { startX: e.clientX, startRatio: checked ? 1 : 0, moved: false };
      }}
      onPointerMove={(e) => {
        const drag = dragRef.current;
        if (!drag) return;
        const dx = e.clientX - drag.startX;
        if (!drag.moved && Math.abs(dx) < 3) return;
        drag.moved = true;
        const next = Math.max(0, Math.min(1, drag.startRatio + dx / REST_TRAVEL));
        setDragRatio(next);
      }}
      onPointerUp={(e) => {
        const drag = dragRef.current;
        dragRef.current = null;
        if (e.currentTarget.hasPointerCapture(e.pointerId)) {
          e.currentTarget.releasePointerCapture(e.pointerId);
        }
        setHolding(false);
        if (drag?.moved) {
          suppressClickRef.current = true;
          const next = (dragRatio ?? (checked ? 1 : 0)) >= 0.5;
          setDragRatio(null);
          if (next !== checked) onChange(next);
          triggerPulse();
        } else {
          setDragRatio(null);
        }
      }}
      onPointerCancel={() => {
        dragRef.current = null;
        setHolding(false);
        setDragRatio(null);
      }}
      onClick={(e) => {
        if (suppressClickRef.current) {
          suppressClickRef.current = false;
          e.preventDefault();
        }
      }}
    >
      <input
        type="checkbox"
        className="peer sr-only"
        checked={checked}
        disabled={disabled}
        onChange={(e) => {
          if (disabled) return;
          if (suppressClickRef.current) {
            suppressClickRef.current = false;
            return;
          }
          triggerPulse();
          onChange(e.currentTarget.checked);
        }}
      />
      <span
        aria-hidden="true"
        className="absolute inset-0 rounded-pill transition-[background-color,box-shadow] duration-250 ease-out"
        style={{
          backgroundColor: visualOn ? 'var(--systemGreen)' : 'var(--systemQuaternary)',
          boxShadow: visualOn
            ? 'inset 0 1px 2px rgba(0, 0, 0, 0.14)'
            : 'inset 0 1px 2px rgba(0, 0, 0, 0.18)',
        }}
      />
      <span
        aria-hidden="true"
        className="pointer-events-none absolute rounded-pill"
        style={{
          width: thumbW,
          height: thumbH,
          top: thumbTop,
          left: 0,
          transform: `translate3d(${thumbLeft.toFixed(2)}px, 0, 0)`,
          backgroundColor: glassActive ? 'transparent' : '#ffffff',
          backdropFilter: glassActive ? 'blur(0.6px) saturate(1.35) contrast(1.06)' : 'none',
          WebkitBackdropFilter: glassActive ? 'blur(0.6px) saturate(1.35) contrast(1.06)' : 'none',
          boxShadow: glassActive
            ? glassShadow
            : '0 2px 6px rgba(0, 0, 0, 0.22), 0 0 1px rgba(0, 0, 0, 0.12)',
          transition:
            dragRatio !== null
              ? 'width 0.22s var(--spring-hero), height 0.22s var(--spring-hero), top 0.22s var(--spring-hero), background-color 0.18s ease-out, box-shadow 0.2s ease-out'
              : 'transform 0.42s var(--spring-hero), width 0.34s var(--spring-hero), height 0.34s var(--spring-hero), top 0.34s var(--spring-hero), background-color 0.22s ease-out, box-shadow 0.22s ease-out',
        }}
      />
    </span>
  );
}
