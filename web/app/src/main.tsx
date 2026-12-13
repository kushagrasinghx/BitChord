import { QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, RouterProvider } from 'react-router';
import { queryClient } from '@/lib/queryClient';
import { initCustomFont } from '@/lib/customFont';
import { routes } from '@/routes';
import '@/styles/global.css';

// Desktop shells load the entry as `/index.html` (Electron's scheme and
// the Native shell's zero://app both do); the router's index route only
// matches `/`, so normalize the entry path before creating it or every
// launch lands on the catch-all 404 page.
if (window.location.pathname.endsWith('/index.html')) {
  const base = window.location.pathname.slice(0, -'index.html'.length);
  window.history.replaceState({}, '', `${base}${window.location.search}${window.location.hash}`);
}

initCustomFont();

const router = createBrowserRouter(routes);

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  </StrictMode>,
);
