import { Play, Radio } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { playList } from '@/components/music/play';
import { Shelves } from '@/components/music/ShelfView';
import { LoadError, NeedsExtension } from '@/components/music/States';
import { IndiaMusicStrip } from '@/data/india/IndiaMusicStrip';
import { useExplore, useYouTubeReady } from '@/data/music/queries';
import type { Track } from '@/data/music/types';
import { NewSkeleton } from '@/skeletons/PageSkeletons';

export interface CuratedRadioStation {
  id: string;
  name: string;
  tagline: string;
  streamUrl: string;
  genre: string;
}

export const CURATED_RADIO_STATIONS: readonly CuratedRadioStation[] = [
  {
    id: 'rp-main',
    name: 'Radio Paradise · Main Mix',
    tagline: 'Eclectic ad-free global rock, world & electronic',
    streamUrl: 'https://stream.radioparadise.com/aac-320',
    genre: 'Eclectic · 320 kbps',
  },
  {
    id: 'rp-mellow',
    name: 'Radio Paradise · Mellow Mix',
    tagline: 'Warm acoustic, indie & late-night chill',
    streamUrl: 'https://stream.radioparadise.com/mellow-320',
    genre: 'Mellow · 320 kbps',
  },
  {
    id: 'somafm-groove',
    name: 'SomaFM · Groove Salad',
    tagline: 'Ambient & downtempo beats from San Francisco',
    streamUrl: 'https://ice2.somafm.com/groovesalad-256-mp3',
    genre: 'Downtempo · 256 kbps',
  },
  {
    id: 'somafm-drone',
    name: 'SomaFM · Drone Zone',
    tagline: 'Deep atmospheric ambient for focus & sleep',
    streamUrl: 'https://ice2.somafm.com/dronezone-256-mp3',
    genre: 'Ambient · 256 kbps',
  },
  {
    id: 'nts-1',
    name: 'NTS Radio · Channel 1',
    tagline: 'Live underground DJs & global culture 24/7',
    streamUrl: 'https://stream-relay-geo.ntslive.net/stream',
    genre: 'Live · London',
  },
  {
    id: 'nts-2',
    name: 'NTS Radio · Channel 2',
    tagline: 'Experimental, jazz, hip-hop & club sets',
    streamUrl: 'https://stream-relay-geo.ntslive.net/stream2',
    genre: 'Live · Global',
  },
];

function stationToTrack(station: CuratedRadioStation): Track {
  return {
    videoId: `radio:${station.id}:${station.streamUrl}`,
    title: station.name,
    artists: [{ name: station.genre, id: null }],
    album: { name: 'Live Radio', id: null },
    durationSec: null,
    explicit: false,
    thumbnail: '',
    index: null,
    plays: 'LIVE',
  };
}

export function LiveRadioStrip({ limit = 6 }: { limit?: number }) {
  const stations = CURATED_RADIO_STATIONS.slice(0, limit);
  const tracks = stations.map(stationToTrack);
  return (
    <section className="mx-(--body-gutter) mt-3 mb-6" aria-label="Live Radio Stations">
      <div className="mb-3 flex items-center justify-between gap-3">
        <div className="flex items-center gap-2">
          <Radio size={18} className="text-key" />
          <h2 className="type-title-2-emphasized text-primary">Live Radio · 24/7 Stations</h2>
        </div>
        <span className="type-caption-1 text-secondary">Standalone · No extension needed</span>
      </div>
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
        {stations.map((station, idx) => (
          <button
            key={station.id}
            type="button"
            onClick={() => playList(tracks, idx, { source: { title: 'Live Radio', type: 'playlist', id: 'radio:live' } })}
            className="group flex items-center justify-between gap-3 rounded-[14px] border border-white/10 bg-white/[0.04] px-4 py-3 text-left transition-colors hover:bg-white/[0.08]"
          >
            <div className="min-w-0">
              <div className="flex items-center gap-2">
                <span className="inline-block size-2 shrink-0 rounded-full bg-red-500" aria-hidden="true" />
                <span className="truncate type-body-emphasized text-primary">{station.name}</span>
              </div>
              <p className="mt-0.5 truncate type-caption-1 text-secondary">{station.tagline}</p>
              <p className="mt-0.5 type-caption-2 text-tertiary">{station.genre}</p>
            </div>
            <span className="grid size-8 shrink-0 place-items-center rounded-full bg-key-bg text-white opacity-85 transition-transform group-hover:scale-105 group-hover:opacity-100">
              <Play size={14} />
            </span>
          </button>
        ))}
      </div>
    </section>
  );
}

/** New: YouTube Music's Explore (new albums and singles, trending, new videos) plus standalone 24/7 Live Radio. */
export default function NewPage() {
  const { missing } = useYouTubeReady();
  const explore = useExplore();

  if (missing) {
    return (
      <>
        <PageHeader title="New" />
        <LiveRadioStrip />
        <IndiaMusicStrip />
        <NeedsExtension />
      </>
    );
  }
  if (explore.isError) {
    return (
      <>
        <PageHeader title="New" />
        <LiveRadioStrip />
        <LoadError error={explore.error} onRetry={() => void explore.refetch()} />
      </>
    );
  }
  if (!explore.data) return <NewSkeleton />;
  return (
    <>
      <PageHeader title="New" />
      <LiveRadioStrip />
      <IndiaMusicStrip />
      <Shelves shelves={explore.data} />
    </>
  );
}
