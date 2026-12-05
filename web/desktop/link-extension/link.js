// Runs on BitChord's one-time sign-in page (served by the desktop app on
// 127.0.0.1). The page names the service and where to hand the session over;
// the background script does the rest. Does nothing on any other page.
(() => {
  const read = () => {
    const meta = document.querySelector('meta[name="bitchord-link"]');
    if (!meta) return;
    let request;
    try {
      request = JSON.parse(meta.content);
    } catch {
      return;
    }
    if (!/^http:\/\/127\.0\.0\.1:\d+\/[A-Za-z0-9_-]{32,}\/cookies$/.test(request.endpoint)) return;
    document.documentElement.dataset.bitchordLink = 'ready';
    chrome.runtime.sendMessage({ type: 'bitchord-link', service: request.service, endpoint: request.endpoint });
  };
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', read);
  else read();
})();
