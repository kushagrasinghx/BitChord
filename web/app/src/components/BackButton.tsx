import { ChevronLeft } from 'lucide-react';
import { useNavigate } from 'react-router';

const base =
  'inline-grid size-9 flex-none place-items-center rounded-full transition-[background-color,color] duration-150 focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-key';

const variants = {
  // On the page: the same quiet grey circle as the artwork actions.
  default: 'bg-quinary text-primary hover:bg-quaternary',
  // Over a photograph: a dark glass circle so the glyph stays white.
  overlay: 'bg-black/35 text-white [backdrop-filter:blur(12px)] hover:bg-black/50',
};

/**
 * The chevron at the top of a detail page. It steps back through the history
 * it came from, and falls back to `fallback` when the page was opened directly
 * (an invite link, a fresh window) and there is nowhere to step back to.
 */
export function BackButton({
  className = '',
  fallback = '/home',
  label = 'Back',
  variant = 'default',
}: {
  className?: string;
  fallback?: string;
  label?: string;
  variant?: keyof typeof variants;
}) {
  const navigate = useNavigate();
  return (
    <button
      type="button"
      className={`${base} ${variants[variant]} ${className}`}
      aria-label={label}
      title={label}
      onClick={() => {
        const index = (window.history.state as { idx?: number } | null)?.idx ?? 0;
        if (index > 0) navigate(-1);
        else navigate(fallback);
      }}
    >
      <ChevronLeft size={20} strokeWidth={2.2} />
    </button>
  );
}
