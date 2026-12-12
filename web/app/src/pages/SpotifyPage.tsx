import { Loader2, Search, UserPlus, Users, X } from 'lucide-react';
import { useState } from 'react';
import type { SpotifyUserSummary } from '@bitchord/shared/bridge';
import { PageHeader } from '@/components/PageHeader';
import { SquareLockup } from '@/components/music/Lockups';
import { EmptyState, LoadError, NeedsExtension, stateStyles } from '@/components/music/States';
import type { MusicItem } from '@/data/music/types';
import { searchSpotifyUsers } from '@/data/spotify/api';
import { useSpotifyPlaylists } from '@/data/spotify/queries';
import { useExtension } from '@/extension/useExtension';
import { openSpotifySignIn, useRefreshSpotifyAuth, useSetSpotifyConnected, useSpotifyAuth } from '@/extension/useSpotifyAuth';
import { useFriends } from '@/friends/friendsStore';
import { PlainSkeleton } from '@/skeletons/PageSkeletons';
import { seeAllGrid } from './pageStyles';

/**
 * The signed-in Spotify account's playlists and friend/profile search.
 */
export default function SpotifyPage() {
  const extension = useExtension();
  const auth = useSpotifyAuth();
  const playlists = useSpotifyPlaylists();
  const connect = useSetSpotifyConnected();
  const retry = useRefreshSpotifyAuth();
  const setSelectedSpotifyProfileId = useFriends((s) => s.setSelectedSpotifyProfileId);

  const [profileQuery, setProfileQuery] = useState('');
  const [searching, setSearching] = useState(false);
  const [profileHits, setProfileHits] = useState<SpotifyUserSummary[] | null>(null);
  const [searchError, setSearchError] = useState<string | null>(null);

  const handleProfileSearch = async (e: React.FormEvent) => {
    e.preventDefault();
    const q = profileQuery.trim();
    if (!q) {
      setProfileHits(null);
      setSearchError(null);
      return;
    }
    setSearching(true);
    setSearchError(null);
    try {
      setProfileHits(await searchSpotifyUsers(q));
    } catch (err) {
      setProfileHits([]);
      setSearchError(err instanceof Error ? err.message : 'Could not search Spotify profiles');
    } finally {
      setSearching(false);
    }
  };

  if (extension.state === 'missing') return <NeedsExtension what="your Spotify playlists" />;
  if (auth.state === 'checking') return <PlainSkeleton />;
  if (auth.state === 'unavailable') {
    return (
      <>
        <PageHeader title="Spotify" />
        <EmptyState title="Update the extension" detail="This version of the BitChord extension doesn’t include Spotify yet." />
      </>
    );
  }
  const state = auth.auth;
  if (!state.signedIn) {
    const [title, detail, action] = !state.browserSignedIn
      ? ['Sign in to Spotify', 'BitChord uses the Spotify account this browser is signed in to, through the extension.', 'Sign In']
      : !state.connected
        ? ['Spotify is disconnected', 'You’re signed in to Spotify in this browser. Connect to see your playlists here.', 'Connect']
        : ['Couldn’t read your Spotify account', state.problem ?? 'Spotify didn’t answer.', 'Try Again'];
    return (
      <>
        <PageHeader title="Spotify" />
        <div className={stateStyles.state}>
          <p className={stateStyles.title}>{title}</p>
          <p className={stateStyles.detail}>{detail}</p>
          <button
            className={stateStyles.button}
            disabled={connect.isPending || retry.isPending}
            onClick={() =>
              !state.browserSignedIn ? openSpotifySignIn() : !state.connected ? connect.mutate(true) : retry.mutate()
            }
          >
            {action}
          </button>
        </div>
      </>
    );
  }
  if (playlists.isError && !playlists.data) return <LoadError error={playlists.error} onRetry={() => void playlists.refetch()} />;
  if (!playlists.data) return <PlainSkeleton />;

  const items: MusicItem[] = playlists.data.map((p) => ({
    kind: 'spotify-playlist',
    id: p.id,
    title: p.name,
    subtitle: p.owner ?? 'Spotify',
    artists: [],
    album: null,
    thumbnail: p.imageUrl,
    wide: false,
    durationSec: null,
    explicit: false,
  }));

  return (
    <>
      <PageHeader title="Spotify" />
      <section className="mb-6 rounded-2xl border border-white/10 bg-white/[0.03] p-3.5">
        <form onSubmit={(e) => void handleProfileSearch(e)} className="flex flex-wrap items-center gap-2">
          <div className="relative min-w-[220px] flex-1">
            <Search size={15} className="pointer-events-none absolute top-1/2 left-3 -translate-y-1/2 text-tertiary" />
            <input
              type="text"
              value={profileQuery}
              onChange={(e) => {
                setProfileQuery(e.target.value);
                if (!e.target.value.trim()) {
                  setProfileHits(null);
                  setSearchError(null);
                }
              }}
              placeholder="Search Spotify friends or paste open.spotify.com/user/… link"
              className="w-full rounded-xl border border-white/12 bg-black/20 py-2 pr-8 pl-9 text-[13px] text-primary placeholder:text-tertiary outline-none focus:border-white/30"
            />
            {profileQuery && (
              <button
                type="button"
                aria-label="Clear search"
                onClick={() => {
                  setProfileQuery('');
                  setProfileHits(null);
                  setSearchError(null);
                }}
                className="absolute top-1/2 right-2.5 -translate-y-1/2 text-tertiary hover:text-primary"
              >
                <X size={14} />
              </button>
            )}
          </div>
          <button
            type="submit"
            disabled={searching}
            className="inline-flex items-center gap-1.5 rounded-xl bg-emerald-500/20 px-4 py-2 text-[13px] font-semibold text-emerald-200 transition-colors hover:bg-emerald-500/35 disabled:opacity-60"
          >
            {searching ? <Loader2 size={14} className="animate-spin" /> : <Users size={14} />}
            <span>Find Profiles</span>
          </button>
        </form>
        {searchError && <p className="mt-2 text-[12px] text-rose-300">{searchError}</p>}
        {profileHits !== null && (
          <div className="mt-3 space-y-2">
            {profileHits.length === 0 ? (
              <p className="text-[12px] text-tertiary">
                No matching Spotify profiles found. Try their exact username or profile URL.
              </p>
            ) : (
              <div className="grid grid-cols-1 gap-2 sm:grid-cols-2 lg:grid-cols-3">
                {profileHits.map((user) => (
                  <button
                    key={user.id}
                    type="button"
                    onClick={() => setSelectedSpotifyProfileId(user.id)}
                    className="flex items-center gap-3 rounded-xl border border-white/10 bg-white/[0.04] p-2.5 text-left transition-colors hover:bg-white/[0.09]"
                  >
                    {user.avatarUrl ? (
                      <img
                        src={user.avatarUrl}
                        alt={user.name}
                        referrerPolicy="no-referrer"
                        className="size-10 rounded-full object-cover ring-1 ring-white/15"
                      />
                    ) : (
                      <div className="grid size-10 shrink-0 place-items-center rounded-full bg-white/12 text-[14px] font-bold">
                        {(user.name[0] ?? '?').toUpperCase()}
                      </div>
                    )}
                    <div className="min-w-0 flex-1">
                      <p className="truncate text-[13px] font-semibold text-primary">{user.name}</p>
                      <p className="truncate text-[11px] text-tertiary">
                        @{user.id}
                        {typeof user.followersCount === 'number' ? ` · ${user.followersCount.toLocaleString()} followers` : ''}
                      </p>
                    </div>
                    <UserPlus size={14} className="shrink-0 text-emerald-300" />
                  </button>
                ))}
              </div>
            )}
          </div>
        )}
      </section>
      {!items.length && <EmptyState title="No playlists yet" />}
      <ul className={seeAllGrid}>
        {items.map((item) => (
          <li key={item.id}>
            <SquareLockup item={item} />
          </li>
        ))}
      </ul>
    </>
  );
}
