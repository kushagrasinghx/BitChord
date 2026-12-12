import { useEffect } from 'react';
import { useNavigate } from 'react-router';
import { usePlayer } from '@/state/player';
import { useUi } from '@/state/ui';
import { nextVolumeFromWheel } from './wheelVolume';

/** Typing in a field shouldn't trigger the player. */
function typing(target: EventTarget | null): boolean {
  const element = target as HTMLElement | null;
  if (!element) return false;
  return Boolean(element.isContentEditable || (typeof element.tagName === 'string' && /^(INPUT|TEXTAREA|SELECT)$/.test(element.tagName)));
}

function closestMatch(target: EventTarget | null, selector: string): boolean {
  return typeof (target as Element | null)?.closest === 'function' && Boolean((target as Element).closest(selector));
}

function inBlockingControl(target: EventTarget | null): boolean {
  return closestMatch(target, '[role="menu"], [role="alertdialog"]');
}

function focusSearch(navigate: ReturnType<typeof useNavigate>) {
  const field = document.querySelector<HTMLInputElement>('input[type="search"]');
  if (field) return field.focus();
  navigate('/search');
  // The search page is lazy: focus its field once it has rendered (for up to 3 s).
  const started = performance.now();
  const attempt = () => {
    const field = document.querySelector<HTMLInputElement>('input[type="search"]');
    if (field) field.focus();
    else if (performance.now() - started < 3000) setTimeout(attempt, 50);
  };
  attempt();
}

/**
 * Universal keyboard shortcuts across the app:
 * - Space: play/pause (even when controls/buttons are focused, outside typing/menus)
 * - F: toggle full-screen player; ⌘/Ctrl+F or "/": focus search
 * - M: toggle mute
 * - L: toggle Lyrics panel (or Lyrics tab when full-screen)
 * - ↑ / ↓ (and ⌘/Ctrl+↑/↓): volume up / down
 * - ⌘/Ctrl+→ / ←: next / previous track
 * - Esc: close full-screen player, else side panel
 */
export function useKeyboardShortcuts() {
  const navigate = useNavigate();
  useEffect(() => {
    const onKey = (event: KeyboardEvent) => {
      if (event.defaultPrevented || event.altKey) return;
      const player = usePlayer.getState();
      const command = event.metaKey || event.ctrlKey;
      const key = event.key.toLowerCase();

      if (command && key === 'k') {
        event.preventDefault();
        const ui = useUi.getState();
        return ui.setCommandPaletteOpen(!ui.commandPaletteOpen);
      }
      if (command && key === 'f') {
        event.preventDefault();
        return focusSearch(navigate);
      }
      if (useUi.getState().commandPaletteOpen) return;
      if (typing(event.target)) return;

      if ((event.key === ' ' || event.code === 'Space') && !command && !event.shiftKey) {
        if (inBlockingControl(event.target)) return;
        event.preventDefault();
        return player.togglePlay();
      }
      if (event.key === '/' && !command) {
        event.preventDefault();
        return focusSearch(navigate);
      }
      if (event.key === '?' && !command) {
        if (closestMatch(event.target, '[role="menu"], [role="alertdialog"]')) return;
        event.preventDefault();
        window.dispatchEvent(new CustomEvent('bitchord:toggle-shortcuts'));
        return;
      }
      if (event.key === 'Escape') {
        const ui = useUi.getState();
        // A menu or dialog over the player closes first, on its own.
        if (closestMatch(event.target, '[role="menu"], [role="dialog"]:not([data-full-screen])')) return;
        if (ui.fullScreen) ui.setFullScreen(false);
        else if (ui.sidePanel) ui.closeSidePanel();
        return;
      }

      if (!command && !event.shiftKey) {
        if (key === 'm') {
          if (inBlockingControl(event.target)) return;
          event.preventDefault();
          useUi.getState().revealVolume();
          return player.toggleMute();
        }
        if (key === 'f') {
          if (closestMatch(event.target, '[role="menu"], [role="dialog"]:not([data-full-screen]), [role="alertdialog"]')) return;
          const ui = useUi.getState();
          if (!player.nowPlaying && !ui.fullScreen) return;
          event.preventDefault();
          return ui.setFullScreen(!ui.fullScreen);
        }
        if (key === 'l') {
          if (closestMatch(event.target, '[role="menu"], [role="dialog"]:not([data-full-screen]), [role="alertdialog"]')) return;
          const ui = useUi.getState();
          event.preventDefault();
          if (ui.fullScreen) {
            return ui.setFullScreenPanel(ui.fullScreenPanel === 'lyrics' ? null : 'lyrics');
          }
          return ui.toggleSidePanel('lyrics');
        }
      }

      if ((event.key === 'ArrowUp' || event.key === 'ArrowDown') && !event.shiftKey) {
        if (closestMatch(event.target, '[role="menu"], [role="listbox"], [role="combobox"], [role="slider"], [role="alertdialog"]')) {
          if (!command) return;
        }
        event.preventDefault();
        useUi.getState().revealVolume();
        return player.setVolume(nextVolumeFromWheel(player.volume, event.key === 'ArrowUp' ? -1 : 1));
      }

      if (!command) return;
      switch (event.key) {
        case 'ArrowRight':
          event.preventDefault();
          return player.next();
        case 'ArrowLeft':
          event.preventDefault();
          return player.previous();
      }
    };

    // Suppress native Space button activation on keyup when Space is handled as global play/pause.
    const onKeyUp = (event: KeyboardEvent) => {
      if (event.altKey || event.metaKey || event.ctrlKey || event.shiftKey) return;
      if (event.key !== ' ' && event.code !== 'Space') return;
      if (typing(event.target) || inBlockingControl(event.target)) return;
      if (closestMatch(event.target, 'button, a, [role="button"], [role="slider"]')) {
        event.preventDefault();
      }
    };

    window.addEventListener('keydown', onKey);
    window.addEventListener('keyup', onKeyUp);
    return () => {
      window.removeEventListener('keydown', onKey);
      window.removeEventListener('keyup', onKeyUp);
    };
  }, [navigate]);
}
