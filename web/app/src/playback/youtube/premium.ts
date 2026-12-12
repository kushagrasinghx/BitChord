import { create } from 'zustand';
import { ytAuthSnapshot } from '@/extension/useYtAuth';

/**
 * AppSettings.youtubePremiumAudio: the listener's word that their YouTube
 * account has Premium. Only a signed-in session is offered Premium's ~256 kbps
 * Opus (itag 774); the anonymous clients top out at itag 251 (~160 kbps), so
 * with this on YouTube playback asks as the signed-in user first, and the
 * player's own rule (highest-bitrate Opus) then picks 774 when it's there.
 *
 * Off by default and asked rather than detected, as on the phone: nothing
 * YouTube returns confirms the entitlement, and claiming it for an account
 * without Premium only costs the faster anonymous route.
 */
const KEY = 'bitchord:youtube-premium-audio';

interface PremiumState {
  enabled: boolean;
  setEnabled: (on: boolean) => void;
}

export const useYoutubePremium = create<PremiumState>()((set) => ({
  enabled: localStorage.getItem(KEY) === '1',
  setEnabled: (enabled) => {
    localStorage.setItem(KEY, enabled ? '1' : '0');
    set({ enabled });
  },
}));

/** Whether a YouTube resolve should start signed in for Premium's Opus: the setting is on and there's a session to use. */
export function premiumRouteActive(): boolean {
  return useYoutubePremium.getState().enabled && ytAuthSnapshot().signedIn;
}
