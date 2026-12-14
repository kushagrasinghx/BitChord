import { create } from 'zustand';

/**
 * Short confirmations ("Link copied", "Removed from playlist"), the phone's
 * Toast: one at a time, bottom centre, gone after a few seconds. An action
 * ("Show") rides along when there's somewhere to go.
 */
export interface Toast {
  id: number;
  message: string;
  action?: { label: string; run: () => void };
}

interface ToastState {
  current: Toast | null;
  dismiss: () => void;
}

const SHOW_MS = 3200;
let nextId = 1;
let timer: ReturnType<typeof setTimeout> | null = null;

export const useToast = create<ToastState>()((set) => ({
  current: null,
  dismiss: () => {
    if (timer) clearTimeout(timer);
    timer = null;
    set({ current: null });
  },
}));

export function toast(message: string, action?: Toast['action'], ms = SHOW_MS): void {
  if (timer) clearTimeout(timer);
  const id = nextId++;
  useToast.setState({ current: { id, message, action } });
  timer = setTimeout(() => {
    if (useToast.getState().current?.id === id) useToast.setState({ current: null });
  }, ms);
}

/** Copies [text] and says so; the failure is said too (a clipboard the page may not use). */
export async function copyText(text: string, done: string): Promise<boolean> {
  try {
    await navigator.clipboard.writeText(text);
    toast(done);
    return true;
  } catch {
    toast('Couldn’t copy to the clipboard');
    return false;
  }
}
