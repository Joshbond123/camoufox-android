/* Camoufox Stealth — Android port of Camoufox's JS fingerprint layer.
 *
 * Runs synchronously at document_start in every frame. The identity preset
 * is chosen from the natively-applied User-Agent (GeckoView's
 * userAgentOverride), so the JS values can never disagree with the UA the
 * server sees. When the UA is the device UA (identity mode = DEVICE) the
 * script leaves everything alone: the real device is already coherent.
 *
 * Ported concepts from daijro/camoufox patches (fingerprint-injection,
 * screen/timezone/audio/webgl spoofing) — see docs/COMPATIBILITY_MATRIX.md
 * for what still requires native patches.
 */
(() => {
  "use strict";

  const ua = navigator.userAgent;
  let preset = null;

  if (/Windows NT/.test(ua)) {
    preset = {
      key: "windows",
      platform: "Win32",
      oscpu: "Windows NT 10.0; Win64; x64",
      appVersion: "5.0 (Windows)",
      hardwareConcurrency: 8,
      maxTouchPoints: 0,
      screen: { w: 1920, h: 1080, aw: 1920, ah: 1040, colorDepth: 24, dpr: 1.0 },
      webgl: {
        vendor: "Google Inc. (Intel)",
        renderer: "ANGLE (Intel, Intel(R) UHD Graphics 630 Direct3D11 vs_5_0 ps_5_0, D3D11)",
        unmaskedVendor: "Intel Inc.",
        unmaskedRenderer: "Intel(R) UHD Graphics 630",
      },
      audio: { sampleRate: 44100, channels: 2, latency: 0.02 },
      timezone: "America/New_York",
      languages: ["en-US", "en"],
    };
  } else if (/Macintosh/.test(ua)) {
    preset = {
      key: "macos",
      platform: "MacIntel",
      oscpu: "Intel Mac OS X 10.15",
      appVersion: "5.0 (Macintosh)",
      hardwareConcurrency: 8,
      maxTouchPoints: 0,
      screen: { w: 1440, h: 900, aw: 1440, ah: 877, colorDepth: 30, dpr: 2.0 },
      webgl: {
        vendor: "Apple Inc.",
        renderer: "Apple M1",
        unmaskedVendor: "Apple Inc.",
        unmaskedRenderer: "Apple M1",
      },
      audio: { sampleRate: 48000, channels: 2, latency: 0.01 },
      timezone: "America/Los_Angeles",
      languages: ["en-US", "en"],
    };
  } else if (/X11; Linux/.test(ua)) {
    preset = {
      key: "linux",
      platform: "Linux x86_64",
      oscpu: "Linux x86_64",
      appVersion: "5.0 (X11)",
      hardwareConcurrency: 8,
      maxTouchPoints: 0,
      screen: { w: 1920, h: 1080, aw: 1920, ah: 1040, colorDepth: 24, dpr: 1.0 },
      webgl: {
        vendor: "Mozilla",
        renderer: "llvmpipe (LLVM 15.0.7, 256 bits)",
        unmaskedVendor: "Mesa",
        unmaskedRenderer: "llvmpipe (LLVM 15.0.7, 256 bits)",
      },
      audio: { sampleRate: 44100, channels: 2, latency: 0.02 },
      timezone: "Europe/Berlin",
      languages: ["en-US", "en"],
    };
  }

  // Device mode (or unknown UA): only harden what Camoufox hardens for
  // everyone without changing the identity.
  if (!preset) {
    try {
      Object.defineProperty(navigator, "webdriver", { get: () => undefined, configurable: true });
    } catch (e) {}
    return;
  }

  const define = (obj, prop, value) => {
    try {
      Object.defineProperty(obj, prop, {
        get: () => value,
        configurable: true,
        enumerable: true,
      });
    } catch (e) {}
  };

  const defineMethod = (obj, prop, fn) => {
    try {
      Object.defineProperty(obj, prop, {
        value: fn,
        configurable: true,
        writable: true,
        enumerable: false,
      });
    } catch (e) {}
  };

  // ---- Navigator --------------------------------------------------------
  define(Navigator.prototype, "platform", preset.platform);
  define(Navigator.prototype, "appVersion", preset.appVersion);
  define(Navigator.prototype, "hardwareConcurrency", preset.hardwareConcurrency);
  define(Navigator.prototype, "maxTouchPoints", preset.maxTouchPoints);
  define(Navigator.prototype, "oscpu", preset.oscpu);
  define(Navigator.prototype, "webdriver", undefined);
  define(Navigator.prototype, "languages", Object.freeze(preset.languages.slice()));
  define(Navigator.prototype, "language", preset.languages[0]);

  // Desktop Firefox exposes the PDF plugin set.
  try {
    const makePlugin = (name, filename, description, mimeTypes) => {
      const plugin = {
        name, filename, description,
        length: mimeTypes.length,
        item: (i) => mimeTypes[i] || null,
        namedItem: (n) => mimeTypes.find((m) => m.type === n) || null,
      };
      mimeTypes.forEach((m, i) => { plugin[i] = m; });
      return plugin;
    };
    const pdfMimes = [
      { type: "application/pdf", suffixes: "pdf", description: "Portable Document Format", enabledPlugin: null },
      { type: "text/pdf", suffixes: "pdf", description: "Portable Document Format", enabledPlugin: null },
    ];
    const pdfPlugin = makePlugin(
      "PDF Viewer",
      "internal-pdf-viewer",
      "Portable Document Format",
      pdfMimes,
    );
    pdfMimes.forEach((m) => { m.enabledPlugin = pdfPlugin; });
    const plugins = [pdfPlugin];
    plugins.item = (i) => plugins[i] || null;
    plugins.namedItem = (n) => (n === "PDF Viewer" ? pdfPlugin : null);
    plugins.refresh = () => {};
    define(Navigator.prototype, "plugins", Object.freeze(plugins));
    const mimes = Object.freeze(pdfMimes);
    mimes.item = (i) => pdfMimes[i] || null;
    mimes.namedItem = (n) => pdfMimes.find((m) => m.type === n) || null;
    define(Navigator.prototype, "mimeTypes", mimes);
  } catch (e) {}

  // ---- Screen -----------------------------------------------------------
  try {
    const s = preset.screen;
    define(Screen.prototype, "width", s.w);
    define(Screen.prototype, "height", s.h);
    define(Screen.prototype, "availWidth", s.aw);
    define(Screen.prototype, "availHeight", s.ah);
    define(Screen.prototype, "colorDepth", s.colorDepth);
    define(Screen.prototype, "pixelDepth", s.colorDepth);
    define(window, "devicePixelRatio", s.dpr);
    define(window, "innerWidth", s.w);
    define(window, "innerHeight", s.h - 87);
    define(window, "outerWidth", s.w);
    define(window, "outerHeight", s.h);
  } catch (e) {}

  // ---- WebGL ------------------------------------------------------------
  const UNMASKED_VENDOR = 0x9245;
  const UNMASKED_RENDERER = 0x9246;
  const wrapGetParameter = (proto) => {
    if (!proto || !proto.getParameter) return;
    const original = proto.getParameter;
    defineMethod(proto, "getParameter", function (param) {
      if (param === UNMASKED_VENDOR) return preset.webgl.unmaskedVendor;
      if (param === UNMASKED_RENDERER) return preset.webgl.unmaskedRenderer;
      return original.call(this, param);
    });
  };
  wrapGetParameter(window.WebGLRenderingContext && WebGLRenderingContext.prototype);
  wrapGetParameter(window.WebGL2RenderingContext && WebGL2RenderingContext.prototype);

  try {
    const patchContext = (proto) => {
      if (!proto) return;
      const originalGetParameter = proto.getParameter;
      defineMethod(proto, "getParameter", function (param) {
        if (param === 0x1f00) return preset.webgl.vendor; // VENDOR
        if (param === 0x1f01) return preset.webgl.renderer; // RENDERER
        return originalGetParameter.call(this, param);
      });
    };
    patchContext(window.WebGLRenderingContext && WebGLRenderingContext.prototype);
    patchContext(window.WebGL2RenderingContext && WebGL2RenderingContext.prototype);
  } catch (e) {}

  // ---- Audio ------------------------------------------------------------
  try {
    const AC = window.AudioContext || window.webkitAudioContext;
    if (AC) {
      Object.defineProperty(AC.prototype, "sampleRate", {
        get: () => preset.audio.sampleRate,
        configurable: true,
      });
      Object.defineProperty(AC.prototype, "baseLatency", {
        get: () => preset.audio.latency,
        configurable: true,
      });
      Object.defineProperty(AC.prototype, "outputLatency", {
        get: () => preset.audio.latency,
        configurable: true,
      });
    }
  } catch (e) {}

  // ---- Intl / timezone --------------------------------------------------
  try {
    const resolved = Intl.DateTimeFormat().resolvedOptions();
    const tz = preset.timezone;
    const OriginalDTF = Intl.DateTimeFormat;
    Intl.DateTimeFormat = function (locales, options) {
      const opts = Object.assign({}, options || {});
      if (!opts.timeZone) opts.timeZone = tz;
      return new OriginalDTF(locales, opts);
    };
    Intl.DateTimeFormat.prototype = OriginalDTF.prototype;
    define(resolved, "timeZone", tz);

    const offsetFor = (date) => {
      // Compute the preset zone offset for the given instant.
      const dtf = new OriginalDTF("en-US", {
        timeZone: tz,
        hour12: false,
        year: "numeric", month: "2-digit", day: "2-digit",
        hour: "2-digit", minute: "2-digit", second: "2-digit",
      });
      const parts = {};
      dtf.formatToParts(date).forEach((p) => { parts[p.type] = p.value; });
      const asUTC = Date.UTC(
        Number(parts.year), Number(parts.month) - 1, Number(parts.day),
        Number(parts.hour) % 24, Number(parts.minute), Number(parts.second),
      );
      return (asUTC - date.getTime()) / 60000;
    };
    const originalGetOffset = Date.prototype.getTimezoneOffset;
    defineMethod(Date.prototype, "getTimezoneOffset", function () {
      return -offsetFor(this);
    });
  } catch (e) {}

  // ---- Misc hardening (both modes) --------------------------------------
  try {
    Object.defineProperty(Navigator.prototype, "webdriver", {
      get: () => undefined,
      configurable: true,
    });
  } catch (e) {}
})();
