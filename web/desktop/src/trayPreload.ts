import { contextBridge, ipcRenderer } from 'electron';

export type TrayPopupAction =
  | 'togglePlay'
  | 'previous'
  | 'next'
  | 'toggleShuffle'
  | 'cycleRepeat'
  | 'toggleMute'
  | 'show'
  | 'hide'
  | 'quit';

contextBridge.exposeInMainWorld('bitchordTray', {
  getState: () => ipcRenderer.invoke('bitchord-tray:get-state'),
  onState: (callback: (state: unknown) => void) => {
    const handler = (_event: unknown, state: unknown) => callback(state);
    ipcRenderer.on('bitchord-tray:state', handler);
    return () => ipcRenderer.removeListener('bitchord-tray:state', handler);
  },
  sendAction: (action: TrayPopupAction) => ipcRenderer.send('bitchord-tray:action', action),
  resize: (height: number) => ipcRenderer.send('bitchord-tray:resize', height),
  dismiss: () => ipcRenderer.send('bitchord-tray:dismiss'),
});
