import {
  Check,
  Copy,
  EyeOff,
  Loader2,
  Music2,
  Pencil,
  Play,
  Radio,
  RefreshCw,
  Search,
  UserPlus,
  Users,
  X,
} from 'lucide-react';
import { useMemo, useState } from 'react';
import type { SpotifyUserSummary } from '@bitchord/shared/bridge';
import { searchSpotifyUsers } from '@/data/spotify/api';
import { openSpotifySignIn, useSetSpotifyConnected } from '@/extension/useSpotifyAuth';
import { mergeFriendLists, useFriends } from '@/friends/friendsStore';
import { computeTasteMatch, extractOwnTasteSummary } from '@/friends/tasteMatch';
import type { FriendProfile } from '@/friends/types';
import { copyText } from '@/state/toast';
import { useUi } from '@/state/ui';

type ActivityFilter = 'all' | 'live' | 'spotify' | 'bitchord';

function formatRelativeTime(timestampMs: number): string {
  if (!timestampMs) return '';
  const diffSec = Math.max(0, Math.floor((Date.now() - timestampMs) / 1000));
  if (diffSec < 120) return 'Now';
  const diffMin = Math.floor(diffSec / 60);
  if (diffMin < 60) return `${diffMin}m ago`;
  const diffHr = Math.floor(diffMin / 60);
  if (diffHr < 24) return `${diffHr}h ago`;
  const diffDay = Math.floor(diffHr / 24);
  return `${diffDay}d ago`;
}

function FriendAvatar({ name, avatarUrl, live }: { name: string; avatarUrl: string | null; live: boolean }) {
  const initial = (name.trim()[0] ?? '?').toUpperCase();
  return (
    <div className="relative size-10 shrink-0">
      {avatarUrl ? (
        <img
          src={avatarUrl}
          alt={name}
          referrerPolicy="no-referrer"
          className="size-10 rounded-full object-cover ring-1 ring-white/15"
        />
      ) : (
        <div className="grid size-10 place-items-center rounded-full bg-white/12 text-[14px] font-bold text-primary ring-1 ring-white/15">
          {initial}
        </div>
      )}
      {live && (
        <span
          className="absolute right-0 bottom-0 size-2.5 rounded-full bg-emerald-400 ring-2 ring-[#18181c]"
          title="Listening now"
        />
      )}
    </div>
  );
}

function FriendRow({
  friend,
  matchScore,
  isMatching,
  onSelect,
  onPlay,
  onJoinParty,
}: {
  friend: FriendProfile;
  matchScore: number;
  isMatching: boolean;
  onSelect: () => void;
  onPlay: () => void;
  onJoinParty: (code: string) => void;
}) {
  const live = friend.isPlaying && friend.nowPlaying !== null;
  const ageLabel = friend.source === 'spotify' ? formatRelativeTime(friend.updatedAtMs) : live ? 'Now' : '';
  return (
    <div
      role="button"
      tabIndex={0}
      onClick={onSelect}
      onKeyDown={(e) => {
        if (e.key === 'Enter' || e.key === ' ') {
          e.preventDefault();
          onSelect();
        }
      }}
      className="group flex cursor-pointer items-center gap-3 rounded-xl px-2.5 py-2 transition-colors hover:bg-white/[0.06]"
    >
      <FriendAvatar name={friend.displayName} avatarUrl={friend.avatarUrl} live={live} />
      <div className="min-w-0 flex-1">
        <div className="flex items-center gap-1.5">
          <span className="truncate text-[13px] font-semibold text-primary">{friend.displayName}</span>
          {friend.source === 'spotify' ? (
            <span className="shrink-0 rounded-full bg-emerald-500/15 px-1.5 py-0.5 text-[10px] font-semibold text-emerald-300">
              Spotify
            </span>
          ) : (
            <span className="shrink-0 rounded-full bg-white/10 px-1.5 py-0.5 text-[10px] font-medium text-secondary">
              {matchScore}% match
            </span>
          )}
          {ageLabel && (
            <span className={`ml-auto shrink-0 text-[10px] font-medium ${live ? 'text-emerald-300' : 'text-tertiary'}`}>
              {ageLabel}
            </span>
          )}
        </div>
        {friend.nowPlaying ? (
          <>
            <p className="truncate text-[12px] text-secondary">
              <span className="text-primary/90">{friend.nowPlaying.title}</span>
              {friend.nowPlaying.artist ? ` · ${friend.nowPlaying.artist}` : ''}
            </p>
            {friend.spotifyContextName && (
              <p className="truncate text-[10px] text-tertiary">
                Playing from {friend.spotifyContextName}
              </p>
            )}
          </>
        ) : (
          <p className="truncate text-[12px] text-tertiary">Not sharing playback</p>
        )}
      </div>
      <div className="flex shrink-0 items-center gap-1">
        {friend.partyCode && (
          <button
            type="button"
            className="grid size-7 place-items-center rounded-full bg-indigo-500/20 text-indigo-300 transition-colors hover:bg-indigo-500/35 hover:text-white"
            title={`Join party ${friend.partyCode}`}
            aria-label={`Join ${friend.displayName}'s party`}
            onClick={(e) => {
              e.stopPropagation();
              onJoinParty(friend.partyCode!);
            }}
          >
            <Radio size={14} />
          </button>
        )}
        {friend.nowPlaying && (
          <button
            type="button"
            disabled={isMatching}
            className="grid size-7 place-items-center rounded-full bg-white/10 text-primary transition-colors hover:bg-white/20 disabled:opacity-60"
            title={`Play ${friend.nowPlaying.title}`}
            aria-label={`Play ${friend.nowPlaying.title}`}
            onClick={(e) => {
              e.stopPropagation();
              onPlay();
            }}
          >
            {isMatching ? <Loader2 size={13} className="animate-spin" /> : <Play size={13} fill="currentColor" />}
          </button>
        )}
      </div>
    </div>
  );
}

export function FriendsPanel() {
  const closeSidePanel = useUi((s) => s.closeSidePanel);
  const self = useFriends((s) => s.self);
  const friends = useFriends((s) => s.friends);
  const incoming = useFriends((s) => s.incoming);
  const spotifyFriends = useFriends((s) => s.spotifyFriends);
  const spotifyStatus = useFriends((s) => s.spotifyStatus);
  const spotifyProblem = useFriends((s) => s.spotifyProblem);
  const mutedSpotifyIds = useFriends((s) => s.mutedSpotifyIds);
  const playingFriendId = useFriends((s) => s.playingFriendId);
  const loading = useFriends((s) => s.loading);
  const shareActivity = useFriends((s) => s.shareActivity);
  const privateSession = useFriends((s) => s.privateSession);
  const connectSpotify = useSetSpotifyConnected();
  const {
    refreshFriends,
    addFriendByCode,
    acceptFriend,
    updateProfile,
    setShareActivity,
    setPrivateSession,
    setSelectedFriendId,
    setSelectedSpotifyProfileId,
    unmuteSpotifyFriend,
    playFriendTrack,
    joinFriendParty,
  } = useFriends.getState();

  const [codeInput, setCodeInput] = useState('');
  const [addFeedback, setAddFeedback] = useState<{ ok: boolean; text: string } | null>(null);
  const [editingProfile, setEditingProfile] = useState(false);
  const [draftName, setDraftName] = useState('');
  const [draftBio, setDraftBio] = useState('');
  const [filter, setFilter] = useState<ActivityFilter>('all');

  const [spotifyQuery, setSpotifyQuery] = useState('');
  const [searchingUsers, setSearchingUsers] = useState(false);
  const [userResults, setUserResults] = useState<SpotifyUserSummary[] | null>(null);
  const [userSearchError, setUserSearchError] = useState<string | null>(null);

  const ownSummary = useMemo(() => extractOwnTasteSummary(), [friends.length, self?.updatedAtMs]);
  const visibleSpotifyFriends = useMemo(() => {
    const muted = new Set(mutedSpotifyIds);
    return spotifyFriends.filter((f) => !muted.has(f.userId));
  }, [spotifyFriends, mutedSpotifyIds]);

  const mergedFriends = useMemo(
    () => mergeFriendLists(friends, visibleSpotifyFriends),
    [friends, visibleSpotifyFriends],
  );

  const filteredFriends = useMemo(() => {
    const base = (() => {
      switch (filter) {
        case 'live':
          return mergedFriends.filter((f) => f.isPlaying && f.nowPlaying !== null);
        case 'spotify':
          return mergedFriends.filter((f) => f.source === 'spotify');
        case 'bitchord':
          return mergedFriends.filter((f) => f.source === 'bitchord');
        default:
          return mergedFriends;
      }
    })();
    const q = spotifyQuery.trim().toLowerCase();
    if (!q) return base;
    return base.filter((f) => {
      const hay = [
        f.displayName,
        f.userId,
        f.friendCode,
        f.nowPlaying?.title,
        f.nowPlaying?.artist,
        f.spotifyContextName,
      ]
        .filter(Boolean)
        .join(' ')
        .toLowerCase();
      return hay.includes(q);
    });
  }, [mergedFriends, filter, spotifyQuery]);

  const handleAdd = async (e: React.FormEvent) => {
    e.preventDefault();
    if (!codeInput.trim()) return;
    const res = await addFriendByCode(codeInput);
    setAddFeedback({ ok: res.ok, text: res.message });
    if (res.ok) setCodeInput('');
  };

  const handleSpotifySearch = async (e: React.FormEvent) => {
    e.preventDefault();
    const q = spotifyQuery.trim();
    if (!q) {
      setUserResults(null);
      setUserSearchError(null);
      return;
    }
    setSearchingUsers(true);
    setUserSearchError(null);
    try {
      const hits = await searchSpotifyUsers(q);
      setUserResults(hits);
    } catch (err) {
      setUserResults([]);
      setUserSearchError(err instanceof Error ? err.message : 'Could not search Spotify profiles');
    } finally {
      setSearchingUsers(false);
    }
  };

  const startEdit = () => {
    setDraftName(self?.displayName ?? 'BitChord Listener');
    setDraftBio(self?.bio ?? '');
    setEditingProfile(true);
  };

  const saveEdit = async (e: React.FormEvent) => {
    e.preventDefault();
    await updateProfile({
      displayName: draftName.trim() || 'BitChord Listener',
      bio: draftBio.trim(),
    });
    setEditingProfile(false);
  };

  const showSpotifyBanner =
    spotifyStatus === 'signed_out' ||
    spotifyStatus === 'disconnected' ||
    spotifyStatus === 'error' ||
    spotifyStatus === 'unsupported';

  return (
    <div className="flex h-full flex-col overflow-hidden text-primary">
      <header className="flex items-center justify-between border-b border-white/10 px-4 py-3">
        <div className="flex items-center gap-2">
          <Users size={17} className="text-secondary" />
          <h2 className="text-[15px] font-bold tracking-[-0.01em]">Friends Listening</h2>
        </div>
        <div className="flex items-center gap-1">
          <button
            type="button"
            className="grid size-7 place-items-center rounded-full text-secondary hover:bg-white/10 hover:text-primary"
            aria-label="Refresh friends"
            onClick={() => void refreshFriends()}
          >
            <RefreshCw size={14} className={loading ? 'animate-spin' : ''} />
          </button>
          <button
            type="button"
            className="grid size-7 place-items-center rounded-full text-secondary hover:bg-white/10 hover:text-primary"
            aria-label="Close friends panel"
            onClick={closeSidePanel}
          >
            <X size={15} />
          </button>
        </div>
      </header>

      <div className="flex-1 space-y-4 overflow-y-auto px-3.5 py-3 [scrollbar-width:none]">
        {/* Self Profile & Privacy Card */}
        <section className="rounded-2xl border border-white/10 bg-white/[0.04] p-3">
          {editingProfile ? (
            <form onSubmit={(e) => void saveEdit(e)} className="space-y-2">
              <input
                type="text"
                value={draftName}
                onChange={(e) => setDraftName(e.target.value)}
                maxLength={60}
                placeholder="Your display name"
                className="w-full rounded-lg border border-white/15 bg-black/25 px-2.5 py-1.5 text-[13px] text-primary outline-none focus:border-white/35"
              />
              <input
                type="text"
                value={draftBio}
                onChange={(e) => setDraftBio(e.target.value)}
                maxLength={160}
                placeholder="Short bio or listening vibe…"
                className="w-full rounded-lg border border-white/15 bg-black/25 px-2.5 py-1.5 text-[12px] text-primary outline-none focus:border-white/35"
              />
              <div className="flex justify-end gap-1.5">
                <button
                  type="button"
                  onClick={() => setEditingProfile(false)}
                  className="rounded-lg px-2.5 py-1 text-[12px] text-secondary hover:bg-white/10"
                >
                  Cancel
                </button>
                <button
                  type="submit"
                  className="rounded-lg bg-white/15 px-2.5 py-1 text-[12px] font-semibold text-primary hover:bg-white/25"
                >
                  Save
                </button>
              </div>
            </form>
          ) : (
            <div className="flex items-start justify-between gap-2">
              <div className="min-w-0">
                <div className="flex items-center gap-1.5">
                  <span className="truncate text-[13px] font-semibold text-primary">
                    {self?.displayName ?? 'BitChord Listener'}
                  </span>
                  <button
                    type="button"
                    onClick={startEdit}
                    aria-label="Edit your profile"
                    className="rounded p-0.5 text-secondary hover:bg-white/10 hover:text-primary"
                  >
                    <Pencil size={12} />
                  </button>
                </div>
                {self?.bio ? (
                  <p className="mt-0.5 truncate text-[11px] text-secondary">{self.bio}</p>
                ) : null}
                <div className="mt-1.5 flex items-center gap-1.5">
                  <span className="rounded-md bg-white/10 px-2 py-0.5 font-mono text-[11px] font-semibold tracking-wider text-primary">
                    {self?.friendCode ?? 'Connecting…'}
                  </span>
                  {self?.friendCode && (
                    <button
                      type="button"
                      onClick={() => void copyText(self.friendCode, 'Friend code copied')}
                      className="grid size-6 place-items-center rounded-md text-secondary hover:bg-white/10 hover:text-primary"
                      aria-label="Copy your friend code"
                    >
                      <Copy size={12} />
                    </button>
                  )}
                </div>
              </div>
              {self?.moodTag && (
                <span className="shrink-0 rounded-full bg-white/10 px-2 py-0.5 text-[10px] font-medium text-secondary">
                  {self.moodTag}
                </span>
              )}
            </div>
          )}

          {self?.anthem && (
            <div className="mt-2.5 flex items-center gap-2 rounded-xl bg-black/20 px-2.5 py-1.5 text-[11px]">
              <Music2 size={12} className="shrink-0 text-secondary" />
              <span className="truncate text-secondary">
                Anthem: <strong className="text-primary">{self.anthem.title}</strong>
              </span>
            </div>
          )}

          <div className="mt-2.5 flex items-center gap-2 border-t border-white/10 pt-2.5">
            <button
              type="button"
              onClick={() => void setShareActivity(!shareActivity)}
              className={`flex-1 rounded-lg px-2 py-1 text-[11px] font-medium transition-colors ${
                shareActivity ? 'bg-emerald-500/20 text-emerald-200' : 'bg-white/5 text-secondary'
              }`}
            >
              {shareActivity ? 'Sharing On' : 'Sharing Off'}
            </button>
            <button
              type="button"
              onClick={() => void setPrivateSession(!privateSession)}
              className={`flex flex-1 items-center justify-center gap-1 rounded-lg px-2 py-1 text-[11px] font-medium transition-colors ${
                privateSession ? 'bg-amber-500/20 text-amber-200' : 'bg-white/5 text-secondary'
              }`}
            >
              <EyeOff size={11} />
              <span>{privateSession ? 'Private' : 'Public'}</span>
            </button>
          </div>
        </section>

        {/* Spotify Connection Banner */}
        {showSpotifyBanner && (
          <section className="rounded-2xl border border-emerald-400/20 bg-emerald-500/[0.08] p-3">
            <div className="flex items-center justify-between gap-2">
              <div className="min-w-0">
                <p className="text-[12px] font-semibold text-emerald-200">
                  {spotifyStatus === 'signed_out'
                    ? 'Sign in to Spotify'
                    : spotifyStatus === 'disconnected'
                      ? 'Spotify is disconnected'
                      : spotifyStatus === 'unsupported'
                        ? 'Update BitChord extension'
                        : 'Spotify activity unavailable'}
                </p>
                <p className="mt-0.5 text-[11px] text-secondary">
                  {spotifyStatus === 'signed_out'
                    ? 'Sign in to see your Spotify friends’ live listening activity and search profiles.'
                    : spotifyStatus === 'disconnected'
                      ? 'Reconnect Spotify to restore your live friend feed.'
                      : spotifyProblem || 'Try refreshing after signing in to Spotify.'}
                </p>
              </div>
              {spotifyStatus === 'signed_out' ? (
                <button
                  type="button"
                  onClick={() => openSpotifySignIn()}
                  className="shrink-0 rounded-xl bg-emerald-500/25 px-3 py-1.5 text-[11px] font-semibold text-emerald-100 hover:bg-emerald-500/40"
                >
                  Sign In
                </button>
              ) : spotifyStatus === 'disconnected' ? (
                <button
                  type="button"
                  disabled={connectSpotify.isPending}
                  onClick={() => connectSpotify.mutate(true, { onSuccess: () => void refreshFriends() })}
                  className="shrink-0 rounded-xl bg-emerald-500/25 px-3 py-1.5 text-[11px] font-semibold text-emerald-100 hover:bg-emerald-500/40"
                >
                  Connect
                </button>
              ) : (
                <button
                  type="button"
                  onClick={() => void refreshFriends()}
                  className="shrink-0 rounded-xl bg-white/15 px-3 py-1.5 text-[11px] font-semibold text-primary hover:bg-white/25"
                >
                  Retry
                </button>
              )}
            </div>
          </section>
        )}

        {/* Search Spotify Profiles */}
        {spotifyStatus === 'ready' && (
          <section className="space-y-2">
            <form onSubmit={(e) => void handleSpotifySearch(e)} className="flex gap-1.5">
              <div className="relative min-w-0 flex-1">
                <Search size={13} className="pointer-events-none absolute top-1/2 left-2.5 -translate-y-1/2 text-tertiary" />
                <input
                  type="text"
                  value={spotifyQuery}
                  onChange={(e) => {
                    setSpotifyQuery(e.target.value);
                    if (!e.target.value.trim()) {
                      setUserResults(null);
                      setUserSearchError(null);
                    }
                  }}
                  placeholder="Search Spotify profiles or paste URL…"
                  className="w-full rounded-xl border border-white/12 bg-white/[0.05] py-1.5 pr-7 pl-8 text-[12px] text-primary placeholder:text-tertiary outline-none focus:border-white/30"
                />
                {spotifyQuery && (
                  <button
                    type="button"
                    aria-label="Clear profile search"
                    onClick={() => {
                      setSpotifyQuery('');
                      setUserResults(null);
                      setUserSearchError(null);
                    }}
                    className="absolute top-1/2 right-2 -translate-y-1/2 text-tertiary hover:text-primary"
                  >
                    <X size={12} />
                  </button>
                )}
              </div>
              <button
                type="submit"
                disabled={searchingUsers}
                className="inline-flex shrink-0 items-center gap-1 rounded-xl bg-emerald-500/20 px-3 py-1.5 text-[12px] font-semibold text-emerald-200 hover:bg-emerald-500/35 disabled:opacity-60"
              >
                {searchingUsers ? <Loader2 size={13} className="animate-spin" /> : <span>Find</span>}
              </button>
            </form>

            {userSearchError && <p className="px-1 text-[11px] text-rose-300">{userSearchError}</p>}

            {userResults !== null && (
              <div className="space-y-1 rounded-2xl border border-white/10 bg-white/[0.03] p-2">
                <div className="flex items-center justify-between px-1 pb-1">
                  <span className="text-[10px] font-semibold tracking-wider text-secondary uppercase">
                    Spotify Profiles ({userResults.length})
                  </span>
                  <button
                    type="button"
                    onClick={() => setUserResults(null)}
                    className="text-[11px] text-tertiary hover:text-primary"
                  >
                    Close
                  </button>
                </div>
                {userResults.length === 0 ? (
                  <p className="px-2 py-2 text-[12px] text-tertiary">
                    No matching Spotify profile found. Try a username or open.spotify.com/user/… link.
                  </p>
                ) : (
                  userResults.map((user) => (
                    <button
                      key={user.id}
                      type="button"
                      onClick={() => setSelectedSpotifyProfileId(user.id)}
                      className="flex w-full items-center gap-2.5 rounded-xl px-2 py-1.5 text-left transition-colors hover:bg-white/[0.07]"
                    >
                      <FriendAvatar name={user.name} avatarUrl={user.avatarUrl} live={false} />
                      <div className="min-w-0 flex-1">
                        <p className="truncate text-[13px] font-semibold text-primary">{user.name}</p>
                        <p className="truncate text-[11px] text-tertiary">
                          @{user.id}
                          {typeof user.followersCount === 'number' ? ` · ${user.followersCount.toLocaleString()} followers` : ''}
                        </p>
                      </div>
                      <span className="shrink-0 rounded-lg bg-white/10 px-2 py-1 text-[11px] font-medium text-secondary">
                        View
                      </span>
                    </button>
                  ))
                )}
              </div>
            )}
          </section>
        )}

        {/* Add BitChord Friend by Code */}
        <section>
          <form onSubmit={(e) => void handleAdd(e)} className="flex gap-1.5">
            <input
              type="text"
              value={codeInput}
              onChange={(e) => setCodeInput(e.target.value)}
              placeholder="Add BitChord code (BC-XXXX-XXXX)"
              className="min-w-0 flex-1 rounded-xl border border-white/12 bg-white/[0.05] px-3 py-1.5 text-[12px] text-primary placeholder:text-tertiary outline-none focus:border-white/30"
            />
            <button
              type="submit"
              className="inline-flex shrink-0 items-center gap-1 rounded-xl bg-white/15 px-3 py-1.5 text-[12px] font-semibold text-primary hover:bg-white/25"
            >
              <UserPlus size={13} />
              <span>Add</span>
            </button>
          </form>
          {addFeedback && (
            <p className={`mt-1.5 px-1 text-[11px] ${addFeedback.ok ? 'text-emerald-300' : 'text-rose-300'}`}>
              {addFeedback.text}
            </p>
          )}
        </section>

        {/* Incoming Requests */}
        {incoming.length > 0 && (
          <section className="space-y-1.5">
            <h3 className="px-1 text-[11px] font-semibold tracking-wider text-secondary uppercase">
              Requests ({incoming.length})
            </h3>
            {incoming.map((req) => (
              <div
                key={req.friendCode}
                className="flex items-center justify-between gap-2 rounded-xl border border-white/10 bg-white/[0.04] px-2.5 py-2"
              >
                <div className="min-w-0">
                  <p className="truncate text-[13px] font-semibold text-primary">{req.displayName}</p>
                  <p className="font-mono text-[11px] text-secondary">{req.friendCode}</p>
                </div>
                <button
                  type="button"
                  onClick={() => void acceptFriend(req.friendCode)}
                  className="inline-flex items-center gap-1 rounded-lg bg-emerald-500/20 px-2.5 py-1 text-[11px] font-semibold text-emerald-200 hover:bg-emerald-500/35"
                >
                  <Check size={12} />
                  <span>Accept</span>
                </button>
              </div>
            ))}
          </section>
        )}

        {/* Friends Activity List */}
        <section className="space-y-2">
          <div className="flex items-center justify-between gap-2 px-1">
            <h3 className="text-[11px] font-semibold tracking-wider text-secondary uppercase">
              Activity ({filteredFriends.length})
            </h3>
            <div className="flex items-center gap-1">
              {(
                [
                  ['all', 'All'],
                  ['live', 'Live'],
                  ['spotify', 'Spotify'],
                  ['bitchord', 'BitChord'],
                ] as const
              ).map(([id, label]) => (
                <button
                  key={id}
                  type="button"
                  onClick={() => setFilter(id)}
                  className={`rounded-full px-2 py-0.5 text-[10px] font-semibold transition-colors ${
                    filter === id ? 'bg-white/20 text-primary' : 'text-tertiary hover:bg-white/10 hover:text-secondary'
                  }`}
                >
                  {label}
                </button>
              ))}
            </div>
          </div>

          {filteredFriends.length === 0 ? (
            <div className="rounded-2xl border border-dashed border-white/10 px-4 py-6 text-center">
              <p className="text-[13px] font-medium text-secondary">
                {mergedFriends.length === 0 ? 'No friends listening yet' : 'No friends match this filter'}
              </p>
              <p className="mt-1 text-[11px] text-tertiary">
                {mergedFriends.length === 0
                  ? 'Follow friends on Spotify (search above) or share your BitChord code to see what they’re playing.'
                  : 'Try switching back to All to see everyone.'}
              </p>
            </div>
          ) : (
            filteredFriends.map((friend) => {
              const match = computeTasteMatch(
                { ...ownSummary, nowPlaying: self?.nowPlaying ?? null, anthem: self?.anthem ?? null },
                friend,
              );
              return (
                <FriendRow
                  key={friend.userId}
                  friend={friend}
                  matchScore={match.score}
                  isMatching={playingFriendId === friend.userId}
                  onSelect={() => setSelectedFriendId(friend.userId)}
                  onPlay={() => void playFriendTrack(friend, 'nowPlaying')}
                  onJoinParty={(code) => void joinFriendParty(code)}
                />
              );
            })
          )}

          {mutedSpotifyIds.length > 0 && (
            <div className="pt-1 text-center">
              <button
                type="button"
                onClick={() => mutedSpotifyIds.forEach((id) => unmuteSpotifyFriend(id))}
                className="text-[11px] text-tertiary underline-offset-2 hover:text-secondary hover:underline"
              >
                Show {mutedSpotifyIds.length} hidden Spotify {mutedSpotifyIds.length === 1 ? 'friend' : 'friends'}
              </button>
            </div>
          )}
        </section>
      </div>
    </div>
  );
}
