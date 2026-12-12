import { useMutation, useQuery } from '@tanstack/react-query';
import {
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Download,
  ExternalLink,
  FolderGit2,
  Plus,
  RefreshCw,
  Search,
  ShieldCheck,
  SlidersHorizontal,
  Store,
  Terminal,
  Trash2,
  Upload,
} from 'lucide-react';
import { useEffect, useMemo, useRef, useState } from 'react';
import { ConfirmDialog } from '@/components/ConfirmDialog';
import { Dialog, DialogButton, dialogField } from '@/components/Dialog';
import { toast } from '@/state/toast';
import { PageHeader } from '@/components/PageHeader';
import { Select } from '@/components/Select';
import { config } from '@/config';
import { getBridge } from '@/extension/bridge';
import { useParty } from '@/party/listenTogether';
import {
  compareVersions,
  parseExtensionPackage,
  useAddonRegistry,
  type AddonCapability,
  type RegistryExtension,
} from '@/addons/registry';
import {
  addonName,
  addonsEditor,
  checkHealth,
  DEFAULT_LENGTH_SLACK_SEC,
  duplicateOf,
  ensureAddonsLoaded,
  identifyAddon,
  MAX_LENGTH_SLACK_SEC,
  MIN_LENGTH_SLACK_SEC,
  useAddons,
  type AddonConfig,
  type AddonHealth,
} from '@/addons/store';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

/** The phone's "Track length tolerance" slider, as a menu: 0 to 10 seconds. */
const SLACK_CHOICES = Array.from({ length: MAX_LENGTH_SLACK_SEC - MIN_LENGTH_SLACK_SEC + 1 }, (_, i) => {
  const sec = MIN_LENGTH_SLACK_SEC + i;
  return { value: sec, label: `${sec} s${sec === DEFAULT_LENGTH_SLACK_SEC ? ' (default)' : ''}` };
});

type AddonsTab = 'installed' | 'store' | 'repos';
const CAPABILITY_FILTERS: ('all' | AddonCapability)[] = ['all', 'stream', 'search', 'metadata', 'lyrics', 'server'];

/** Addons (the phone's Sources screen, for addons): add, test, order, switch off, pick a quality, browse Extension Store. */
export default function AddonsPage() {
  const loaded = useAddons((s) => s.loaded);
  const sources = useAddons((s) => s.sources);
  const playFromAddons = useAddons((s) => s.playFromAddons);
  const setPlayFromAddons = useAddons((s) => s.setPlayFromAddons);
  const directSourceStream = useAddons((s) => s.directSourceStream);
  const setDirectSourceStream = useAddons((s) => s.setDirectSourceStream);
  const lengthSlackSec = useAddons((s) => s.lengthSlackSec);
  const setLengthSlackSec = useAddons((s) => s.setLengthSlackSec);
  const inParty = useParty((s) => !!s.code);

  const repos = useAddonRegistry((s) => s.repos);
  const [tab, setTab] = useState<AddonsTab>('installed');
  const allExtensions = useMemo(() => repos.flatMap((r) => r.extensions.map((ext) => ({ ext, repoName: r.name }))), [repos]);

  useEffect(() => void ensureAddonsLoaded(), []);

  if (!config.desktop) {
    return (
      <div className={settingsUi.centered}>
        <PageHeader title="Addons" back fallback="/settings" />
        <p className={`${settingsUi.footer} mt-5`}>Addons are available in the BitChord desktop app and the Android app.</p>
      </div>
    );
  }

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Addons" back fallback="/settings" />
      <div className={settingsUi.body}>
        <div className="mb-5 flex flex-wrap gap-1.5 rounded-[12px] bg-quinary p-1 ring-1 ring-white/10" role="tablist" aria-label="Addon views">
          <button
            role="tab"
            aria-selected={tab === 'installed'}
            onClick={() => setTab('installed')}
            className={`flex flex-1 items-center justify-center gap-1.5 rounded-[9px] px-3 py-1.5 type-body-emphasized transition-colors ${
              tab === 'installed' ? 'bg-key-bg text-white shadow-sm' : 'text-secondary hover:text-primary'
            }`}
          >
            Installed ({sources.length})
          </button>
          <button
            role="tab"
            aria-selected={tab === 'store'}
            onClick={() => setTab('store')}
            className={`flex flex-1 items-center justify-center gap-1.5 rounded-[9px] px-3 py-1.5 type-body-emphasized transition-colors ${
              tab === 'store' ? 'bg-key-bg text-white shadow-sm' : 'text-secondary hover:text-primary'
            }`}
          >
            <Store size={14} />
            Extension Store ({allExtensions.length})
          </button>
          <button
            role="tab"
            aria-selected={tab === 'repos'}
            onClick={() => setTab('repos')}
            className={`flex flex-1 items-center justify-center gap-1.5 rounded-[9px] px-3 py-1.5 type-body-emphasized transition-colors ${
              tab === 'repos' ? 'bg-key-bg text-white shadow-sm' : 'text-secondary hover:text-primary'
            }`}
          >
            <FolderGit2 size={14} />
            Repositories ({repos.length})
          </button>
        </div>

        {tab === 'installed' && (
          <>
            <section className={settingsUi.group}>
              <Toggle
                label="Play From Addons"
                detail="When an addon has a song, play it from there, in the best quality it offers. YouTube Music plays the rest."
                checked={playFromAddons}
                onChange={setPlayFromAddons}
              />
              {/* Off for the length of a party, as on the phone: a sync must never wait on an addon. */}
              <Toggle
                label="Direct Source Stream"
                detail={
                  inParty
                    ? 'Off while you’re in a Listen Together party.'
                    : 'Wait for your addons before a song starts, so it plays from one from the first note. Off, a song starts on whichever answers first, and a better copy takes over mid-song.'
                }
                checked={directSourceStream && !inParty}
                onChange={setDirectSourceStream}
                disabled={inParty}
              />
              <div className={settingsUi.integrationPlain}>
                <span className={settingsUi.integrationName}>Track Length Tolerance</span>
                <Select<number>
                  value={lengthSlackSec}
                  options={SLACK_CHOICES}
                  onChange={setLengthSlackSec}
                  label="Track length tolerance"
                />
              </div>
            </section>
            <p className={settingsUi.footer}>
              How far an addon’s copy may run from the song’s length and still count as the same recording. Larger accepts more
              matches; smaller is stricter. The default is {DEFAULT_LENGTH_SLACK_SEC} seconds. When a song plays from YouTube, the
              addons keep looking, and a lossless copy, or one clearly better than YouTube’s, takes over. Upgrade Quality and Revert to
              Original in the song’s menu do it by hand.
            </p>

            <h2 className={settingsUi.sectionHeader}>Your Addons</h2>
            <section className={settingsUi.group}>
              {loaded && sources.map((source, i) => <AddonRow key={source.id} source={source} first={i === 0} last={i === sources.length - 1} />)}
              <AddAddon />
              <ImportExtensionPackage />
            </section>
            <p className={settingsUi.footer}>
              HTTP addons run on a server you connect, while installed .sflx / .spotiflac-ext JS extensions run inside BitChord’s local sandboxed extension runtime.
              Addons are asked in this order, before YouTube Music.
            </p>
          </>
        )}

        {tab === 'store' && <ExtensionStoreView extensions={allExtensions} onOpenRepos={() => setTab('repos')} />}
        {tab === 'repos' && <RepositoriesView />}
      </div>
    </div>
  );
}

function healthLine(health: AddonHealth | undefined, pending: boolean): { text: string; tone: string } {
  if (pending || !health) return { text: 'Checking…', tone: 'text-secondary' };
  if (health.kind === 'ok') {
    const latency = health.avgLatencyMs != null ? ` · ${health.avgLatencyMs}ms` : '';
    return { text: health.detail ? `Working · ${health.detail}${latency}` : `Working${latency}`, tone: 'text-secondary' };
  }
  if (health.kind === 'degraded') {
    return { text: `Degraded · ${health.reason}`, tone: 'text-amber-400' };
  }
  if (health.kind === 'cooldown') {
    const remSec = Math.max(1, Math.ceil((health.untilMs - Date.now()) / 1000));
    const rem = remSec >= 60 ? `${Math.ceil(remSec / 60)}m` : `${remSec}s`;
    return { text: `Cooldown (${rem}) · ${health.reason}`, tone: 'text-amber-400' };
  }
  if (health.kind === 'rejected') return { text: health.reason, tone: 'text-red' };
  return { text: `Not answering: ${health.reason}`, tone: 'text-secondary' };
}

function AddonRow({ source, first, last }: { source: AddonConfig; first: boolean; last: boolean }) {
  const [confirming, setConfirming] = useState(false);
  const [explainOutdated, setExplainOutdated] = useState(false);
  const [settingsOpen, setSettingsOpen] = useState(false);
  const localExtMatch = /^http:\/\/(?:127\.0\.0\.1:\d+|bitchord-ext\.local)\/ext\/([^/?#]+)/.exec(source.baseUrl);
  const localExtId = localExtMatch?.[1] ? decodeURIComponent(localExtMatch[1]) : null;
  const health = useQuery({
    queryKey: ['addons', 'health', source.id, source.baseUrl, source.pickedQuality],
    queryFn: () => checkHealth(source),
    staleTime: 60_000,
    enabled: source.enabled,
  });
  const line = source.enabled ? healthLine(health.data, health.isFetching) : { text: 'Off', tone: 'text-secondary' };
  const dot = !source.enabled
    ? 'bg-tertiary'
    : health.data?.kind === 'ok'
      ? 'bg-green'
      : health.data?.kind === 'degraded' || health.data?.kind === 'cooldown'
        ? 'bg-amber-400'
        : health.data?.kind === 'rejected'
          ? 'bg-red'
          : 'bg-tertiary';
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
          {source.bitchordAuth === false && !localExtId && (
            <button className={`${settingsUi.rowDetail} w-fit text-start underline-offset-2 hover:underline`} onClick={() => setExplainOutdated(true)}>
              Outdated addon
            </button>
          )}
          {localExtId && <span className={settingsUi.rowDetail}>Local JS sandbox extension</span>}
          {source.bitchordAuth === true && <span className={settingsUi.rowDetail}>Asks for BitChord verification</span>}
        </div>
      </div>
      <div className="flex flex-none items-center gap-1.5">
        {(() => {
          const qualityOpts = (source.qualityOptions ?? []).filter(
            (o): o is { value: string; label: string } => Boolean(o && typeof o === 'object' && o.value),
          );
          if (qualityOpts.length <= 1) return null;
          const firstVal = qualityOpts[0]!.value;
          const currentVal = qualityOpts.some((o) => o.value === source.pickedQuality) ? source.pickedQuality! : firstVal;
          return (
            <Select<string>
              label={`Quality for ${addonName(source)}`}
              value={currentVal}
              options={qualityOpts.map((o) => ({ value: o.value, label: o.label || o.value }))}
              onChange={(value) => addonsEditor.setPickedQuality(source.id, value === firstVal ? null : value)}
            />
          );
        })()}
        {localExtId && (
          <button
            className={iconButton}
            onClick={() => setSettingsOpen(true)}
            aria-label={`Settings for ${addonName(source)}`}
            title="Extension settings & tokens"
          >
            <SlidersHorizontal size={15} />
          </button>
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
      {settingsOpen && localExtId && (
        <ExtensionSettingsDialog
          extId={localExtId}
          name={addonName(source)}
          onClose={() => setSettingsOpen(false)}
        />
      )}
      {confirming && (
        <ConfirmDialog
          title={`Remove ${addonName(source)}?`}
          confirmLabel="Remove"
          onConfirm={() => {
            setConfirming(false);
            addonsEditor.remove(source.id);
            if (localExtId) {
              void getBridge()?.call('addon.uninstallPackage', { id: localExtId }).catch(() => {});
            }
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

function ExtensionSettingsDialog({ extId, name, onClose }: { extId: string; name: string; onClose: () => void }) {
  const [values, setValues] = useState<Record<string, string>>({});
  const [customKey, setCustomKey] = useState('');
  const [customVal, setCustomVal] = useState('');
  const [saving, setSaving] = useState(false);

  const settingsQuery = useQuery({
    queryKey: ['addons', 'pkg-settings', extId],
    queryFn: async () => {
      const bridge = getBridge();
      if (!bridge) throw new Error('Desktop bridge unavailable');
      return bridge.call('addon.getPackageSettings', { id: extId });
    },
  });

  useEffect(() => {
    if (!settingsQuery.data) return;
    const initial: Record<string, string> = {};
    for (const field of settingsQuery.data.schema) {
      const v = settingsQuery.data.values[field.key] ?? field.defaultValue ?? '';
      initial[field.key] = v === null || v === undefined ? '' : String(v);
    }
    for (const [k, v] of Object.entries(settingsQuery.data.values)) {
      if (!(k in initial) && v !== null && v !== undefined) initial[k] = String(v);
    }
    setValues(initial);
  }, [settingsQuery.data]);

  const handleSave = async () => {
    const bridge = getBridge();
    if (!bridge || saving) return;
    setSaving(true);
    try {
      const payload: Record<string, unknown> = { ...values };
      if (customKey.trim()) payload[customKey.trim()] = customVal;
      await bridge.call('addon.savePackageSettings', { id: extId, values: payload });
      toast(`Saved settings for ${name}`);
      onClose();
    } catch (err) {
      toast(err instanceof Error ? err.message : 'Failed to save extension settings');
    } finally {
      setSaving(false);
    }
  };

  const schema = settingsQuery.data?.schema ?? [];
  const extraKeys = Object.keys(values).filter((k) => !schema.some((s) => s.key === k));

  return (
    <Dialog
      title={`${name} Settings`}
      description="Configure tokens, API keys, or options stored locally in this extension’s sandboxed storage."
      onClose={onClose}
      onSubmit={() => void handleSave()}
      actions={
        <>
          <DialogButton onClick={onClose}>Cancel</DialogButton>
          <DialogButton tone="primary" type="submit" disabled={settingsQuery.isLoading || saving}>
            {saving ? 'Saving…' : 'Save'}
          </DialogButton>
        </>
      }
    >
      {settingsQuery.isLoading ? (
        <p className="type-callout text-secondary">Loading settings…</p>
      ) : settingsQuery.error ? (
        <p className="type-callout text-red">
          {settingsQuery.error instanceof Error ? settingsQuery.error.message : 'Failed to load settings'}
        </p>
      ) : (
        <div className="flex max-h-[340px] flex-col gap-3 overflow-y-auto pr-1">
          {schema.map((field) => (
            <label key={field.key} className="flex flex-col gap-1">
              <span className="type-callout-emphasized text-primary">{field.label}</span>
              {field.description && <span className="text-[11px] text-secondary">{field.description}</span>}
              {field.options && field.options.length > 0 ? (
                <select
                  className={dialogField}
                  value={values[field.key] ?? ''}
                  onChange={(e) => setValues((prev) => ({ ...prev, [field.key]: e.currentTarget.value }))}
                >
                  {field.options.map((opt) => (
                    <option key={opt.value} value={opt.value}>
                      {opt.label}
                    </option>
                  ))}
                </select>
              ) : (
                <input
                  className={dialogField}
                  type={field.secret ? 'password' : 'text'}
                  value={values[field.key] ?? ''}
                  placeholder={field.defaultValue !== undefined ? String(field.defaultValue) : `Enter ${field.key}`}
                  autoComplete="off"
                  spellCheck={false}
                  onChange={(e) => setValues((prev) => ({ ...prev, [field.key]: e.currentTarget.value }))}
                />
              )}
            </label>
          ))}
          {extraKeys.map((key) => (
            <label key={key} className="flex flex-col gap-1">
              <span className="type-callout-emphasized text-primary">{key}</span>
              <input
                className={dialogField}
                type={/token|secret|key|pass|cookie|auth/i.test(key) ? 'password' : 'text'}
                value={values[key] ?? ''}
                autoComplete="off"
                spellCheck={false}
                onChange={(e) => setValues((prev) => ({ ...prev, [key]: e.currentTarget.value }))}
              />
            </label>
          ))}
          <div className="mt-1 flex flex-col gap-1.5 border-t border-white/10 pt-2.5">
            <span className="text-[11px] font-medium text-secondary">Add custom setting / token</span>
            <div className="flex gap-2">
              <input
                className={dialogField}
                type="text"
                placeholder="Key (e.g. token)"
                value={customKey}
                onChange={(e) => setCustomKey(e.currentTarget.value)}
              />
              <input
                className={dialogField}
                type="password"
                placeholder="Value"
                value={customVal}
                onChange={(e) => setCustomVal(e.currentTarget.value)}
              />
            </div>
          </div>
        </div>
      )}
    </Dialog>
  );
}

const iconButton = 'grid size-7 place-items-center rounded-full text-secondary hover:bg-quaternary disabled:opacity-30 disabled:hover:bg-transparent';

/** The phone's "Add an addon" row: a popup asks for the URL and identifies the addon before saving it. */
function AddAddon() {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button className={`${settingsUi.row} w-full cursor-pointer gap-3 text-start`} onClick={() => setOpen(true)}>
        <span className="grid size-7 flex-none place-items-center rounded-full bg-key-bg text-white" aria-hidden="true">
          <Plus size={16} strokeWidth={2.4} />
        </span>
        <span className={settingsUi.rowText}>
          <span className="text-key">Add an Addon</span>
          <span className={settingsUi.rowDetail}>Point BitChord at an addon server you host or were given a link to</span>
        </span>
      </button>
      {open && <AddAddonDialog onClose={() => setOpen(false)} />}
    </>
  );
}

function AddAddonDialog({ onClose }: { onClose: () => void }) {
  const [url, setUrl] = useState('');
  const add = useMutation({
    mutationFn: async (raw: string) => {
      const duplicate = duplicateOf(raw);
      if (duplicate) throw new Error(`${addonName(duplicate)} already uses this address`);
      return identifyAddon(raw);
    },
    onSuccess: (source) => {
      addonsEditor.add(source);
      toast(`Added ${addonName(source)}`);
      onClose();
    },
  });
  const submit = () => {
    if (url.trim() && !add.isPending) add.mutate(url.trim());
  };
  return (
    <Dialog
      title="Add an Addon"
      description="Paste the addon’s URL, either its root or its manifest.json. BitChord reads what it can search and stream, then asks it for tracks over plain HTTP."
      onClose={onClose}
      onSubmit={submit}
      actions={
        <>
          <DialogButton onClick={onClose}>Cancel</DialogButton>
          <DialogButton tone="primary" type="submit" disabled={!url.trim() || add.isPending}>
            {add.isPending ? 'Checking…' : 'Add'}
          </DialogButton>
        </>
      }
    >
      <div className="flex flex-col gap-1.5">
        <input
          className={dialogField}
          type="url"
          placeholder="https://addon.example.com"
          value={url}
          spellCheck={false}
          autoComplete="off"
          autoFocus
          onChange={(e) => {
            setUrl(e.currentTarget.value);
            add.reset();
          }}
          aria-label="Addon URL"
          aria-invalid={!!add.error}
        />
        {add.error && <span className="type-callout text-red">{add.error.message}</span>}
      </div>
    </Dialog>
  );
}

function ImportExtensionPackage() {
  const fileRef = useRef<HTMLInputElement>(null);
  const installExtension = useAddonRegistry((s) => s.installExtension);
  const installArchiveFile = useAddonRegistry((s) => s.installArchiveFile);
  const [busy, setBusy] = useState(false);

  const onFileChange = async (e: React.ChangeEvent<HTMLInputElement>) => {
    const file = e.currentTarget.files?.[0];
    e.currentTarget.value = '';
    if (!file) return;
    setBusy(true);
    try {
      if (/\.(sflx|spotiflac-ext|zip)$/i.test(file.name)) {
        await installArchiveFile(file);
      } else {
        const text = await file.text();
        const ext = parseExtensionPackage(text);
        await installExtension(ext);
      }
    } catch (error) {
      toast(error instanceof Error ? error.message : 'Failed to import extension package');
    } finally {
      setBusy(false);
    }
  };

  return (
    <>
      <input
        ref={fileRef}
        type="file"
        accept=".sflx,.spotiflac-ext,.bitchord-ext,.zip,.json,application/json"
        className="hidden"
        onChange={(e) => void onFileChange(e)}
      />
      <button
        className={`${settingsUi.row} w-full cursor-pointer gap-3 text-start`}
        disabled={busy}
        onClick={() => fileRef.current?.click()}
      >
        <span className="grid size-7 flex-none place-items-center rounded-full bg-quaternary text-primary" aria-hidden="true">
          <Upload size={15} />
        </span>
        <span className={settingsUi.rowText}>
          <span>{busy ? 'Importing…' : 'Import Extension Package (.sflx / .spotiflac-ext / .bitchord-ext)'}</span>
          <span className={settingsUi.rowDetail}>Install a .sflx, .spotiflac-ext, or .bitchord-ext package from disk</span>
        </span>
      </button>
    </>
  );
}

function ExtensionStoreView({
  extensions,
  onOpenRepos,
}: {
  extensions: { ext: RegistryExtension; repoName: string }[];
  onOpenRepos: () => void;
}) {
  const [query, setQuery] = useState('');
  const [capability, setCapability] = useState<'all' | AddonCapability>('all');
  const [installingId, setInstallingId] = useState<string | null>(null);
  const [updatingAll, setUpdatingAll] = useState(false);
  const installExtension = useAddonRegistry((s) => s.installExtension);
  const sources = useAddons((s) => s.sources);

  const installedPackages = useQuery({
    queryKey: ['addons', 'packages'],
    queryFn: async () => {
      const bridge = getBridge();
      if (!bridge) return [];
      const res = await bridge.call('addon.listPackages', {});
      return res.packages;
    },
    staleTime: 10_000,
  });

  const installedVersionById = useMemo(() => {
    const map = new Map<string, string>();
    for (const pkg of installedPackages.data ?? []) {
      map.set(pkg.id.toLowerCase(), pkg.version);
    }
    return map;
  }, [installedPackages.data]);

  const updatable = useMemo(() => {
    const seen = new Set<string>();
    return extensions
      .filter(({ ext }) => {
        if (ext.runtime === 'python' || (!ext.baseUrl && !ext.downloadUrl)) return false;
        const idKey = ext.id.toLowerCase();
        if (seen.has(idKey)) return false;
        const currentVersion = installedVersionById.get(idKey);
        if (!currentVersion) return false;
        if (compareVersions(ext.version, currentVersion) > 0) {
          seen.add(idKey);
          return true;
        }
        return false;
      })
      .map(({ ext }) => ext);
  }, [extensions, installedVersionById]);

  const filtered = useMemo(() => {
    const q = query.trim().toLowerCase();
    return extensions.filter(({ ext }) => {
      if (capability !== 'all' && !ext.capabilities.includes(capability)) return false;
      if (!q) return true;
      return (
        ext.name.toLowerCase().includes(q) ||
        ext.author.toLowerCase().includes(q) ||
        ext.description.toLowerCase().includes(q) ||
        (ext.qualityTag?.toLowerCase().includes(q) ?? false)
      );
    });
  }, [extensions, query, capability]);

  const handleInstall = async (ext: RegistryExtension) => {
    setInstallingId(ext.id);
    try {
      await installExtension(ext);
      void installedPackages.refetch();
    } catch (error) {
      toast(error instanceof Error ? error.message : `Failed to install ${ext.name}`);
    } finally {
      setInstallingId(null);
    }
  };

  const handleUpdateAll = async () => {
    if (updatingAll || updatable.length === 0) return;
    setUpdatingAll(true);
    let updated = 0;
    try {
      for (const ext of updatable) {
        setInstallingId(ext.id);
        try {
          await installExtension(ext);
          updated++;
        } catch (error) {
          toast(error instanceof Error ? error.message : `Failed to update ${ext.name}`);
        }
      }
      if (updated > 0) {
        toast(`Updated ${updated} extension${updated === 1 ? '' : 's'}`);
        void installedPackages.refetch();
      }
    } finally {
      setInstallingId(null);
      setUpdatingAll(false);
    }
  };

  return (
    <div className="flex flex-col gap-4">
      <div className="flex items-center gap-2 rounded-[12px] bg-quinary px-3 py-2 ring-1 ring-white/10">
        <Search size={15} className="shrink-0 text-secondary" />
        <input
          type="search"
          value={query}
          onChange={(e) => setQuery(e.currentTarget.value)}
          placeholder="Search extensions by name, author, or audio quality…"
          className="min-w-0 flex-1 bg-transparent type-body text-primary outline-none placeholder:text-tertiary"
          aria-label="Search Extension Store"
        />
      </div>

      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap gap-1.5">
          {CAPABILITY_FILTERS.map((cap) => (
            <button
              key={cap}
              onClick={() => setCapability(cap)}
              className={`rounded-full px-3 py-1 type-callout-emphasized capitalize transition-colors ${
                capability === cap ? 'bg-key-bg text-white' : 'bg-quaternary text-secondary hover:text-primary'
              }`}
            >
              {cap === 'all' ? 'All' : cap}
            </button>
          ))}
        </div>
        {updatable.length > 0 && (
          <button
            className={settingsUi.primaryButton}
            disabled={updatingAll}
            onClick={() => void handleUpdateAll()}
          >
            <span className="inline-flex items-center gap-1.5">
              <RefreshCw size={13} className={updatingAll ? 'animate-spin' : ''} />
              {updatingAll ? 'Updating…' : `Update All (${updatable.length})`}
            </span>
          </button>
        )}
      </div>

      {extensions.length === 0 ? (
        <section className={`${settingsUi.group} p-5 text-center`}>
          <p className="type-title-3 text-primary">No community repositories connected yet</p>
          <p className="mt-1 type-callout text-secondary">
            Add a GitHub-hosted <code className="text-primary">registry.json</code> repository to browse and install lossless stream, metadata, and lyrics extensions.
          </p>
          <button className={`${settingsUi.primaryButton} mt-4`} onClick={onOpenRepos}>
            Add Repository
          </button>
        </section>
      ) : filtered.length === 0 ? (
        <section className={`${settingsUi.group} p-5 text-center`}>
          <p className="type-callout text-secondary">No extensions match “{query}”.</p>
        </section>
      ) : (
        <section className={settingsUi.group}>
          {filtered.map(({ ext, repoName }) => {
            const localBase = `http://bitchord-ext.local/ext/${encodeURIComponent(ext.id.toLowerCase())}`;
            const installed = ext.baseUrl
              ? duplicateOf(ext.baseUrl) ?? sources.find((s) => s.baseUrl === ext.baseUrl!.replace(/\/+$/, ''))
              : sources.find((s) => s.baseUrl === localBase || s.baseUrl.endsWith(`/ext/${encodeURIComponent(ext.id.toLowerCase())}`));
            const installedVersion = installedVersionById.get(ext.id.toLowerCase());
            const hasUpdate = installedVersion ? compareVersions(ext.version, installedVersion) > 0 : false;
            const canInstallInApp = ext.runtime !== 'python' && (Boolean(ext.baseUrl) || Boolean(ext.downloadUrl));
            const busy = installingId === ext.id;
            return (
              <div key={`${repoName}:${ext.id}`} className={`${settingsUi.row} flex-col items-stretch gap-2.5`}>
                <div className="flex items-start justify-between gap-3">
                  {ext.iconUrl && (
                    <img
                      src={ext.iconUrl}
                      alt=""
                      className="size-10 shrink-0 rounded-[10px] bg-quaternary object-cover ring-1 ring-white/10"
                      loading="lazy"
                    />
                  )}
                  <div className="min-w-0 flex-1">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="type-title-3-emphasized text-primary">{ext.name}</span>
                      <span className="rounded-full bg-quaternary px-2 py-0.5 text-[11px] font-medium text-secondary">v{ext.version}</span>
                      {hasUpdate && installedVersion && (
                        <span className="rounded-full bg-amber-400/15 px-2 py-0.5 text-[11px] font-medium text-amber-400">
                          v{installedVersion} → v{ext.version}
                        </span>
                      )}
                      <span className="rounded-full bg-white/8 px-2 py-0.5 text-[10px] font-medium uppercase tracking-wider text-secondary">
                        {ext.packageType === 'http' ? 'HTTP Addon' : ext.runtime === 'python' ? 'Python .sflx' : 'JS .sflx'}
                      </span>
                      {ext.verified && (
                        <span className="inline-flex items-center gap-1 rounded-full bg-green/15 px-2 py-0.5 text-[11px] font-medium text-green">
                          <ShieldCheck size={11} />
                          Verified
                        </span>
                      )}
                      {ext.qualityTag && (
                        <span className="rounded-full bg-key-bg/20 px-2 py-0.5 text-[11px] font-medium text-key">{ext.qualityTag}</span>
                      )}
                    </div>
                    <p className="mt-0.5 type-callout text-secondary">
                      {ext.author} · {repoName}
                    </p>
                    <p className="mt-1 type-body text-primary/90">{ext.description}</p>
                  </div>
                  {canInstallInApp ? (
                    <button
                      className={hasUpdate ? settingsUi.primaryButton : installed ? settingsUi.secondaryButton : settingsUi.primaryButton}
                      disabled={busy || updatingAll}
                      onClick={() => void handleInstall(ext)}
                    >
                      {busy ? (
                        'Installing…'
                      ) : installed ? (
                        <span className="inline-flex items-center gap-1">
                          <CheckCircle2 size={14} />
                          {hasUpdate ? 'Update' : 'Reinstall'}
                        </span>
                      ) : (
                        <span className="inline-flex items-center gap-1">
                          <Download size={14} />
                          Install
                        </span>
                      )}
                    </button>
                  ) : ext.downloadUrl ? (
                    <a
                      href={ext.downloadUrl}
                      target="_blank"
                      rel="noreferrer"
                      className={`${settingsUi.secondaryButton} inline-flex items-center gap-1`}
                    >
                      <Download size={14} />
                      Download
                    </a>
                  ) : null}
                </div>
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex flex-wrap gap-1">
                    {ext.capabilities.map((cap) => (
                      <span key={cap} className="rounded-[6px] bg-white/6 px-2 py-0.5 text-[11px] uppercase tracking-wider text-secondary">
                        {cap}
                      </span>
                    ))}
                  </div>
                  {ext.homepage && (
                    <a
                      href={ext.homepage}
                      target="_blank"
                      rel="noreferrer"
                      className="inline-flex items-center gap-1 text-[11px] text-secondary hover:text-primary"
                    >
                      Source <ExternalLink size={11} />
                    </a>
                  )}
                </div>
              </div>
            );
          })}
        </section>
      )}
    </div>
  );
}

function RepositoriesView() {
  const repos = useAddonRegistry((s) => s.repos);
  const busy = useAddonRegistry((s) => s.busy);
  const addRepository = useAddonRegistry((s) => s.addRepository);
  const refreshRepository = useAddonRegistry((s) => s.refreshRepository);
  const refreshAllRepositories = useAddonRegistry((s) => s.refreshAllRepositories);
  const removeRepository = useAddonRegistry((s) => s.removeRepository);
  const [repoUrl, setRepoUrl] = useState('');
  const [error, setError] = useState<string | null>(null);

  const handleAdd = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!repoUrl.trim() || busy) return;
    setError(null);
    try {
      const repo = await addRepository(repoUrl.trim());
      setRepoUrl('');
      toast(`Connected ${repo.name} (${repo.extensions.length} extensions)`);
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Failed to add repository');
    }
  };

  return (
    <div className="flex flex-col gap-4">
      <form onSubmit={(e) => void handleAdd(e)} className={`${settingsUi.group} flex flex-col gap-2 p-3.5`}>
        <div className="flex items-center gap-2">
          <input
            type="url"
            value={repoUrl}
            onChange={(e) => {
              setRepoUrl(e.currentTarget.value);
              setError(null);
            }}
            placeholder="https://raw.githubusercontent.com/<user>/<repo>/main/registry.json"
            className={settingsUi.inputWide}
            aria-label="Repository registry.json URL"
          />
          <button type="submit" className={settingsUi.primaryButton} disabled={!repoUrl.trim() || busy}>
            {busy ? 'Adding…' : 'Add'}
          </button>
        </div>
        {error && <p className="type-callout text-red">{error}</p>}
      </form>

      <div className="flex items-center justify-between px-1">
        <h2 className={settingsUi.sectionHeaderFirst}>Connected Repositories</h2>
        {repos.length > 0 && (
          <button
            onClick={() => void refreshAllRepositories()}
            disabled={busy}
            className="inline-flex items-center gap-1.5 type-callout-emphasized text-key hover:underline disabled:opacity-50"
          >
            <RefreshCw size={12} className={busy ? 'animate-spin' : ''} />
            Refresh All
          </button>
        )}
      </div>

      {repos.length === 0 ? (
        <section className={`${settingsUi.group} p-5 text-center`}>
          <p className="type-callout text-secondary">No repositories added yet. Paste any community registry.json URL above.</p>
        </section>
      ) : (
        <section className={settingsUi.group}>
          {repos.map((repo) => (
            <div key={repo.id} className={`${settingsUi.row} gap-3`}>
              <div className={settingsUi.rowText}>
                <span className="truncate text-primary">{repo.name}</span>
                <span className={`${settingsUi.rowDetail} truncate`}>{repo.url}</span>
                <span className={`${settingsUi.rowDetail} ${repo.error ? 'text-red' : ''}`}>
                  {repo.error
                    ? `Sync failed: ${repo.error}`
                    : `${repo.extensions.length} extension${repo.extensions.length === 1 ? '' : 's'} · Updated ${new Date(repo.lastFetchedAt).toLocaleTimeString()}`}
                </span>
              </div>
              <div className="flex flex-none items-center gap-1">
                <button
                  className={iconButton}
                  disabled={busy}
                  onClick={() => void refreshRepository(repo.id)}
                  aria-label={`Refresh ${repo.name}`}
                >
                  <RefreshCw size={14} />
                </button>
                <button
                  className={iconButton}
                  onClick={() => removeRepository(repo.id)}
                  aria-label={`Remove ${repo.name}`}
                >
                  <Trash2 size={15} />
                </button>
              </div>
            </div>
          ))}
        </section>
      )}

      <p className={settingsUi.footer}>
        Community repositories are JSON manifests (<code className="text-primary">{'{"name": "...", "extensions": [...]}'}</code>) hosted on GitHub or any HTTPS server. Extensions declare capabilities (<code className="text-primary">stream</code>, <code className="text-primary">search</code>, <code className="text-primary">metadata</code>, <code className="text-primary">lyrics</code>, <code className="text-primary">server</code>) and install in one click.
      </p>
      <LocalBridgeGuide />
    </div>
  );
}

function LocalBridgeGuide() {
  const [open, setOpen] = useState(false);
  return (
    <>
      <button
        type="button"
        onClick={() => setOpen(true)}
        className="inline-flex w-fit items-center gap-1.5 rounded-pill border border-white/12 bg-white/[0.05] px-3.5 py-1.5 type-callout-emphasized text-primary hover:bg-white/[0.1]"
      >
        <Terminal size={14} />
        <span>Local .sflx / .spotiflac-ext Bridge Guide</span>
      </button>
      {open && (
        <Dialog
          title="Local .sflx Sidecar Bridge"
          description="Run community .sflx or .spotiflac-ext packages locally and connect them to BitChord over loopback HTTP."
          onClose={() => setOpen(false)}
          actions={<DialogButton tone="primary" onClick={() => setOpen(false)}>Got it</DialogButton>}
        >
          <div className="flex flex-col gap-2.5 type-callout text-secondary">
            <p>1. Start your local sidecar bridge on <code className="text-primary">http://localhost:8787</code>.</p>
            <p>2. Expose <code className="text-primary">/manifest.json</code>, <code className="text-primary">/search</code>, and <code className="text-primary">/stream</code>.</p>
            <p>3. Go to <strong>Installed → Add an Addon</strong> and paste the local URL.</p>
          </div>
        </Dialog>
      )}
    </>
  );
}
