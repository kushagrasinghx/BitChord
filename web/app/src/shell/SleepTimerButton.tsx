import { useCallback, useState } from 'react';
import { Menu, MenuHeader, MenuItem, MenuSeparator } from '@/components/Menu';
import { MoonIcon } from '@/components/icons/Transport';
import { SLEEP_TIMER_PRESETS, useSleepTimer } from '@/state/sleepTimer';

/** Formats remaining seconds like "45:00" or "1:30:00". */
export function formatSleepRemaining(sec: number): string {
  const h = Math.floor(sec / 3600);
  const m = Math.floor((sec % 3600) / 60);
  const s = sec % 60;
  const mm = String(m).padStart(2, '0');
  const ss = String(s).padStart(2, '0');
  return h > 0 ? `${h}:${mm}:${ss}` : `${m}:${ss}`;
}

interface Props {
  /** Base button classes from PlayerBar. */
  className?: string;
}

/**
 * Sleep Timer button and contextual menu on the player bar.
 * Displays the remaining countdown while timed mode is active.
 */
export function SleepTimerButton({ className }: Props) {
  const mode = useSleepTimer((s) => s.mode);
  const preset = useSleepTimer((s) => s.preset);
  const remainingSec = useSleepTimer((s) => s.remainingSec);
  const set = useSleepTimer((s) => s.set);
  const cancel = useSleepTimer((s) => s.cancel);

  const [anchor, setAnchor] = useState<HTMLElement | null>(null);
  const close = useCallback(() => setAnchor(null), []);

  const isActive = mode !== null;
  const showCountdown = isActive && remainingSec !== null;
  const label = showCountdown
    ? `Sleep Timer: ${formatSleepRemaining(remainingSec)} remaining`
    : isActive
      ? 'Sleep Timer: End of Track'
      : 'Sleep Timer';

  return (
    <>
      <button
        type="button"
        className={`${className ?? ''} ${showCountdown ? 'inline-flex! min-w-6 shrink-0 items-center justify-center px-1.5 whitespace-nowrap text-key' : ''}`}
        style={showCountdown ? { width: 'auto' } : undefined}
        aria-label={label}
        aria-pressed={isActive}
        aria-haspopup="menu"
        aria-expanded={anchor !== null}
        title={label}
        onClick={(e) => setAnchor(anchor ? null : e.currentTarget)}
      >
        {showCountdown ? (
          <span className="text-[11px] leading-none font-semibold tabular-nums">{formatSleepRemaining(remainingSec)}</span>
        ) : (
          <MoonIcon size={18} />
        )}
      </button>

      {anchor && (
        <Menu anchor={anchor} placement="above-end" onClose={close} label="Sleep Timer">
          <MenuHeader>Sleep Timer</MenuHeader>
          {isActive && (
            <>
              <MenuItem
                destructive
                onSelect={() => {
                  cancel();
                  close();
                }}
              >
                Cancel Timer{showCountdown ? ` (${formatSleepRemaining(remainingSec)})` : ''}
              </MenuItem>
              <MenuSeparator />
            </>
          )}
          <MenuItem
            checked={mode === 'end-of-track'}
            onSelect={() => {
              set('end-of-track');
              close();
            }}
          >
            End of Track
          </MenuItem>
          {SLEEP_TIMER_PRESETS.map((minutes) => (
            <MenuItem
              key={minutes}
              checked={mode === 'timed' && preset === minutes}
              onSelect={() => {
                set(minutes);
                close();
              }}
            >
              {minutes} minutes
            </MenuItem>
          ))}
        </Menu>
      )}
    </>
  );
}
