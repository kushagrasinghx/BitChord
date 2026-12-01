/**
 * EqualizerPanel – modal sheet for the 7-band web equalizer.
 *
 * Opened from SettingsPage > Playback section.
 * Rendered via portal at z-(--z-modal) with bg-page so it clears the sidebar,
 * player bar, and banners cleanly in both light and dark themes.
 */

import { X } from 'lucide-react';
import { useEffect } from 'react';
import { createPortal } from 'react-dom';
import { EQ_BANDS_HZ, EQ_PRESETS, EQ_RANGE_DB, useEqualizer, type EqBands } from '@/state/equalizer';
import { settingsUi } from '@/pages/settingsStyles';

const BAND_LABELS = ['60Hz', '150Hz', '400Hz', '1kHz', '2.5kHz', '6kHz', '14kHz'] as const;

interface Props {
  onClose: () => void;
}

export function EqualizerPanel({ onClose }: Props) {
  const { enabled, bands, presetLabel, setEnabled, setBand, applyPreset, reset } = useEqualizer();

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.stopPropagation();
        onClose();
      }
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, [onClose]);

  return createPortal(
    <div
      className="fixed inset-0 z-(--z-modal) grid animate-fade place-items-center bg-scrim"
      onPointerDown={(e) => e.target === e.currentTarget && onClose()}
    >
      <div
        className="flex max-h-[min(680px,calc(100vh-48px))] w-[min(560px,calc(100vw-32px))] animate-zoom flex-col rounded-[14px] bg-page shadow-glass"
        role="dialog"
        aria-modal="true"
        aria-label="Equalizer"
      >
        <header className="flex items-center justify-between px-5 pt-[18px] pb-2">
          <h2 className="type-title-2-emphasized text-primary">Equalizer</h2>
          <button
            type="button"
            className="grid size-[30px] place-items-center rounded-full bg-quinary text-secondary hover:bg-quaternary"
            aria-label="Close"
            onClick={onClose}
          >
            <X size={16} />
          </button>
        </header>

        <div className="overflow-y-auto px-5 pb-5">
          {/* Enable toggle */}
          <label className={`${settingsUi.controlRow} mt-1 mb-4 rounded-[10px] bg-quinary`}>
            <span className="type-title-3 text-primary">Enable Equalizer</span>
            <input
              type="checkbox"
              className={settingsUi.switch}
              checked={enabled}
              onChange={(e) => setEnabled(e.target.checked)}
            />
          </label>

          {/* Preset picker */}
          <div className="mb-4">
            <p className="mb-2 type-subhead-emphasized uppercase text-secondary">Preset</p>
            <div className="flex flex-wrap gap-1.5">
              {EQ_PRESETS.map((preset) => (
                <button
                  key={preset.label}
                  type="button"
                  className={[
                    'rounded-full px-3 py-1 type-callout-emphasized transition-colors',
                    presetLabel === preset.label
                      ? 'bg-key text-white'
                      : 'bg-quinary text-secondary hover:bg-quaternary hover:text-primary',
                  ].join(' ')}
                  onClick={() => applyPreset(preset)}
                >
                  {preset.label}
                </button>
              ))}
            </div>
          </div>

          {/* Band sliders */}
          <div className="mb-4 rounded-[10px] bg-quinary p-4">
            <div className="flex items-end justify-between gap-2">
              {EQ_BANDS_HZ.map((_, i) => {
                const db = (bands as EqBands)[i] ?? 0;
                const pct = ((db + EQ_RANGE_DB) / (2 * EQ_RANGE_DB)) * 100;
                return (
                  <div key={i} className="flex flex-1 flex-col items-center gap-1.5">
                    <span className="type-caption-2 text-primary tabular-nums">
                      {db > 0 ? `+${db.toFixed(1)}` : db.toFixed(1)}
                    </span>
                    <div className="relative flex h-32 w-8 items-center justify-center">
                      <input
                        type="range"
                        min={-EQ_RANGE_DB}
                        max={EQ_RANGE_DB}
                        step={0.5}
                        value={db}
                        disabled={!enabled}
                        aria-label={`${BAND_LABELS[i]} band gain`}
                        onChange={(e) => setBand(i, parseFloat(e.target.value))}
                        className="h-4 w-32 -rotate-90 cursor-pointer appearance-none bg-transparent disabled:cursor-not-allowed disabled:opacity-40 [&::-moz-range-thumb]:size-3.5 [&::-moz-range-thumb]:rounded-full [&::-moz-range-thumb]:border-0 [&::-moz-range-thumb]:bg-white [&::-moz-range-thumb]:shadow-[0_0_2px_#0006] [&::-moz-range-track]:h-1.5 [&::-moz-range-track]:rounded-full [&::-moz-range-track]:bg-quaternary [&::-webkit-slider-runnable-track]:h-1.5 [&::-webkit-slider-runnable-track]:rounded-full [&::-webkit-slider-runnable-track]:bg-quaternary [&::-webkit-slider-thumb]:-mt-1 [&::-webkit-slider-thumb]:size-3.5 [&::-webkit-slider-thumb]:appearance-none [&::-webkit-slider-thumb]:rounded-full [&::-webkit-slider-thumb]:bg-white [&::-webkit-slider-thumb]:shadow-[0_0_2px_#0006]"
                        style={{
                          accentColor: pct > 50 ? '#ff453a' : pct < 50 ? '#30d158' : '#8e8e93',
                        }}
                      />
                    </div>
                    <span className="text-center type-caption-2 text-secondary">
                      {BAND_LABELS[i]}
                    </span>
                  </div>
                );
              })}
            </div>
            <div className="relative mt-2 border-t-[0.5px] border-t-divider pt-1 text-right">
              <span className="type-caption-2 text-tertiary">±{EQ_RANGE_DB} dB</span>
            </div>
          </div>

          {/* Footer actions */}
          <div className="flex items-center justify-between">
            <button
              type="button"
              className="rounded-full bg-quinary px-4 py-1.5 type-callout-emphasized text-secondary hover:bg-quaternary hover:text-primary"
              onClick={reset}
            >
              Reset to Flat
            </button>
            <button
              type="button"
              className="rounded-full bg-key px-4 py-1.5 type-callout-emphasized text-white"
              onClick={onClose}
            >
              Done
            </button>
          </div>
        </div>
      </div>
    </div>,
    document.body,
  );
}
