import { party, useParty } from '@/party/listenTogether';
import { Infinity as InfinityIcon, ListPlus, Moon, MoreHorizontal, ThumbsDown, ThumbsUp, X } from 'lucide-react';
import { useCallback, useEffect, useState } from 'react';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import { desktop } from '@/desktop';
import { Artwork } from '@/components/music/Artwork';
import { formatDuration } from '@/components/music/links';
import { addToPlaylist, createPlaylist } from '@/data/music/api';
import { useLibraryPlaylists } from '@/data/music/queries';
import { MOOD_OPTIONS, type EnergyArc } from '@/playback/mood/moodEngine';
import { autoplaySectionStart, upcomingUserQueueIndices, type QueueEntry } from '@/playback/queue/timeline';
import { SLEEP_PRESETS, cancelSleepTimer, formatCountdown, sleepAfterThisSong, startSleepTimer, useSleepTimer } from '@/playback/sleepTimer';
import { useTurnOnAutomix } from '@/shell/AutomixWarning';
import { CROSSFADE_CHOICES, usePlayer } from '@/state/player';
import { toast } from '@/state/toast';

// Circular buttons matching FullScreenPlayer's ♡ and ⋯ circles (key colour when AutoPlay is on).
const circleButton =
  'grid size-8 flex-none place-items-center rounded-full bg-quinary text-primary transition-colors duration-100 hover:bg-quaternary aria-pressed:text-key';
const list = 'flex flex-col';

/** A row: 55px, [art] 40px [title] 1fr [right] 40px, gap 12px, radius 6px; a key-colour line where a drag would drop. */
function Row({
  entry,
  at,
  onDragStart,
  onDropAt,
  dragging,
}: {
  entry: QueueEntry;
  at: number;
  onDragStart: (at: number) => void;
  onDropAt: (at: number) => void;
  dragging: boolean;
}) {
  const { jumpTo, removeAt, playNext, steerAutoplay } = usePlayer.getState();
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const [over, setOver] = useState(false);
  const close = useCallback(() => setAnchor(null), []);
  const { track } = entry;

  return (
    <li
      className="group/row relative grid h-[55px] grid-cols-[40px_minmax(0,1fr)_40px] items-center gap-x-3 rounded-row px-2.5 [contain:layout_style] [content-visibility:auto] [contain-intrinsic-size:auto_55px] hover:bg-quinary data-dragging:opacity-40 data-over:before:absolute data-over:before:inset-x-2.5 data-over:before:-top-px data-over:before:border-t-2 data-over:before:border-t-key"
      data-over={over || undefined}
      data-dragging={dragging || undefined}
      draggable
      onDragStart={(e) => {
        e.dataTransfer.effectAllowed = 'move';
        onDragStart(at);
      }}
      onDragOver={(e) => {
        e.preventDefault();
        setOver(true);
      }}
      onDragLeave={() => setOver(false)}
      onDrop={(e) => {
        e.preventDefault();
        setOver(false);
        onDropAt(at);
      }}
      onDoubleClick={() => jumpTo(at)}
    >
      <div className="relative size-10">
        <Artwork src={track.thumbnail} displayWidth={40} radius="var(--radius-artwork-small)" />
        {/* The × over the artwork's top-left, on hover. */}
        <button
          className="absolute -top-1.5 -left-1.5 hidden size-[22px] place-items-center rounded-full bg-thick-material text-primary shadow-[0_1px_3px_#0004] [backdrop-filter:blur(10px)] group-hover/row:grid"
          aria-label={`Remove ${track.title}`}
          onClick={() => removeAt(at)}
        >
          <X size={12} strokeWidth={3} />
        </button>
      </div>
      <button className="flex min-w-0 flex-col text-start" onClick={() => jumpTo(at)} aria-label={`Play ${track.title}`}>
        <span className="truncate type-body text-primary">{track.title}</span>
        <span className="truncate type-body text-secondary">{track.artists.map((a) => a.name).join(', ')}</span>
        {entry.tier === 'autoplay' && entry.reason && (
          <span className="truncate text-[10px] leading-tight text-secondary/75">{entry.reason}</span>
        )}
      </button>
      <div className="relative grid items-center justify-items-end">
        <span className="type-body tabular-nums text-secondary group-hover/row:invisible group-has-[[data-open]]/row:invisible">{formatDuration(track.durationSec)}</span>
        <div className="absolute inset-y-0 right-0 my-auto hidden items-center gap-0.5 group-hover/row:flex has-[[data-open]]:flex">
          {entry.tier === 'autoplay' && (
            <>
              <button
                className="grid size-6 cursor-pointer place-items-center rounded-full text-secondary transition-colors hover:bg-quaternary hover:text-primary"
                title="More like this"
                aria-label={`More like ${track.title}`}
                onClick={(e) => {
                  e.stopPropagation();
                  steerAutoplay('more', at);
                }}
              >
                <ThumbsUp size={13} />
              </button>
              <button
                className="grid size-6 cursor-pointer place-items-center rounded-full text-secondary transition-colors hover:bg-quaternary hover:text-primary"
                title="Less like this"
                aria-label={`Less like ${track.title}`}
                onClick={(e) => {
                  e.stopPropagation();
                  steerAutoplay('less', at);
                }}
              >
                <ThumbsDown size={13} />
              </button>
            </>
          )}
          <button
            className="grid size-7 cursor-pointer place-items-center rounded-full text-key data-open:grid"
            aria-label={`More options for ${track.title}`}
            aria-haspopup="menu"
            data-open={anchor !== null || undefined}
            onClick={(e) => setAnchor(anchor ? null : e.currentTarget)}
          >
            <MoreHorizontal size={16} />
          </button>
        </div>
      </div>
      {anchor && (
        <Menu anchor={anchor} onClose={close} label={track.title}>
          <MenuItem onSelect={() => (close(), jumpTo(at))}>Play Now</MenuItem>
          <MenuItem
            onSelect={() => {
              close();
              removeAt(at);
              playNext([track], entry.source);
            }}
          >
            Play Next
          </MenuItem>
          {entry.tier === 'autoplay' && (
            <>
              <MenuSeparator />
              <MenuItem onSelect={() => (close(), steerAutoplay('more', at))}>More like this</MenuItem>
              <MenuItem onSelect={() => (close(), steerAutoplay('less', at))}>Less like this</MenuItem>
            </>
          )}
          <MenuSeparator />
          <MenuItem destructive onSelect={() => (close(), removeAt(at))}>
            Remove from Up Next
          </MenuItem>
        </Menu>
      )}
    </li>
  );
}

const hasWindowControls = Boolean(desktop?.windowControls && desktop.platform !== 'darwin');

/** Apple's Up Next (report §7), over the three-tier queue: what's next, then AutoPlay's section. */
export function UpNext({ sidePanel = false }: { sidePanel?: boolean }) {
  const queue = usePlayer((s) => s.queue);
  const index = usePlayer((s) => s.index);
  const localAutoplay = usePlayer((s) => s.autoplay);
  // In a party AutoPlay is the party's setting (Autoplay.autoplayEnabledFor).
  const inParty = useParty((s) => !!s.code);
  const partyAutoplay = useParty((s) => s.playback.autoplayEnabled);
  const autoplay = inParty ? partyAutoplay : localAutoplay;
  const repeat = usePlayer((s) => s.repeat);
  const mood = usePlayer((s) => s.mood);
  const energyArc = usePlayer((s) => s.energyArc);
  const discoveryRatio = usePlayer((s) => s.discoveryRatio);
  const gemHunter = usePlayer((s) => s.gemHunter);
  const loudnessNormalization = usePlayer((s) => s.loudnessNormalization);
  const crossfadeSec = usePlayer((s) => s.crossfadeSec);
  const automix = usePlayer((s) => s.automix);
  const automixOutroMode = usePlayer((s) => s.automixOutroMode);
  const {
    clearUpNext,
    setAutoplay,
    setMood,
    setEnergyArc,
    setDiscoveryRatio,
    setGemHunter,
    setLoudnessNormalization,
    setCrossfade,
    setAutomixOutroMode,
    move,
  } = usePlayer.getState();
  const automixWarning = useTurnOnAutomix();
  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const [sleepAnchor, setSleepAnchor] = useState<HTMLElement | null>(null);
  const [saveOpen, setSaveOpen] = useState(false);
  const [newPlaylistTitle, setNewPlaylistTitle] = useState('');
  const [savingPlaylist, setSavingPlaylist] = useState(false);
  const [dragFrom, setDragFrom] = useState<number | null>(null);
  const close = useCallback(() => setAnchor(null), []);
  const closeSleep = useCallback(() => setSleepAnchor(null), []);

  const sleep = useSleepTimer();
  const [sleepNow, setSleepNow] = useState(() => Date.now());
  const sleepActive = sleep.endsAt !== null || sleep.afterTrack;
  useEffect(() => {
    if (sleep.endsAt === null) return;
    const id = setInterval(() => setSleepNow(Date.now()), 1000);
    return () => clearInterval(id);
  }, [sleep.endsAt]);

  const playlists = useLibraryPlaylists();
  const playableIds = queue
    .map((e) => e.track.videoId)
    .filter((id) => id && !id.startsWith('local:') && !id.startsWith('webdav:') && !id.startsWith('src:'));

  const handleCreatePlaylist = async () => {
    const title = newPlaylistTitle.trim() || `Queue · ${new Date().toLocaleDateString()}`;
    if (!playableIds.length || savingPlaylist) return;
    setSavingPlaylist(true);
    try {
      await createPlaylist(title, playableIds);
      toast(`Saved ${playableIds.length} songs to "${title}"`);
      setNewPlaylistTitle('');
      setSaveOpen(false);
    } catch (err) {
      toast(err instanceof Error ? err.message : 'Failed to save playlist');
    } finally {
      setSavingPlaylist(false);
    }
  };

  const handleAppendPlaylist = async (playlistId: string, title: string) => {
    if (!playableIds.length || savingPlaylist) return;
    setSavingPlaylist(true);
    try {
      await Promise.all(playableIds.map((vid) => addToPlaylist(playlistId, vid)));
      toast(`Added ${playableIds.length} songs to "${title}"`);
      setSaveOpen(false);
    } catch (err) {
      toast(err instanceof Error ? err.message : 'Failed to update playlist');
    } finally {
      setSavingPlaylist(false);
    }
  };

  const tiers = queue.map((e) => e.tier);
  const autoplayAt = autoplaySectionStart(tiers, index);
  const canClear = upcomingUserQueueIndices(tiers, index).length > 0;
  const upcoming = queue.map((entry, at) => ({ entry, at })).filter(({ at }) => at > index);
  const beforeAutoplay = upcoming.filter(({ at }) => at < autoplayAt);
  const afterAutoplay = upcoming.filter(({ at }) => at >= autoplayAt);
  const playingFrom = queue[index]?.source?.title;

  const rows = (items: typeof upcoming) =>
    items.map(({ entry, at }) => (
      <Row
        key={entry.entryId}
        entry={entry}
        at={at}
        dragging={dragFrom === at}
        onDragStart={setDragFrom}
        onDropAt={(to) => {
          if (dragFrom !== null) move(dragFrom, to);
          setDragFrom(null);
        }}
      />
    ));

  return (
    <>
      <div className={`flex items-center gap-2 px-5 pb-3 ${sidePanel && hasWindowControls ? 'pt-[52px]' : 'pt-[23px]'}`}>
        <div className="flex min-w-0 flex-1 flex-col gap-0.5">
          <div className="flex items-center gap-2">
            <h3 className="type-title-2-emphasized">Up Next</h3>
            {sleep.endsAt !== null && (
              <span className="rounded-pill bg-white/[0.12] px-2 py-0.5 type-caption-1 tabular-nums text-key">
                {formatCountdown(sleep.endsAt - sleepNow)}
              </span>
            )}
            {sleep.afterTrack && (
              <span className="rounded-pill bg-white/[0.12] px-2 py-0.5 type-caption-1 text-key">
                End of song
              </span>
            )}
          </div>
          {playingFrom && <p className="truncate type-callout text-secondary">Playing from {playingFrom}</p>}
        </div>
        {canClear && (
          <button className="mr-1 type-title-3 text-key" onClick={clearUpNext}>
            Clear
          </button>
        )}
        <button
          className={circleButton}
          aria-label="Sleep Timer"
          title="Sleep Timer"
          aria-haspopup="menu"
          aria-pressed={sleepActive}
          onClick={(e) => setSleepAnchor(sleepAnchor ? null : e.currentTarget)}
        >
          <Moon size={17} />
        </button>
        {sleepAnchor && (
          <Menu anchor={sleepAnchor} onClose={closeSleep} label="Sleep Timer">
            <MenuHeader>Sleep Timer</MenuHeader>
            {SLEEP_PRESETS.map((minutes) => (
              <MenuItem
                key={minutes}
                onSelect={() => {
                  closeSleep();
                  startSleepTimer(minutes);
                  toast(`Sleep timer set for ${minutes} min`);
                }}
              >
                {minutes} minutes
              </MenuItem>
            ))}
            <MenuItem
              checked={sleep.afterTrack}
              onSelect={() => {
                closeSleep();
                sleepAfterThisSong();
                toast('Playback will pause after this song');
              }}
            >
              After this song
            </MenuItem>
            {sleepActive && (
              <>
                <MenuSeparator />
                <MenuItem
                  destructive
                  onSelect={() => {
                    closeSleep();
                    cancelSleepTimer();
                    toast('Sleep timer cancelled');
                  }}
                >
                  Cancel Timer
                </MenuItem>
              </>
            )}
          </Menu>
        )}
        <button
          className={circleButton}
          aria-label="AutoPlay"
          title="AutoPlay: keep playing similar music when the queue ends"
          aria-pressed={autoplay}
          onClick={() => (inParty ? party.setAutoplay(!autoplay) : setAutoplay(!autoplay))}
        >
          <InfinityIcon size={18} strokeWidth={2.2} />
        </button>
        <button className={circleButton} aria-label="Playback options" aria-haspopup="menu" onClick={(e) => setAnchor(e.currentTarget)}>
          <MoreHorizontal size={18} />
        </button>
        {anchor && (
          <Menu anchor={anchor} onClose={close} label="Playback options">
            <MenuItem
              icon={<ListPlus size={15} />}
              disabled={playableIds.length === 0}
              onSelect={() => {
                close();
                setSaveOpen((v) => !v);
              }}
            >
              Save Queue as Playlist…
            </MenuItem>
            <MenuSeparator />
            <MenuHeader>Crossfade</MenuHeader>
            {CROSSFADE_CHOICES.map((seconds) => (
              <MenuItem key={seconds} checked={!automix && crossfadeSec === seconds} onSelect={() => (close(), setCrossfade(seconds))}>
                {seconds === 0 ? 'Off' : `${seconds} seconds`}
              </MenuItem>
            ))}
            <MenuItem checked={automix} onSelect={() => (close(), automixWarning.turnOn())}>
              Automix
            </MenuItem>
            <MenuSeparator />
            <MenuHeader>Audio</MenuHeader>
            <MenuItem
              checked={loudnessNormalization}
              onSelect={() => (close(), setLoudnessNormalization(!loudnessNormalization))}
            >
              Loudness Leveling
            </MenuItem>
          </Menu>
        )}
        {automixWarning.dialog}
      </div>

      {saveOpen && (
        <div className="mx-5 mb-3 rounded-[14px] border border-white/12 bg-white/[0.06] p-3">
          <div className="mb-2 flex items-center justify-between">
            <span className="type-subhead-emphasized text-primary">Save Queue ({playableIds.length} songs)</span>
            <button
              type="button"
              aria-label="Close save queue picker"
              onClick={() => setSaveOpen(false)}
              className="text-secondary hover:text-primary"
            >
              <X size={14} />
            </button>
          </div>
          <div className="flex gap-2">
            <input
              type="text"
              value={newPlaylistTitle}
              onChange={(e) => setNewPlaylistTitle(e.target.value)}
              placeholder={`Queue · ${new Date().toLocaleDateString()}`}
              className="h-8 min-w-0 flex-1 rounded-pill border border-white/12 bg-white/[0.06] px-3 type-footnote text-primary placeholder:text-tertiary focus:border-white/25 focus:outline-none"
            />
            <button
              type="button"
              disabled={savingPlaylist || playableIds.length === 0}
              onClick={() => void handleCreatePlaylist()}
              className="rounded-pill bg-pill-bg px-3 py-1 type-footnote font-medium text-pill disabled:opacity-50"
            >
              {savingPlaylist ? 'Saving…' : 'Create'}
            </button>
          </div>
          {playlists.data && playlists.data.length > 0 && (
            <div className="mt-2.5 flex max-h-28 flex-col gap-1 overflow-y-auto border-t border-white/8 pt-2">
              <span className="type-caption-1 text-secondary">Or add to existing playlist</span>
              {playlists.data.map((pl) => (
                <button
                  key={pl.id}
                  type="button"
                  disabled={savingPlaylist}
                  onClick={() => void handleAppendPlaylist(pl.id, pl.title)}
                  className="flex items-center justify-between rounded-[8px] px-2 py-1 text-left type-footnote text-primary hover:bg-white/[0.08] disabled:opacity-50"
                >
                  <span className="truncate">{pl.title}</span>
                  <span className="ml-2 flex-none text-secondary">+ Add</span>
                </button>
              ))}
            </div>
          )}
        </div>
      )}

      <div className="mx-5 mb-2.5 flex items-center gap-1 rounded-pill border border-white/[0.08] bg-white/[0.05] p-0.5 type-caption-1" role="group" aria-label="Transition mode">
        <button
          type="button"
          className={`flex-1 rounded-pill px-2.5 py-1 font-medium transition-colors ${automix ? 'bg-white/[0.14] text-primary shadow-xs' : 'text-secondary hover:text-primary'}`}
          aria-pressed={automix}
          onClick={() => automixWarning.turnOn()}
        >
          AutoMix
        </button>
        <button
          type="button"
          className={`flex-1 rounded-pill px-2.5 py-1 font-medium transition-colors ${!automix && crossfadeSec > 0 ? 'bg-white/[0.14] text-primary shadow-xs' : 'text-secondary hover:text-primary'}`}
          aria-pressed={!automix && crossfadeSec > 0}
          onClick={() => setCrossfade(crossfadeSec > 0 ? crossfadeSec : 6)}
        >
          Crossfade{!automix && crossfadeSec > 0 ? ` · ${crossfadeSec}s` : ''}
        </button>
        <button
          type="button"
          className={`flex-1 rounded-pill px-2.5 py-1 font-medium transition-colors ${!automix && crossfadeSec === 0 ? 'bg-white/[0.14] text-primary shadow-xs' : 'text-secondary hover:text-primary'}`}
          aria-pressed={!automix && crossfadeSec === 0}
          onClick={() => setCrossfade(0)}
        >
          Off
        </button>
      </div>

      {automix && (
        <div className="mx-5 mb-2.5 flex items-center gap-1 rounded-pill border border-white/[0.06] bg-white/[0.03] p-0.5 text-[11px]" role="group" aria-label="AutoMix outro style">
          {([
            { id: 'smart', label: 'Smart' },
            { id: 'full-outros', label: 'Full Outros' },
            { id: 'club-mix', label: 'Club Mix' },
          ] as const).map((option) => {
            const active = automixOutroMode === option.id;
            return (
              <button
                key={option.id}
                type="button"
                aria-pressed={active}
                onClick={() => setAutomixOutroMode(option.id)}
                className={`flex-1 rounded-pill px-2 py-0.5 font-medium transition-colors ${
                  active ? 'bg-white/[0.14] text-primary shadow-xs' : 'text-secondary hover:text-primary'
                }`}
              >
                {option.label}
              </button>
            );
          })}
        </div>
      )}

      {autoplay && !inParty && (
        <div className="mx-5 mb-2.5 flex flex-col gap-1.5">
          <div
            className="flex items-center gap-1.5 overflow-x-auto pb-0.5 type-caption-1 [scrollbar-width:none] [&::-webkit-scrollbar]:hidden"
            role="group"
            aria-label="AutoPlay mood"
          >
            {MOOD_OPTIONS.map((option) => {
              const selected = mood === option.id;
              return (
                <button
                  key={option.id}
                  type="button"
                  title={option.description}
                  aria-pressed={selected}
                  onClick={() => setMood(option.id)}
                  className={`flex-none rounded-pill border px-2.5 py-1 font-medium transition-colors ${
                    selected
                      ? 'border-white/[0.22] bg-white/[0.16] text-primary shadow-xs'
                      : 'border-white/[0.06] bg-white/[0.04] text-secondary hover:bg-white/[0.08] hover:text-primary'
                  }`}
                >
                  {option.label}
                </button>
              );
            })}
          </div>
          <div className="flex items-center justify-between gap-2 text-[11px] text-secondary">
            <div className="flex items-center gap-1" role="group" aria-label="Energy arc">
              {([
                { id: 'steady', label: 'Steady' },
                { id: 'build', label: 'Build' },
                { id: 'wind-down', label: 'Wind Down' },
              ] as { id: EnergyArc; label: string }[]).map((arc) => (
                <button
                  key={arc.id}
                  type="button"
                  aria-pressed={energyArc === arc.id}
                  onClick={() => setEnergyArc(arc.id)}
                  className={`rounded-pill px-2 py-0.5 transition-colors ${
                    energyArc === arc.id ? 'bg-white/[0.14] text-primary' : 'hover:text-primary'
                  }`}
                >
                  {arc.label}
                </button>
              ))}
            </div>
            <div className="flex items-center gap-1" role="group" aria-label="Discovery balance">
              {([
                { value: 0, label: 'Familiar' },
                { value: 0.2, label: 'Balanced' },
                { value: 0.5, label: 'Explore' },
              ] as const).map((tier) => {
                const active = !gemHunter && Math.abs(discoveryRatio - tier.value) < 0.05;
                return (
                  <button
                    key={tier.label}
                    type="button"
                    aria-pressed={active}
                    onClick={() => {
                      setGemHunter(false);
                      setDiscoveryRatio(tier.value);
                    }}
                    className={`rounded-pill px-2 py-0.5 transition-colors ${
                      active ? 'bg-white/[0.14] text-primary' : 'hover:text-primary'
                    }`}
                  >
                    {tier.label}
                  </button>
                );
              })}
              <button
                type="button"
                title="Gem Hunter: surface underrated (<250K plays) & underground tracks early"
                aria-pressed={gemHunter}
                onClick={() => setGemHunter(!gemHunter)}
                className={`rounded-pill px-2 py-0.5 transition-colors ${
                  gemHunter ? 'bg-white/[0.14] text-key' : 'hover:text-primary'
                }`}
              >
                Gems
              </button>
            </div>
          </div>
        </div>
      )}

      {upcoming.length === 0 ? (
        <div className="flex flex-1 flex-col items-center justify-center gap-3 px-6 pb-20 text-center type-callout text-secondary">
          <p className="type-callout-emphasized">Nothing in Up Next</p>
          <p>
            {autoplay && repeat === 'off' && index >= 0
              ? 'AutoPlay is finding similar music.'
              : 'Songs you play next appear here.'}
          </p>
        </div>
      ) : (
        <div className="min-h-0 flex-1 overflow-y-auto overscroll-contain px-2.5 pb-[120px] [scrollbar-width:thin]">
          <ol className={list}>{rows(beforeAutoplay)}</ol>
          {afterAutoplay.length > 0 && (
            <>
              <h4 className="mx-2.5 mt-[18px] mb-0.5 flex items-center gap-1.5 type-callout-emphasized">
                <InfinityIcon size={14} strokeWidth={2.4} /> AutoPlay
              </h4>
              <p className="mx-2.5 mb-2 type-callout text-secondary">Similar music, from YouTube Music’s radio.</p>
              <ol className={list}>{rows(afterAutoplay)}</ol>
            </>
          )}
        </div>
      )}
    </>
  );
}
