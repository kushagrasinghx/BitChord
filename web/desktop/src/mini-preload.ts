import { contextBridge, ipcRenderer } from 'electron';

/** The Mini Player's whole API: the playing state in, control clicks out. */
contextBridge.exposeInMainWorld('mini', {
  onState(listener: (state: unknown) => void) {
    ipcRenderer.on('mini:state', (_event, state) => listener(state));
  },
  action(action: 'previous' | 'toggle' | 'next' | 'expand' | 'close') {
    ipcRenderer.send('mini:action', action);
  },
});
