/** Animated staggered vertical `rounded-pill` wave loader used across the player and lyrics panel. */
export function PillLoader({ size = 20, className = '' }: { size?: number; className?: string }) {
  return (
    <span
      className={`inline-flex flex-none items-center justify-center gap-[18%] ${className}`}
      style={{ width: size, height: size }}
      aria-hidden="true"
    >
      {[0, 1, 2].map((i) => (
        <span
          key={i}
          className="h-[78%] w-[18%] rounded-pill bg-current animate-pill-wave motion-reduce:animate-none"
          style={{ animationDelay: `${i * 160}ms` }}
        />
      ))}
    </span>
  );
}
