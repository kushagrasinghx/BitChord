import { Sliders, Upload, X } from 'lucide-react';
import { useRef, useState } from 'react';
import { EQ_BANDS_HZ, EQ_PRESETS, parseAutoEqProfile } from '@/playback/audio/dsp';
import { usePlayer } from '@/state/player';

function formatHz(hz: number): string {
  return hz >= 1000 ? `${hz / 1000}k` : `${hz}`;
}

export function AudioDspPanel() {
  const dsp = usePlayer((s) => s.dsp);
  const setDsp = usePlayer((s) => s.setDsp);
  const fileRef = useRef<HTMLInputElement>(null);
  const [pasteOpen, setPasteOpen] = useState(false);
  const [pasteText, setPasteText] = useState('');
  const [importError, setImportError] = useState<string | null>(null);

  const importProfile = (text: string, name: string) => {
    const profile = parseAutoEqProfile(text, name);
    if (profile.filters.length === 0) {
      setImportError('No valid EqualizerAPO / AutoEQ filter lines found.');
      return;
    }
    setImportError(null);
    setDsp({ eqEnabled: true, autoEq: profile });
    setPasteOpen(false);
    setPasteText('');
  };

  return (
    <div className="flex flex-col gap-4 border-t border-white/10 p-4">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <Sliders size={16} className="text-key" />
          <span className="type-body-emphasized text-primary">10-Band Equalizer &amp; AutoEQ</span>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <select
            aria-label="EQ Preset"
            className="rounded-lg border border-white/15 bg-white/5 px-2.5 py-1.5 text-xs text-primary outline-none"
            value={dsp.autoEq ? '__autoeq__' : dsp.eqPreset}
            onChange={(e) => {
              const name = e.target.value;
              const gains = EQ_PRESETS[name];
              if (!gains) return;
              setDsp({ eqEnabled: true, eqPreset: name, eqGains: [...gains], autoEq: null });
            }}
          >
            {Object.keys(EQ_PRESETS).map((name) => (
              <option key={name} value={name} className="bg-zinc-900 text-white">
                {name}
              </option>
            ))}
            {dsp.autoEq && (
              <option value="__autoeq__" className="bg-zinc-900 text-white">
                AutoEQ: {dsp.autoEq.name}
              </option>
            )}
          </select>

          <button
            type="button"
            onClick={() => fileRef.current?.click()}
            className="inline-flex items-center gap-1.5 rounded-lg border border-white/15 bg-white/5 px-2.5 py-1.5 text-xs text-primary hover:bg-white/10"
          >
            <Upload size={13} />
            Import AutoEQ .txt
          </button>
          <button
            type="button"
            onClick={() => setPasteOpen((v) => !v)}
            className="rounded-lg border border-white/15 bg-white/5 px-2.5 py-1.5 text-xs text-primary hover:bg-white/10"
          >
            Paste AutoEQ
          </button>
          <input
            ref={fileRef}
            type="file"
            accept=".txt,text/plain"
            className="hidden"
            onChange={(e) => {
              const file = e.target.files?.[0];
              if (!file) return;
              void file.text().then((text) => importProfile(text, file.name.replace(/\.txt$/i, '')));
              e.target.value = '';
            }}
          />
        </div>
      </div>

      {dsp.autoEq ? (
        <div className="flex items-center justify-between rounded-xl border border-key/30 bg-key/10 px-3 py-2 text-xs">
          <span className="text-primary">
            Active AutoEQ: <strong>{dsp.autoEq.name}</strong> ({dsp.autoEq.filters.length} parametric filters, preamp{' '}
            {dsp.autoEq.preampDb.toFixed(1)} dB)
          </span>
          <button
            type="button"
            aria-label="Clear AutoEQ profile"
            onClick={() => setDsp({ autoEq: null })}
            className="rounded p-1 text-secondary hover:bg-white/10 hover:text-primary"
          >
            <X size={14} />
          </button>
        </div>
      ) : (
        <div className="grid grid-cols-10 gap-1.5 pt-1 max-sm:grid-cols-5">
          {EQ_BANDS_HZ.map((hz, i) => {
            const val = dsp.eqGains[i] ?? 0;
            return (
              <label key={hz} className="flex flex-col items-center gap-1 text-[11px] text-secondary">
                <span className="tabular-nums text-primary">{val > 0 ? `+${val.toFixed(1)}` : val.toFixed(1)}</span>
                <input
                  type="range"
                  min={-12}
                  max={12}
                  step={0.5}
                  value={val}
                  aria-label={`${formatHz(hz)} Hz`}
                  onChange={(e) => {
                    const next = [...dsp.eqGains];
                    next[i] = Number(e.target.value);
                    setDsp({ eqEnabled: true, eqGains: next, eqPreset: 'Custom' });
                  }}
                  className="h-20 w-4 cursor-pointer accent-key [writing-mode:vertical-lr] [direction:rtl]"
                />
                <span>{formatHz(hz)}</span>
              </label>
            );
          })}
        </div>
      )}

      {pasteOpen && (
        <div className="flex flex-col gap-2 rounded-xl border border-white/10 bg-black/30 p-3">
          <textarea
            rows={4}
            value={pasteText}
            onChange={(e) => setPasteText(e.target.value)}
            placeholder="Paste EqualizerAPO / AutoEQ ParametricEQ.txt contents here..."
            className="w-full rounded-lg border border-white/15 bg-black/40 p-2 font-mono text-xs text-primary outline-none"
          />
          {importError && <p className="text-xs text-red-400">{importError}</p>}
          <div className="flex justify-end gap-2">
            <button
              type="button"
              onClick={() => setPasteOpen(false)}
              className="rounded-lg px-2.5 py-1 text-xs text-secondary hover:text-primary"
            >
              Cancel
            </button>
            <button
              type="button"
              onClick={() => importProfile(pasteText, 'Pasted AutoEQ')}
              className="rounded-lg bg-key px-3 py-1 text-xs font-semibold text-white hover:opacity-90"
            >
              Apply Profile
            </button>
          </div>
        </div>
      )}
    </div>
  );
}
