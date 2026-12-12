import { EyeOff, Globe, Languages, LayoutGrid, Music, Sparkles } from 'lucide-react';
import { PageHeader } from '@/components/PageHeader';
import { INDIAN_LANGUAGES, useIndiaMusic } from '@/data/india/preferences';
import { useContentPrefs } from '@/data/music/contentPrefs';
import { queryClient } from '@/lib/queryClient';
import { resetInnertubeClients } from '@/playback/youtube/innertube';
import { usePlayer } from '@/state/player';
import { Toggle } from './IntegrationSettings';
import { settingsUi } from './settingsStyles';

/** Content preference: music-only playback and India regional catalog settings. */
export default function ContentSettingsPage() {
  const preferMusicOnly = usePlayer((s) => s.preferMusicOnly);
  const setPreferMusicOnly = usePlayer.getState().setPreferMusicOnly;
  const storefront = useIndiaMusic((s) => s.storefront);
  const languages = useIndiaMusic((s) => s.languages);
  const jiosaavnLyrics = useIndiaMusic((s) => s.jiosaavnLyrics);
  const setStorefront = useIndiaMusic((s) => s.setStorefront);
  const toggleLanguage = useIndiaMusic((s) => s.toggleLanguage);
  const setJioSaavnLyrics = useIndiaMusic((s) => s.setJioSaavnLyrics);

  const showDailyMixes = useContentPrefs((s) => s.showDailyMixes);
  const showRecentlyPlayed = useContentPrefs((s) => s.showRecentlyPlayed);
  const hideQuickPicks = useContentPrefs((s) => s.hideQuickPicks);
  const hideCharts = useContentPrefs((s) => s.hideCharts);
  const hidePodcasts = useContentPrefs((s) => s.hidePodcasts);
  const hiddenShelfKeywords = useContentPrefs((s) => s.hiddenShelfKeywords);
  const setShowDailyMixes = useContentPrefs((s) => s.setShowDailyMixes);
  const setShowRecentlyPlayed = useContentPrefs((s) => s.setShowRecentlyPlayed);
  const setHideQuickPicks = useContentPrefs((s) => s.setHideQuickPicks);
  const setHideCharts = useContentPrefs((s) => s.setHideCharts);
  const setHidePodcasts = useContentPrefs((s) => s.setHidePodcasts);
  const setHiddenShelfKeywords = useContentPrefs((s) => s.setHiddenShelfKeywords);

  const handleStorefrontChange = (next: 'in' | 'auto') => {
    if (next === storefront) return;
    setStorefront(next);
    resetInnertubeClients();
    void queryClient.invalidateQueries({ queryKey: ['music'] });
    void queryClient.invalidateQueries({ queryKey: ['apple'] });
  };

  return (
    <div className={settingsUi.centered}>
      <PageHeader title="Content Preference" back fallback="/settings" />
      <div className={settingsUi.body}>
        <section className={settingsUi.group}>
          <Toggle
            label="Prefer Music Only"
            detail="Music videos play their catalogue song, without the picture. Off in Listen Together, where everyone hears the same cut."
            icon={<Music size={18} />}
            checked={preferMusicOnly}
            onChange={setPreferMusicOnly}
          />
        </section>

        <section className={settingsUi.group}>
          <div className="flex items-center justify-between gap-4 px-4 py-3.5">
            <div className="flex min-w-0 items-center gap-3">
              <Globe size={18} className="flex-none text-secondary" />
              <div className="min-w-0">
                <p className="type-[500_14px/20px] text-primary">Music Storefront Region</p>
                <p className="type-[400_12px/16px] text-secondary">
                  Pinning India (IN) unlocks Indian charts, Bollywood/regional shelves, and Apple Music IN motion artwork.
                </p>
              </div>
            </div>
            <div className="flex flex-none items-center gap-1 rounded-pill bg-quinary p-1">
              {(['in', 'auto'] as const).map((opt) => (
                <button
                  key={opt}
                  type="button"
                  onClick={() => handleStorefrontChange(opt)}
                  className={`cursor-pointer rounded-pill px-3 py-1 type-[500_12px/16px] transition-colors ${
                    storefront === opt ? 'bg-primary text-on-accent' : 'text-secondary hover:text-primary'
                  }`}
                >
                  {opt === 'in' ? 'India (IN)' : 'Auto'}
                </button>
              ))}
            </div>
          </div>

          <Toggle
            label="JioSaavn Indian Lyrics"
            detail="Search JioSaavn’s licensed Indian film, indie, and regional catalog for Hindi, Bengali, Punjabi, and South Indian lyrics."
            icon={<Sparkles size={18} />}
            checked={jiosaavnLyrics}
            onChange={setJioSaavnLyrics}
          />

          <div className="px-4 py-3.5">
            <div className="mb-2.5 flex items-center gap-3">
              <Languages size={18} className="flex-none text-secondary" />
              <div>
                <p className="type-[500_14px/20px] text-primary">Preferred Indian Languages</p>
                <p className="type-[400_12px/16px] text-secondary">
                  Pinned first in Explore &amp; India Music hubs.
                </p>
              </div>
            </div>
            <div className="flex flex-wrap gap-2 pl-7">
              {INDIAN_LANGUAGES.map((lang) => {
                const active = languages.includes(lang.id);
                return (
                  <button
                    key={lang.id}
                    type="button"
                    onClick={() => toggleLanguage(lang.id)}
                    aria-pressed={active}
                    className={`inline-flex cursor-pointer items-center gap-1.5 rounded-pill px-3 py-1 type-[500_12px/16px] transition-colors ${
                      active
                        ? 'bg-primary text-on-accent'
                        : 'bg-quinary text-secondary hover:bg-quaternary hover:text-primary'
                    }`}
                  >
                    <span>{lang.label}</span>
                    <span className="opacity-70">{lang.native}</span>
                  </button>
                );
              })}
            </div>
          </div>
        </section>

        <section className={settingsUi.group}>
          <Toggle
            label="Show Daily Mixes"
            detail="Show personalized Made for Your Day mixes at the top of Home."
            icon={<LayoutGrid size={18} />}
            checked={showDailyMixes}
            onChange={setShowDailyMixes}
          />
          <Toggle
            label="Show Recently Played"
            detail="Pin your Recently Played shelf at the top of Home."
            icon={<LayoutGrid size={18} />}
            checked={showRecentlyPlayed}
            onChange={setShowRecentlyPlayed}
          />
          <Toggle
            label="Hide Quick Picks"
            detail="Filter out Quick Picks shelves from your Home feed."
            icon={<EyeOff size={18} />}
            checked={hideQuickPicks}
            onChange={setHideQuickPicks}
          />
          <Toggle
            label="Hide Charts"
            detail="Filter out Top Charts shelves from your Home feed."
            icon={<EyeOff size={18} />}
            checked={hideCharts}
            onChange={setHideCharts}
          />
          <Toggle
            label="Hide Podcasts & Episodes"
            detail="Keep your Home feed focused on music by hiding podcast shelves."
            icon={<EyeOff size={18} />}
            checked={hidePodcasts}
            onChange={setHidePodcasts}
          />
          <div className="px-4 py-3.5">
            <div className="flex items-center gap-3">
              <EyeOff size={18} className="flex-none text-secondary" />
              <div className="min-w-0 flex-1">
                <p className="type-[500_14px/20px] text-primary">Hidden Shelf Keywords</p>
                <p className="type-[400_12px/16px] text-secondary">
                  Comma-separated words; any Home shelf whose title matches is hidden.
                </p>
                <input
                  type="text"
                  value={hiddenShelfKeywords.join(', ')}
                  onChange={(e) => setHiddenShelfKeywords(e.target.value.split(','))}
                  placeholder="e.g. workout, sleep, podcast"
                  className="mt-2 w-full rounded-[10px] border border-white/12 bg-white/[0.05] px-3 py-1.5 type-body-reduced text-primary placeholder:text-secondary focus:border-white/25 focus:outline-none"
                />
              </div>
            </div>
          </div>
        </section>
      </div>
    </div>
  );
}
