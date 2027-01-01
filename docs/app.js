(() => {
  "use strict";

  const REPO = "Mahim0007/Linkora--Mobile-app-video-downloader";
  const FALLBACK_APK_64 = `https://github.com/${REPO}/releases/latest/download/app-release.apk`;
  const FALLBACK_APK_32 = `https://github.com/${REPO}/releases/latest/download/app-armeabi-v7a-release.apk`;
  const RELEASE_API = `https://api.github.com/repos/${REPO}/releases/latest`;

  const root = document.documentElement;
  const heroPreview = document.getElementById("heroPreview");
  const stageTabs = Array.from(document.querySelectorAll(".stage-tab"));
  const themeToggle = document.getElementById("themeToggle");
  const themePills = Array.from(document.querySelectorAll("[data-set-theme]"));
  const themedScreens = Array.from(document.querySelectorAll("img[data-screen]"));

  const SCREEN_ALT = {
    home: "Linkora home screen showing YouTube link preview and download controls",
    format: "Linkora format and quality sheet with 4K, 1080p, and MP3 320 kbps choices",
    library: "Linkora offline library showing active download and saved media",
    audio: "Linkora Studio audio player with tape deck VU meter and waveform",
    video: "Linkora Studio offline video player with seek controls and MP3 extraction",
    queue: "Linkora active download queue with circular progress ring",
  };

  const reducedMotion = window.matchMedia && window.matchMedia("(prefers-reduced-motion: reduce)").matches;
  const finePointer = window.matchMedia && window.matchMedia("(hover: hover) and (pointer: fine)").matches;

  function getTheme() {
    return root.getAttribute("data-theme") === "light" ? "light" : "dark";
  }

  // Sliding pill indicator for tab/toggle groups (Rule 57 & 58).
  const glideControls = [];
  function setupGlide(containerSelector, itemSelector, isActive) {
    const container = document.querySelector(containerSelector);
    if (!container) return null;
    const pill = document.createElement("span");
    pill.className = "glide-pill";
    pill.setAttribute("aria-hidden", "true");
    container.prepend(pill);
    container.classList.add("has-glide");

    const update = (instant) => {
      const items = Array.from(container.querySelectorAll(itemSelector));
      const active = items.find(isActive) || items[0];
      if (!active) return;
      if (instant) pill.style.transition = "none";
      pill.style.width = `${active.offsetWidth}px`;
      pill.style.height = `${active.offsetHeight}px`;
      pill.style.transform = `translate3d(${active.offsetLeft}px, ${active.offsetTop}px, 0)`;
      if (instant) {
        // Force reflow so subsequent switches animate smoothly.
        void pill.offsetWidth;
        pill.style.transition = "";
      }
    };
    const ctrl = { update };
    glideControls.push(ctrl);
    return ctrl;
  }

  const stageGlide = setupGlide(".stage-tabs", ".stage-tab", (el) => el.getAttribute("aria-selected") === "true");
  const themeGlide = setupGlide(".theme-toggle-row", ".theme-pill", (el) => el.getAttribute("aria-pressed") === "true");

  function refreshAllGlides(instant) {
    glideControls.forEach((c) => c.update(instant));
  }

  function applyTheme(mode, animateIcon) {
    const next = mode === "light" ? "light" : "dark";
    const changed = root.getAttribute("data-theme") !== next;
    if (animateIcon && changed && themeToggle && !reducedMotion) {
      themeToggle.classList.add("is-switching");
      setTimeout(() => themeToggle.classList.remove("is-switching"), 180);
    }
    root.setAttribute("data-theme", next);
    try {
      localStorage.setItem("linkora-web-theme", next);
    } catch (_) {
      // Ignore storage errors in private browsing.
    }
    const metaTheme = document.querySelector('meta[name="theme-color"]');
    if (metaTheme) {
      metaTheme.setAttribute("content", next === "light" ? "#f6f5f2" : "#101012");
    }
    themePills.forEach((btn) => {
      btn.setAttribute("aria-pressed", String(btn.dataset.setTheme === next));
    });
    themedScreens.forEach((img) => {
      const screen = img.dataset.screen;
      if (screen) {
        img.src = `./assets/${screen}-${next}.png`;
      }
    });
    if (themeGlide) themeGlide.update(false);
  }

  let activeScreenIdx = Math.max(0, stageTabs.findIndex((t) => t.getAttribute("aria-selected") === "true"));
  let swapToken = 0;

  function setHeroScreen(screen) {
    if (!heroPreview || !SCREEN_ALT[screen]) return;
    const nextIdx = stageTabs.findIndex((t) => t.dataset.target === screen);
    const direction = nextIdx >= activeScreenIdx ? "is-swapping-next" : "is-swapping-prev";
    const sameScreen = heroPreview.dataset.screen === screen;
    activeScreenIdx = nextIdx >= 0 ? nextIdx : activeScreenIdx;

    stageTabs.forEach((tab) => {
      tab.setAttribute("aria-selected", String(tab.dataset.target === screen));
    });
    if (stageGlide) stageGlide.update(false);

    if (sameScreen || reducedMotion) {
      heroPreview.dataset.screen = screen;
      heroPreview.src = `./assets/${screen}-${getTheme()}.png`;
      heroPreview.alt = SCREEN_ALT[screen];
      return;
    }

    const token = ++swapToken;
    heroPreview.classList.remove("is-swapping-next", "is-swapping-prev");
    heroPreview.classList.add(direction);
    setTimeout(() => {
      if (token !== swapToken) return;
      heroPreview.dataset.screen = screen;
      heroPreview.src = `./assets/${screen}-${getTheme()}.png`;
      heroPreview.alt = SCREEN_ALT[screen];
      requestAnimationFrame(() => {
        heroPreview.classList.remove("is-swapping-next", "is-swapping-prev");
      });
    }, 110);
  }

  // Full-page real-time 60fps canvas motion-video background.
  // Renders across the entire viewport (position: fixed) so every section
  // has live flowing cinema waves, light streaks, and bokeh matched to
  // Studio Graphite (dark) & Warm Paper (light).
  const bgCanvas = document.getElementById("heroBgCanvas");
  if (bgCanvas) {
    const ctx = bgCanvas.getContext("2d");
    if (ctx) {
      let w = 0;
      let h = 0;
      let dpr = 1;
      let rafId = 0;
      let t = 0;
      let pointerX = 0.5;
      let pointerY = 0.5;

      const particles = Array.from({ length: 34 }, (_, i) => ({
        x: Math.random(),
        y: Math.random(),
        r: 2.5 + Math.random() * 6.5,
        vx: 0.00025 + Math.random() * 0.00048,
        vy: -0.00018 - Math.random() * 0.00042,
        phase: i * 0.85,
        hue: i % 4,
      }));

      const streaks = Array.from({ length: 12 }, (_, i) => ({
        x: Math.random(),
        y: 0.08 + (i / 12) * 0.84,
        len: 120 + Math.random() * 190,
        speed: 0.0009 + Math.random() * 0.0012,
        alpha: 0.16 + Math.random() * 0.18,
        hue: i % 3,
      }));

      function resizeCanvas() {
        dpr = Math.min(window.devicePixelRatio || 1, 1.5);
        w = Math.max(1, window.innerWidth);
        h = Math.max(1, window.innerHeight);
        bgCanvas.width = Math.round(w * dpr);
        bgCanvas.height = Math.round(h * dpr);
        ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      }

      if (finePointer) {
        window.addEventListener("pointermove", (e) => {
          pointerX = e.clientX / Math.max(1, window.innerWidth);
          pointerY = e.clientY / Math.max(1, window.innerHeight);
        }, { passive: true });
      }

      function palette() {
        if (getTheme() === "light") {
          return {
            ribbons: [
              "rgba(201, 36, 27, 0.24)",
              "rgba(255, 45, 85, 0.18)",
              "rgba(225, 48, 108, 0.15)",
              "rgba(24, 119, 242, 0.12)",
            ],
            dots: ["#c9241b", "#ff2d55", "#e1306c", "#1877f2"],
            waveStroke: "rgba(201, 36, 27, 0.26)",
            dotAlpha: 0.36,
            streakAlphaScale: 1.0,
          };
        }
        return {
          ribbons: [
            "rgba(217, 45, 32, 0.34)",
            "rgba(255, 45, 85, 0.26)",
            "rgba(225, 48, 108, 0.20)",
            "rgba(62, 207, 142, 0.14)",
          ],
          dots: ["#ff2d55", "#d92d20", "#e1306c", "#3ecf8e"],
          waveStroke: "rgba(255, 45, 85, 0.30)",
          dotAlpha: 0.48,
          streakAlphaScale: 1.35,
        };
      }

      function drawRibbon(yBase, amp, freq, phase, color, thickness) {
        ctx.beginPath();
        const step = Math.max(18, Math.round(w / 48));
        ctx.moveTo(0, h);
        for (let x = 0; x <= w + step; x += step) {
          const y =
            yBase +
            Math.sin(x * freq + phase) * amp +
            Math.cos(x * freq * 0.52 - phase * 0.7) * (amp * 0.48) +
            (pointerY - 0.5) * 34;
          ctx.lineTo(x, y);
        }
        ctx.lineTo(w, h);
        ctx.closePath();
        const grad = ctx.createLinearGradient(0, yBase - amp, 0, yBase + thickness);
        grad.addColorStop(0, color);
        grad.addColorStop(1, "rgba(0, 0, 0, 0)");
        ctx.fillStyle = grad;
        ctx.fill();
      }

      function drawFrame() {
        t += 0.018;
        ctx.clearRect(0, 0, w, h);
        const pal = palette();

        // Flowing cinema wave ribbons
        drawRibbon(h * 0.48, 52, 0.0032, t * 1.2, pal.ribbons[0], 310);
        drawRibbon(h * 0.60, 42, 0.0041, -t * 0.95 + 1.4, pal.ribbons[1], 260);
        drawRibbon(h * 0.72, 34, 0.0028, t * 0.78 + 2.8, pal.ribbons[2], 220);
        drawRibbon(h * 0.82, 26, 0.0036, -t * 0.65 + 4.1, pal.ribbons[3], 180);

        // Soft animated horizontal frequency lines
        ctx.save();
        ctx.lineWidth = 1.8;
        ctx.strokeStyle = pal.waveStroke;
        for (let row = 0; row < 2; row += 1) {
          ctx.beginPath();
          const base = h * (0.36 + row * 0.28);
          for (let x = 0; x <= w; x += 22) {
            const y =
              base +
              Math.sin(x * 0.006 + t * (1.45 - row * 0.35) + row * 2) * (22 + row * 8) +
              (pointerX - 0.5) * 18 * (row === 0 ? 1 : -1);
            if (x === 0) ctx.moveTo(x, y);
            else ctx.lineTo(x, y);
          }
          ctx.stroke();
        }
        ctx.restore();

        // Moving diagonal cinema light streaks
        ctx.save();
        streaks.forEach((s) => {
          s.x += s.speed;
          if (s.x > 1.22) s.x = -0.22;
          const sx = s.x * w;
          const sy = s.y * h + Math.sin(t + s.y * 8) * 16;
          const sg = ctx.createLinearGradient(sx, sy, sx + s.len, sy - 22);
          sg.addColorStop(0, "rgba(0,0,0,0)");
          sg.addColorStop(0.5, pal.dots[s.hue]);
          sg.addColorStop(1, "rgba(0,0,0,0)");
          ctx.globalAlpha = s.alpha * pal.streakAlphaScale;
          ctx.strokeStyle = sg;
          ctx.lineWidth = 2.5;
          ctx.beginPath();
          ctx.moveTo(sx, sy);
          ctx.lineTo(sx + s.len, sy - 22);
          ctx.stroke();
        });
        ctx.restore();

        // Floating bokeh particles
        ctx.save();
        particles.forEach((p) => {
          p.x += p.vx;
          p.y += p.vy;
          if (p.x > 1.04) p.x = -0.04;
          if (p.y < -0.05) {
            p.y = 1.05;
            p.x = Math.random();
          }
          const px = p.x * w + (pointerX - 0.5) * p.r * 6;
          const py = p.y * h + Math.sin(t * 1.5 + p.phase) * 10;
          ctx.globalAlpha = pal.dotAlpha * (0.55 + 0.45 * Math.sin(t * 2 + p.phase));
          ctx.fillStyle = pal.dots[p.hue];
          ctx.beginPath();
          ctx.arc(px, py, p.r, 0, Math.PI * 2);
          ctx.fill();
        });
        ctx.restore();

        rafId = requestAnimationFrame(drawFrame);
      }

      function startBg() {
        if (!rafId && !document.hidden) {
          rafId = requestAnimationFrame(drawFrame);
        }
      }

      function stopBg() {
        if (rafId) {
          cancelAnimationFrame(rafId);
          rafId = 0;
        }
      }

      resizeCanvas();
      window.addEventListener("resize", resizeCanvas, { passive: true });
      document.addEventListener("visibilitychange", () => {
        if (document.hidden) stopBg();
        else startBg();
      });
      startBg();
    }
  }

  // Restore saved theme if present
  try {
    const saved = localStorage.getItem("linkora-web-theme");
    if (saved === "light" || saved === "dark") {
      applyTheme(saved, false);
    }
  } catch (_) {
    // Keep default Studio Graphite dark theme.
  }

  if (themeToggle) {
    themeToggle.addEventListener("click", () => {
      applyTheme(getTheme() === "dark" ? "light" : "dark", true);
    });
  }

  themePills.forEach((btn) => {
    btn.addEventListener("click", () => applyTheme(btn.dataset.setTheme, true));
  });

  stageTabs.forEach((tab) => {
    tab.addEventListener("click", () => setHeroScreen(tab.dataset.target));
  });

  // Position gliding pills accurately after fonts & resize.
  requestAnimationFrame(() => refreshAllGlides(true));
  if (document.fonts && document.fonts.ready) {
    document.fonts.ready.then(() => refreshAllGlides(true));
  }
  window.addEventListener("resize", () => refreshAllGlides(true), { passive: true });

  // Header glass scroll state, progress hairline & subtle hero parallax.
  const siteHeader = document.querySelector(".site-header");
  const heroStage = document.querySelector(".hero-stage");
  let scrollTicking = false;
  function updateScrollUi() {
    scrollTicking = false;
    const max = Math.max(1, document.documentElement.scrollHeight - window.innerHeight);
    const ratio = Math.min(1, Math.max(0, window.scrollY / max));
    if (siteHeader) {
      siteHeader.classList.toggle("is-scrolled", window.scrollY > 12);
      siteHeader.style.setProperty("--scroll-progress", ratio.toFixed(4));
    }
    if (heroStage && !reducedMotion) {
      const py = Math.min(44, window.scrollY * 0.09);
      heroStage.style.setProperty("--hero-parallax-y", `${(-py).toFixed(1)}px`);
    }
  }
  window.addEventListener("scroll", () => {
    if (!scrollTicking) {
      scrollTicking = true;
      requestAnimationFrame(updateScrollUi);
    }
  }, { passive: true });
  updateScrollUi();

  // Interactive 3D perspective tilt + specular glare on the hero phone.
  const heroShot = document.querySelector(".hero-shot");
  if (heroShot && finePointer && !reducedMotion) {
    heroShot.addEventListener("pointermove", (e) => {
      const rect = heroShot.getBoundingClientRect();
      const px = (e.clientX - rect.left) / rect.width;
      const py = (e.clientY - rect.top) / rect.height;
      const rotY = ((px - 0.5) * 14).toFixed(2);
      const rotX = ((0.5 - py) * 12).toFixed(2);
      heroShot.style.setProperty("--tilt-x", `${rotX}deg`);
      heroShot.style.setProperty("--tilt-y", `${rotY}deg`);
      heroShot.style.setProperty("--glare-x", `${(px * 100).toFixed(1)}%`);
      heroShot.style.setProperty("--glare-y", `${(py * 100).toFixed(1)}%`);
      heroShot.style.setProperty("--glare-opacity", "1");
    });
    heroShot.addEventListener("pointerleave", () => {
      heroShot.style.setProperty("--tilt-x", "0deg");
      heroShot.style.setProperty("--tilt-y", "0deg");
      heroShot.style.setProperty("--glare-opacity", "0");
    });
  }

  // Subtle magnetic pull on primary download CTAs (desktop pointer only, Rule 70).
  if (finePointer && !reducedMotion) {
    document.querySelectorAll(".btn-accent, .hero-actions .btn-primary").forEach((btn) => {
      btn.addEventListener("pointermove", (e) => {
        const rect = btn.getBoundingClientRect();
        const x = Math.max(-8, Math.min(8, (e.clientX - rect.left - rect.width / 2) * 0.2));
        const y = Math.max(-6, Math.min(6, (e.clientY - rect.top - rect.height / 2) * 0.2));
        btn.style.setProperty("--mag-x", `${x.toFixed(1)}px`);
        btn.style.setProperty("--mag-y", `${y.toFixed(1)}px`);
      });
      btn.addEventListener("pointerleave", () => {
        btn.style.setProperty("--mag-x", "0px");
        btn.style.setProperty("--mag-y", "0px");
      });
    });
  }

  // Staggered scroll reveals (Rules 52, 56, 78, 92).
  if (!reducedMotion && "IntersectionObserver" in window) {
    const groups = [
      document.querySelectorAll(".section-head"),
      document.querySelectorAll(".cap-item"),
      document.querySelectorAll(".screen-figure"),
      document.querySelectorAll(".theme-pair img"),
      document.querySelectorAll(".install-steps li"),
    ];
    const observer = new IntersectionObserver(
      (entries) => {
        entries.forEach((entry) => {
          if (entry.isIntersecting) {
            entry.target.classList.add("is-visible");
            observer.unobserve(entry.target);
          }
        });
      },
      { threshold: 0.12, rootMargin: "0px 0px -24px 0px" }
    );
    groups.forEach((nodeList) => {
      nodeList.forEach((el, idx) => {
        el.classList.add("reveal-ready");
        el.style.setProperty("--reveal-delay", `${Math.min(idx, 5) * 70}ms`);
        observer.observe(el);
      });
    });
  }

  // Live GitHub Releases metadata (version, size, direct APK URL).
  // New releases appear automatically: fetched on load, every 5 minutes,
  // and when the tab becomes visible again. Last known values are cached so
  // a rate-limited API never shows a stale hardcoded version.
  const RELEASE_CACHE_KEY = "linkora-latest-release";

  // The version baked into the HTML is the floor: a cached or fetched
  // value older than it must never downgrade what the visitor sees.
  function versionParts(tag) {
    const m = /^v?(\d+)\.(\d+)\.(\d+)/.exec(String(tag || "").trim());
    return m ? [Number(m[1]), Number(m[2]), Number(m[3])] : null;
  }

  function isNewerOrEqual(tag, floorTag) {
    const a = versionParts(tag);
    const b = versionParts(floorTag);
    if (!a) return false;
    if (!b) return true;
    for (let i = 0; i < 3; i += 1) {
      if (a[i] !== b[i]) return a[i] > b[i];
    }
    return true;
  }

  const staticVersionEl = document.querySelector("[data-release-version]");
  let shownVersion = staticVersionEl ? staticVersionEl.textContent.trim() : "";

  function swapText(el, nextText) {
    if (!el || el.textContent === nextText) return;
    el.textContent = nextText;
    if (reducedMotion) return;
    el.classList.remove("text-swap");
    void el.offsetWidth;
    el.classList.add("text-swap");
  }

  let prefer32Bit = false;
  let lastRelease = null;

  async function detectDeviceAbi() {
    let detected32 = false;
    try {
      const ua = navigator.userAgent || "";
      if (/Android/i.test(ua)) {
        if (navigator.userAgentData && typeof navigator.userAgentData.getHighEntropyValues === "function") {
          const high = await navigator.userAgentData.getHighEntropyValues(["bitness", "architecture"]);
          if (String(high.bitness) === "32") detected32 = true;
        } else if (/(armv7|armeabi|arm;)/i.test(ua) && !/(arm64|aarch64)/i.test(ua)) {
          detected32 = true;
        }
      }
    } catch (_) {}
    prefer32Bit = detected32;
    if (lastRelease) {
      renderRelease(lastRelease);
    } else {
      renderRelease({
        tag: shownVersion,
        size64: 0,
        url64: FALLBACK_APK_64,
        size32: 0,
        url32: FALLBACK_APK_32,
        releaseUrl: "",
      });
    }
  }

  function renderRelease(rel) {
    lastRelease = rel;
    const primaryUrl = prefer32Bit ? (rel.url32 || FALLBACK_APK_32) : (rel.url64 || FALLBACK_APK_64);
    const primarySize = prefer32Bit ? (rel.size32 || 0) : (rel.size64 || 0);
    const altUrl = prefer32Bit ? (rel.url64 || FALLBACK_APK_64) : (rel.url32 || FALLBACK_APK_32);
    const altSize = prefer32Bit ? (rel.size64 || 0) : (rel.size32 || 0);

    if (rel.tag) {
      document.querySelectorAll("[data-release-version]").forEach((el) => {
        swapText(el, rel.tag);
      });
    }
    if (primarySize > 0) {
      const mb = (primarySize / (1024 * 1024)).toFixed(1);
      document.querySelectorAll("[data-release-size]").forEach((el) => {
        swapText(el, `${mb} MB installer`);
      });
      document.querySelectorAll("[data-release-size-plain]").forEach((el) => {
        swapText(el, `${mb} MB`);
      });
    }
    document.querySelectorAll("[data-abi-badge]").forEach((el) => {
      swapText(el, prefer32Bit ? "32-bit (armeabi-v7a · Detected)" : "64-bit (arm64-v8a)");
    });
    document.querySelectorAll("[data-alt-abi-prompt]").forEach((el) => {
      el.textContent = prefer32Bit ? "Have a newer 64-bit phone?" : "Older 32-bit phone (e.g. Samsung F13)?";
    });
    document.querySelectorAll("[data-alt-abi-cta]").forEach((el) => {
      el.textContent = prefer32Bit ? "Download 64-bit APK" : "Download 32-bit APK";
    });
    if (altSize > 0) {
      const altMb = (altSize / (1024 * 1024)).toFixed(1);
      document.querySelectorAll("[data-alt-release-size]").forEach((el) => {
        swapText(el, `(${altMb} MB)`);
      });
    }
    document.querySelectorAll("[data-apk-link]").forEach((link) => {
      link.setAttribute("href", primaryUrl);
    });
    document.querySelectorAll("[data-alt-apk-link]").forEach((link) => {
      link.setAttribute("href", altUrl);
    });
    if (rel.releaseUrl) {
      document.querySelectorAll("[data-release-notes-link]").forEach((link) => {
        link.setAttribute("href", rel.releaseUrl);
      });
    }
  }

  function applyRelease(tag, size64, url64, size32, url32, releaseUrl) {
    if (!isNewerOrEqual(tag, shownVersion)) return false;
    shownVersion = tag;
    renderRelease({ tag, size64, url64, size32, url32, releaseUrl });
    return true;
  }

  try {
    const cached = JSON.parse(localStorage.getItem(RELEASE_CACHE_KEY) || "null");
    if (cached) {
      applyRelease(
        cached.tag,
        cached.size64 ?? cached.size ?? 0,
        cached.url64 ?? cached.url ?? FALLBACK_APK_64,
        cached.size32 ?? 0,
        cached.url32 ?? FALLBACK_APK_32,
        cached.releaseUrl || ""
      );
    }
  } catch (_) {}

  async function loadLatestRelease() {
    try {
      const res = await fetch(RELEASE_API, {
        headers: { Accept: "application/vnd.github+json" },
        cache: "no-store",
      });
      if (!res.ok) return;
      const data = await res.json();
      const tag = typeof data.tag_name === "string" ? data.tag_name : "";
      const assets = Array.isArray(data.assets) ? data.assets : [];
      const apk64 =
        assets.find((a) => a.name === "app-release.apk") ||
        assets.find((a) => typeof a.name === "string" && a.name.endsWith(".apk") && !a.name.includes("armeabi-v7a"));
      const apk32 = assets.find((a) => a.name === "app-armeabi-v7a-release.apk");
      const size64 = apk64 && typeof apk64.size === "number" ? apk64.size : 0;
      const url64 = apk64 && apk64.browser_download_url ? apk64.browser_download_url : FALLBACK_APK_64;
      const size32 = apk32 && typeof apk32.size === "number" ? apk32.size : 0;
      const url32 = apk32 && apk32.browser_download_url ? apk32.browser_download_url : FALLBACK_APK_32;
      const releaseUrl = typeof data.html_url === "string" ? data.html_url : "";
      // Only cache a real, non-downgrading release, so a bad or
      // rate-limited response can never erase the last known good one.
      if (applyRelease(tag, size64, url64, size32, url32, releaseUrl)) {
        try {
          localStorage.setItem(
            RELEASE_CACHE_KEY,
            JSON.stringify({ tag, size64, url64, size32, url32, releaseUrl })
          );
        } catch (_) {}
      }
    } catch (_) {
      // Cached / static fallback links remain fully functional.
    }
  }

  detectDeviceAbi();
  loadLatestRelease();
  setInterval(loadLatestRelease, 5 * 60 * 1000);
  document.addEventListener("visibilitychange", () => {
    if (!document.hidden) loadLatestRelease();
  });
})();
