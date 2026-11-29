import { Minus, Square, X } from 'lucide-react';
import { desktop } from '@/desktop';

/**
 * Custom window controls for the frameless Electron desktop app.
 * Renders minimize, maximize and close buttons that follow the
 * app's colour scheme (systemPrimary text on hover backgrounds
 * drawn from the design tokens).
 *
 * On the web (no desktop API) or on macOS (which keeps its own
 * traffic-light controls in titleBarStyle: 'hidden'), nothing
 * renders.
 */
export function WindowControls() {
  if (!desktop?.windowControls) return null;
  // macOS uses its native traffic lights even with titleBarStyle:'hidden'.
  if (desktop.platform === 'darwin') return null;

  const controls = desktop.windowControls;

  const btn =
    'inline-grid size-11 place-items-center text-secondary transition-colors duration-150 hover:text-primary hover:bg-quinary';

  return (
    <div
      className="fixed top-0 right-0 z-(--z-web-chrome) flex"
      style={{ WebkitAppRegion: 'no-drag' } as React.CSSProperties}
    >
      <button className={btn} onClick={() => controls.minimize()} aria-label="Minimize">
        <Minus size={16} strokeWidth={1.5} />
      </button>
      <button className={btn} onClick={() => controls.maximize()} aria-label="Maximize">
        <Square size={13} strokeWidth={1.5} />
      </button>
      <button
        className="inline-grid size-11 place-items-center text-secondary transition-colors duration-150 hover:bg-red hover:text-white"
        onClick={() => controls.close()}
        aria-label="Close"
      >
        <X size={16} strokeWidth={1.5} />
      </button>
    </div>
  );
}
