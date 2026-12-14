import { BarChart3, Clock, Disc3, Download, HeartHandshake, Music2, Sparkles, Trash2, Users } from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { PageHeader } from '@/components/PageHeader';
import { Artwork } from '@/components/music/Artwork';
import {
  clearListeningStats,
  computeStatsSummary,
  initListeningStats,
  useListeningStats,
  type StatsWindow,
} from '@/playback/listeningStats';
import { toast } from '@/state/toast';

const BUDGET_STORAGE_KEY = 'bitchord:singer-budget';

function loadBudgetConfig(): { amount: number; currency: 'INR' | 'USD' } {
  try {
    const raw = JSON.parse(localStorage.getItem(BUDGET_STORAGE_KEY) ?? '{}') as { amount?: number; currency?: string };
    const currency = raw.currency === 'USD' ? 'USD' : 'INR';
    const amount = typeof raw.amount === 'number' && Number.isFinite(raw.amount) && raw.amount >= 0 ? raw.amount : currency === 'INR' ? 199 : 5;
    return { amount, currency };
  } catch {
    return { amount: 199, currency: 'INR' };
  }
}

const WINDOWS: { value: StatsWindow; label: string }[] = [
  { value: '7d', label: '7 Days' },
  { value: '30d', label: '30 Days' },
  { value: 'all', label: 'All Time' },
];

function formatHour(hour: number | null): string {
  if (hour === null) return '—';
  const suffix = hour >= 12 ? 'PM' : 'AM';
  const h12 = hour % 12 || 12;
  return `${h12} ${suffix}`;
}

function downloadReplayCard(summary: ReturnType<typeof computeStatsSummary>, windowLabel: string) {
  const canvas = document.createElement('canvas');
  canvas.width = 1080;
  canvas.height = 1350;
  const ctx = canvas.getContext('2d');
  if (!ctx) return;

  const grad = ctx.createLinearGradient(0, 0, 1080, 1350);
  grad.addColorStop(0, '#141418');
  grad.addColorStop(0.55, '#2b121c');
  grad.addColorStop(1, '#0c0c10');
  ctx.fillStyle = grad;
  ctx.fillRect(0, 0, 1080, 1350);

  ctx.fillStyle = '#fa2d48';
  ctx.font = '700 34px -apple-system, BlinkMacSystemFont, sans-serif';
  ctx.fillText(`BITCHORD REPLAY · ${windowLabel.toUpperCase()}`, 80, 120);

  ctx.fillStyle = '#ffffff';
  ctx.font = '800 92px -apple-system, BlinkMacSystemFont, sans-serif';
  ctx.fillText(`${summary.totalMinutes} min`, 80, 260);
  ctx.fillStyle = '#a1a1aa';
  ctx.font = '500 36px -apple-system, BlinkMacSystemFont, sans-serif';
  ctx.fillText(`${summary.totalPlays} plays · ${summary.uniqueArtists} artists · ${summary.timePersona}`, 80, 320);

  ctx.fillStyle = '#fa2d48';
  ctx.font = '700 28px -apple-system, BlinkMacSystemFont, sans-serif';
  ctx.fillText('TOP ARTISTS', 80, 460);
  ctx.fillStyle = '#ffffff';
  ctx.font = '600 42px -apple-system, BlinkMacSystemFont, sans-serif';
  summary.topArtists.slice(0, 5).forEach((a, i) => {
    ctx.fillText(`${i + 1}. ${a.name} (${a.minutes}m)`, 80, 530 + i * 64);
  });

  ctx.fillStyle = '#fa2d48';
  ctx.font = '700 28px -apple-system, BlinkMacSystemFont, sans-serif';
  ctx.fillText('TOP SONGS', 80, 910);
  ctx.fillStyle = '#ffffff';
  ctx.font = '600 38px -apple-system, BlinkMacSystemFont, sans-serif';
  summary.topTracks.slice(0, 3).forEach((t, i) => {
    ctx.fillText(`${i + 1}. ${t.title} — ${t.artist}`, 80, 975 + i * 62);
  });

  ctx.fillStyle = '#71717a';
  ctx.font = '500 28px -apple-system, BlinkMacSystemFont, sans-serif';
  ctx.fillText('BitChord · Lossless Desktop Player', 80, 1260);

  const link = document.createElement('a');
  link.download = `bitchord-replay-${windowLabel.toLowerCase().replace(/\s+/g, '-')}.png`;
  link.href = canvas.toDataURL('image/png');
  link.click();
  toast('Saved Replay Milestone Card PNG');
}

export default function StatsPage() {
  const [window, setWindow] = useState<StatsWindow>('30d');
  const initialized = useListeningStats((s) => s.initialized);
  const events = useListeningStats((s) => s.events);

  useEffect(() => {
    if (!initialized) void initListeningStats();
  }, [initialized]);

  const summary = useMemo(() => computeStatsSummary(events, window), [events, window]);
  const maxHourMinutes = Math.max(1, ...summary.hourlyMinutes);
  const [budget, setBudget] = useState(loadBudgetConfig);

  const updateBudget = (next: { amount: number; currency: 'INR' | 'USD' }) => {
    setBudget(next);
    localStorage.setItem(BUDGET_STORAGE_KEY, JSON.stringify(next));
  };

  const artistSplits = useMemo(() => {
    if (!summary.topArtists.length || budget.amount <= 0) return [];
    const totalWeight = summary.topArtists.reduce((acc, a) => acc + Math.max(a.minutes, a.plays), 0);
    if (totalWeight <= 0) return [];
    return summary.topArtists.map((a) => {
      const weight = Math.max(a.minutes, a.plays);
      const share = weight / totalWeight;
      return { ...a, sharePct: Math.round(share * 100), payout: budget.amount * share };
    });
  }, [summary.topArtists, budget.amount]);

  return (
    <div className="mx-(--body-gutter) pb-16">
      <div className="flex flex-wrap items-center justify-between gap-3 pt-5 pb-4">
        <PageHeader title="Listening Stats" />
        <div className="flex flex-wrap items-center gap-2">
          <div className="inline-flex rounded-pill border border-white/12 bg-white/[0.05] p-1">
            {WINDOWS.map((w) => (
              <button
                key={w.value}
                type="button"
                className={`rounded-pill px-3 py-1 type-subhead-emphasized transition-colors ${
                  window === w.value ? 'bg-pill-bg text-pill' : 'text-secondary hover:text-primary'
                }`}
                onClick={() => setWindow(w.value)}
              >
                {w.label}
              </button>
            ))}
          </div>
          {summary.totalPlays > 0 && (
            <button
              type="button"
              className="inline-flex items-center gap-1.5 rounded-pill border border-key/40 bg-key/15 px-3 py-1.5 type-subhead-emphasized text-key hover:bg-key/25"
              onClick={() => downloadReplayCard(summary, WINDOWS.find((w) => w.value === window)?.label ?? 'Replay')}
              title="Download shareable Replay milestone PNG card"
            >
              <Download size={14} />
              <span>Share Card</span>
            </button>
          )}
          {events.length > 0 && (
            <button
              type="button"
              className="inline-flex items-center gap-1.5 rounded-pill border border-white/12 bg-white/[0.05] px-3 py-1.5 type-subhead-emphasized text-secondary hover:bg-white/[0.1] hover:text-primary"
              onClick={() => void clearListeningStats()}
              title="Reset local listening history"
            >
              <Trash2 size={14} />
              <span>Reset</span>
            </button>
          )}
        </div>
      </div>

      {/* Summary KPIs */}
      <div className="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <StatCard icon={<Clock size={18} />} label="Listening Time" value={`${summary.totalMinutes} min`} sub={`${summary.totalPlays} plays`} />
        <StatCard icon={<Music2 size={18} />} label="Unique Songs" value={String(summary.uniqueTracks)} sub="Tracks heard" />
        <StatCard icon={<Users size={18} />} label="Unique Artists" value={String(summary.uniqueArtists)} sub="Artists explored" />
        <StatCard
          icon={<Sparkles size={18} />}
          label="Listening Vibe"
          value={summary.timePersona}
          sub={`Peak at ${formatHour(summary.peakHour)}`}
        />
      </div>

      {/* Time-of-Day Breakdown */}
      <section className="mt-6 rounded-[18px] border border-white/10 bg-white/[0.04] p-5">
        <div className="mb-4 flex items-center justify-between">
          <div className="flex items-center gap-2">
            <BarChart3 size={18} className="text-secondary" />
            <h2 className="type-title-3-emphasized text-primary">Time of Day</h2>
          </div>
          <span className="type-caption-1 text-secondary">Minutes by hour</span>
        </div>
        <div className="grid h-32 grid-cols-24 items-end gap-1.5">
          {summary.hourlyMinutes.map((mins, hour) => {
            const pct = Math.max(4, Math.round((mins / maxHourMinutes) * 100));
            return (
              <div key={hour} className="group flex h-full flex-col items-center justify-end gap-1" title={`${formatHour(hour)}: ${mins} min`}>
                <div
                  className={`w-full rounded-t-[4px] transition-all ${
                    mins > 0 ? 'bg-key/80 group-hover:bg-key' : 'bg-white/[0.08]'
                  }`}
                  style={{ height: `${mins > 0 ? pct : 6}%` }}
                />
                {hour % 6 === 0 && <span className="type-caption-2 text-secondary">{hour}h</span>}
              </div>
            );
          })}
        </div>
      </section>

      {/* Top Artists & Top Tracks */}
      {summary.totalPlays === 0 ? (
        <div className="mt-8 rounded-[18px] border border-white/10 bg-white/[0.04] p-8 text-center">
          <Disc3 size={28} className="mx-auto mb-2 text-secondary" />
          <p className="type-title-3-emphasized text-primary">No listening data yet</p>
          <p className="mt-1 type-body-reduced text-secondary">Play songs for at least 10 seconds to build your personal Wrapped.</p>
        </div>
      ) : (
        <div className="mt-6 grid gap-6 lg:grid-cols-2">
          <section className="rounded-[18px] border border-white/10 bg-white/[0.04] p-5">
            <h2 className="mb-3 type-title-3-emphasized text-primary">Top Artists</h2>
            <ol className="flex flex-col gap-2.5">
              {summary.topArtists.map((artist, idx) => (
                <li key={artist.name} className="flex items-center justify-between gap-3 rounded-[10px] bg-white/[0.03] px-3 py-2">
                  <div className="flex min-w-0 items-center gap-3">
                    <span className="w-5 text-right type-callout-emphasized text-secondary">{idx + 1}</span>
                    <span className="truncate type-body-reduced text-primary">{artist.name}</span>
                  </div>
                  <span className="shrink-0 type-caption-1 text-secondary">
                    {artist.plays} {artist.plays === 1 ? 'play' : 'plays'} · {artist.minutes}m
                  </span>
                </li>
              ))}
            </ol>
          </section>

          <section className="rounded-[18px] border border-white/10 bg-white/[0.04] p-5">
            <h2 className="mb-3 type-title-3-emphasized text-primary">Top Songs</h2>
            <ol className="flex flex-col gap-2.5">
              {summary.topTracks.map((track, idx) => (
                <li key={track.videoId} className="flex items-center justify-between gap-3 rounded-[10px] bg-white/[0.03] px-3 py-2">
                  <div className="flex min-w-0 items-center gap-3">
                    <span className="w-5 text-right type-callout-emphasized text-secondary">{idx + 1}</span>
                    <Artwork src={track.artworkUrl} displayWidth={36} radius="6px" className="size-9 shrink-0" />
                    <div className="min-w-0">
                      <div className="truncate type-body-reduced text-primary">{track.title}</div>
                      <div className="truncate type-caption-1 text-secondary">{track.artist}</div>
                    </div>
                  </div>
                  <span className="shrink-0 type-caption-1 text-secondary">
                    {track.plays} {track.plays === 1 ? 'play' : 'plays'} · {track.minutes}m
                  </span>
                </li>
              ))}
            </ol>
          </section>
        </div>
      )}

      {/* Singer-First User-Centric Listening Budget */}
      <section className="mt-6 rounded-[18px] border border-white/10 bg-white/[0.04] p-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <div className="flex items-center gap-2">
              <HeartHandshake size={18} className="text-key" />
              <h2 className="type-title-3-emphasized text-primary">User-Centric Singer Budget</h2>
              <span className="rounded-full bg-green/15 px-2 py-0.5 text-[11px] font-medium text-green">
                100% Direct · 0% Platform Cut
              </span>
            </div>
            <p className="mt-1 type-caption-1 text-secondary">
              Unlike pro-rata streaming pools, your monthly budget splits strictly among the singers you actually listened to.
            </p>
          </div>
          <div className="flex items-center gap-2">
            <div className="inline-flex rounded-pill border border-white/12 bg-white/[0.05] p-0.5">
              {(['INR', 'USD'] as const).map((cur) => (
                <button
                  key={cur}
                  type="button"
                  onClick={() => updateBudget({ currency: cur, amount: cur === 'INR' ? 199 : 5 })}
                  className={`rounded-pill px-2.5 py-1 text-[11px] font-semibold transition-colors ${budget.currency === cur ? 'bg-pill-bg text-pill' : 'text-secondary hover:text-primary'}`}
                >
                  {cur === 'INR' ? '₹ INR' : '$ USD'}
                </button>
              ))}
            </div>
            <input
              type="number"
              min={0}
              step={budget.currency === 'INR' ? 50 : 1}
              value={budget.amount}
              onChange={(e) => updateBudget({ ...budget, amount: Math.max(0, Number(e.target.value) || 0) })}
              aria-label="Monthly singer budget"
              className="w-24 rounded-[10px] border border-white/12 bg-white/[0.06] px-2.5 py-1 text-right type-body-reduced tabular-nums text-primary outline-none focus:border-key"
            />
          </div>
        </div>
        {artistSplits.length > 0 ? (
          <div className="mt-4 grid gap-2 sm:grid-cols-2 lg:grid-cols-3">
            {artistSplits.map((artist) => (
              <div key={artist.name} className="flex items-center justify-between gap-3 rounded-[12px] bg-white/[0.03] px-3.5 py-2.5">
                <div className="min-w-0">
                  <div className="truncate type-body-reduced text-primary">{artist.name}</div>
                  <div className="type-caption-1 text-secondary">{artist.sharePct}% of your listening</div>
                </div>
                <span className="shrink-0 type-callout-emphasized tabular-nums text-key">
                  {budget.currency === 'INR' ? `₹${artist.payout.toFixed(0)}` : `$${artist.payout.toFixed(2)}`}
                </span>
              </div>
            ))}
          </div>
        ) : (
          <p className="mt-3 type-caption-1 text-secondary">Listen to songs in this window to see your direct singer payout breakdown.</p>
        )}
      </section>
    </div>
  );
}

function StatCard({ icon, label, value, sub }: { icon: React.ReactNode; label: string; value: string; sub: string }) {
  return (
    <div className="rounded-[16px] border border-white/10 bg-white/[0.04] p-4">
      <div className="flex items-center gap-2 text-secondary">
        {icon}
        <span className="type-caption-1">{label}</span>
      </div>
      <div className="mt-1.5 truncate type-title-2-emphasized text-primary">{value}</div>
      <div className="mt-0.5 type-caption-1 text-secondary">{sub}</div>
    </div>
  );
}
