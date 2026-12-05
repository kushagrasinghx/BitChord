/**
 * The desktop app's half of the bridge: the page's "relay" transport
 * (web/shared/src/bridge/client.ts, relayBridge) posts window messages, as it
 * does to the Firefox content script; this forwards them to the main process
 * and posts the answers and pushed events back.
 */
import { contextBridge, ipcRenderer } from 'electron';

const CHANNEL = 'bitchord-bridge';

window.addEventListener('message', (event: MessageEvent) => {
  if (event.origin !== location.origin) return;
  const data = event.data as { channel?: string; direction?: string; id?: string } | null;
  if (!data || data.channel !== CHANNEL || data.direction !== 'to-extension' || typeof data.id !== 'string') return;
  ipcRenderer
    .invoke('bridge:call', data)
    .then((response) => {
      if (response) window.postMessage(response, location.origin);
    })
    .catch((error: unknown) => {
      window.postMessage(
        {
          channel: CHANNEL,
          protocol: 1,
          direction: 'to-page',
          id: data.id,
          ok: false,
          error: { code: 'internal', message: String(error) },
        },
        location.origin,
      );
    });
});

ipcRenderer.on('bridge:event', (_event, payload: unknown) => {
  window.postMessage({ channel: CHANNEL, direction: 'event', payload }, location.origin);
});

ipcRenderer.send('bridge:connect');

/**
 * What the page can ask of the desktop app itself (web/app/src/lib/desktop.ts):
 * window material, zoom, theme, and sign-in in the default browser.
 */
contextBridge.exposeInMainWorld('bitchordDesktop', {
  info: () => ipcRenderer.invoke('desktop:info'),
  setPrefs: (change: object) => ipcRenderer.invoke('desktop:setPrefs', change),
  signIn: (service: 'google' | 'spotify', browser?: string) => ipcRenderer.invoke('desktop:signIn', service, browser),
  cancelSignIn: () => ipcRenderer.invoke('desktop:cancelSignIn'),
  signOut: (service: 'google' | 'spotify') => ipcRenderer.invoke('desktop:signOut', service),
  browsers: () => ipcRenderer.invoke('desktop:browsers'),
  lastSignIn: () => ipcRenderer.invoke('desktop:lastSignIn'),
  reportPlayback: (state: object) => ipcRenderer.send('desktop:playback', state),
  features: () => ipcRenderer.invoke('desktop:features'),
  setFeatures: (change: object) => ipcRenderer.invoke('desktop:setFeatures', change),
  setSleep: (value: number | 'track' | 0) => ipcRenderer.invoke('desktop:sleep', value),
  miniPlayer: () => ipcRenderer.send('desktop:mini'),
  lyricsOverlay: () => ipcRenderer.send('desktop:lyricsOverlay'),
  updateState: () => ipcRenderer.invoke('desktop:updateState'),
  checkUpdates: () => ipcRenderer.invoke('desktop:checkUpdates'),
  installUpdate: () => ipcRenderer.send('desktop:installUpdate'),
  onUpdate(listener: (state: unknown) => void) {
    const wrapped = (_event: unknown, state: unknown) => listener(state);
    ipcRenderer.on('desktop:update', wrapped);
    return () => ipcRenderer.removeListener('desktop:update', wrapped);
  },
  reportLyric: (state: object) => ipcRenderer.send('desktop:lyric', state),
  onLyricsActive(listener: (active: boolean) => void) {
    const wrapped = (_event: unknown, active: boolean) => listener(active);
    ipcRenderer.on('desktop:lyricsActive', wrapped);
    return () => ipcRenderer.removeListener('desktop:lyricsActive', wrapped);
  },
  windowAction: (action: 'minimize' | 'maximize' | 'close' | 'fullscreen') => ipcRenderer.send('desktop:window', action),
  onMedia(listener: (action: 'previous' | 'toggle' | 'next') => void) {
    const wrapped = (_event: unknown, action: 'previous' | 'toggle' | 'next') => listener(action);
    ipcRenderer.on('desktop:media', wrapped);
    return () => ipcRenderer.removeListener('desktop:media', wrapped);
  },
  onSignIn(listener: (status: { service: string; state: string; message: string }) => void) {
    const wrapped = (_event: unknown, status: { service: string; state: string; message: string }) => listener(status);
    ipcRenderer.on('desktop:signin', wrapped);
    return () => ipcRenderer.removeListener('desktop:signin', wrapped);
  },
});
