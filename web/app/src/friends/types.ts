export type FriendSource = 'bitchord' | 'spotify';

export interface SharedFriendTrack {
  videoId: string;
  title: string;
  artist: string;
  artworkUrl?: string | null;
}

export interface FriendActivityEntry {
  track: SharedFriendTrack;
  timestampMs: number;
  contextName?: string | null;
  source: FriendSource;
  spotifyTrackId?: string;
  spotifyAlbum?: string | null;
}

export type SpotifyActivityStatus =
  | 'idle'
  | 'ready'
  | 'no_extension'
  | 'signed_out'
  | 'disconnected'
  | 'unsupported'
  | 'error';

export interface FriendProfile {
  userId: string;
  friendCode: string;
  displayName: string;
  avatarUrl: string | null;
  bio?: string;
  anthem?: SharedFriendTrack | null;
  topArtists?: string[];
  moodTag?: string;
  nowPlaying: SharedFriendTrack | null;
  isPlaying: boolean;
  partyCode: string | null;
  updatedAtMs: number;
  lastSeenMs: number;
  source: FriendSource;
  spotifyTrackId?: string;
  spotifyAlbum?: string | null;
  spotifyContextName?: string | null;
  spotifyContextUri?: string | null;
}

export interface OwnFriendProfile {
  userId: string;
  friendCode: string;
  displayName: string;
  avatarUrl: string | null;
  bio?: string;
  anthem?: SharedFriendTrack | null;
  topArtists?: string[];
  moodTag?: string;
  shareActivity: boolean;
  privateSession: boolean;
  partyCode: string | null;
  nowPlaying: SharedFriendTrack | null;
  isPlaying: boolean;
  updatedAtMs: number;
  lastSeenMs: number;
}

export interface TasteMatchResult {
  score: number;
  label: string;
  sharedArtists: string[];
  moodMatch: boolean;
}
