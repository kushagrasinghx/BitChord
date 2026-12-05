import { Check, RotateCcw } from 'lucide-react';
import { useEffect, useState, type ReactNode } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { desktop, type DesktopInfo, type DesktopPrefs, type WindowMaterial } from '@/lib/desktop';
import { gpuGlassSupported } from '@/shell/GlassRenderer';
import { ACCENTS, useAppearance, type Backdrop, type GlassTint } from '@/state/appearance';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

function Segmented<T extends string>({ value, options, onChange }: { value: T; options: { value: T; label: string }[]; onChange: (v: T) => void }) {
  return (
    <div className="inline-flex rounded-[9px] bg-segmented p-[2px]" role="radiogroup">
      {options.map((o) => (
        <button
          key={o.value}
          role="radio"
          aria-checked={value === o.value}
          className="rounded-[7px] px-3 py-[3px] whitespace-nowrap type-body-emphasized text-primary transition-[background-color,box-shadow] duration-150 aria-checked:bg-segmented-selected aria-checked:shadow-[0_1px_4px_rgb(0_0_0/0.2)]"
          onClick={() => onChange(o.value)}
        >
          {o.label}
        </button>
      ))}
    </div>
  );
}

function SliderRow({
  label,
  detail,
  value,
  min = 0,
  max = 100,
  unit = '%',
  onChange,
}: {
  label: string;
  detail?: string;
  value: number;
  min?: number;
  max?: number;
  unit?: string;
  onChange: (v: number) => void;
}) {
  return (
    <label className={`${settingsUi.controlRow} flex-wrap`}>
      <span className={settingsUi.rowText}>
        <span>{label}</span>
        {detail && <span className={settingsUi.rowDetail}>{detail}</span>}
      </span>
      <span className="flex items-center gap-3">
        <input
          type="range"
          min={min}
          max={max}
          value={value}
          onChange={(e) => onChange(Number(e.currentTarget.value))}
          className="w-[180px] accent-(--keyColor)"
        />
        <span className="w-11 text-right type-body tabular-nums text-secondary">
          {value}
          {unit}
        </span>
      </span>
    </label>
  );
}

function Row({ label, detail, children }: { label: string; detail?: string; children: ReactNode }) {
  return (
    <div className={settingsUi.controlRow}>
      <span className={settingsUi.rowText}>
        <span>{label}</span>
        {detail && <span className={settingsUi.rowDetail}>{detail}</span>}
      </span>
      {children}
    </div>
  );
}

/** A miniature of the shell, so changes read at a glance. */
function Preview() {
  return (
    <div className="relative mb-2 h-[150px] overflow-hidden rounded-[14px] bg-page">
      <div
        className="absolute inset-0 opacity-90"
        style={{
          background:
            'radial-gradient(45% 70% at 25% 35%, rgba(var(--keyColor-rgb), 0.95), transparent), radial-gradient(40% 60% at 80% 70%, #0a84ff, transparent), radial-gradient(35% 50% at 55% 15%, #bf5af2, transparent), radial-gradient(30% 50% at 45% 90%, #ffd60a, transparent)',
        }}
      />
      {/* Stripes for the glass to bend: refraction reads on straight lines. */}
      <div
        className="absolute inset-0 opacity-25"
        style={{ background: 'repeating-linear-gradient(90deg, #fff 0 2px, transparent 2px 22px)' }}
      />
      <div className="absolute top-3 bottom-3 left-3 w-[120px] glass-material rounded-[calc(var(--lg-radius)*0.7)] p-3">
        <div className="mb-2 h-2 w-14 rounded-full bg-primary/60" />
        <div className="mb-1.5 h-1.5 w-20 rounded-full bg-secondary" />
        <div className="mb-1.5 h-1.5 w-16 rounded-full bg-key" />
        <div className="h-1.5 w-18 rounded-full bg-secondary" />
      </div>
      <div className="glass-pill absolute right-6 bottom-4 left-[150px] flex h-10 items-center gap-3 rounded-pill px-4">
        <div className="size-6 rounded-artwork-sm bg-key" />
        <div className="h-1.5 flex-1 rounded-full bg-secondary" />
      </div>
    </div>
  );
}

/** Settings › Appearance. */
export default function AppearancePage() {
  const a = useAppearance();
  const [info, setInfo] = useState<DesktopInfo | null>(null);
  const [prefs, setPrefsState] = useState<DesktopPrefs | null>(null);

  useEffect(() => {
    void desktop?.info().then((i) => {
      setInfo(i);
      setPrefsState(i.prefs);
    });
  }, []);

  const setPrefs = (change: Partial<DesktopPrefs>) => void desktop?.setPrefs(change).then(setPrefsState);
  const liquid = a.style === 'liquid';

  const setBackdrop = (backdrop: Backdrop) => a.set({ backdrop });

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Appearance" />
      <div className={settingsUi.body}>
        <Preview />

        <h2 className={settingsUi.sectionHeader}>Style</h2>
        <section className={settingsUi.group}>
          <Row label="Look" detail="Liquid Glass turns the sidebar, panels, menus and player into refracting glass.">
            <Segmented
              value={a.style}
              options={[
                { value: 'classic', label: 'Classic' },
                { value: 'liquid', label: 'Liquid Glass' },
              ]}
              onChange={(style) => a.set({ style })}
            />
          </Row>
          {desktop && prefs && (
            <Row label="Theme">
              <Segmented
                value={prefs.theme}
                options={[
                  { value: 'system', label: 'Auto' },
                  { value: 'light', label: 'Light' },
                  { value: 'dark', label: 'Dark' },
                ]}
                onChange={(theme) => setPrefs({ theme })}
              />
            </Row>
          )}
          <div className={`${settingsUi.row} flex-wrap gap-3`}>
            <span>Accent Colour</span>
            <span className="flex flex-wrap items-center gap-2">
              {ACCENTS.map((c) => (
                <button
                  key={c.name}
                  title={c.name}
                  aria-label={c.name}
                  className="grid size-6 place-items-center rounded-full text-white shadow-[inset_0_0_0_1px_rgb(0_0_0/0.15)]"
                  style={{ background: c.value ?? '#fa233b' }}
                  onClick={() => a.set({ accent: c.value })}
                >
                  {a.accent === c.value && <Check size={14} strokeWidth={3} />}
                </button>
              ))}
              <label
                title="Custom"
                className="relative size-6 cursor-pointer overflow-hidden rounded-full bg-[conic-gradient(red,yellow,lime,cyan,blue,magenta,red)]"
              >
                <input
                  type="color"
                  className="absolute inset-0 cursor-pointer opacity-0"
                  value={a.accent ?? '#fa233b'}
                  onChange={(e) => a.set({ accent: e.currentTarget.value })}
                />
              </label>
            </span>
          </div>
        </section>

        {liquid && (
          <>
            <h2 className={settingsUi.sectionHeader}>Glass</h2>
            <section className={settingsUi.group}>
              {gpuGlassSupported() && a.backdrop !== 'desktop' && (
                <Row label="Renderer" detail="GPU draws real refracting glass with WebGL. CSS is lighter on older graphics.">
                  <Segmented
                    value={a.renderer}
                    options={[
                      { value: 'gpu', label: 'GPU' },
                      { value: 'css', label: 'CSS' },
                    ]}
                    onChange={(renderer) => a.set({ renderer })}
                  />
                </Row>
              )}
              <Row label="Tint">
                <Select<GlassTint>
                  label="Tint"
                  value={a.tint}
                  options={[
                    { value: 'clear', label: 'Clear' },
                    { value: 'frosted', label: 'Frosted' },
                    { value: 'tinted', label: 'Accent Tinted' },
                  ]}
                  onChange={(tint) => a.set({ tint })}
                />
              </Row>
              <SliderRow label="Transparency" value={a.transparency} onChange={(transparency) => a.set({ transparency })} />
              <SliderRow label="Blur" value={a.blur} max={40} unit="px" onChange={(blur) => a.set({ blur })} />
              <SliderRow
                label="Refraction"
                detail="How much the glass bends what’s behind it at its edges."
                value={a.refraction}
                onChange={(refraction) => a.set({ refraction })}
              />
              <SliderRow label="Edge Light" value={a.specular} onChange={(specular) => a.set({ specular })} />
              {a.renderer === 'gpu' && a.backdrop !== 'desktop' && (
                <SliderRow
                  label="Dispersion"
                  detail="Colour fringing where light bends at the glass edge."
                  value={a.dispersion}
                  onChange={(dispersion) => a.set({ dispersion })}
                />
              )}
              <Toggle
                label="Floating Sidebar"
                detail="The sidebar and side panel as rounded panes over the page."
                checked={a.floatingSidebar}
                onChange={(floatingSidebar) => a.set({ floatingSidebar })}
              />
            </section>

            <h2 className={settingsUi.sectionHeader}>Background</h2>
            <section className={settingsUi.group}>
              <Row label="Behind the Glass">
                <Select<Backdrop>
                  label="Behind the Glass"
                  value={a.backdrop}
                  options={[
                    { value: 'artwork', label: 'Artwork Glow' },
                    { value: 'mesh', label: 'Animated Mesh' },
                    ...(info?.materials ? [{ value: 'desktop' as const, label: 'Desktop (see-through)' }] : []),
                    { value: 'none', label: 'Plain' },
                  ]}
                  onChange={setBackdrop}
                />
              </Row>
              {a.backdrop !== 'none' && (
                <SliderRow label="Intensity" value={a.ambience} onChange={(ambience) => a.set({ ambience })} />
              )}
              {a.renderer === 'gpu' && (a.backdrop === 'artwork' || a.backdrop === 'mesh') && (
                <Toggle
                  label="Moving Background"
                  detail="The colours behind the glass drift slowly, as in Apple Music."
                  checked={a.animateBackdrop}
                  onChange={(animateBackdrop) => a.set({ animateBackdrop })}
                />
              )}
              {a.backdrop === 'desktop' && (
                <Row label="Window Material" detail="Windows 11 only.">
                  <Select<Exclude<WindowMaterial, 'none'>>
                    label="Window Material"
                    value={a.windowMaterial}
                    options={[
                      { value: 'acrylic', label: 'Acrylic' },
                      { value: 'mica', label: 'Mica' },
                      { value: 'tabbed', label: 'Mica Alt' },
                    ]}
                    onChange={(windowMaterial) => a.set({ windowMaterial })}
                  />
                </Row>
              )}
            </section>
          </>
        )}

        <h2 className={settingsUi.sectionHeader}>Layout</h2>
        <section className={settingsUi.group}>
          <SliderRow label="Corner Roundness" value={a.roundness} min={50} max={160} onChange={(roundness) => a.set({ roundness })} />
          {desktop && prefs && (
            <Row label="Interface Size">
              <Select<number>
                label="Interface Size"
                value={prefs.zoom}
                options={[0.8, 0.9, 1, 1.1, 1.2, 1.3].map((z) => ({ value: z, label: `${Math.round(z * 100)}%` }))}
                onChange={(zoom) => setPrefs({ zoom })}
              />
            </Row>
          )}
        </section>

        <button
          className="mx-4 mt-5 inline-flex items-center gap-1.5 type-body-emphasized text-key"
          onClick={() => {
            a.reset();
            if (desktop) setPrefs({ theme: 'system', zoom: 1 });
          }}
        >
          <RotateCcw size={14} /> Reset Appearance
        </button>
      </div>
    </div>
  );
}
