import { QueryClientProvider } from '@tanstack/react-query';
import { StrictMode } from 'react';
import { createRoot } from 'react-dom/client';
import { createBrowserRouter, RouterProvider } from 'react-router';
import { queryClient } from '@/lib/queryClient';
import { routes } from '@/routes';
import '@/styles/global.css';
import '@/styles/liquid.css';

// After an update the old page's lazy chunks are gone: load the new version instead of erroring.
window.addEventListener('vite:preloadError', (event) => {
  event.preventDefault();
  if (sessionStorage.getItem('bc-reloaded-for-update') !== '1') {
    sessionStorage.setItem('bc-reloaded-for-update', '1');
    location.reload();
  }
});
window.addEventListener('load', () => setTimeout(() => sessionStorage.removeItem('bc-reloaded-for-update'), 10_000));

const router = createBrowserRouter(routes);

createRoot(document.getElementById('root')!).render(
  <StrictMode>
    <QueryClientProvider client={queryClient}>
      <RouterProvider router={router} />
    </QueryClientProvider>
  </StrictMode>,
);
