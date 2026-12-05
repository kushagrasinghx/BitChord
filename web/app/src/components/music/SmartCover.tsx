import { Ear, History, Hourglass, Moon, Repeat, Sparkles, Star, Sunrise, Trophy, type LucideIcon } from 'lucide-react';
import type { SmartPlaylist } from '@/state/history';

/** Each smart playlist's own glyph, so they tell apart at a glance (and in the collapsed sidebar). */
const GLYPHS: Record<string, LucideIcon> = {
  'on-repeat': Repeat,
  'top-25': Trophy,
  'all-time': Star,
  forgotten: Hourglass,
  'late-night': Moon,
  mornings: Sunrise,
  'one-hit': Ear,
  history: History,
};

/** A smart playlist's cover: its two colours and its glyph, as Music's generated covers. */
export function SmartCover({ list, size }: { list: Pick<SmartPlaylist, 'colors' | 'title'> & { id?: string }; size: number | 'fill' }) {
  const Glyph = (list.id && GLYPHS[list.id]) || Sparkles;
  const small = size !== 'fill' && size <= 32;
  return (
    <span
      className="relative grid flex-none place-items-center overflow-hidden text-white shadow-[0_0_0_0.5px_rgb(0_0_0/0.2),inset_0_0.5px_0_rgb(255_255_255/0.35)]"
      style={{
        width: size === 'fill' ? '100%' : size,
        height: size === 'fill' ? '100%' : size,
        borderRadius: size === 'fill' ? 12 : Math.max(6, size * 0.26),
        background: `linear-gradient(160deg, ${list.colors[0]}, ${list.colors[1]})`,
      }}
      aria-hidden
    >
      <Glyph size={size === 'fill' ? 64 : size * (small ? 0.54 : 0.42)} strokeWidth={small ? 2.3 : 1.6} />
    </span>
  );
}
