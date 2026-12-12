import {
  Disc3,
  ExternalLink,
  EyeOff,
  ListMusic,
  Loader2,
  Music2,
  Play,
  Radio,
  Shuffle,
  Sparkles,
  UserCheck,
  UserMinus,
  UserPlus,
} from 'lucide-react';
import { useEffect, useMemo, useState } from 'react';
import { createPortal } from 'react-dom';
import { useNavigate } from 'react-router';
import type { SpotifyUserProfile, SpotifyUserSummary } from '@bitchord/shared/bridge';
import { playList } from '@/components/music/play';
import { fetchSpotifyUserConnections, fetchSpotifyUserProfile, openInSpotifyUrl } from '@/data/spotify/api';
import { useFriends } from '@/friends/friendsStore';
import { computeTasteMatch, extractOwnTasteSummary } from '@/friends/tasteMatch';
import { buildFriendBlendTracks } from '@/playback/mood/dailyMixes';
import { toast } from '@/state/toast';
import { useUi } from '@/state/ui';

function formatRelativeTime(timestampMs: number): string {
  if (!timestampMs) return '';
  const diffSec = Math.max(0, Math.floor((Date.now() - timestampMs) / 1000));
  if (diffSec < 120) return 'Listening Now';
  const diffMin = Math.floor(diffSec / 60);
  if (diffMin < 60) return `Played ${diffMin}m ago`;
  const diffHr = Math.floor(diffMin / 60);
  if (diffHr < 24) return `Played ${diffHr}h ago`;
  const diffDay = Math.floor(diffHr / 24);
  return `Played ${diffDay}d ago`;
}

export function FriendProfileDialog() {
  const navigate = useNavigate();
  const closeSidePanel = useUi((s) => s.closeSidePanel);
  const selectedId = useFriends((s) => s.selectedFriendId);
  const selectedSpotifyProfileId = useFriends((s) => s.selectedSpotifyProfileId);
  const friends = useFriends((s) => s.friends);
  const spotifyFriends = useFriends((s) => s.spotifyFriends);
  const playingFriendId = useFriends((s) => s.playingFriendId);
  const activityHistory = useFriends((s) => s.activityHistory);
  const self = useFriends((s) => s.self);
  const {
    setSelectedFriendId,
    setSelectedSpotifyProfileId,
    playFriendTrack,
    joinFriendParty,
    removeFriend,
    muteSpotifyFriend,
    setSpotifyFollow,
  } = useFriends.getState();

  const friend = useMemo(
    () =>
      selectedId
        ? [...friends, ...spotifyFriends].find(
            (f) => f.userId === selectedId || f.friendCode === selectedId,
          ) ?? null
        : null,
    [selectedId, friends, spotifyFriends],
  );

  const rawSpotifyId = useMemo(() => {
    if (selectedSpotifyProfileId) return selectedSpotifyProfileId;
    if (friend?.source === 'spotify') return friend.userId.replace(/^spotify:/, '');
    return null;
  }, [selectedSpotifyProfileId, friend]);

  const [spotifyProfile, setSpotifyProfile] = useState<SpotifyUserProfile | null>(null);
  const [loadingProfile, setLoadingProfile] = useState(false);
  const [togglingFollow, setTogglingFollow] = useState(false);
  const [buildingBlend, setBuildingBlend] = useState(false);
  const [connectionsKind, setConnectionsKind] = useState<'followers' | 'following' | null>(null);
  const [connectionsList, setConnectionsList] = useState<SpotifyUserSummary[]>([]);
  const [loadingConnections, setLoadingConnections] = useState(false);

  const isOpen = Boolean(friend || rawSpotifyId);

  const close = () => {
    setSelectedFriendId(null);
    setSelectedSpotifyProfileId(null);
  };

  useEffect(() => {
    setConnectionsKind(null);
    setConnectionsList([]);
    if (!rawSpotifyId) {
      setSpotifyProfile(null);
      return;
    }
    let cancelled = false;
    setLoadingProfile(true);
    fetchSpotifyUserProfile(rawSpotifyId)
      .then((profile) => {
        if (!cancelled) setSpotifyProfile(profile);
      })
      .catch(() => {
        if (!cancelled) setSpotifyProfile(null);
      })
      .finally(() => {
        if (!cancelled) setLoadingProfile(false);
      });
    return () => {
      cancelled = true;
    };
  }, [rawSpotifyId]);

  const toggleConnections = async (kind: 'followers' | 'following') => {
    if (!rawSpotifyId) return;
    if (connectionsKind === kind) {
      setConnectionsKind(null);
      return;
    }
    setConnectionsKind(kind);
    setLoadingConnections(true);
    try {
      const list = await fetchSpotifyUserConnections(rawSpotifyId, kind);
      setConnectionsList(list);
    } catch {
      setConnectionsList([]);
    } finally {
      setLoadingConnections(false);
    }
  };

  useEffect(() => {
    if (!isOpen) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      e.preventDefault();
      e.stopPropagation();
      close();
    };
    window.addEventListener('keydown', onKey, true);
    return () => window.removeEventListener('keydown', onKey, true);
  }, [isOpen]);

  const ownSummary = useMemo(() => extractOwnTasteSummary(), [friend?.userId, rawSpotifyId]);

  if (!isOpen) return null;

  const displayName = friend?.displayName ?? spotifyProfile?.name ?? rawSpotifyId ?? 'Spotify User';
  const avatarUrl = friend?.avatarUrl ?? spotifyProfile?.avatarUrl ?? null;

  const match = friend
    ? computeTasteMatch(
        { ...ownSummary, nowPlaying: self?.nowPlaying ?? null, anthem: self?.anthem ?? null },
        friend,
      )
    : null;

  const handleToggleFollow = async () => {
    if (!rawSpotifyId || !spotifyProfile) return;
    setTogglingFollow(true);
    const next = await setSpotifyFollow(rawSpotifyId, !spotifyProfile.isFollowing);
    setSpotifyProfile((prev) => (prev ? { ...prev, isFollowing: next } : prev));
    setTogglingFollow(false);
  };

  const handlePlayBlend = async () => {
    if (!friend || buildingBlend) return;
    setBuildingBlend(true);
    try {
      const tracks = await buildFriendBlendTracks(friend);
      if (tracks.length === 0) {
        toast('Not enough track data to build a Taste Blend yet');
        return;
      }
      playList(tracks, 0, { source: { title: `Blend with ${displayName}`, type: 'home' } });
      toast(`Playing Taste Blend with ${displayName} (${tracks.length} songs)`);
      close();
    } finally {
      setBuildingBlend(false);
    }
  };

  return createPortal(
    <div className="fixed inset-0 z-(--z-modal) grid place-items-center p-4">
      <div
        className="absolute inset-0 animate-fade bg-black/32 backdrop-blur-[10px] backdrop-saturate-[120%]"
        onPointerDown={close}
        aria-hidden="true"
      />
      <div
        className="relative flex w-[min(430px,calc(100vw-32px))] animate-zoom flex-col overflow-hidden rounded-[26px] border border-white/22 bg-[rgba(24,24,28,0.72)] bg-[linear-gradient(180deg,rgba(255,255,255,0.10)_0%,rgba(255,255,255,0.02)_38%,rgba(0,0,0,0.08)_100%)] text-white shadow-[inset_0_0.5px_0_rgba(255,255,255,0.35),0_24px_64px_rgba(0,0,0,0.52)] [backdrop-filter:blur(28px)_saturate(180%)]"
        role="dialog"
        aria-modal="true"
        aria-labelledby="friend-profile-title"
      >
        <div className="flex items-center gap-3.5 px-5 pt-5 pb-3">
          {avatarUrl ? (
            <img
              src={avatarUrl}
              alt={displayName}
              referrerPolicy="no-referrer"
              className="size-14 rounded-full object-cover ring-1 ring-white/20"
            />
          ) : (
            <div className="grid size-14 shrink-0 place-items-center rounded-full bg-white/14 text-[20px] font-bold text-white ring-1 ring-white/20">
              {(displayName[0] ?? '?').toUpperCase()}
            </div>
          )}
          <div className="min-w-0 flex-1">
            <h2 id="friend-profile-title" className="truncate text-[18px] font-bold tracking-[-0.01em]">
              {displayName}
            </h2>
            <div className="mt-1 flex flex-wrap items-center gap-1.5">
              <span className="rounded-md bg-white/10 px-2 py-0.5 font-mono text-[11px] text-white/80">
                {rawSpotifyId ? `@${rawSpotifyId}` : friend?.friendCode}
              </span>
              {spotifyProfile && (
                <>
                  <button
                    type="button"
                    onClick={() => void toggleConnections('followers')}
                    className={`rounded-full px-2 py-0.5 text-[11px] transition-colors ${
                      connectionsKind === 'followers'
                        ? 'bg-emerald-500 text-black font-semibold'
                        : 'bg-emerald-500/20 text-emerald-200 hover:bg-emerald-500/35'
                    }`}
                  >
                    {spotifyProfile.followersCount.toLocaleString()} followers
                  </button>
                  <button
                    type="button"
                    onClick={() => void toggleConnections('following')}
                    className={`rounded-full px-2 py-0.5 text-[11px] transition-colors ${
                      connectionsKind === 'following'
                        ? 'bg-emerald-500 text-black font-semibold'
                        : 'bg-white/12 text-white/85 hover:bg-white/22'
                    }`}
                  >
                    {spotifyProfile.followingCount.toLocaleString()} following
                  </button>
                </>
              )}
              {friend?.moodTag && (
                <span className="rounded-full bg-white/12 px-2 py-0.5 text-[11px] text-white/85">
                  {friend.moodTag}
                </span>
              )}
            </div>
          </div>
          {rawSpotifyId && spotifyProfile && (
            <button
              type="button"
              disabled={togglingFollow}
              onClick={() => void handleToggleFollow()}
              className={`inline-flex shrink-0 items-center gap-1 rounded-full px-3 py-1.5 text-[12px] font-semibold transition-colors ${
                spotifyProfile.isFollowing
                  ? 'bg-white/14 text-white hover:bg-white/22'
                  : 'bg-emerald-500 text-black hover:bg-emerald-400'
              }`}
            >
              {togglingFollow ? (
                <Loader2 size={13} className="animate-spin" />
              ) : spotifyProfile.isFollowing ? (
                <>
                  <UserCheck size={13} />
                  <span>Following</span>
                </>
              ) : (
                <>
                  <UserPlus size={13} />
                  <span>Follow</span>
                </>
              )}
            </button>
          )}
        </div>

        <div className="max-h-[min(480px,calc(100vh-180px))] space-y-3 overflow-y-auto px-5 pb-4 [scrollbar-width:none]">
          {friend?.bio && <p className="text-[13px] leading-[18px] text-white/75">{friend.bio}</p>}

          {/* Clickable Followers / Following list */}
          {connectionsKind && (
            <div className="rounded-2xl border border-white/12 bg-white/[0.06] p-3">
              <div className="mb-2 flex items-center justify-between">
                <span className="text-[11px] font-semibold tracking-wider text-emerald-300 uppercase">
                  {connectionsKind === 'followers' ? 'Followers' : 'Following'}
                </span>
                <button
                  type="button"
                  onClick={() => setConnectionsKind(null)}
                  className="text-[11px] text-white/55 hover:text-white"
                >
                  Close
                </button>
              </div>
              {loadingConnections ? (
                <div className="flex items-center gap-2 py-2 text-[12px] text-white/65">
                  <Loader2 size={13} className="animate-spin" />
                  <span>Loading {connectionsKind}…</span>
                </div>
              ) : connectionsList.length > 0 ? (
                <div className="max-h-44 space-y-1.5 overflow-y-auto [scrollbar-width:none]">
                  {connectionsList.map((user) => (
                    <button
                      key={user.id}
                      type="button"
                      onClick={() => setSelectedSpotifyProfileId(user.id)}
                      className="flex w-full items-center gap-2.5 rounded-xl bg-white/[0.05] px-2.5 py-1.5 text-left transition-colors hover:bg-white/[0.12]"
                    >
                      {user.avatarUrl ? (
                        <img
                          src={user.avatarUrl}
                          alt={user.name}
                          referrerPolicy="no-referrer"
                          className="size-8 shrink-0 rounded-full object-cover"
                        />
                      ) : (
                        <div className="grid size-8 shrink-0 place-items-center rounded-full bg-white/12 text-[12px] font-bold">
                          {(user.name[0] ?? '?').toUpperCase()}
                        </div>
                      )}
                      <div className="min-w-0 flex-1">
                        <p className="truncate text-[12px] font-semibold text-white">{user.name}</p>
                        <p className="truncate font-mono text-[10px] text-white/55">
                          @{user.id}
                          {user.followersCount != null ? ` · ${user.followersCount.toLocaleString()} followers` : ''}
                        </p>
                      </div>
                      <span className="text-[11px] font-medium text-emerald-300">View</span>
                    </button>
                  ))}
                </div>
              ) : (
                <p className="text-[12px] text-white/50">
                  No {connectionsKind} visible on this Spotify profile.
                </p>
              )}
            </div>
          )}

          {/* Taste Match & 1-click Taste Blend */}
          {match && (friend?.source === 'bitchord' || match.sharedArtists.length > 0 || friend?.nowPlaying || friend?.topArtists?.length) && (
            <div className="rounded-2xl border border-white/12 bg-white/[0.06] p-3">
              <div className="flex items-center justify-between">
                <div className="flex items-center gap-1.5 text-[12px] font-semibold text-white/80">
                  <Sparkles size={14} className="text-amber-300" />
                  <span>Taste Match</span>
                </div>
                <span className="text-[14px] font-bold text-white">
                  {match.score}% · {match.label}
                </span>
              </div>
              {match.sharedArtists.length > 0 && (
                <div className="mt-2 flex flex-wrap gap-1.5">
                  {match.sharedArtists.slice(0, 5).map((artist) => (
                    <span key={artist} className="rounded-full bg-white/12 px-2 py-0.5 text-[11px] text-white/90">
                      {artist}
                    </span>
                  ))}
                </div>
              )}
              {friend && (
                <button
                  type="button"
                  disabled={buildingBlend}
                  onClick={() => void handlePlayBlend()}
                  className="mt-2.5 flex w-full items-center justify-center gap-1.5 rounded-xl bg-white/14 py-2 text-[12px] font-semibold text-white transition-colors hover:bg-white/22 disabled:opacity-60"
                >
                  {buildingBlend ? <Loader2 size={14} className="animate-spin" /> : <Shuffle size={14} />}
                  <span>{buildingBlend ? 'Building Taste Blend…' : `Play Taste Blend with ${displayName}`}</span>
                </button>
              )}
            </div>
          )}

          {/* Now Playing */}
          {friend?.nowPlaying && (
            <div className="rounded-2xl border border-white/12 bg-white/[0.06] p-3">
              <div className="mb-2 flex items-center justify-between gap-2 text-[11px] font-semibold tracking-wider text-emerald-300 uppercase">
                <span className="flex items-center gap-1.5">
                  <Disc3 size={13} />
                  <span>
                    {friend.source === 'spotify'
                      ? formatRelativeTime(friend.updatedAtMs)
                      : friend.isPlaying
                        ? 'Listening Now'
                        : 'Recently Played'}
                  </span>
                </span>
                {friend.spotifyTrackId && (
                  <a
                    href={openInSpotifyUrl('track', friend.spotifyTrackId)}
                    target="_blank"
                    rel="noreferrer"
                    className="inline-flex items-center gap-1 text-[10px] font-medium text-white/65 normal-case hover:text-white"
                  >
                    <span>Spotify</span>
                    <ExternalLink size={10} />
                  </a>
                )}
              </div>
              <div className="flex items-center gap-3">
                {friend.nowPlaying.artworkUrl ? (
                  <img
                    src={friend.nowPlaying.artworkUrl}
                    alt={friend.nowPlaying.title}
                    referrerPolicy="no-referrer"
                    className="size-11 rounded-lg object-cover"
                  />
                ) : (
                  <div className="grid size-11 shrink-0 place-items-center rounded-lg bg-white/10">
                    <Music2 size={18} />
                  </div>
                )}
                <div className="min-w-0 flex-1">
                  <p className="truncate text-[13px] font-semibold">{friend.nowPlaying.title}</p>
                  <p className="truncate text-[12px] text-white/70">{friend.nowPlaying.artist}</p>
                  {friend.spotifyContextName && (
                    <p className="truncate text-[11px] text-white/50">From {friend.spotifyContextName}</p>
                  )}
                </div>
                <button
                  type="button"
                  disabled={playingFriendId === friend.userId}
                  onClick={() => void playFriendTrack(friend, 'nowPlaying')}
                  className="grid size-8 shrink-0 place-items-center rounded-full bg-white text-black hover:bg-white/90 disabled:opacity-60"
                  aria-label="Play friend's current song"
                >
                  {playingFriendId === friend.userId ? (
                    <Loader2 size={14} className="animate-spin" />
                  ) : (
                    <Play size={14} fill="currentColor" />
                  )}
                </button>
              </div>
              {friend.partyCode && (
                <button
                  type="button"
                  onClick={() => {
                    close();
                    void joinFriendParty(friend.partyCode!);
                  }}
                  className="mt-2.5 flex w-full items-center justify-center gap-1.5 rounded-xl bg-indigo-500/30 py-2 text-[12px] font-semibold text-indigo-100 hover:bg-indigo-500/45"
                >
                  <Radio size={14} />
                  <span>Join Listen Together ({friend.partyCode})</span>
                </button>
              )}
            </div>
          )}

          {/* Pinned Anthem */}
          {friend?.anthem && (
            <div className="rounded-2xl border border-white/12 bg-white/[0.06] p-3">
              <div className="mb-2 flex items-center gap-1.5 text-[11px] font-semibold tracking-wider text-white/65 uppercase">
                <Music2 size={12} />
                <span>Pinned Anthem</span>
              </div>
              <div className="flex items-center gap-3">
                {friend.anthem.artworkUrl ? (
                  <img
                    src={friend.anthem.artworkUrl}
                    alt={friend.anthem.title}
                    referrerPolicy="no-referrer"
                    className="size-10 rounded-lg object-cover"
                  />
                ) : (
                  <div className="grid size-10 shrink-0 place-items-center rounded-lg bg-white/10">
                    <Music2 size={16} />
                  </div>
                )}
                <div className="min-w-0 flex-1">
                  <p className="truncate text-[13px] font-semibold">{friend.anthem.title}</p>
                  <p className="truncate text-[12px] text-white/70">{friend.anthem.artist}</p>
                </div>
                <button
                  type="button"
                  onClick={() => void playFriendTrack(friend, 'anthem')}
                  className="grid size-8 shrink-0 place-items-center rounded-full bg-white/15 text-white hover:bg-white/25"
                  aria-label="Play pinned anthem"
                >
                  <Play size={13} fill="currentColor" />
                </button>
              </div>
            </div>
          )}

          {/* Spotify Public Playlists */}
          {rawSpotifyId && (
            <div className="space-y-2">
              <div className="flex items-center gap-1.5 text-[11px] font-semibold tracking-wider text-white/60 uppercase">
                <ListMusic size={12} />
                <span>Public Playlists</span>
              </div>
              {loadingProfile && !spotifyProfile ? (
                <div className="flex items-center gap-2 rounded-xl bg-white/[0.04] px-3 py-3 text-[12px] text-white/60">
                  <Loader2 size={14} className="animate-spin" />
                  <span>Loading Spotify profile…</span>
                </div>
              ) : spotifyProfile && spotifyProfile.publicPlaylists.length > 0 ? (
                <div className="space-y-1.5">
                  {spotifyProfile.publicPlaylists.slice(0, 8).map((pl) => (
                    <button
                      key={pl.id}
                      type="button"
                      onClick={() => {
                        close();
                        closeSidePanel();
                        navigate(`/spotify/playlist/${encodeURIComponent(pl.id)}`);
                      }}
                      className="flex w-full items-center gap-2.5 rounded-xl border border-white/8 bg-white/[0.04] px-2.5 py-2 text-left transition-colors hover:bg-white/[0.1]"
                    >
                      {pl.imageUrl ? (
                        <img
                          src={pl.imageUrl}
                          alt={pl.name}
                          referrerPolicy="no-referrer"
                          className="size-10 rounded-lg object-cover"
                        />
                      ) : (
                        <div className="grid size-10 shrink-0 place-items-center rounded-lg bg-white/10">
                          <ListMusic size={16} />
                        </div>
                      )}
                      <div className="min-w-0 flex-1">
                        <p className="truncate text-[13px] font-semibold">{pl.name}</p>
                        <p className="truncate text-[11px] text-white/60">Open & play in BitChord</p>
                      </div>
                    </button>
                  ))}
                </div>
              ) : (
                <p className="text-[12px] text-white/50">No public playlists visible.</p>
              )}
            </div>
          )}

          {/* Recently Played / Top Artists */}
          {((friend?.topArtists && friend.topArtists.length > 0) ||
            (spotifyProfile?.recentlyPlayedArtists && spotifyProfile.recentlyPlayedArtists.length > 0)) && (
            <div>
              <p className="mb-1.5 text-[11px] font-semibold tracking-wider text-white/60 uppercase">
                {spotifyProfile?.recentlyPlayedArtists?.length ? 'Recently Played Artists' : 'Top Artists'}
              </p>
              <div className="flex flex-wrap gap-1.5">
                {(spotifyProfile?.recentlyPlayedArtists?.map((a) => a.name) ?? friend?.topArtists ?? []).map((artist) => (
                  <span key={artist} className="rounded-full bg-white/10 px-2.5 py-1 text-[12px] text-white/90">
                    {artist}
                  </span>
                ))}
              </div>
            </div>
          )}

          {/* Complete Listening Activity Timeline */}
          {friend && (activityHistory[friend.userId]?.length ?? 0) > 0 && (
            <div className="space-y-2">
              <p className="text-[11px] font-semibold tracking-wider text-white/60 uppercase">
                Listening Activity
              </p>
              <div className="space-y-1.5">
                {(activityHistory[friend.userId] ?? []).map((entry, idx) => (
                  <div
                    key={`${entry.track.videoId || entry.track.title}-${entry.timestampMs}-${idx}`}
                    className="flex items-center gap-2.5 rounded-xl border border-white/8 bg-white/[0.04] px-2.5 py-2"
                  >
                    {entry.track.artworkUrl ? (
                      <img
                        src={entry.track.artworkUrl}
                        alt={entry.track.title}
                        referrerPolicy="no-referrer"
                        className="size-9 shrink-0 rounded-lg object-cover"
                      />
                    ) : (
                      <div className="grid size-9 shrink-0 place-items-center rounded-lg bg-white/10">
                        <Music2 size={14} />
                      </div>
                    )}
                    <div className="min-w-0 flex-1">
                      <p className="truncate text-[12px] font-semibold text-white">{entry.track.title}</p>
                      <p className="truncate text-[11px] text-white/65">
                        {entry.track.artist}
                        {entry.contextName ? ` · ${entry.contextName}` : ''}
                      </p>
                      <p className="text-[10px] text-white/45">{formatRelativeTime(entry.timestampMs)}</p>
                    </div>
                    <button
                      type="button"
                      onClick={() =>
                        void playFriendTrack(
                          {
                            ...friend,
                            nowPlaying: entry.track,
                            source: entry.source,
                            spotifyTrackId: entry.spotifyTrackId,
                            spotifyAlbum: entry.spotifyAlbum,
                          },
                          'nowPlaying',
                        )
                      }
                      className="grid size-7 shrink-0 place-items-center rounded-full bg-white/14 text-white hover:bg-white/25"
                      aria-label={`Play ${entry.track.title}`}
                    >
                      <Play size={12} fill="currentColor" />
                    </button>
                  </div>
                ))}
              </div>
            </div>
          )}
        </div>

        <div className="flex items-center gap-2 border-t border-white/12 p-2">
          {friend?.source === 'bitchord' && (
            <button
              type="button"
              onClick={() => void removeFriend(friend.friendCode)}
              className="inline-flex items-center gap-1.5 rounded-[18px] px-3.5 py-2.5 text-[13px] font-semibold text-rose-300 hover:bg-rose-500/15"
            >
              <UserMinus size={14} />
              <span>Remove</span>
            </button>
          )}
          {friend?.source === 'spotify' && (
            <button
              type="button"
              onClick={() => muteSpotifyFriend(friend.userId)}
              className="inline-flex items-center gap-1.5 rounded-[18px] px-3.5 py-2.5 text-[13px] font-semibold text-white/75 hover:bg-white/10"
            >
              <EyeOff size={14} />
              <span>Hide</span>
            </button>
          )}
          {rawSpotifyId && (
            <a
              href={openInSpotifyUrl('user', rawSpotifyId)}
              target="_blank"
              rel="noreferrer"
              className="inline-flex items-center gap-1.5 rounded-[18px] px-3.5 py-2.5 text-[13px] font-semibold text-emerald-300 hover:bg-emerald-500/15"
            >
              <ExternalLink size={14} />
              <span>Spotify</span>
            </a>
          )}
          <button
            type="button"
            className="flex-1 rounded-[18px] py-2.5 text-[15px] font-semibold text-white hover:bg-white/10"
            onClick={close}
          >
            Done
          </button>
        </div>
      </div>
    </div>,
    document.body,
  );
}
