/* ============================================================
   wavr — script.js (v3, the glass pressing)
   · builds the river of album art (iTunes Search API covers)
   · glass chrome: nav, rail, progress, cursor
   · reveal / mask-rise / stagger / sheen / tilt motion
   · pressing accordion, copy chips, theme switch
   Dependency-free; respects prefers-reduced-motion.
   ============================================================ */
(function () {
  "use strict";

  var REDUCED = window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  var COARSE = window.matchMedia("(hover: none), (pointer: coarse)").matches;

  /* ------------------------------------------------------------
     The pressing library — covers via Apple's public iTunes
     Search API, © their respective labels & artists.
     ------------------------------------------------------------ */
  var COVERS = [
    { album: "cover 1", artist: "", url: "assets/r1.svg" },
    { album: "cover 2", artist: "", url: "assets/r2.svg" },
    { album: "cover 3", artist: "", url: "assets/r3.svg" },
    { album: "cover 4", artist: "", url: "assets/r4.svg" },
    { album: "cover 5", artist: "", url: "assets/r5.svg" },
    { album: "cover 6", artist: "", url: "assets/r6.svg" },
    { album: "cover 7", artist: "", url: "assets/r7.svg" },
    { album: "cover 8", artist: "", url: "assets/r8.svg" },
    { album: "cover 9", artist: "", url: "assets/r9.svg" },
    { album: "cover 10", artist: "", url: "assets/r10.svg" },
    { album: "cover 11", artist: "", url: "assets/r11.svg" }
  ];

  function $(id) { return document.getElementById(id); }
  function qs(sel, root) { return (root || document).querySelector(sel); }
  function qsa(sel, root) { return Array.prototype.slice.call((root || document).querySelectorAll(sel)); }

  /* ------------------------------------------------------------
     01 · The river — two rows drifting in opposite directions
     ------------------------------------------------------------ */
  function buildRiver() {
    var rowA = $("riverRowA");
    var rowB = $("riverRowB");
    if (!rowA || !rowB) return;

    /* second row runs the deck rotated so the two never echo */
    var deckB = COVERS.slice();
    for (var r = 0; r < 7; r++) { deckB.push(deckB.shift()); }

    function fill(row, deck) {
      var frag = document.createDocumentFragment();
      /* track = deck twice; the animation translates exactly one half */
      for (var copy = 0; copy < 2; copy++) {
        deck.forEach(function (c) {
          var cell = document.createElement("div");
          cell.className = "river__cell";
          var img = document.createElement("img");
          img.src = c.url;
          img.alt = "";
          img.width = 300; img.height = 300;
          img.decoding = "async";
          img.loading = "lazy";
          img.draggable = false;
          cell.appendChild(img);
          frag.appendChild(cell);
        });
      }
      row.appendChild(frag);
    }

    fill(rowA, COVERS);
    fill(rowB, deckB);
  }
  buildRiver();

  /* ------------------------------------------------------------
     02 · Mask-rise for display headlines (auto word-wrap)
     ------------------------------------------------------------ */
  qsa(".mask-headline").forEach(function (el) {
    if (el.children.length > 0) return; /* never destroy authored spans */
    var text = el.textContent.trim();
    el.textContent = "";
    var i = 0;
    text.split(/\s+/).forEach(function (word, idx, arr) {
      var line = document.createElement("span");
      line.className = "mask-line";
      var inner = document.createElement("span");
      inner.className = "mask-line__inner";
      inner.textContent = word;
      inner.style.transitionDelay = (i * 0.07).toFixed(2) + "s";
      i++;
      line.appendChild(inner);
      el.appendChild(line);
      if (idx < arr.length - 1) el.appendChild(document.createTextNode(" "));
    });
  });

  /* ------------------------------------------------------------
     03 · Stagger — children of a revealed group arrive in turn
     ------------------------------------------------------------ */
  qsa("[data-stagger]").forEach(function (group) {
    Array.prototype.forEach.call(group.children, function (child, i) {
      child.style.setProperty("--stagger-i", Math.min(i, 12));
    });
  });

  /* ------------------------------------------------------------
     04 · Reveal on scroll + one-time sheen sweep
     ------------------------------------------------------------ */
  var revealObs = new IntersectionObserver(function (entries) {
    entries.forEach(function (e) {
      if (!e.isIntersecting) return;
      e.target.classList.add("reveal--in");
      if (e.target.hasAttribute("data-mask")) e.target.classList.add("mask-headline--in");
      revealObs.unobserve(e.target);
    });
  }, { threshold: 0.14, rootMargin: "0px 0px -5% 0px" });

  qsa(".reveal, .mask-headline").forEach(function (el) { revealObs.observe(el); });

  var sheetObs = new IntersectionObserver(function (entries) {
    entries.forEach(function (e) {
      if (!e.isIntersecting) return;
      if (!REDUCED) e.target.classList.add("sheen--played");
      sheetObs.unobserve(e.target);
    });
  }, { threshold: 0.35 });
  qsa("[data-sheen]").forEach(function (el) { sheetObs.observe(el); });

  /* ------------------------------------------------------------
     05 · Chapter rail (desktop) + progress strip (mobile)
     ------------------------------------------------------------ */
  var sections = qsa("section[id].chapter");
  var rail = $("chapterRail");
  var gnav = $("gnav");
  var cpNum = $("cpNum"), cpTitle = $("cpTitle"), cpBar = $("cpBar");
  var navLinks = qsa(".gnav a.gnav__link");
  var railItems = [];
  var activeIdx = -1;

  if (rail) {
    sections.forEach(function (s) {
      var it = document.createElement("a");
      it.className = "chapter-rail__item";
      it.href = "#" + s.id;
      var bar = document.createElement("span");
      bar.className = "chapter-rail__bar";
      var ttl = document.createElement("span");
      ttl.className = "chapter-rail__ttl";
      ttl.textContent = (s.dataset.index || "") + " · " + (s.dataset.title || "");
      it.appendChild(bar);
      it.appendChild(ttl);
      rail.appendChild(it);
      railItems.push(it);
    });
  }

  function setActive(i) {
    if (i === activeIdx) return;
    activeIdx = i;
    railItems.forEach(function (it, k) { it.classList.toggle("chapter-rail__item--active", k === i); });
    var s = sections[i];
    if (!s) return;
    if (cpNum) cpNum.textContent = s.dataset.index || "";
    if (cpTitle) cpTitle.textContent = s.dataset.title || "";
    navLinks.forEach(function (a) {
      var on = a.getAttribute("href") === "#" + s.id;
      if (on) a.setAttribute("aria-current", "true");
      else a.removeAttribute("aria-current");
    });
  }
  setActive(0);

  var sectObs = new IntersectionObserver(function (entries) {
    entries.forEach(function (e) {
      if (e.isIntersecting) setActive(sections.indexOf(e.target));
    });
  }, { rootMargin: "-42% 0px -42% 0px", threshold: 0 });
  sections.forEach(function (s) { sectObs.observe(s); });

  /* nav pill rises once you leave the overture; progress bar fills;
     the river sleeps when scrolled past or the tab is in the background */
  var riverRows = qsa(".river__row");
  var ticking = false;

  function updateChrome() {
    ticking = false;
    var y = window.scrollY || window.pageYOffset;
    if (gnav) gnav.classList.toggle("gnav--shown", y > window.innerHeight * 0.45);
    if (riverRows.length) {
      var live = !document.hidden;
      riverRows.forEach(function (row) { row.style.animationPlayState = live ? "running" : "paused"; });
    }
    if (cpBar) {
      var max = document.documentElement.scrollHeight - window.innerHeight;
      cpBar.style.transform = "scaleX(" + (max > 0 ? Math.min(y / max, 1) : 0) + ")";
    }
  }
  function requestChrome() {
    if (ticking) return;
    ticking = true;
    requestAnimationFrame(updateChrome);
  }
  window.addEventListener("scroll", requestChrome, { passive: true });
  window.addEventListener("resize", requestChrome, { passive: true });
  document.addEventListener("visibilitychange", requestChrome);
  updateChrome();

  /* ------------------------------------------------------------
     06 · Cursor — the bright ring, resting when the pointer rests
     ------------------------------------------------------------ */
  var cursor = $("cursor");
  if (cursor && !COARSE && !REDUCED) {
    var cx = 0, cy = 0, tx = 0, ty = 0;
    var following = false;
    var seen = false;

    function follow() {
      cx += (tx - cx) * 0.18;
      cy += (ty - cy) * 0.18;
      cursor.style.transform = "translate(" + cx + "px," + cy + "px)";
      if (Math.abs(tx - cx) > 0.2 || Math.abs(ty - cy) > 0.2) {
        requestAnimationFrame(follow);
      } else {
        following = false;
      }
    }

    document.addEventListener("pointermove", function (e) {
      tx = e.clientX; ty = e.clientY;
      if (!seen) {
        seen = true;
        cx = tx; cy = ty;
        cursor.classList.add("cursor--ready");
      }
      if (!following) {
        following = true;
        requestAnimationFrame(follow);
      }
    }, { passive: true });

    document.addEventListener("pointerover", function (e) {
      if (!e.target.closest) return;
      cursor.classList.toggle("cursor--hot", !!e.target.closest("a, button, [data-copy]"));
    });

    document.addEventListener("pointerleave", function () {
      cursor.classList.remove("cursor--ready");
    });
  } else if (cursor) {
    cursor.remove();
  }

  /* ------------------------------------------------------------
     07 · Tilt — cards ride the pointer
     ------------------------------------------------------------ */
  if (!COARSE && !REDUCED) {
    qsa(".tilt").forEach(function (card) {
      var raf = null;
      card.addEventListener("pointermove", function (e) {
        if (raf) return;
        raf = requestAnimationFrame(function () {
          var r = card.getBoundingClientRect();
          var px = (e.clientX - r.left) / r.width - 0.5;
          var py = (e.clientY - r.top) / r.height - 0.5;
          card.style.transform = "perspective(900px) rotateX(" + (-py * 5).toFixed(2) + "deg) rotateY(" + (px * 5).toFixed(2) + "deg) translateY(-2px)";
          raf = null;
        });
      });
      card.addEventListener("pointerleave", function () {
        card.style.transform = "";
      });
    });
  }

  /* ------------------------------------------------------------
     08 · The pressings — expandable rows
     ------------------------------------------------------------ */
  qsa(".pressing-row").forEach(function (row) {
    var btn = qs(".pressing-row__chevron", row);
    if (!btn) return;
    btn.addEventListener("click", function () {
      var open = row.classList.toggle("pressing-row--expanded");
      btn.setAttribute("aria-expanded", open ? "true" : "false");
    });
  });

  /* ------------------------------------------------------------
     09 · Copy chips
     ------------------------------------------------------------ */
  qsa("[data-copy]").forEach(function (btn) {
    btn.addEventListener("click", function () {
      var text = btn.getAttribute("data-copy") || "";
      function done() {
        var old = btn.textContent;
        btn.textContent = "Copied ✓";
        setTimeout(function () { btn.textContent = old; }, 1600);
      }
      function fallback() {
        var ta = document.createElement("textarea");
        ta.value = text;
        ta.style.position = "fixed";
        ta.style.opacity = "0";
        document.body.appendChild(ta);
        ta.select();
        try { document.execCommand("copy"); done(); } catch (err) {}
        ta.remove();
      }
      if (navigator.clipboard && navigator.clipboard.writeText) {
        navigator.clipboard.writeText(text).then(done, fallback);
      } else fallback();
    });
  });

  /* ------------------------------------------------------------
     10 · Small courtesies — external links open safely
     ------------------------------------------------------------ */
  qsa('a[target="_blank"]').forEach(function (a) {
    var rel = a.getAttribute("rel") || "";
    if (rel.indexOf("noopener") === -1) a.setAttribute("rel", (rel + " noopener").trim());
  });

  /* ------------------------------------------------------------
     11 · Theme toggle — dark is home, light is a day trip
     ------------------------------------------------------------ */
  var modeBtn = $("modeToggle");
  if (modeBtn) {
    var metaTheme = document.querySelector('meta[name="theme-color"]');
    function paintTheme(t) {
      document.documentElement.setAttribute("data-theme", t);
      if (metaTheme) metaTheme.setAttribute("content", t === "dark" ? "#131110" : "#f6f5f2");
      modeBtn.setAttribute("aria-label", t === "dark" ? "Switch to light mode" : "Switch to dark mode");
      try { window.localStorage.setItem("wavr-theme", t); } catch (e) {}
    }
    modeBtn.addEventListener("click", function () {
      var current = document.documentElement.getAttribute("data-theme") || "dark";
      var next = current === "dark" ? "light" : "dark";
      if (document.startViewTransition && !REDUCED) {
        var r = modeBtn.getBoundingClientRect();
        var root = document.documentElement;
        root.style.setProperty("--tx", (r.left + r.width / 2) + "px");
        root.style.setProperty("--ty", (r.top + r.height / 2) + "px");
        document.startViewTransition(function () { paintTheme(next); });
      } else {
        paintTheme(next);
      }
    });
    paintTheme(document.documentElement.getAttribute("data-theme") || "dark");
  }

  /* ------------------------------------------------------------
     12 · The hero stage — pointer sway + scroll dolly
     Fine pointers only; reduced motion stands still. Mobile folds
     the fan into a snap rail, no JS needed.
     ------------------------------------------------------------ */
  var stage = $("stage");
  var stageDeck = $("stageDeck");
  if (stage && stageDeck && !REDUCED) {
    var tPx = 0, tPy = 0, cPx = 0, cPy = 0;      /* pointer, target/current */
    var tDo = 0, cDo = 0;                        /* dolly,   target/current */
    var rafOn = false;

    function schedule() {
      if (!rafOn) { rafOn = true; requestAnimationFrame(apply); }
    }
    function apply() {
      rafOn = false;
      cPx += (tPx - cPx) * 0.085;
      cPy += (tPy - cPy) * 0.085;
      cDo += (tDo - cDo) * 0.1;
      stage.style.setProperty("--px", cPx.toFixed(4));
      stage.style.setProperty("--py", cPy.toFixed(4));
      stage.style.setProperty("--dolly", cDo.toFixed(4));
      if (Math.abs(tPx - cPx) > 0.0015 || Math.abs(tPy - cPy) > 0.0015 || Math.abs(tDo - cDo) > 0.002) schedule();
    }

    if (!COARSE) {
      stage.addEventListener("pointermove", function (e) {
        var r = stage.getBoundingClientRect();
        tPx = (e.clientX - r.left) / r.width - 0.5;
        tPy = (e.clientY - r.top) / r.height - 0.5;
        schedule();
      }, { passive: true });
      stage.addEventListener("pointerleave", function () {
        tPx = 0; tPy = 0;
        schedule();
      }, { passive: true });
    }

    /* the last leg of the overture pushes the deck toward you */
    var dollyTick = false;
    function readDolly() {
      dollyTick = false;
      var y = window.scrollY || window.pageYOffset;
      if (y > window.innerHeight * 1.25) {
        if (tDo !== 0) { tDo = 0; schedule(); }
        return;
      }
      var r = stage.getBoundingClientRect();
      var enter = (r.bottom - 120) / (r.height + window.innerHeight * 0.6);
      enter = Math.max(0, Math.min(1, enter));
      var fade = Math.max(0, Math.min(1, r.bottom / (window.innerHeight * 0.75)));
      tDo = enter * fade;
      schedule();
    }
    function requestDolly() {
      if (dollyTick) return;
      dollyTick = true;
      requestAnimationFrame(readDolly);
    }
    window.addEventListener("scroll", requestDolly, { passive: true });
    window.addEventListener("resize", requestDolly, { passive: true });
    readDolly();
  }
})();
