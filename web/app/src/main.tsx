import { QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, RouterProvider } from 'react-router';
import { queryClient } from '@/lib/queryClient';
import { routes } from '@/routes';
import '@/styles/global.css';

// Recover cleanly if a cached tab requests a stale lazy-loaded chunk after an update.
window.addEventListener('vite:preloadError', () => {
  window.location.reload();
});

const router = createBrowserRouter(routes);

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  </StrictMode>,
);

// Warm up InnerTube + BotGuard in the background so Home and first playback are fast.
void import('@/playback/youtube/innertube').then((m) => m.getInnertube().catch(() => {}));
void import('@/playback/youtube/botguard').then((m) => m.botguard.init().catch(() => {}));
