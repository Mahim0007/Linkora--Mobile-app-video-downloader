(() => {
  "use strict";

  const REPO = "Mahim0007/Linkora--Mobile-app-video-downloader";
  const FALLBACK_APK = `https://github.com/${REPO}/releases/latest/download/app-release.apk`;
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

  function getTheme() {
    return root.getAttribute("data-theme") === "light" ? "light" : "dark";
  }

  function applyTheme(mode) {
    const next = mode === "light" ? "light" : "dark";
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
  }

  function setHeroScreen(screen) {
    if (!heroPreview || !SCREEN_ALT[screen]) return;
    heroPreview.dataset.screen = screen;
    heroPreview.src = `./assets/${screen}-${getTheme()}.png`;
    heroPreview.alt = SCREEN_ALT[screen];
    stageTabs.forEach((tab) => {
      tab.setAttribute("aria-selected", String(tab.dataset.target === screen));
    });
  }

  // Restore saved theme if present
  try {
    const saved = localStorage.getItem("linkora-web-theme");
    if (saved === "light" || saved === "dark") {
      applyTheme(saved);
    }
  } catch (_) {
    // Keep default Studio Graphite dark theme.
  }

  if (themeToggle) {
    themeToggle.addEventListener("click", () => {
      applyTheme(getTheme() === "dark" ? "light" : "dark");
    });
  }

  themePills.forEach((btn) => {
    btn.addEventListener("click", () => applyTheme(btn.dataset.setTheme));
  });

  stageTabs.forEach((tab) => {
    tab.addEventListener("click", () => setHeroScreen(tab.dataset.target));
  });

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

  function applyRelease(tag, sizeBytes, downloadUrl, releaseUrl) {
    if (!isNewerOrEqual(tag, shownVersion)) return false;
    shownVersion = tag;
    if (tag) {
      document.querySelectorAll("[data-release-version]").forEach((el) => {
        el.textContent = tag;
      });
    }
    if (sizeBytes > 0) {
      const mb = (sizeBytes / (1024 * 1024)).toFixed(1);
      document.querySelectorAll("[data-release-size]").forEach((el) => {
        el.textContent = `${mb} MB installer`;
      });
      document.querySelectorAll("[data-release-size-plain]").forEach((el) => {
        el.textContent = `${mb} MB`;
      });
    }
    const url = downloadUrl || FALLBACK_APK;
    document.querySelectorAll("[data-apk-link]").forEach((link) => {
      link.setAttribute("href", url);
    });
    if (releaseUrl) {
      document.querySelectorAll("[data-release-notes-link]").forEach((link) => {
        link.setAttribute("href", releaseUrl);
      });
    }
    return true;
  }

  try {
    const cached = JSON.parse(localStorage.getItem(RELEASE_CACHE_KEY) || "null");
    if (cached) applyRelease(cached.tag, cached.size, cached.url, cached.releaseUrl);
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
      const apk =
        assets.find((a) => a.name === "app-release.apk") ||
        assets.find((a) => typeof a.name === "string" && a.name.endsWith(".apk"));
      const size = apk && typeof apk.size === "number" ? apk.size : 0;
      const url = apk && apk.browser_download_url ? apk.browser_download_url : FALLBACK_APK;
      const releaseUrl = typeof data.html_url === "string" ? data.html_url : "";
      // Only cache a real, non-downgrading release, so a bad or
      // rate-limited response can never erase the last known good one.
      if (applyRelease(tag, size, url, releaseUrl)) {
        try {
          localStorage.setItem(
            RELEASE_CACHE_KEY,
            JSON.stringify({ tag, size, url, releaseUrl })
          );
        } catch (_) {}
      }
    } catch (_) {
      // Cached / static fallback links remain fully functional.
    }
  }

  loadLatestRelease();
  setInterval(loadLatestRelease, 5 * 60 * 1000);
  document.addEventListener("visibilitychange", () => {
    if (!document.hidden) loadLatestRelease();
  });
})();
