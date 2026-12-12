import { Compass, Disc3, Globe, Sparkles } from 'lucide-react';
import { Link } from 'react-router';
import { INDIA_CHART_HUBS, INDIAN_LANGUAGES, useIndiaMusic } from './preferences';

export function IndiaMusicStrip() {
  const languages = useIndiaMusic((s) => s.languages);
  const storefront = useIndiaMusic((s) => s.storefront);
  const preferredLangs = INDIAN_LANGUAGES.filter((l) => languages.includes(l.id));
  const otherLangs = INDIAN_LANGUAGES.filter((l) => !languages.includes(l.id));
  const orderedLangs = [...preferredLangs, ...otherLangs];

  return (
    <section className="mb-6 px-(--body-gutter)" aria-label="India Music Hub">
      <div className="mb-3 flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-2">
          <Compass size={18} className="text-primary" />
          <h2 className="type-title-2-emphasized text-primary">India Music &amp; Regional</h2>
          <span className="inline-flex items-center gap-1 rounded-pill bg-quinary px-2 py-0.5 type-[600_10px/14px] uppercase tracking-wider text-secondary">
            <Globe size={10} />
            {storefront === 'in' ? 'IN Storefront' : 'Auto'}
          </span>
        </div>
        <Link
          to="/settings/content"
          className="type-[500_12px/16px] text-secondary transition-colors hover:text-primary"
        >
          Languages &amp; Region
        </Link>
      </div>

      {/* Regional Language Quick-Jump Pills */}
      <div className="mb-4 flex flex-wrap gap-2">
        {orderedLangs.map((lang) => {
          const active = languages.includes(lang.id);
          return (
            <Link
              key={lang.id}
              to={`/search?q=${encodeURIComponent(lang.query)}`}
              className={`inline-flex items-center gap-1.5 rounded-pill px-3 py-1.5 type-[500_12px/16px] transition-colors ${
                active
                  ? 'bg-key-bg text-on-accent shadow-sm hover:opacity-90'
                  : 'bg-quinary text-secondary hover:bg-quaternary hover:text-primary'
              }`}
            >
              <span>{lang.label}</span>
              <span className="opacity-70">{lang.native}</span>
            </Link>
          );
        })}
      </div>

      {/* Curated India Charts & Genre Hubs */}
      <div className="grid grid-cols-2 gap-3 sm:grid-cols-4">
        {INDIA_CHART_HUBS.map((hub) => (
          <Link
            key={hub.id}
            to={`/search?q=${encodeURIComponent(hub.query)}`}
            className="group flex items-start gap-3 rounded-xl border border-separator bg-tertiary/55 p-3 transition-colors hover:bg-quinary"
          >
            <span className="grid size-9 flex-none place-items-center rounded-lg bg-quinary text-primary transition-transform group-hover:scale-105">
              {hub.id === 'india-top-50' ? <Sparkles size={17} /> : <Disc3 size={17} />}
            </span>
            <span className="min-w-0 flex-1">
              <span className="block truncate type-[600_13px/18px] text-primary">{hub.title}</span>
              <span className="block truncate type-[400_11px/15px] text-secondary">{hub.subtitle}</span>
            </span>
          </Link>
        ))}
      </div>
    </section>
  );
}
