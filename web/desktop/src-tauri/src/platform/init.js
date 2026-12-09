/*
 * BitChord's desktop compatibility layer.
 *
 * The site (web/app) is unchanged: it finds the desktop app through
 * `window.bitchordDesktop` and talks to the bridge through window messages,
 * exactly as it does with the browser extension. This script, injected by Tauri
 * before the page's own code runs, provides both and redirects the page's
 * cross-origin requests to the app's loopback proxy, which applies the header
 * rules Electron's webRequest used to.
 */
(function () {
  'use strict';

  var PLATFORM = '__BC_PLATFORM__';
  var PROXY_ORIGIN = '__BC_PROXY_ORIGIN__';
  var PROXY_TOKEN = '__BC_PROXY_TOKEN__';
  var CALLBACK_URL = '__BC_CALLBACK_URL__';

  function internals() {
    return window.__TAURI_INTERNALS__;
  }

  function invoke(cmd, payload, options) {
    var api = internals();
    if (!api || !api.invoke) {
      return Promise.reject(new Error('BitChord is still starting.'));
    }
    return api.invoke(cmd, payload || {}, options);
  }

  function listen(event, callback) {
    var api = internals();
    if (!api || !api.transformCallback) {
      return function () {};
    }
    var handler = api.transformCallback(function (message) {
      callback(message && message.payload !== undefined ? message.payload : message);
    });
    var unlisten = null;
    invoke('plugin:event|listen', {
      event: event,
      target: { kind: 'Any' },
      handler: handler
    }).then(function (eventId) {
      unlisten = function () {
        invoke('plugin:event|unlisten', { event: event, eventId: eventId }).catch(function () {});
      };
    }).catch(function () {});
    return function () {
      if (unlisten) unlisten();
    };
  }

  // ---- The app's own API ------------------------------------------------------

  var platform = PLATFORM;

  window.bitchordDesktop = {
    platform: platform,
    settings: {
      get: function () { return invoke('desktop_settings_get'); },
      set: function (change) { return invoke('desktop_settings_set', { change: change }); }
    },
    paths: {
      root: function () { return invoke('app_root'); }
    },
    downloads: {
      save: function (name, extension, bytes) {
        return invoke('downloads_save', bytes, {
          headers: { 'x-bc-name': String(name), 'x-bc-ext': String(extension) }
        });
      },
      reveal: function (path) { return invoke('downloads_reveal', { path: path }); }
    },
    config: {
      get: function () { return invoke('config_get'); },
      set: function (patch) { return invoke('config_set', { patch: patch }); }
    },
    playback: {
      get: function () { return invoke('playback_get'); },
      set: function (state) { return invoke('playback_set', { state: state }); },
      saveNow: function (state) { invoke('playback_save_now', { state: state }).catch(function () {}); },
      updateThumbar: function (state) { invoke('thumbar_update', { state: state }).catch(function () {}); },
      onThumbarAction: function (callback) {
        return listen('bitchord-playback:thumbar-action', callback);
      }
    },
    windowControls: {
      minimize: function () { invoke('window_minimize').catch(function () {}); },
      maximize: function () { invoke('window_maximize').catch(function () {}); },
      close: function () { invoke('window_close').catch(function () {}); }
    },
    window: {
      state: function () { return invoke('window_state'); },
      setFullScreen: function (on) { return invoke('window_set_fullscreen', { on: !!on }); },
      onStateChange: function (callback) {
        return listen('bitchord-desktop:window-state', callback);
      }
    }
  };

  // ---- The bridge, over window messages --------------------------------------

  function isBridgeRequest(value) {
    return !!value && typeof value === 'object' &&
      value.channel === 'bitchord-bridge' &&
      value.direction === 'to-extension' &&
      typeof value.id === 'string' &&
      typeof value.method === 'string';
  }

  window.addEventListener('message', function (event) {
    if (event.source !== window || event.origin !== location.origin) return;
    var request = event.data;
    if (!isBridgeRequest(request)) return;
    invoke('bridge_call', { request: request }).then(function (response) {
      if (response) window.postMessage(response, location.origin);
    }).catch(function (error) {
      window.postMessage({
        channel: 'bitchord-bridge',
        protocol: 1,
        direction: 'to-page',
        id: request.id,
        ok: false,
        error: { code: 'internal', message: String(error) }
      }, location.origin);
    });
  });

  listen('bitchord-bridge:event', function (payload) {
    window.postMessage({
      channel: 'bitchord-bridge',
      direction: 'event',
      payload: payload
    }, location.origin);
  });

  // ---- Redirecting the page's requests to the loopback proxy -------------------

  function encoded(url) {
    return encodeURIComponent(url);
  }

  function proxyTarget(url, ws) {
    if (!url) return url;
    var parsed;
    try {
      parsed = new URL(url, location.href);
    } catch (error) {
      return url;
    }
    var scheme = parsed.protocol.toLowerCase();
    var media = scheme === 'bitchord-media:';
    if (media) {
      parsed = new URL('https:' + url.slice('bitchord-media:'.length));
      scheme = 'https:';
    }
    if (ws) {
      if (scheme !== 'ws:' && scheme !== 'wss:') return url;
    } else if (scheme !== 'http:' && scheme !== 'https:') {
      return url;
    }
    // Tauri's own IPC and asset protocols live on `<protocol>.localhost`
    // hosts on Windows (`http://ipc.localhost/<cmd>`); on macOS, Linux and iOS
    // they are custom schemes (`ipc://localhost`), which the scheme check
    // above already passes through. Rewriting the `.localhost` form would send
    // the IPC fetch to the loopback server instead of Tauri's invoke handler,
    // and every command (the bridge, events, the window) would fail — which
    // is why the site asked for the extension on Windows. Same for any other
    // `<protocol>.localhost` host Tauri registers; plain `localhost` with an
    // explicit port (a development server) is still proxied.
    if (parsed.hostname.endsWith('.localhost')) {
      return url;
    }
    // The app's own origin (and Vite's in development) is left alone.
    if (parsed.origin === location.origin) return url;
    if (parsed.host === location.host) return url;
    if (parsed.origin === PROXY_ORIGIN) return url;
    if (parsed.hostname === '127.0.0.1' && parsed.port && PROXY_ORIGIN.indexOf(':' + parsed.port) !== -1) {
      return url;
    }
    var wsOrigin = PROXY_ORIGIN.replace(/^http/, 'ws');
    if (ws) {
      return wsOrigin + '/__ws/' + PROXY_TOKEN + '/' + encoded(parsed.toString());
    }
    return PROXY_ORIGIN + (media ? '/__m/' : '/__p/') + PROXY_TOKEN + '/' + encoded(parsed.toString());
  }

  var realFetch = window.fetch ? window.fetch.bind(window) : null;
  if (realFetch) {
    window.fetch = function (input, init) {
      try {
        if (input instanceof Request) {
          var target = proxyTarget(input.url, false);
          if (target !== input.url) {
            try {
              return realFetch(new Request(target, input));
            } catch (error) {
              // A Request whose mode the proxy URL cannot inherit (or whose body
              // is already consumed) is copied field by field instead.
              var init = {
                method: input.method,
                headers: input.headers,
                signal: input.signal,
                cache: input.cache,
                credentials: input.credentials,
                integrity: input.integrity,
                keepalive: input.keepalive,
                mode: input.mode,
                redirect: input.redirect
              };
              if (input.method !== 'GET' && input.method !== 'HEAD') {
                return input.arrayBuffer().then(function (body) {
                  return realFetch(target, Object.assign({}, init, { body: body }));
                });
              }
              return realFetch(target, init);
            }
          }
        } else if (typeof input === 'string' || input instanceof URL) {
          var url = String(input);
          var target = proxyTarget(url, false);
          if (target !== url) return realFetch(target, init);
        }
      } catch (error) {
        // Fall through to the page's own request.
      }
      return realFetch(input, init);
    };
  }

  if (window.XMLHttpRequest && window.XMLHttpRequest.prototype) {
    var realOpen = window.XMLHttpRequest.prototype.open;
    window.XMLHttpRequest.prototype.open = function (method, url) {
      var target = proxyTarget(String(url), false);
      if (target !== String(url)) {
        arguments[1] = target;
      }
      return realOpen.apply(this, arguments);
    };
  }

  if (window.WebSocket) {
    var RealWebSocket = window.WebSocket;
    var ProxyWebSocket = function (url, protocols) {
      var target = proxyTarget(String(url), true);
      if (protocols === undefined) {
        return new RealWebSocket(target);
      }
      return new RealWebSocket(target, protocols);
    };
    ProxyWebSocket.prototype = RealWebSocket.prototype;
    ProxyWebSocket.CONNECTING = RealWebSocket.CONNECTING;
    ProxyWebSocket.OPEN = RealWebSocket.OPEN;
    ProxyWebSocket.CLOSING = RealWebSocket.CLOSING;
    ProxyWebSocket.CLOSED = RealWebSocket.CLOSED;
    window.WebSocket = ProxyWebSocket;
  }

  // ---- Addon media on the audio element ----------------------------------------

  // Shaka plays a plain addon file by assigning it to the audio element's src
  // (src= mode), which the patched fetch never sees. Electron served
  // bitchord-media:// from its main process through a registered protocol;
  // here the src is rewritten to the loopback proxy (/__m, no Origin or
  // Referer on the way out). Manifest requests (HLS/DASH) keep going through
  // fetch above, where relative segment URLs resolve against the original
  // bitchord-media:// address, which the proxy URL is never shown to.
  function patchMediaSrc(constructor) {
    if (!constructor || !constructor.prototype) return;
    var descriptor = Object.getOwnPropertyDescriptor(constructor.prototype, 'src');
    if (!descriptor || !descriptor.set || !descriptor.get) return;
    Object.defineProperty(constructor.prototype, 'src', {
      get: function () { return descriptor.get.call(this); },
      set: function (value) {
        var url = String(value);
        var target = proxyTarget(url, false);
        return descriptor.set.call(this, target === url ? value : target);
      },
      enumerable: descriptor.enumerable,
      configurable: true
    });
  }
  patchMediaSrc(window.HTMLMediaElement);
  patchMediaSrc(window.HTMLSourceElement);
  if (window.HTMLMediaElement && window.Element && window.Element.prototype && window.Element.prototype.setAttribute) {
    var realSetAttribute = window.Element.prototype.setAttribute;
    window.HTMLMediaElement.prototype.setAttribute = function (name, value) {
      if (typeof name === 'string' && name.toLowerCase() === 'src') {
        var url = String(value);
        var target = proxyTarget(url, false);
        if (target !== url) return realSetAttribute.call(this, name, target);
      }
      return realSetAttribute.call(this, name, value);
    };
  }

  // ---- Sign-ins and external links ----------------------------------------------

  // The opener plugin's automatic link handling is off (lib.rs): this app
  // routes its own windows. New-window requests reach the webview's handler on
  // most platforms, but WebView2 misses target="_blank" anchors in some
  // versions, so the layer routes them itself, exactly as Electron's
  // setWindowOpenHandler did: sign-in hosts in the app's own window, every
  // other link in the system browser.
  function routeUrl(url) {
    if (!url) return;
    invoke('open_url', { url: String(url) }).catch(function () {});
  }

  if (window.open) {
    var realWindowOpen = window.open.bind(window);
    window.open = function (url) {
      if (url !== undefined && url !== null && String(url) !== '' && String(url) !== 'about:blank') {
        routeUrl(url);
        return null;
      }
      return realWindowOpen.apply(window, arguments);
    };
  }

  function anchorOf(event) {
    var target = event.target;
    if (target && target.closest && typeof target.closest === 'function') {
      return target.closest('a[href]');
    }
    return null;
  }

  function wantsNewWindow(event, anchor) {
    if (anchor.getAttribute) {
      var target = anchor.getAttribute('target');
      // A target that names a new browsing context (_blank, a window name);
      // _self/_parent/_top stay in this one.
      if (target && !/^_(self|parent|top)$/i.test(target)) return true;
    }
    return !!(event.ctrlKey || event.metaKey || event.shiftKey);
  }

  document.addEventListener('click', function (event) {
    if (event.button !== 0 || event.defaultPrevented) return;
    var anchor = anchorOf(event);
    if (!anchor || !anchor.href) return;
    if (!wantsNewWindow(event, anchor)) return;
    event.preventDefault();
    event.stopPropagation();
    routeUrl(anchor.href);
  }, true);

  document.addEventListener('auxclick', function (event) {
    if (event.button !== 1 || event.defaultPrevented) return;
    var anchor = anchorOf(event);
    if (!anchor || !anchor.href) return;
    event.preventDefault();
    event.stopPropagation();
    routeUrl(anchor.href);
  }, true);

  // ---- The frameless window's drag region -------------------------------------

  function interactive(target) {
    return !!(target && target.closest && target.closest('button,a,input,select,textarea,[role="button"]'));
  }

  document.addEventListener('mousedown', function (event) {
    if (event.button !== 0 || event.clientY > 32) return;
    if (interactive(event.target)) return;
    invoke('plugin:window|start_dragging').catch(function () {});
  }, true);

  document.addEventListener('dblclick', function (event) {
    if (event.button !== 0 || event.clientY > 32) return;
    if (interactive(event.target)) return;
    invoke('window_maximize').catch(function () {});
  }, true);

})();
