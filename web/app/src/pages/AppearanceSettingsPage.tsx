import { lazy, Suspense, useEffect, useState } from 'react';
import { AudioLines, ChevronRight, Gauge, Layers, Link2, Palette, PenTool, Quote, ShieldCheck, Type } from 'lucide-react';
import { config } from '@/config';
import { PageHeader } from '@/components/PageHeader';
import { useAppleSettings, type MotionQuality } from '@/data/apple/motionArt';
import {
  checkSignatureHealth,
  isValidSignatureApiUrl,
  normalizeSignatureApiUrl,
  useArtistSignatureSettings,
} from '@/data/artistSignature';
import { useExtension } from '@/extension/useExtension';
import { queryClient } from '@/lib/queryClient';
import { applyCustomFont, FONT_PRESETS, normalizeFontName } from '@/lib/customFont';
import { useLyricsSettings } from '@/lyrics/settings';
import { AppleMusicToggles, LyricSourcesAccess, Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';
import { useUi, type FullScreenTheme, type ThemePreference } from '@/state/ui';

const LyricsSettings = lazy(() => import('@/shell/LyricsSettings').then((m) => ({ default: m.LyricsSettings })));

const THEME_OPTIONS: { value: ThemePreference; label: string }[] = [
  { value: 'dark', label: 'Dark' },
  { value: 'system', label: 'System' },
  { value: 'light', label: 'Light' },
];

const FULLSCREEN_THEME_OPTIONS: { value: FullScreenTheme; label: string }[] = [
  { value: 'simple', label: 'Simple' },
  { value: 'glassy', label: 'Glassy' },
];

const MOTION_QUALITY_OPTIONS: { value: MotionQuality; label: string }[] = [
  { value: 'auto', label: 'Auto' },
  { value: 'high', label: 'High' },
  { value: 'low', label: 'Low' },
];

function SegmentedPills<T extends string>({
  label,
  value,
  options,
  onChange,
}: {
  label: string;
  value: T;
  options: { value: T; label: string }[];
  onChange: (value: T) => void;
}) {
  return (
    <div
      role="radiogroup"
      aria-label={label}
      className="inline-flex flex-none items-center gap-0.5 rounded-pill bg-quaternary p-[3px]"
    >
      {options.map((option) => {
        const active = value === option.value;
        return (
          <button
            key={option.value}
            type="button"
            role="radio"
            aria-checked={active}
            onClick={() => onChange(option.value)}
            className={`rounded-pill px-3 py-1 type-callout-emphasized transition-[background-color,color,box-shadow] duration-150 ${
              active
                ? 'bg-page text-primary shadow-[0_1px_4px_rgb(0_0_0/0.22)]'
                : 'text-secondary hover:text-primary'
            }`}
          >
            {option.label}
          </button>
        );
      })}
    </div>
  );
}

/** Artist Signatures toggle + inline API URL editor mirroring Android's SignatureApiEditor. */
function ArtistSignatureSettings() {
  const { enabled, apiUrl, setEnabled, setApiUrl } = useArtistSignatureSettings();
  const [draft, setDraft] = useState(apiUrl);
  const [busy, setBusy] = useState(false);
  const [status, setStatus] = useState<{ text: string; ok: boolean } | null>(null);

  useEffect(() => {
    setDraft(apiUrl);
  }, [apiUrl]);

  const verify = async (saveOnSuccess: boolean) => {
    const normalized = normalizeSignatureApiUrl(draft);
    if (!isValidSignatureApiUrl(normalized)) {
      setStatus({ text: 'Enter a valid http:// or https:// URL.', ok: false });
      return;
    }
    setBusy(true);
    setStatus(null);
    const ok = await checkSignatureHealth(normalized);
    setBusy(false);
    setStatus({
      text: ok ? 'Connected' : 'Could not reach the API at that URL',
      ok,
    });
    if (ok && saveOnSuccess) {
      setApiUrl(normalized);
      void queryClient.invalidateQueries({ queryKey: ['artist-signature'] });
    }
  };

  const removeUrl = () => {
    setApiUrl('');
    setDraft('');
    setStatus(null);
    void queryClient.invalidateQueries({ queryKey: ['artist-signature'] });
  };

  return (
    <>
      <Toggle
        label="Artist Signatures"
        detail="Shows a handwritten signature when Apple Music has no title logo."
        icon={<PenTool size={18} />}
        checked={enabled}
        onChange={setEnabled}
      />
      {enabled && (
        <div className="relative flex flex-col items-stretch gap-2 px-4 py-[11px] hairline-[16px]">
          <div className="flex items-center gap-2">
            <span className={settingsUi.rowIcon} aria-hidden="true"><Link2 size={18} /></span>
            <input
              type="url"
              value={draft}
              onChange={(e) => {
                setDraft(e.target.value);
                setStatus(null);
              }}
              onKeyDown={(e) => {
                if (e.key === 'Enter' && !busy && draft.trim()) void verify(true);
              }}
              placeholder="https://signatures.example.com"
              aria-label="Signature API URL"
              className={settingsUi.inputWide}
            />
            <div className="flex flex-none items-center gap-2">
              <button
                type="button"
                disabled={busy || !draft.trim()}
                onClick={() => void verify(false)}
                className={settingsUi.secondaryButton}
              >
                {busy ? 'Testing…' : 'Test'}
              </button>
              <button
                type="button"
                disabled={busy || !draft.trim()}
                onClick={() => void verify(true)}
                className={settingsUi.primaryButton}
              >
                Save
              </button>
              {apiUrl && (
                <button
                  type="button"
                  disabled={busy}
                  onClick={removeUrl}
                  className={`${settingsUi.secondaryButton} text-destructive!`}
                >
                  Remove
                </button>
              )}
            </div>
          </div>
          {status && (
            <p className={`pl-8 type-callout ${status.ok ? 'text-green' : 'text-destructive'}`}>
              {status.text}
            </p>
          )}
        </div>
      )}
    </>
  );
}

/** Custom font from Google Fonts: preset list, or any family name typed in. */
function FontSettings() {
  const fontFamily = useUi((s) => s.fontFamily);
  const setFontFamily = useUi((s) => s.setFontFamily);
  const [draft, setDraft] = useState(fontFamily);
  const [status, setStatus] = useState<{ text: string; ok: boolean } | null>(null);

  useEffect(() => {
    setDraft(fontFamily);
  }, [fontFamily]);

  const apply = async (raw: string) => {
    const name = (raw.trim() ? normalizeFontName(raw) : null) ?? '';
    if (raw.trim() && !name) {
      setStatus({ text: 'Enter a Google Fonts family name (letters and spaces).', ok: false });
      return;
    }
    const ok = await applyCustomFont(name || null);
    if (!ok) {
      setStatus({ text: `Couldn't load ${name} from Google Fonts — check the name and your connection.`, ok: false });
      return;
    }
    setFontFamily(name);
    setStatus({ text: name ? `Using ${name}` : 'Using Poppins (Default)', ok: true });
  };

  const isPreset = FONT_PRESETS.some((p) => p.value === fontFamily);
  return (
    <>
      <div className={`${settingsUi.row} gap-4`}>
        <span className={settingsUi.rowIcon} aria-hidden="true"><Type size={18} /></span>
        <span className={settingsUi.rowText}>
          <span>Font</span>
          <span className={settingsUi.rowDetail}>Any Google Fonts family, app-wide. Needs internet once to fetch it.</span>
        </span>
        <select
          value={fontFamily}
          onChange={(e) => void apply(e.target.value)}
          aria-label="Font"
          className={settingsUi.input}
        >
          {!isPreset && fontFamily && <option value={fontFamily}>{fontFamily}</option>}
          {FONT_PRESETS.map((preset) => (
            <option key={preset.label} value={preset.value}>
              {preset.label}
            </option>
          ))}
        </select>
      </div>
      <div className="relative flex flex-col items-stretch gap-2 px-4 py-[11px] hairline-[16px]">
        <div className="flex items-center gap-2">
          <span className={settingsUi.rowIcon} aria-hidden="true"><Type size={18} /></span>
          <input
            type="text"
            value={draft}
            onChange={(e) => {
              setDraft(e.target.value);
              setStatus(null);
            }}
            onKeyDown={(e) => {
              if (e.key === 'Enter' && draft.trim()) void apply(draft);
            }}
            placeholder="Custom font name (e.g. Playfair Display)"
            aria-label="Custom font name"
            className={settingsUi.inputWide}
          />
          <div className="flex flex-none items-center gap-2">
            {fontFamily && (
              <button type="button" disabled={!draft.trim()} onClick={() => void apply('')} className={settingsUi.secondaryButton}>
                Reset
              </button>
            )}
            <button
              type="button"
              disabled={!draft.trim() || draft.trim() === fontFamily}
              onClick={() => void apply(draft)}
              className={settingsUi.primaryButton}
            >
              Apply
            </button>
          </div>
        </div>
        {status && (
          <p className={`pl-8 type-callout ${status.ok ? 'text-secondary' : 'text-destructive'}`}>{status.text}</p>
        )}
      </div>
    </>
  );
}

/** Appearance: theme, artwork and lyric sources. */
export default function AppearanceSettingsPage() {
  const extension = useExtension();
  const present = extension.state === 'present';
  const [lyrics, setLyrics] = useState(false);
  const theme = useUi((s) => s.theme);
  const setTheme = useUi((s) => s.setTheme);
  const fullScreenTheme = useUi((s) => s.fullScreenTheme);
  const setFullScreenTheme = useUi((s) => s.setFullScreenTheme);
  const motion = useAppleSettings((s) => s.motion);
  const motionQuality = useAppleSettings((s) => s.motionQuality);
  const setMotionQuality = useAppleSettings((s) => s.setMotionQuality);
  const { preferSyllables, setPreferSyllables } = useLyricsSettings();

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Appearance" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <div className={`${settingsUi.row} gap-4`}>
            <span className={settingsUi.rowIcon} aria-hidden="true"><Palette size={18} /></span>
            <span className={settingsUi.rowLabel}>Theme</span>
            <SegmentedPills label="Theme" value={theme} options={THEME_OPTIONS} onChange={setTheme} />
          </div>
        </section>

        <section className={`${settingsUi.group} mt-3`}>
          <FontSettings />
        </section>

        <section className={`${settingsUi.group} mt-3`}>
          <AppleMusicToggles />
          {motion && (
            <div className={`${settingsUi.row} gap-4`}>
              <span className={settingsUi.rowIcon} aria-hidden="true"><Gauge size={18} /></span>
              <span className={settingsUi.rowText}>
                <span>Animated Artwork Quality</span>
                <span className={settingsUi.rowDetail}>Auto adjusts to your connection speed; High uses max quality with fallback.</span>
              </span>
              <SegmentedPills
                label="Animated Artwork Quality"
                value={motionQuality}
                options={MOTION_QUALITY_OPTIONS}
                onChange={setMotionQuality}
              />
            </div>
          )}
          <div className={`${settingsUi.row} gap-4`}>
            <span className={settingsUi.rowIcon} aria-hidden="true"><Layers size={18} /></span>
            <span className={settingsUi.rowLabel}>Full Screen Theme</span>
            <SegmentedPills
              label="Full Screen Theme"
              value={fullScreenTheme}
              options={FULLSCREEN_THEME_OPTIONS}
              onChange={setFullScreenTheme}
            />
          </div>
        </section>

        {!config.desktop && (
          <section className={`${settingsUi.group} mt-3`}>
            <div className={settingsUi.integration}>
              <span className={settingsUi.rowIcon} aria-hidden="true"><ShieldCheck size={18} /></span>
              <span className={settingsUi.integrationName}>Lyric Sources Access</span>
              {present ? <LyricSourcesAccess /> : <span className={settingsUi.value}>Needs the extension</span>}
            </div>
          </section>
        )}

        <section className={`${settingsUi.group} mt-3`}>
          <ArtistSignatureSettings />
          <button
            type="button"
            className={`${settingsUi.controlRow} w-full text-start`}
            onClick={() => setLyrics(true)}
          >
            <span className={settingsUi.rowIcon} aria-hidden="true"><Quote size={18} /></span>
            <span className={settingsUi.rowText}>
              <span>Lyric Sources</span>
              <span className={settingsUi.rowDetail}>Order and enabled providers</span>
            </span>
            <ChevronRight size={16} className={settingsUi.chevron} />
          </button>
        </section>

        <section className={`${settingsUi.group} mt-3`}>
          <Toggle
            label="Prefer syllable timing"
            detail="Keep looking past a line-timed answer for a word-timed one."
            icon={<AudioLines size={18} />}
            checked={preferSyllables}
            onChange={setPreferSyllables}
          />
        </section>
      </div>
      {lyrics && (
        <Suspense fallback={null}>
          <LyricsSettings onClose={() => setLyrics(false)} />
        </Suspense>
      )}
    </div>
  );
}
