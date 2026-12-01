import { useMutation, useQuery } from '@tanstack/react-query';
import { ChevronDown, ChevronUp, Trash2 } from 'lucide-react';
import { useEffect, useState, type FormEvent } from 'react';
import { ConfirmDialog } from '@/components/ConfirmDialog';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { config } from '@/config';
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
