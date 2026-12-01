import { useMutation, useQuery } from '@tanstack/react-query';
import { ChevronDown, ChevronUp, Trash2 } from 'lucide-react';
import { useEffect, useState, type FormEvent } from 'react';
import type { AddonAuthState } from '@bitchord/shared/bridge';
import { ConfirmDialog } from '@/components/ConfirmDialog';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { config } from '@/config';
import { getBridge } from '@/extension/bridge';
import { queryClient } from '@/lib/queryClient';
import { clearAddonLookups } from '@/addons/resolve';
import {
  addonName,
  addonsEditor,
  checkHealth,
  duplicateOf,
  ensureAddonsLoaded,
  identifyAddon,
  useAddons,
  type AddonConfig,
  type AddonHealth,
} from '@/addons/store';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

const authKey = ['addons', 'auth'] as const;

function useAddonAuth() {
  return useQuery({
    queryKey: authKey,
    queryFn: () => getBridge()!.call('addon.authState', {}),
    enabled: !!getBridge(),
    refetchInterval: 60_000,
  });
}

/** Addons (the phone's Sources screen, for addons): add, test, order, switch off, pick a quality. */
export default function AddonsPage() {
  const loaded = useAddons((s) => s.loaded);
  const sources = useAddons((s) => s.sources);
  const playFromAddons = useAddons((s) => s.playFromAddons);
  const setPlayFromAddons = useAddons((s) => s.setPlayFromAddons);
  useEffect(() => void ensureAddonsLoaded(), []);

  if (!config.desktop) {
    return (
      <div className={settingsUi.centered}>
        <PageHeader title="Addons" />
        <p className={`${settingsUi.footer} mt-5`}>Addons are available in the BitChord desktop app and the Android app.</p>
      </div>
    );
  }

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Addons" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <Toggle
            label="Play From Addons"
            detail="When an addon has a song, play it from there, in the best quality it offers. YouTube Music plays the rest."
            checked={playFromAddons}
            onChange={setPlayFromAddons}
          />
        </section>

        <h2 className={settingsUi.sectionHeader}>Your Addons</h2>
        <section className={settingsUi.group}>
          {loaded && sources.map((source, i) => <AddonRow key={source.id} source={source} first={i === 0} last={i === sources.length - 1} />)}
          <AddAddon />
        </section>
        <p className={settingsUi.footer}>
          An addon is a server you host or were given a link to. BitChord asks it for songs over plain HTTP; no code is downloaded or run.
          Addons are asked in this order, before YouTube Music.
        </p>

        <h2 className={settingsUi.sectionHeader}>Addon Verification</h2>
        <AccessCode />
      </div>
    </div>
  );
}

function healthLine(health: AddonHealth | undefined, pending: boolean): { text: string; tone: string } {
  if (pending || !health) return { text: 'Checking…', tone: 'text-secondary' };
  if (health.kind === 'ok') return { text: health.detail ? `Working · ${health.detail}` : 'Working', tone: 'text-secondary' };
  if (health.kind === 'rejected') return { text: health.reason, tone: 'text-red' };
  return { text: `Not answering: ${health.reason}`, tone: 'text-secondary' };
}

function AddonRow({ source, first, last }: { source: AddonConfig; first: boolean; last: boolean }) {
  const [confirming, setConfirming] = useState(false);
  const [explainOutdated, setExplainOutdated] = useState(false);
  const health = useQuery({
    queryKey: ['addons', 'health', source.id, source.baseUrl, source.pickedQuality],
    queryFn: () => checkHealth(source),
    staleTime: 60_000,
    enabled: source.enabled,
  });
  const line = source.enabled ? healthLine(health.data, health.isFetching) : { text: 'Off', tone: 'text-secondary' };
  const dot = !source.enabled ? 'bg-tertiary' : health.data?.kind === 'ok' ? 'bg-green' : health.data?.kind === 'rejected' ? 'bg-red' : 'bg-tertiary';
  let host = '';
  try {
    host = new URL(source.baseUrl).host;
  } catch {
    host = source.baseUrl;
  }

  return (
    <div className={`${settingsUi.row} flex-wrap gap-y-2`}>
      <div className="flex min-w-0 flex-1 items-start gap-3">
        <span className={`mt-[7px] size-2 flex-none rounded-full ${dot}`} aria-hidden />
        <div className={`${settingsUi.rowText} min-w-0`}>
          <span className="truncate">{addonName(source)}</span>
          <span className={`${settingsUi.rowDetail} truncate`}>{host}</span>
          <span className={`${settingsUi.rowDetail} ${line.tone}`}>{line.text}</span>
          {source.bitchordAuth === false && (
            <button className={`${settingsUi.rowDetail} w-fit text-start underline-offset-2 hover:underline`} onClick={() => setExplainOutdated(true)}>
              Outdated addon
            </button>
          )}
          {source.bitchordAuth === true && <span className={settingsUi.rowDetail}>Asks for BitChord verification</span>}
        </div>
      </div>
      <div className="flex flex-none items-center gap-1.5">
        {source.qualityOptions.length > 1 && (
          <Select<string>
            label={`Quality for ${addonName(source)}`}
            value={source.pickedQuality ?? source.qualityOptions[0]!.value}
            options={source.qualityOptions.map((o) => ({ value: o.value, label: o.label }))}
            onChange={(value) => addonsEditor.setPickedQuality(source.id, value === source.qualityOptions[0]!.value ? null : value)}
          />
        )}
        <button className={iconButton} disabled={first} onClick={() => addonsEditor.move(source.id, -1)} aria-label="Ask it earlier">
          <ChevronUp size={16} />
        </button>
        <button className={iconButton} disabled={last} onClick={() => addonsEditor.move(source.id, 1)} aria-label="Ask it later">
          <ChevronDown size={16} />
        </button>
        <button className={iconButton} onClick={() => setConfirming(true)} aria-label={`Remove ${addonName(source)}`}>
          <Trash2 size={15} />
        </button>
        <input
          type="checkbox"
          className={settingsUi.switch}
          checked={source.enabled}
          onChange={(e) => addonsEditor.setEnabled(source.id, e.currentTarget.checked)}
          aria-label={`Use ${addonName(source)}`}
        />
      </div>
      {confirming && (
        <ConfirmDialog
          title={`Remove ${addonName(source)}?`}
          confirmLabel="Remove"
          onConfirm={() => {
            setConfirming(false);
            addonsEditor.remove(source.id);
          }}
          onCancel={() => setConfirming(false)}
        >
          BitChord stops asking it for songs. You can add it again with its URL.
        </ConfirmDialog>
      )}
      {explainOutdated && (
        <ConfirmDialog title="Outdated addon" confirmLabel="OK" onConfirm={() => setExplainOutdated(false)} onCancel={() => setExplainOutdated(false)}>
          This addon is out of date. It still works, but ask its developer to update it by following the latest BitChord addon docs.
        </ConfirmDialog>
      )}
    </div>
  );
}

/** settingsUi.input, filling the row instead of its fixed 220px. */
const wideField = 'min-w-0 flex-1 rounded-[8px] border-0 bg-quaternary px-2.5 py-[5px] type-body text-primary';

const iconButton = 'grid size-7 place-items-center rounded-full text-secondary hover:bg-quaternary disabled:opacity-30 disabled:hover:bg-transparent';

/** The URL field: identifies what's there before saving, so a wrong URL is said while it's still on screen. */
function AddAddon() {
  const [url, setUrl] = useState('');
  const add = useMutation({
    mutationFn: async (raw: string) => {
      const duplicate = duplicateOf(raw);
      if (duplicate) throw new Error(`${addonName(duplicate)} already uses this address`);
      return identifyAddon(raw);
    },
    onSuccess: (source) => {
      addonsEditor.add(source);
      setUrl('');
    },
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (url.trim()) add.mutate(url.trim());
  };
  return (
    <form className={`${settingsUi.row} flex-col items-stretch gap-2`} onSubmit={submit}>
      <div className="flex items-center gap-3">
        <input
          className={wideField}
          type="url"
          placeholder="https://… addon or manifest.json URL"
          value={url}
          spellCheck={false}
          autoComplete="off"
          onChange={(e) => {
            setUrl(e.currentTarget.value);
            add.reset();
          }}
          aria-label="Addon URL"
        />
        <button type="submit" className={settingsUi.inlineButton} disabled={!url.trim() || add.isPending}>
          {add.isPending ? 'Checking…' : 'Add Addon'}
        </button>
      </div>
      {add.error && <span className={`${settingsUi.rowDetail} text-red`}>{add.error.message}</span>}
    </form>
  );
}

function authLine(state: AddonAuthState | undefined): string {
  if (!state) return 'Checking…';
  if (state.verified && state.expiresAt) return 'Verified';
  if (state.problem) return state.problem;
  return state.hasAccessCode ? 'Saved; verifies on the next addon that asks' : 'Not set';
}

/**
 * The desktop access code: what admits this computer to addons that ask for
 * BitChord verification (the phone proves itself with its secure hardware,
 * which a computer can't). Write-only: a saved code is never shown again.
 */
function AccessCode() {
  const auth = useAddonAuth();
  const [code, setCode] = useState('');
  const save = useMutation({
    mutationFn: (value: string | null) => getBridge()!.call('addon.setAccessCode', { code: value }, { timeoutMs: 45_000 }),
    onSuccess: (state) => {
      queryClient.setQueryData(authKey, state);
      setCode('');
      clearAddonLookups();
      void queryClient.invalidateQueries({ queryKey: ['addons', 'health'] });
    },
  });
  const state = auth.data;
  return (
    <>
      <section className={settingsUi.group}>
        <div className={settingsUi.integrationPlain}>
          <span className={settingsUi.integrationName}>Desktop Access Code</span>
          <span className={`${settingsUi.value} ${state?.problem && !state.verified ? 'text-red' : ''}`}>
            {state?.verified && <span className={settingsUi.dot} aria-hidden />}
            {authLine(state)}
            {state?.hasAccessCode && (
              <button className={settingsUi.inlineButton} disabled={save.isPending} onClick={() => save.mutate(null)}>
                Remove
              </button>
            )}
          </span>
        </div>
        <form
          className={`${settingsUi.row} gap-3`}
          onSubmit={(e) => {
            e.preventDefault();
            if (code.trim()) save.mutate(code.trim());
          }}
        >
          <input
            className={wideField}
            type="password"
            placeholder={state?.hasAccessCode ? 'Replace the saved code' : 'XXXXX-XXXXX-XXXXX-XXXXX-XXXXX'}
            value={code}
            autoComplete="off"
            spellCheck={false}
            onChange={(e) => setCode(e.currentTarget.value)}
            aria-label="Desktop access code"
          />
          <button type="submit" className={settingsUi.inlineButton} disabled={!code.trim() || save.isPending}>
            {save.isPending ? 'Verifying…' : 'Save'}
          </button>
        </form>
      </section>
      {save.error && <p className={`${settingsUi.footer} text-red`}>{save.error.message}</p>}
      <p className={settingsUi.footer}>
        Some addons only answer the official BitChord app. The phone proves that with its secure hardware; a computer can’t, so the
        desktop app needs an access code from BitChord. Addons that don’t ask for verification work without one.
      </p>
    </>
  );
}
