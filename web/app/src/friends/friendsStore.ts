import { create } from 'zustand';
import { config } from '@/config';
import { matchToYouTube, fetchSpotifyFriendActivity, setSpotifyFollowUser } from '@/data/spotify/api';
import type { Track } from '@/data/music/types';
import { queryClient } from '@/lib/queryClient';
import { joinParty, useParty } from '@/party/listenTogether';
import { usePlayer } from '@/state/player';
import { toast } from '@/state/toast';
import { extractOwnTasteSummary } from './tasteMatch';
import type { FriendActivityEntry, FriendProfile, OwnFriendProfile, SharedFriendTrack, SpotifyActivityStatus } from './types';

const TOKEN_KEY = 'bitchord:friend-token';
const SHARE_KEY = 'bitchord:friend-share';
const PRIVATE_KEY = 'bitchord:friend-private';
const NAME_KEY = 'bitchord:friend-name';
const BIO_KEY = 'bitchord:friend-bio';
const MUTED_SPOTIFY_KEY = 'bitchord:muted-spotify-friends';
const ACTIVITY_HISTORY_KEY = 'bitchord:friend-activity-history';

function safeGet(key: string): string | null {
  try {
    return typeof localStorage !== 'undefined' ? localStorage.getItem(key) : null;
  } catch {
    return null;
  }
}

function safeSet(key: string, val: string): void {
  try {
    if (typeof localStorage !== 'undefined') localStorage.setItem(key, val);
  } catch {
    // ignore storage quota errors
  }
}

function loadActivityHistory(): Record<string, FriendActivityEntry[]> {
  try {
    const raw = safeGet(ACTIVITY_HISTORY_KEY);
    const parsed = raw ? (JSON.parse(raw) as unknown) : {};
    return parsed && typeof parsed === 'object' && !Array.isArray(parsed)
      ? (parsed as Record<string, FriendActivityEntry[]>)
      : {};
  } catch {
    return {};
  }
}

function appendActivityHistory(
  current: Record<string, FriendActivityEntry[]>,
  friends: FriendProfile[],
): Record<string, FriendActivityEntry[]> {
  let changed = false;
  const next: Record<string, FriendActivityEntry[]> = { ...current };
  for (const f of friends) {
    if (!f.nowPlaying) continue;
    const list = next[f.userId] ?? [];
    const latest = list[0];
    if (latest && latest.track.videoId === f.nowPlaying.videoId && latest.track.title === f.nowPlaying.title) continue;
    const entry: FriendActivityEntry = {
      track: f.nowPlaying,
      timestampMs: f.updatedAtMs || Date.now(),
      contextName: f.spotifyContextName ?? null,
      source: f.source,
      spotifyTrackId: f.spotifyTrackId,
      spotifyAlbum: f.spotifyAlbum,
    };
    next[f.userId] = [entry, ...list.filter((e) => e.track.videoId !== f.nowPlaying!.videoId)].slice(0, 20);
    changed = true;
  }
  if (changed) safeSet(ACTIVITY_HISTORY_KEY, JSON.stringify(next));
  return changed ? next : current;
}

function loadMutedSpotifyIds(): string[] {
  try {
    const raw = safeGet(MUTED_SPOTIFY_KEY);
    const parsed = raw ? (JSON.parse(raw) as unknown) : [];
    return Array.isArray(parsed) ? parsed.filter((x): x is string => typeof x === 'string') : [];
  } catch {
    return [];
  }
}

export function normaliseFriendCode(raw: string): string {
  let cleaned = raw.trim().toUpperCase();
  cleaned = cleaned.replace(/^BC[-\s]?/, '');
  cleaned = cleaned.replace(/[-\s]/g, '');
  if (!/^[0-9A-Z]{8}$/.test(cleaned)) return '';
  return `BC-${cleaned.slice(0, 4)}-${cleaned.slice(4)}`;
}

export function mergeFriendLists(
  bitchordFriends: FriendProfile[],
  spotifyFriends: FriendProfile[],
): FriendProfile[] {
  const seenNames = new Set(
    bitchordFriends.map((f) => f.displayName.trim().toLowerCase()),
  );
  const combined = [...bitchordFriends];
  for (const sf of spotifyFriends) {
    const key = sf.displayName.trim().toLowerCase();
    if (!seenNames.has(key)) {
      seenNames.add(key);
      combined.push(sf);
    }
  }
  return combined.sort((a, b) => {
    const aLive = a.isPlaying && a.nowPlaying ? 1 : 0;
    const bLive = b.isPlaying && b.nowPlaying ? 1 : 0;
    if (aLive !== bLive) return bLive - aLive;
    return (b.updatedAtMs || b.lastSeenMs || 0) - (a.updatedAtMs || a.lastSeenMs || 0);
  });
}

function trackToShared(track: {
  videoId: string;
  title: string;
  artist?: string;
  artists?: Array<{ name: string }>;
  artworkUrl?: string | null;
  thumbnail?: string | null;
} | null | undefined): SharedFriendTrack | null {
  if (!track || !track.videoId) return null;
  const artist =
    track.artist ??
    track.artists?.map((a) => a.name).filter(Boolean).join(', ') ??
    '';
  return {
    videoId: track.videoId,
    title: track.title,
    artist,
    artworkUrl: track.artworkUrl ?? track.thumbnail ?? null,
  };
}

function serverBaseUrl(): string {
  return (config.partyServerUrl ?? '').replace(/\/+$/, '');
}

interface FriendsState {
  token: string | null;
  self: OwnFriendProfile | null;
  friends: FriendProfile[];
  incoming: FriendProfile[];
  spotifyFriends: FriendProfile[];
  spotifyStatus: SpotifyActivityStatus;
  spotifyProblem: string | null;
  mutedSpotifyIds: string[];
  activityHistory: Record<string, FriendActivityEntry[]>;
  playingFriendId: string | null;
  selectedFriendId: string | null;
  selectedSpotifyProfileId: string | null;
  loading: boolean;
  error: string | null;
  shareActivity: boolean;
  privateSession: boolean;

  setSelectedFriendId: (id: string | null) => void;
  setSelectedSpotifyProfileId: (id: string | null) => void;
  muteSpotifyFriend: (userId: string) => void;
  unmuteSpotifyFriend: (userId: string) => void;
  setSpotifyFollow: (userId: string, follow: boolean) => Promise<boolean>;
  registerOrSync: () => Promise<void>;
  refreshFriends: () => Promise<void>;
  sendHeartbeat: () => Promise<void>;
  updateProfile: (patch: {
    displayName?: string;
    bio?: string;
    anthem?: SharedFriendTrack | null;
    clearAnthem?: boolean;
    topArtists?: string[];
    moodTag?: string;
    shareActivity?: boolean;
    privateSession?: boolean;
  }) => Promise<void>;
  setShareActivity: (enabled: boolean) => Promise<void>;
  setPrivateSession: (enabled: boolean) => Promise<void>;
  setAnthem: (track: Track | null) => Promise<void>;
  addFriendByCode: (rawCode: string) => Promise<{ ok: boolean; message: string }>;
  acceptFriend: (friendCode: string) => Promise<void>;
  removeFriend: (friendCode: string) => Promise<void>;
  playFriendTrack: (friend: FriendProfile, which: 'nowPlaying' | 'anthem') => Promise<void>;
  joinFriendParty: (partyCode: string) => Promise<void>;
}

let refreshInFlight: Promise<void> | null = null;

export const useFriends = create<FriendsState>()((set, get) => ({
  token: safeGet(TOKEN_KEY),
  self: null,
  friends: [],
  incoming: [],
  spotifyFriends: [],
  spotifyStatus: 'idle',
  spotifyProblem: null,
  mutedSpotifyIds: loadMutedSpotifyIds(),
  activityHistory: loadActivityHistory(),
  playingFriendId: null,
  selectedFriendId: null,
  selectedSpotifyProfileId: null,
  loading: false,
  error: null,
  shareActivity: safeGet(SHARE_KEY) !== '0',
  privateSession: safeGet(PRIVATE_KEY) === '1',

  setSelectedFriendId: (selectedFriendId) => set({ selectedFriendId, selectedSpotifyProfileId: null }),
  setSelectedSpotifyProfileId: (selectedSpotifyProfileId) => set({ selectedSpotifyProfileId, selectedFriendId: null }),

  muteSpotifyFriend: (userId) => {
    const next = [...new Set([...get().mutedSpotifyIds, userId])];
    safeSet(MUTED_SPOTIFY_KEY, JSON.stringify(next));
    set((s) => ({
      mutedSpotifyIds: next,
      selectedFriendId: s.selectedFriendId === userId ? null : s.selectedFriendId,
    }));
    toast('Hidden from Spotify feed');
  },

  unmuteSpotifyFriend: (userId) => {
    const next = get().mutedSpotifyIds.filter((id) => id !== userId);
    safeSet(MUTED_SPOTIFY_KEY, JSON.stringify(next));
    set({ mutedSpotifyIds: next });
  },

  setSpotifyFollow: async (userId, follow) => {
    try {
      const res = await setSpotifyFollowUser(userId, follow);
      toast(res.following ? 'Followed on Spotify' : 'Unfollowed on Spotify');
      void get().refreshFriends();
      return res.following;
    } catch (err) {
      toast(err instanceof Error ? err.message : 'Could not update Spotify follow');
      return !follow;
    }
  },

  registerOrSync: async () => {
    const base = serverBaseUrl();
    if (!base) return;
    const savedToken = get().token ?? safeGet(TOKEN_KEY);
    const savedName = safeGet(NAME_KEY) || 'BitChord Listener';
    const headers: Record<string, string> = { 'Content-Type': 'application/json' };
    if (savedToken) headers.Authorization = `Bearer ${savedToken}`;

    try {
      const res = await fetch(`${base}/api/friends/register`, {
        method: 'POST',
        headers,
        body: JSON.stringify({ displayName: savedName }),
      });
      if (!res.ok) return;
      const data = (await res.json()) as { token?: string; profile?: OwnFriendProfile };
      if (data.token) {
        safeSet(TOKEN_KEY, data.token);
        set({ token: data.token });
      }
      if (data.profile) {
        set({ self: data.profile, error: null });
      }
      const taste = extractOwnTasteSummary();
      const savedBio = safeGet(BIO_KEY);
      await get().updateProfile({
        topArtists: taste.topArtists,
        moodTag: taste.moodTag,
        shareActivity: get().shareActivity,
        privateSession: get().privateSession,
        ...(savedBio !== null ? { bio: savedBio } : {}),
      });
    } catch {
      // Offline or server unavailable
    }
  },

  refreshFriends: async () => {
    if (refreshInFlight) return refreshInFlight;
    refreshInFlight = (async () => {
      const base = serverBaseUrl();
      const token = get().token;
      set({ loading: true });

      const spotifyPromise = fetchSpotifyFriendActivity().then((res) => ({
        status: res.status,
        problem: res.problem,
        friends: res.friends.map(
          (r): FriendProfile => ({
            userId: `spotify:${r.userId}`,
            friendCode: `SP-${r.userId.slice(0, 6).toUpperCase()}`,
            displayName: r.name,
            avatarUrl: r.avatarUrl,
            nowPlaying: {
              videoId: `spotify:${r.track.id}`,
              title: r.track.title,
              artist: r.track.artist,
              artworkUrl: r.track.imageUrl,
            },
            isPlaying: Date.now() - r.timestampMs < 15 * 60 * 1000,
            partyCode: null,
            updatedAtMs: r.timestampMs,
            lastSeenMs: r.timestampMs,
            source: 'spotify',
            spotifyTrackId: r.track.id,
            spotifyAlbum: r.track.album,
            spotifyContextName: r.track.contextName ?? null,
            spotifyContextUri: r.track.contextUri ?? null,
          }),
        ),
      }));

      const bitchordPromise =
        base && token
          ? fetch(`${base}/api/friends`, {
              headers: { Authorization: `Bearer ${token}` },
            })
              .then(async (res) => {
                if (!res.ok) return null;
                return (await res.json()) as {
                  self?: OwnFriendProfile;
                  friends?: FriendProfile[];
                  incoming?: FriendProfile[];
                };
              })
              .catch(() => null)
          : Promise.resolve(null);

      try {
        const [spotifyRes, bcData] = await Promise.all([spotifyPromise, bitchordPromise]);
        set((state) => {
          const allFriends = [...(bcData?.friends ?? state.friends), ...spotifyRes.friends];
          return {
            spotifyFriends: spotifyRes.friends,
            spotifyStatus: spotifyRes.status,
            spotifyProblem: spotifyRes.problem,
            self: bcData?.self ?? state.self,
            friends: bcData?.friends ?? state.friends,
            incoming: bcData?.incoming ?? state.incoming,
            activityHistory: appendActivityHistory(state.activityHistory, allFriends),
            loading: false,
          };
        });
      } catch {
        set({ loading: false });
      }
    })().finally(() => {
      refreshInFlight = null;
    });
    return refreshInFlight;
  },

  sendHeartbeat: async () => {
    const base = serverBaseUrl();
    const token = get().token;
    if (!base || !token) return;

    const { shareActivity, privateSession } = get();
    const visible = shareActivity && !privateSession;
    const player = usePlayer.getState();
    const partyCode = visible ? useParty.getState().code : null;
    const nowPlaying = visible ? trackToShared(player.nowPlaying) : null;
    const isPlaying = visible && player.status === 'playing' && nowPlaying !== null;

    try {
      const res = await fetch(`${base}/api/friends/heartbeat`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({ nowPlaying, isPlaying, partyCode }),
      });
      if (res.ok) {
        const data = (await res.json()) as { profile?: OwnFriendProfile };
        if (data.profile) set({ self: data.profile });
      }
    } catch {
      // ignore transient network errors
    }
  },

  updateProfile: async (patch) => {
    const base = serverBaseUrl();
    const token = get().token;
    if (patch.displayName !== undefined) safeSet(NAME_KEY, patch.displayName);
    if (patch.bio !== undefined) safeSet(BIO_KEY, patch.bio);
    if (!base || !token) return;

    try {
      const res = await fetch(`${base}/api/friends/profile`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify(patch),
      });
      if (res.ok) {
        const data = (await res.json()) as { profile?: OwnFriendProfile };
        if (data.profile) set({ self: data.profile });
      }
    } catch {
      // ignore
    }
  },

  setShareActivity: async (shareActivity) => {
    safeSet(SHARE_KEY, shareActivity ? '1' : '0');
    set({ shareActivity });
    await get().updateProfile({ shareActivity });
    await get().sendHeartbeat();
  },

  setPrivateSession: async (privateSession) => {
    safeSet(PRIVATE_KEY, privateSession ? '1' : '0');
    set({ privateSession });
    await get().updateProfile({ privateSession });
    await get().sendHeartbeat();
  },

  setAnthem: async (track) => {
    if (!track) {
      await get().updateProfile({ clearAnthem: true });
      toast('Anthem cleared');
      return;
    }
    const anthem = trackToShared(track);
    if (!anthem) return;
    await get().updateProfile({ anthem });
    toast(`Pinned "${track.title}" as your Anthem`);
  },

  addFriendByCode: async (rawCode) => {
    const code = normaliseFriendCode(rawCode);
    if (!code) {
      return { ok: false, message: 'Enter a valid code like BC-XXXX-XXXX.' };
    }
    const base = serverBaseUrl();
    if (!base) {
      return { ok: false, message: 'Party server URL is not configured.' };
    }
    if (!get().token) await get().registerOrSync();
    const token = get().token;
    if (!token) {
      return { ok: false, message: 'Could not connect to BitChord friends server.' };
    }

    try {
      const res = await fetch(`${base}/api/friends/add`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({ friendCode: code }),
      });
      const data = (await res.json()) as { status?: string; message?: string; friend?: FriendProfile };
      if (!res.ok) {
        return { ok: false, message: data.message || 'Could not add friend.' };
      }
      await get().refreshFriends();
      if (data.status === 'accepted') {
        return { ok: true, message: `You and ${data.friend?.displayName ?? code} are now friends!` };
      }
      if (data.status === 'already_friends') {
        return { ok: true, message: `Already friends with ${data.friend?.displayName ?? code}.` };
      }
      return { ok: true, message: `Friend request sent to ${data.friend?.displayName ?? code}.` };
    } catch {
      return { ok: false, message: 'Network error reaching friends server.' };
    }
  },

  acceptFriend: async (friendCode) => {
    const base = serverBaseUrl();
    const token = get().token;
    if (!base || !token) return;
    try {
      const res = await fetch(`${base}/api/friends/accept`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({ friendCode }),
      });
      if (res.ok) {
        toast('Friend request accepted');
        await get().refreshFriends();
      }
    } catch {
      toast('Could not accept friend request');
    }
  },

  removeFriend: async (friendCode) => {
    const base = serverBaseUrl();
    const token = get().token;
    if (!base || !token) return;
    try {
      const res = await fetch(`${base}/api/friends/remove`, {
        method: 'POST',
        headers: {
          'Content-Type': 'application/json',
          Authorization: `Bearer ${token}`,
        },
        body: JSON.stringify({ friendCode }),
      });
      if (res.ok) {
        set((s) => ({
          selectedFriendId: s.selectedFriendId === friendCode ? null : s.selectedFriendId,
        }));
        toast('Friend removed');
        await get().refreshFriends();
      }
    } catch {
      toast('Could not remove friend');
    }
  },

  playFriendTrack: async (friend, which) => {
    const item = which === 'nowPlaying' ? friend.nowPlaying : friend.anthem;
    if (!item) return;

    if (which === 'nowPlaying' && friend.source === 'spotify' && friend.spotifyTrackId) {
      set({ playingFriendId: friend.userId });
      toast(`Matching "${item.title}"…`);
      try {
        const matched = await matchToYouTube({
          id: friend.spotifyTrackId,
          title: item.title,
          artist: item.artist,
          album: friend.spotifyAlbum ?? null,
          durationMs: 0,
          imageUrl: item.artworkUrl ?? null,
        });
        if (!matched) {
          toast('Couldn’t find a playable match on YouTube Music');
          return;
        }
        usePlayer.getState().playTrack(matched, {
          title: `${friend.displayName}'s Track`,
          type: 'search',
          id: `friend:${friend.userId}`,
        });
        return;
      } catch {
        toast('Couldn’t play Spotify friend track');
        return;
      } finally {
        set({ playingFriendId: null });
      }
    }

    const track: Track = {
      videoId: item.videoId,
      title: item.title,
      artists: item.artist
        ? item.artist.split(',').map((name) => ({ name: name.trim(), id: null })).filter((a) => a.name)
        : [],
      album: null,
      durationSec: null,
      explicit: false,
      thumbnail: item.artworkUrl ?? null,
      index: null,
      plays: null,
    };
    usePlayer.getState().playTrack(track, {
      title: `${friend.displayName}'s Track`,
      type: 'search',
      id: `friend:${friend.userId}`,
    });
  },

  joinFriendParty: async (partyCode) => {
    try {
      await joinParty(partyCode);
      toast(`Joined party ${partyCode}`);
    } catch (err) {
      toast(err instanceof Error ? err.message : 'Could not join party');
    }
  },
}));

export function startFriendsSync(): () => void {
  let heartbeatTimer: ReturnType<typeof setTimeout> | undefined;
  let pollTimer: ReturnType<typeof setTimeout> | undefined;
  let keepaliveInterval: ReturnType<typeof setInterval> | undefined;
  let ws: WebSocket | null = null;
  let wsReconnectTimer: ReturnType<typeof setTimeout> | undefined;
  let wsBackoffMs = 2_000;
  let wsConnected = false;
  let disposed = false;

  const scheduleHeartbeat = () => {
    clearTimeout(heartbeatTimer);
    heartbeatTimer = setTimeout(() => {
      void useFriends.getState().sendHeartbeat();
    }, 1500);
  };

  const schedulePoll = () => {
    clearTimeout(pollTimer);
    if (disposed) return;
    const offline = typeof navigator !== 'undefined' && navigator.onLine === false;
    // When WebSocket push is active or browser is offline, back off polling to 60s.
    const delayMs = offline || wsConnected ? 60_000 : 25_000;
    pollTimer = setTimeout(() => {
      if (disposed) return;
      if (typeof navigator === 'undefined' || navigator.onLine !== false) {
        void useFriends.getState().refreshFriends();
      }
      schedulePoll();
    }, delayMs);
  };

  const connectFriendsSocket = () => {
    if (disposed) return;
    if (typeof WebSocket === 'undefined') return;
    if (typeof navigator !== 'undefined' && navigator.onLine === false) return;
    const base = serverBaseUrl();
    const token = useFriends.getState().token;
    if (!base || !token) return;
    if (ws && (ws.readyState === WebSocket.OPEN || ws.readyState === WebSocket.CONNECTING)) return;

    const wsUrl = `${base.replace(/^http/i, 'ws')}/ws/friends`;
    try {
      const socket = new WebSocket(wsUrl, ['bitchord.v1', `bitchord.token.${token}`]);
      ws = socket;
      socket.onopen = () => {
        if (disposed) {
          socket.close();
          return;
        }
        wsConnected = true;
        wsBackoffMs = 2_000;
        schedulePoll();
      };
      socket.onmessage = (event) => {
        try {
          const msg = JSON.parse(String(event.data)) as { type?: string };
          if (msg.type === 'friends_dirty') {
            void useFriends.getState().refreshFriends();
          }
        } catch {
          // ignore malformed frames
        }
      };
      socket.onclose = () => {
        if (ws === socket) ws = null;
        wsConnected = false;
        if (disposed) return;
        schedulePoll();
        clearTimeout(wsReconnectTimer);
        const delay = wsBackoffMs;
        wsBackoffMs = Math.min(wsBackoffMs * 2, 30_000);
        wsReconnectTimer = setTimeout(connectFriendsSocket, delay);
      };
      socket.onerror = () => {
        socket.close();
      };
    } catch {
      // ignore invalid URL or blocked WebSocket
    }
  };

  void useFriends
    .getState()
    .registerOrSync()
    .then(() => {
      if (disposed) return;
      connectFriendsSocket();
      void useFriends.getState().sendHeartbeat();
      void useFriends.getState().refreshFriends();
    });

  const unsubPlayer = usePlayer.subscribe((state, prev) => {
    if (
      state.nowPlaying?.videoId !== prev.nowPlaying?.videoId ||
      state.status !== prev.status
    ) {
      scheduleHeartbeat();
    }
  });

  const unsubParty = useParty.subscribe((state, prev) => {
    if (state.code !== prev.code) scheduleHeartbeat();
  });

  let lastSpotifySignedIn: boolean | undefined;
  const unsubQuery = queryClient.getQueryCache().subscribe((event) => {
    const key = event?.query?.queryKey;
    if (!Array.isArray(key) || key[0] !== 'spotify' || key[1] !== 'auth') return;
    const signedIn = (event.query.state.data as { signedIn?: boolean } | undefined)?.signedIn;
    if (signedIn !== undefined && signedIn !== lastSpotifySignedIn) {
      lastSpotifySignedIn = signedIn;
      void useFriends.getState().refreshFriends();
    }
  });

  const onOnline = () => {
    wsBackoffMs = 2_000;
    connectFriendsSocket();
    void useFriends.getState().sendHeartbeat();
    void useFriends.getState().refreshFriends();
    schedulePoll();
  };
  const onOffline = () => {
    schedulePoll();
  };
  if (typeof window !== 'undefined') {
    window.addEventListener('online', onOnline);
    window.addEventListener('offline', onOffline);
  }

  schedulePoll();

  keepaliveInterval = setInterval(() => {
    if (typeof navigator === 'undefined' || navigator.onLine !== false) {
      void useFriends.getState().sendHeartbeat();
    }
  }, 60_000);

  return () => {
    disposed = true;
    clearTimeout(heartbeatTimer);
    clearTimeout(pollTimer);
    clearTimeout(wsReconnectTimer);
    clearInterval(keepaliveInterval);
    if (ws) {
      ws.onclose = null;
      ws.close();
      ws = null;
    }
    if (typeof window !== 'undefined') {
      window.removeEventListener('online', onOnline);
      window.removeEventListener('offline', onOffline);
    }
    unsubPlayer();
    unsubParty();
    unsubQuery();
  };
}
