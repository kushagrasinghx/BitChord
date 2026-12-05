import { contextBridge, ipcRenderer } from 'electron';

/** The desktop lyrics window: the line being sung in, lock/close out. */
contextBridge.exposeInMainWorld('lyrics', {
  onState(listener: (state: unknown) => void) {
    ipcRenderer.on('lyrics:state', (_event, state) => listener(state));
  },
  onLocked(listener: (locked: boolean) => void) {
    ipcRenderer.on('lyrics:locked', (_event, locked: boolean) => listener(locked));
  },
  action(action: 'lock' | 'close' | 'bigger' | 'smaller') {
    ipcRenderer.send('lyrics:action', action);
  },
});
