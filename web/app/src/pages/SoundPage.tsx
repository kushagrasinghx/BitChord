import { RotateCcw } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { EQ_BANDS, EQ_PRESETS, useSound } from '@/playback/effects';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

const label = (hz: number) => (hz >= 1000 ? `${hz / 1000}K` : `${hz}`);

/** A smooth curve through the bands' gains (Catmull–Rom as cubic Béziers), as Music's EQ draws. */
function curve(points: [number, number][]): string {
  if (points.length < 2) return '';
  let d = `M ${points[0]![0]} ${points[0]![1]}`;
  for (let i = 0; i < points.length - 1; i++) {
    const p0 = points[i - 1] ?? points[i]!;
    const p1 = points[i]!;
    const p2 = points[i + 1]!;
    const p3 = points[i + 2] ?? p2;
    const c1 = [p1[0] + (p2[0] - p0[0]) / 6, p1[1] + (p2[1] - p0[1]) / 6];
    const c2 = [p2[0] - (p3[0] - p1[0]) / 6, p2[1] - (p3[1] - p1[1]) / 6];
    d += ` C ${c1[0]} ${c1[1]}, ${c2[0]} ${c2[1]}, ${p2[0]} ${p2[1]}`;
  }
  return d;
}

function Equalizer() {
  const s = useSound();
  const height = 180;
  const y = (db: number) => height / 2 - (db / 12) * (height / 2 - 12);
  const columns = EQ_BANDS.length;
  const points = s.bands.map((db, i) => [((i + 0.5) / columns) * 1000, y(s.eqOn ? db : 0)] as [number, number]);

  return (
    <div className="eq-panel relative px-4 pt-4 pb-3" data-on={s.eqOn || undefined}>
      <div className="relative" style={{ height }}>
        {/* the 0 dB line and ±6/±12 guides */}
        <svg className="pointer-events-none absolute inset-0 h-full w-full" viewBox={`0 0 1000 ${height}`} preserveAspectRatio="none" aria-hidden>
          {[12, 6, 0, -6, -12].map((db) => (
            <line key={db} x1="0" x2="1000" y1={y(db)} y2={y(db)} className={db === 0 ? 'eq-zero' : 'eq-guide'} vectorEffect="non-scaling-stroke" />
          ))}
          <path d={`${curve(points)} L 1000 ${height} L 0 ${height} Z`} className="eq-fill" />
          <path d={curve(points)} className="eq-curve" vectorEffect="non-scaling-stroke" />
        </svg>
        <div className="absolute inset-0 grid" style={{ gridTemplateColumns: `repeat(${columns}, 1fr)` }}>
          {EQ_BANDS.map((hz, i) => (
            <div key={hz} className="relative grid place-items-center">
              <input
                type="range"
                min={-12}
                max={12}
                step={0.5}
                value={s.bands[i] ?? 0}
                aria-label={`${label(hz)} Hz`}
                onChange={(e) => s.setBand(i, Number(e.currentTarget.value))}
                onDoubleClick={() => s.setBand(i, 0)}
                className="eq-slider"
                style={{ height: height - 12 }}
              />
            </div>
          ))}
        </div>
      </div>
      <div className="mt-2 grid type-caption-2 text-secondary" style={{ gridTemplateColumns: `repeat(${columns}, 1fr)` }}>
        {EQ_BANDS.map((hz, i) => (
          <div key={hz} className="flex flex-col items-center gap-0.5 tabular-nums">
            <span>{label(hz)}</span>
            <span className="text-tertiary">{(s.bands[i] ?? 0) > 0 ? '+' : ''}{s.bands[i] ?? 0}</span>
          </div>
        ))}
      </div>
    </div>
  );
}

/** Sound: the equalizer, Sound Check and stereo width. */
export default function SoundPage() {
  const s = useSound();
  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Sound" />
      <div className={settingsUi.body}>
        <h2 className={settingsUi.sectionHeader}>Equalizer</h2>
        <section className={settingsUi.group}>
          <Toggle label="Equalizer" checked={s.eqOn} onChange={s.setEq} />
          <label className={settingsUi.controlRow}>
            <span>Preset</span>
            <Select<string>
              label="Preset"
              value={s.preset}
              options={[
                ...Object.keys(EQ_PRESETS).map((name) => ({ value: name, label: name })),
                ...(s.preset === 'Custom' ? [{ value: 'Custom', label: 'Custom' }] : []),
              ]}
              onChange={(name) => name !== 'Custom' && s.setPreset(name)}
            />
          </label>
          <Equalizer />
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowText}>
              <span>Preamp</span>
              <span className={settingsUi.rowDetail}>Turn down to make room for boosts.</span>
            </span>
            <span className="flex items-center gap-3">
              <input
                type="range"
                min={-12}
                max={6}
                step={0.5}
                value={s.preamp}
                onChange={(e) => s.setPreamp(Number(e.currentTarget.value))}
                className="w-[180px] accent-(--keyColor)"
              />
              <span className="w-14 text-right type-body tabular-nums text-secondary">
                {s.preamp > 0 ? '+' : ''}
                {s.preamp} dB
              </span>
            </span>
          </label>
        </section>
        <p className={settingsUi.footer}>Double-click a band to set it back to 0. A limiter keeps boosts from clipping.</p>

        <h2 className={settingsUi.sectionHeader}>Enhancements</h2>
        <section className={settingsUi.group}>
          <Toggle
            label="Spatial Audio"
            detail="For headphones: puts the music in front of you, like speakers in a room, instead of inside your head."
            checked={s.spatial}
            onChange={s.setSpatial}
          />
          <Toggle
            label="Sound Check"
            detail="Plays every song at the same volume, using YouTube’s loudness measurement."
            checked={s.soundCheck}
            onChange={s.setSoundCheck}
          />
          <label className={settingsUi.controlRow}>
            <span className={settingsUi.rowText}>
              <span>Stereo Width</span>
              <span className={settingsUi.rowDetail}>Narrower toward mono, or wider than the recording.</span>
            </span>
            <span className="flex items-center gap-3">
              <input
                type="range"
                min={0}
                max={200}
                step={5}
                value={Math.round(s.width * 100)}
                onChange={(e) => s.setWidth(Number(e.currentTarget.value) / 100)}
                onDoubleClick={() => s.setWidth(1)}
                className="w-[180px] accent-(--keyColor)"
              />
              <span className="w-14 text-right type-body tabular-nums text-secondary">
                {s.width === 0 ? 'Mono' : `${Math.round(s.width * 100)}%`}
              </span>
            </span>
          </label>
        </section>

        <p className={settingsUi.footer}>
          Spatial Audio here is BitChord’s own headphone effect, not Dolby Atmos: YouTube Music streams stereo only, with no Atmos
          mixes to play.
        </p>

        <button className="mx-4 mt-5 inline-flex items-center gap-1.5 type-body-emphasized text-key" onClick={s.reset}>
          <RotateCcw size={14} strokeWidth={2.2} />
          Reset Sound Settings
        </button>
      </div>
    </div>
  );
}
