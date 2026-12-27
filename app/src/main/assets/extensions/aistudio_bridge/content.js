(() => {
  "use strict";

  const HOST = "aistudio.google.com";
  const LOGIN_HOSTS = [
    "accounts.google.com",
    "accounts.googleusercontent.com",
    "accounts.youtube.com",
    "myaccount.google.com",
    "login.google.com",
    "signin.google.com",
    "gds.google.com",
    "consent.google.com",
    "oauth2.googleapis.com"
  ];

  const host = location.hostname;
  if (host !== HOST || LOGIN_HOSTS.some((h) => host === h || host.endsWith("." + h))) return;
  if (window.__aisContentBridgeInitialized) return;
  window.__aisContentBridgeInitialized = true;

  const runtime =
    globalThis.browser?.runtime || globalThis.chrome?.runtime || null;
  const promiseRuntime = Boolean(globalThis.browser?.runtime);

  const THEME_KEY = "ais_client_theme";
  const MAX_DOWNLOAD_BYTES = 25 * 1024 * 1024;
  const COOLDOWN = 1200;
  const MAX_PENDING = 120;
  const MAX_VISITS = 900;
  const MAX_BLOCKS = 160;

  const SKIP = [
    "pre", "code", "kbd", "samp", ".hljs", ".token",
    "img", "video", "svg", "canvas", "textarea", "input",
    ".cdk-overlay-backdrop", ".mat-drawer-backdrop",
    ".cdk-overlay-container", ".cdk-global-overlay-wrapper",
    "script", "style", "link", "noscript", "iframe",
    ".material-icons", '[class*="material-icons"]',
    ".material-symbols-outlined", ".material-symbols-rounded", ".material-symbols-sharp",
    '[class*="material-symbols"]', ".google-symbols",
    '[class*="symbol"]', '[class*="icon"]'
  ].join(",");

  const BUTTON = [
    "button", '[role="button"]', "a[href]", "summary",
    "mat-button", "mat-icon-button", ".mdc-button",
    ".mat-mdc-button", ".mat-mdc-icon-button",
    "ms-run-button", ".run-button", "mat-progress-spinner", "mat-spinner"
  ].join(",");

  const EXCLUDED = `${SKIP},${BUTTON}`;
  const EXCLUDED_TREE = `:is(${EXCLUDED}),:is(${EXCLUDED}) *`;
  const FONT_EXCLUDED = [
    "pre", "code", "kbd", "samp", ".hljs", ".token",
    "mat-icon", ".material-icons", ".material-icons-outlined",
    ".material-icons-round", ".material-icons-sharp",
    '[class*="material-icons"]',
    ".material-symbols-outlined", ".material-symbols-rounded", ".material-symbols-sharp",
    '[class*="material-symbols"]', ".google-symbols", '[class*="google-symbols"]',
    "svg", "math", ".katex"
  ].join(",");
  const FONT_EXCLUDED_TREE =
    `:is(${FONT_EXCLUDED}),:is(${FONT_EXCLUDED}) *`;

  const MOBILE_BASE_CSS = `
html, body {
  max-width: 100vw;
  overflow-x: hidden;
  -webkit-text-size-adjust: none !important;
  text-size-adjust: none !important;
  font-size-adjust: none !important;
}
body {
  min-height: 100dvh;
  padding-bottom: env(safe-area-inset-bottom, 0px);
  overscroll-behavior-x: none;
}
:is(body, p, li, blockquote, textarea, input, [contenteditable="true"], ms-autosize-textarea, ms-text-chunk, ms-cmark-node, .model-response-text, .user-prompt-container, .turn-content, .chat-container):not(${FONT_EXCLUDED_TREE}) {
  font-family: "Google Sans", "Roboto", "Noto Sans SC", "Noto Sans CJK SC", "PingFang SC", "MiSans", "HarmonyOS Sans SC", "Microsoft YaHei", sans-serif;
  font-size-adjust: none !important;
}
:is(ms-autosize-textarea, ms-text-chunk, ms-cmark-node, .model-response-text, .user-prompt-container, .turn-content) :is(p, span, div, li, blockquote, em, strong, sub, sup, textarea):not(${FONT_EXCLUDED_TREE}) {
  font-family: inherit;
  font-size-adjust: none !important;
}
/* 还原被 AI Studio Markdown 误将成对波浪号 ~...~ 解析为 HTML 下标 <sub> 的中文句子（保留 H2O 等真实短公式下标） */
sub[data-ais-fake-sub="1"] {
  font-size: inherit !important;
  line-height: inherit !important;
  vertical-align: baseline !important;
  position: static !important;
  top: auto !important;
  bottom: auto !important;
}
sub[data-ais-fake-sub="1"]::before,
sub[data-ais-fake-sub="1"]::after {
  content: "~";
}
* { scrollbar-width: thin; }
::-webkit-scrollbar { width: 4px; height: 4px; }
::-webkit-scrollbar-thumb { background: rgba(128,128,128,.35); border-radius: 4px; }
::-webkit-scrollbar-track { background: transparent; }
.cdk-overlay-pane, .mat-mdc-dialog-surface, [role="dialog"] {
  box-sizing: border-box;
  max-width: 100vw !important;
  max-height: 100dvh;
}
html.ais-editing-history-turn footer:has(ms-prompt-box),
html.ais-editing-history-turn ms-prompt-box,
html.ais-editing-history-turn ms-prompt-input-wrapper,
html.ais-editing-history-turn footer:has(ms-prompt-input-wrapper),
html.ais-editing-history-turn .prompt-input-wrapper-container:has(ms-prompt-input-wrapper),
html.ais-editing-history-turn .bottom-container:has(ms-prompt-input-wrapper),
html.ais-editing-history-turn [data-ais-edit-hidden="1"] {
  display: none !important;
}
ms-chat-bottom-overlay,
ms-chat-bottom-overlay .bottom-overlay,
ms-items-scrollbar::before,
ms-items-scrollbar::after {
  display: none !important;
  background: none !important;
}
ms-chat-turn.is-pinned::after {
  height: 6px !important;
  opacity: 0.35 !important;
}
ms-chat-turn.user-turn,
ms-chat-turn.user-turn .turn-content,
ms-chat-turn.user-turn .virtual-scroll-container,
ms-chat-turn.is-editing,
ms-chat-turn.is-editing .turn-content,
ms-chat-turn.is-editing .virtual-scroll-container,
.chat-turn-container.user .turn-content,
.chat-turn-container.edit,
.chat-turn-container.edit .turn-content {
  content-visibility: visible !important;
  contain: none !important;
  overflow: visible !important;
}
.chat-turn-container.user {
  padding-inline-end: 18px !important;
}
ms-prompt-chunk.user-prompt {
  overflow: visible !important;
}
ms-chat-turn.is-editing {
  scroll-margin-top: 28px !important;
  scroll-margin-bottom: 28px !important;
}
:is(ms-chat-turn, ms-prompt-chunk, ms-text-chunk, ms-chunk-editor, .chat-turn-container, .turn-content) ms-autosize-textarea:not(ms-prompt-box *):not(ms-prompt-input-wrapper *) {
  max-height: none !important;
  height: auto !important;
  overflow: visible !important;
}
:is(ms-chat-turn, ms-prompt-chunk, ms-text-chunk, ms-chunk-editor, .chat-turn-container, .turn-content) ms-autosize-textarea:not(ms-prompt-box *):not(ms-prompt-input-wrapper *)::after {
  font-family: inherit !important;
  font-size: inherit !important;
  line-height: inherit !important;
  letter-spacing: inherit !important;
}
:is(ms-chat-turn, ms-prompt-chunk, ms-text-chunk, ms-chunk-editor, .chat-turn-container, .turn-content) textarea:not(ms-prompt-box *):not(ms-prompt-input-wrapper *) {
  max-height: none !important;
  overflow-y: auto !important;
}
`;

  const discoveredVarRoles = new Map();
  let lastSheetCount = -1;
  const repaired = new WeakMap();
  const pendingNodes = new Set();
  const colorCache = new Map();

  let currentTheme = null;
  let currentFontScale = 1;
  let themeRevision = 0;
  let syncingRoot = false;
  let started = false;
  let pendingFullScan = false;
  let idleHandle = null;
  let cooldownTimer = null;
  let lastScanTime = -Infinity;
  let rootObserver = null;
  let domObserver = null;
  let observedBody = null;
  let rasterContext = null;
  let activeHistoryEditor = null;
  let historyEditExitTimer = null;
  let historyEditScrollFrame = null;
  let historyEditScrollTimer = null;
  let maxViewportHeight = window.visualViewport?.height ?? window.innerHeight;
  let historyKeyboardOpen = false;

  function send(message) {
    if (!runtime) return Promise.resolve(null);
    if (promiseRuntime) {
      try {
        return Promise.resolve(runtime.sendMessage(message)).catch(() => null);
      } catch (_) {
        return Promise.resolve(null);
      }
    }
    return new Promise((resolve) => {
      try {
        runtime.sendMessage(message, (response) => {
          const ignored = runtime.lastError;
          resolve(ignored ? null : response);
        });
      } catch (_) {
        resolve(null);
      }
    });
  }

  function readStorage(keys) {
    for (const key of keys) {
      try {
        const raw = localStorage.getItem(key);
        if (raw == null) continue;
        try {
          return JSON.parse(raw);
        } catch (_) {
          return raw;
        }
      } catch (_) {}
    }
    return null;
  }

  function writeStorage(key, value) {
    try {
      localStorage.setItem(key, JSON.stringify(value));
    } catch (_) {}
  }

  function safeColor(value) {
    if (typeof value !== "string") return null;
    const color = value.trim();
    if (!color || color.length > 160 || /[;{}<>\\]/.test(color)) return null;
    if (/\/\*|\*\/|[\u0000-\u001f\u007f]/.test(color)) return null;
    if (/\b(?:var|env|attr|url)\s*\(/i.test(color)) return null;
    if (/\b(?:inherit|initial|unset|transparent|currentcolor|revert|revert-layer)\b/i.test(color)) {
      return null;
    }
    try {
      return window.CSS?.supports("color", color) ? color : null;
    } catch (_) {
      return null;
    }
  }

  function colorRGBA(value) {
    if (colorCache.has(value)) return colorCache.get(value);
    let result = null;
    try {
      if (!rasterContext) {
        const canvas = document.createElement("canvas");
        canvas.width = canvas.height = 1;
        rasterContext = canvas.getContext("2d", { willReadFrequently: true });
      }
      if (rasterContext) {
        rasterContext.clearRect(0, 0, 1, 1);
        rasterContext.fillStyle = value;
        rasterContext.fillRect(0, 0, 1, 1);
        const data = rasterContext.getImageData(0, 0, 1, 1).data;
        result = [data[0], data[1], data[2], data[3] / 255];
      }
    } catch (_) {}
    if (colorCache.size > 512) colorCache.clear();
    colorCache.set(value, result);
    return result;
  }

  function mix(a, b, ratio) {
    const x = colorRGBA(a);
    const y = colorRGBA(b);
    if (!x || !y) return a;
    const values = x.slice(0, 3).map((v, i) =>
      Math.round(v * (1 - ratio) + y[i] * ratio)
    );
    return `rgb(${values.join(", ")})`;
  }

  function luminance(rgb) {
    const linear = rgb.slice(0, 3).map((v) => {
      const c = v / 255;
      return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
    });
    return linear[0] * 0.2126 + linear[1] * 0.7152 + linear[2] * 0.0722;
  }

  function contrast(a, b) {
    const x = luminance(a);
    const y = luminance(b);
    return (Math.max(x, y) + 0.05) / (Math.min(x, y) + 0.05);
  }

  function normalizeTheme(payload) {
    let source = payload;
    if (typeof source === "string") {
      try {
        source = JSON.parse(source);
      } catch (_) {
        source = { id: source };
      }
    }
    if (!source || typeof source !== "object" || Array.isArray(source)) source = {};
    if (source.theme && typeof source.theme === "object") source = source.theme;

    const id = typeof source.id === "string"
      ? source.id.replace(/[^a-zA-Z0-9_\-\u3400-\u9fff]/g, "").slice(0, 64)
      : "starry";
    const isLight = typeof source.isLight === "boolean"
      ? source.isLight
      : /light|paper|浅纸/i.test(id);
    const black = /black|amoled|oled|纯黑/i.test(id);
    const wallpaper = /wallpaper|壁纸/i.test(id);

    const base = isLight
      ? {
          bg: "#F8F6F0", surface: "#F0EEE7", card: "#FFFFFF",
          border: "#D6D3CA", accent: "#425DA8",
          textPrimary: "#202124", textSecondary: "#5F6368"
        }
      : black
        ? {
            bg: "#000000", surface: "#0D0D0F", card: "#151518",
            border: "#303036", accent: "#A8C7FA",
            textPrimary: "#ECEDEE", textSecondary: "#ADB0B6"
          }
        : wallpaper
          ? {
              bg: "#131622", surface: "#1B2030", card: "#232A3B",
              border: "#394359", accent: "#BAC7F5",
              textPrimary: "#EEF0F8", textSecondary: "#BAC1D2"
            }
          : {
              bg: "#0B1220", surface: "#121D30", card: "#19263B",
              border: "#30415A", accent: "#A8C7FA",
              textPrimary: "#E8EEF8", textSecondary: "#ADBBD0"
            };

    const t = { id, isLight };
    for (const key of [
      "bg", "surface", "card", "border", "accent",
      "textPrimary", "textSecondary"
    ]) {
      t[key] = safeColor(source[key]) || base[key];
    }
    t.surfaceHigh = safeColor(source.surfaceHigh) ||
      mix(t.surface, isLight ? "#FFFFFF" : t.textPrimary, isLight ? 0.38 : 0.045);
    t.surfaceHighest = safeColor(source.surfaceHighest) ||
      mix(t.surfaceHigh, isLight ? t.textPrimary : "#FFFFFF", isLight ? 0.065 : 0.055);
    const accentRGB = colorRGBA(t.accent) || [168, 199, 250, 1];
    t.onAccent = safeColor(source.onAccent) ||
      (contrast(accentRGB, [0, 0, 0]) >= contrast(accentRGB, [255, 255, 255])
        ? "#10131A" : "#FFFFFF");
    t.accentContainer = safeColor(source.accentContainer) ||
      mix(t.surface, t.accent, isLight ? 0.16 : 0.22);
    t.inverseSurface = safeColor(source.inverseSurface) || t.textPrimary;
    t.inverseOnSurface = safeColor(source.inverseOnSurface) || (isLight ? "#FFFFFF" : t.bg);
    return t;
  }

  function classifyVarName(name) {
    if (typeof name !== "string" || !/^--[a-zA-Z0-9_-]+$/.test(name)) return null;
    const n = name.toLowerCase();
    if (/inverse-on-surface/.test(n)) return "inverseOnSurface";
    if (/(inverse-surface|surface-inverse)/.test(n)) return "inverseSurface";
    if (/(error|danger|success|warn|warning|green|red|yellow|orange|pink|purple|cyan|teal|amber|blue|font|size|radius|space|gap|pad|margin|width|height|z-index|duration|ease|shadow|opacity|blur|line-height|weight|letter|transition|delay|index|scale|icon|elevation|motion|shape|state-layer-opacity|scrollbar)/.test(n)) {
      return null;
    }
    if (/(on-primary-container|on-accent-container|on-secondary-container)/.test(n)) {
      return "textPrimary";
    }
    if (/(on-primary|on-accent|primary-foreground|accent-foreground)/.test(n)) {
      return "onAccent";
    }
    if (/(button|btn|run-button|stop-button|fab|spinner|progress|send-bg|send-fg|send-border|send-disabled)/.test(n)) return null;
    if (/(^--(color-v3-|mat-sys-|gm3-sys-color-|mdc-theme-|sys-color-|color-)?(primary|accent|link|focus-ring)$|brand-primary|theme-accent|caret-color)/.test(n)) {
      return "accent";
    }
    if (/(on-surface-var|on-surface-variant|text-var|text-secondary|text-muted|muted-foreground|subtext|placeholder|hint|secondary-text)/.test(n)) {
      return "textSecondary";
    }
    if (/(on-surface|on-background|foreground|^--(color-v3-|color-)?text$|text-primary|text-main|ink-color)/.test(n)) {
      return "textPrimary";
    }
    if (/(text|foreground|fg|ink|label|placeholder|hint|title|caption|stroke|fill|caret|cursor)/.test(n)) {
      return null;
    }
    if (/(primary-container|accent-container|secondary-container|selected-container|selected-bg|active-bg|tonal-container)/.test(n)) {
      return "accentContainer";
    }
    if (/(outline-var|outline-variant|outline|border|divider|separator|stroke|hairline)/.test(n)) {
      return "border";
    }
    if (/(surface-container-lowest|surface-dim|^--(color-v3-|mat-sys-|gm3-sys-color-|mdc-theme-|sys-color-|color-)?(surface|background|bg)$|page-bg|body-background|canvas|app-bg|toolbar-bg|header-bg)/.test(n)) {
      return "bg";
    }
    if (/(surface-container-highest|container-highest|surface-highest|surface-bright|hover-bg|elevated-high|bg-highest)/.test(n)) {
      return "surfaceHighest";
    }
    if (/(surface-container-high|container-high|surface-high|surface-variant|surface-var|prompt-bg|input-bg|chip-container|(composer|user-turn|bubble|popover|dialog|menu|tooltip|well)-(bg|background|surface|container))/.test(n)) {
      return "surfaceHigh";
    }
    if (/(surface-container-low|surface-container|surface-low|nav-bg|bg-secondary|(card|panel|sidebar|drawer)-(bg|background|surface|container))/.test(n)) {
      return "surface";
    }
    return null;
  }

  function discoverCssVariables(force = false) {
    const count = document.styleSheets.length;
    if (!force && count === lastSheetCount) return false;
    lastSheetCount = count;
    let changed = false;
    const visited = new WeakSet();

    function remember(name) {
      const role = classifyVarName(name);
      if (role && discoveredVarRoles.get(name) !== role) {
        discoveredVarRoles.set(name, role);
        changed = true;
      }
    }

    function inspectStyle(style) {
      if (!style) return;
      for (let i = 0; i < style.length; i++) {
        const property = style[i];
        if (property.startsWith("--")) remember(property);
        const value = style.getPropertyValue(property);
        if (!value || !value.includes("var(")) continue;
        const pattern = /var\(\s*(--[a-zA-Z0-9_-]+)/g;
        let match;
        while ((match = pattern.exec(value))) remember(match[1]);
      }
    }

    function inspectRules(rules) {
      for (let i = 0; i < rules.length; i++) {
        const rule = rules[i];
        try {
          inspectStyle(rule.style);
          if (rule.styleSheet) inspectSheet(rule.styleSheet);
          if (rule.cssRules) inspectRules(rule.cssRules);
        } catch (_) {}
      }
    }

    function inspectSheet(sheet) {
      if (!sheet || visited.has(sheet)) return;
      visited.add(sheet);
      if (sheet.ownerNode?.id === "ais-theme-override") return;
      try {
        inspectRules(sheet.cssRules);
      } catch (_) {}
    }

    for (const sheet of document.styleSheets) inspectSheet(sheet);
    try {
      for (const sheet of document.adoptedStyleSheets || []) inspectSheet(sheet);
    } catch (_) {}

    inspectStyle(document.documentElement?.style);
    inspectStyle(document.body?.style);
    const walker = document.createTreeWalker(
      document.documentElement,
      NodeFilter.SHOW_ELEMENT,
      {
        acceptNode(node) {
          return node.matches("ms-app, app-root, [data-theme], [style*='--']")
            ? NodeFilter.FILTER_ACCEPT : NodeFilter.FILTER_SKIP;
        }
      }
    );
    let node;
    let inlineCount = 0;
    while (inlineCount < 40 && (node = walker.nextNode())) {
      inspectStyle(node.style);
      inlineCount++;
    }
    return changed;
  }

  function coreVarRoles() {
    const roles = new Map();
    const suffixes = {
      bg: ["surface", "background", "bg", "surface-container-lowest", "surface-dim"],
      surface: ["surface-container-low", "surface-container", "surface-low", "card", "panel"],
      surfaceHigh: [
        "surface-container-high", "surface-high", "surface-variant",
        "surface-var", "input-bg", "prompt-bg"
      ],
      surfaceHighest: [
        "surface-container-highest", "surface-highest", "surface-bright", "hover-bg"
      ],
      border: ["outline", "outline-var", "outline-variant", "border", "divider"],
      accent: ["primary", "accent", "link", "focus-ring"],
      onAccent: ["on-primary", "on-accent"],
      inverseSurface: ["inverse-surface"],
      inverseOnSurface: ["inverse-on-surface"],
      accentContainer: ["primary-container", "accent-container", "secondary-container"],
      textPrimary: [
        "on-surface", "on-background", "text", "text-primary",
        "on-primary-container", "on-secondary-container"
      ],
      textSecondary: [
        "on-surface-variant", "on-surface-var", "text-var", "text-secondary",
        "text-muted", "placeholder"
      ]
    };
    for (const prefix of [
      "--color-v3-", "--mat-sys-", "--gm3-sys-color-",
      "--mdc-theme-", "--sys-color-", "--color-"
    ]) {
      for (const [role, names] of Object.entries(suffixes)) {
        for (const name of names) roles.set(prefix + name, role);
      }
    }
    roles.set("--mdc-theme-text-primary-on-background", "textPrimary");
    roles.set("--mdc-theme-text-secondary-on-background", "textSecondary");
    return roles;
  }

  const CORE_ROLES = coreVarRoles();

  function guarded(selectors) {
    return selectors.split(",").map((s) =>
      `${s.trim()}:not(${EXCLUDED_TREE})`
    ).join(",\n");
  }

  function themeCSS(t) {
    const variables = new Map(CORE_ROLES);
    for (const [name, role] of discoveredVarRoles) variables.set(name, role);
    const declarations = [];
    for (const [name, role] of variables) {
      if (t[role]) declarations.push(`${name}: ${t[role]} !important;`);
    }
    const runButton = ':is(ms-run-button button, button.run-button, ms-prompt-box button.ms-button-primary, ms-prompt-input-wrapper button.run-button, ms-prompt-input-wrapper button[type="submit"])';
    const disabled = ':is(:disabled, [disabled], [aria-disabled="true"])';
    const stopButton = `:is(ms-run-button.stoppable button, ${runButton}:is(.stoppable, :has(.spin), :has(.material-symbols-outlined.spin), [aria-label*="Stop" i], [aria-label*="停止"], :has(mat-progress-spinner), :has(mat-spinner), :has(.stop-icon), :has(svg circle)))`;
    const progressCircle = ":is(svg circle, mat-progress-spinner circle, mat-spinner circle, .mdc-circular-progress__indeterminate-circle-graphic)";

    return `
:root, html, body, ms-app, app-root, .dark-theme, .light-theme,
body.dark-theme, body.light-theme, ms-prompt-box, .v4-chat {
  ${declarations.join("\n  ")}
  --color-v3-orchestrator-bubble: ${t.surfaceHigh} !important;
  --color-v3-button-container: ${t.surfaceHighest} !important;
  --color-v3-button-container-high: ${t.surfaceHighest} !important;
  --color-v3-button-container-highest: ${t.accentContainer} !important;
  --color-v3-button-container-accent: ${t.accentContainer} !important;
  --color-v3-text-on-button: ${t.textPrimary} !important;
  --v4-composer-bg-primary: ${t.surfaceHigh} !important;
  --v4-composer-send-bg: ${t.accent} !important;
  --v4-composer-send-bg-hover: ${t.accent} !important;
  --v4-composer-send-bg-active: ${t.accent} !important;
  --v4-composer-send-fg: ${t.onAccent} !important;
  --v4-composer-send-disabled-bg: ${t.surfaceHighest} !important;
  --v4-composer-send-disabled-fg: ${t.textSecondary} !important;
  --ms-composer-send-bg: ${t.accent} !important;
  --ms-composer-send-bg-hover: ${t.accent} !important;
  --ms-composer-send-bg-active: ${t.accent} !important;
  --ms-composer-send-fg: ${t.onAccent} !important;
  --ms-composer-send-border: ${t.accent} !important;
  --ms-composer-send-disabled-bg: ${t.surfaceHighest} !important;
  --ms-composer-send-disabled-fg: ${t.textSecondary} !important;
  color-scheme: ${t.isLight ? "light" : "dark"} !important;
}
${guarded("html, body, ms-app, app-root, mat-sidenav-container, mat-sidenav-content, .mat-drawer-container, .mat-drawer-content")} {
  background-color: ${t.bg} !important;
  color: ${t.textPrimary} !important;
}
${guarded("ms-toolbar, ms-header, header, mat-toolbar, .toolbar-container")} {
  background-color: ${t.bg} !important;
  color: ${t.textPrimary} !important;
  border-color: ${t.border} !important;
}
${guarded("mat-sidenav, .mat-drawer, .mat-mdc-menu-panel, .mat-mdc-dialog-surface, .mat-mdc-select-panel")} {
  background-color: ${t.surface} !important;
  color: ${t.textPrimary} !important;
  border-color: ${t.border} !important;
}
${guarded("ms-prompt-box, ms-prompt-input-wrapper")} {
  background-color: ${t.bg} !important;
}
:is(ms-prompt-box textarea, ms-prompt-input-wrapper textarea, ms-autosize-textarea textarea,
.prompt-box textarea, .prompt-input-wrapper textarea, textarea,
input[type="text"], input[type="search"], input:not([type])):not(:is(pre, code, .hljs, .token, button, [role="button"]) *) {
  background-color: transparent !important;
  color: ${t.textPrimary} !important;
  caret-color: ${t.accent} !important;
}
:is(ms-prompt-box textarea, ms-prompt-input-wrapper textarea, ms-autosize-textarea textarea) {
  border-color: transparent !important;
  box-shadow: none !important;
}
textarea::placeholder, input::placeholder {
  color: ${t.textSecondary} !important;
  opacity: 0.82 !important;
}
${runButton}:where(:not(:disabled):not([disabled]):not([aria-disabled="true"]):not(.stoppable):not(:has(.spin))) {
  background-color: ${t.accent} !important;
  color: ${t.onAccent} !important;
  border-color: ${t.accent} !important;
}
${runButton}:where(${disabled}:not(.stoppable):not(:has(.spin))) {
  background-color: ${t.surfaceHighest} !important;
  color: ${t.textSecondary} !important;
  border-color: ${t.border} !important;
}
${runButton} :is(span, div, .label, .run-button-label, .mdc-button__label, mat-icon, .material-symbols-outlined):not([class*="ripple"]) {
  color: inherit !important;
  background-color: transparent !important;
  opacity: 1 !important;
  visibility: visible !important;
}
${runButton} svg {
  color: inherit !important;
  visibility: visible !important;
}
${runButton} ${progressCircle} {
  stroke: currentColor !important;
}
${runButton} svg :is(path, rect, polygon):not([fill="none"]) {
  fill: currentColor !important;
}
${runButton} svg :is(path, line)[stroke]:not([stroke="none"]) {
  stroke: currentColor !important;
}
${stopButton} {
  background-color: ${t.accentContainer} !important;
  color: ${t.textPrimary} !important;
  border-color: ${t.accent} !important;
}
${stopButton} .spin {
  color: ${t.accent} !important;
  opacity: 1 !important;
}
${stopButton} ${progressCircle} {
  stroke: ${t.accent} !important;
}
`;
  }

  function setStyle(id, text) {
    let style = document.getElementById(id);
    if (!style || style.tagName !== "STYLE") {
      style = document.createElement("style");
      style.id = id;
      (document.head || document.documentElement).appendChild(style);
    }
    if (style.textContent !== text) style.textContent = text;
    return style;
  }

  function renderTheme() {
    if (!currentTheme) return;
    setStyle("ais-theme-override", themeCSS(currentTheme));
    let meta = document.querySelector('meta[name="theme-color"]');
    if (!meta) {
      meta = document.createElement("meta");
      meta.name = "theme-color";
      (document.head || document.documentElement)?.appendChild(meta);
    }
    if (meta && meta.content !== currentTheme.bg) meta.content = currentTheme.bg;
  }

  function syncRoot() {
    if (!currentTheme || syncingRoot) return;
    syncingRoot = true;
    if (rootObserver) rootObserver.disconnect();
    try {
      for (const el of [document.documentElement, document.body]) {
        if (!el) continue;
        el.classList.toggle("light-theme", currentTheme.isLight);
        el.classList.toggle("dark-theme", !currentTheme.isLight);
        for (const name of ["light", "dark"]) {
          if (el.classList.contains(name)) {
            el.classList.remove(name);
            el.classList.add(currentTheme.isLight ? "light" : "dark");
            break;
          }
        }
        el.setAttribute("data-theme", currentTheme.isLight ? "light" : "dark");
      }
    } finally {
      syncingRoot = false;
      observeRoots();
    }
  }

  function observeRoots() {
    if (!rootObserver) return;
    for (const el of [document.documentElement, document.body]) {
      if (el) rootObserver.observe(el, {
        attributes: true,
        attributeFilter: ["class", "data-theme"],
        subtree: false
      });
    }
  }

  function restoreRepairs() {
    for (const el of document.querySelectorAll('[data-ais-theme-fixed="1"]')) {
      const record = repaired.get(el);
      if (record) {
        for (const [property, entry] of record) {
          if (
            el.style.getPropertyValue(property) === entry.applied &&
            el.style.getPropertyPriority(property) === "important"
          ) {
            if (entry.value) {
              el.style.setProperty(property, entry.value, entry.priority);
            } else {
              el.style.removeProperty(property);
            }
          }
        }
        repaired.delete(el);
      }
      el.removeAttribute("data-ais-theme-fixed");
    }
  }

  function applyTheme(payload, options = {}) {
    currentTheme = normalizeTheme(payload);
    themeRevision++;
    pendingNodes.clear();
    restoreRepairs();
    syncRoot();
    discoverCssVariables(true);
    renderTheme();
    if (options.persist !== false) writeStorage(THEME_KEY, currentTheme);
    if (started && options.scan !== false) scanFullContrast();
    else ensurePromptButtonsReadable();
    return currentTheme;
  }

  // 阅读字号由原生 GeckoView.settings.fontSizeFactor 统一驱动，此处仅维护移动端排版与中文字体回退栈
  function applyFontScale() {
    setStyle("ais-mobile-style", MOBILE_BASE_CSS);
    if (document.documentElement) {
      document.documentElement.style.removeProperty("--ais-font-scale");
    }
    return currentFontScale;
  }

  function isExcluded(el) {
    return !el || el.nodeType !== Node.ELEMENT_NODE ||
      Boolean(el.closest(EXCLUDED));
  }

  function planRepair(el, style, writes) {
    if (el.matches("ms-prompt-chunk, ms-text-chunk, ms-chat-turn") ||
        el.closest("ms-prompt-chunk.user-prompt")) return;
    if (!currentTheme || repaired.has(el) || isExcluded(el)) return;
    if (style.backgroundImage !== "none") return;

    const bg = colorRGBA(style.backgroundColor);
    if (!bg || bg[3] < 0.72) return;
    const chroma = Math.max(...bg.slice(0, 3)) - Math.min(...bg.slice(0, 3));
    if (chroma >= 30) return;

    const rect = el.getBoundingClientRect();
    if (rect.width < 4 || rect.height < 4 ||
        rect.bottom < 0 || rect.top > innerHeight ||
        rect.right < 0 || rect.left > innerWidth) return;

    const t = currentTheme;
    const bgLum = luminance(bg);
    const radius = parseFloat(style.borderTopLeftRadius || "0") || 0;
    let replacement = null;

    if (t.isLight && bgLum < 0.12) {
      if (rect.width >= innerWidth * 0.82 && radius < 12) {
        replacement = t.bg;
      } else if (rect.width <= 260 && rect.height <= 64) {
        replacement = t.surfaceHigh;
      } else {
        replacement = t.surface;
      }
    } else if (!t.isLight) {
      if (bgLum > 0.72) {
        replacement = t.surfaceHigh;
      } else {
        const mean = (bg[0] + bg[1] + bg[2]) / 3;
        const themeBG = colorRGBA(t.bg);
        const distance = themeBG
          ? Math.hypot(bg[0] - themeBG[0], bg[1] - themeBG[1], bg[2] - themeBG[2])
          : 0;
        const deadGray = chroma <= 8 && mean >= 14 && mean <= 48;
        if (deadGray && distance > 10) {
          if (rect.width >= innerWidth * 0.80 && radius < 12) {
            replacement = t.bg;
          } else if (radius >= 12 && themeBG) {
            const themeChroma =
              Math.max(...themeBG.slice(0, 3)) - Math.min(...themeBG.slice(0, 3));
            if (themeChroma > 8 || luminance(themeBG) < 0.005) {
              replacement = t.surfaceHigh;
            }
          }
        }
      }
    }

    const properties = {};
    if (replacement) {
      properties["background-color"] = replacement;
      properties.color = t.textPrimary;
    } else {
      const foreground = colorRGBA(style.color);
      if (foreground && foreground[3] >= 0.72) {
        const composite = foreground.slice(0, 3).map((v, i) =>
          v * foreground[3] + bg[i] * (1 - foreground[3])
        );
        const primary = colorRGBA(t.textPrimary);
        if (contrast(composite, bg) < 4 && primary && contrast(primary, bg) >= 4) {
          properties.color = t.textPrimary;
        }
      }
    }
    if (Object.keys(properties).length) writes.push({ el, properties });
  }

  function applyWrites(writes, revision, allowReapply = false) {
    if (revision !== themeRevision) return;
    for (const { el, properties } of writes) {
      if (!el.isConnected || (!allowReapply && repaired.has(el))) continue;
      const record = repaired.get(el) || new Map();
      for (const [property, value] of Object.entries(properties)) {
        const previous = record.get(property);
        const original = el.style.getPropertyValue(property);
        const priority = el.style.getPropertyPriority(property);
        const entry = previous && previous.applied === original && priority === "important"
          ? previous : { value: original, priority, applied: "" };
        el.style.setProperty(property, value, "important");
        entry.applied = el.style.getPropertyValue(property);
        record.set(property, entry);
      }
      repaired.set(el, record);
      el.setAttribute("data-ais-theme-fixed", "1");
    }
  }

  function ensurePromptButtonsReadable() {
    const t = currentTheme;
    if (!t || !document.body || document.hidden) return;
    const buttons = document.querySelectorAll("ms-prompt-box button, ms-prompt-input-wrapper button, ms-run-button button");
    if (!buttons.length) return;
    const revision = themeRevision;
    const candidates = [t.textPrimary, t.onAccent, "#FFFFFF", "#10131A"];
    const writes = [];
    const contrastOn = (fg, bg) => contrast(fg.slice(0, 3).map((v, i) =>
      v * fg[3] + bg[i] * (1 - fg[3])
    ), bg);

    for (let i = 0; i < Math.min(buttons.length, 16); i++) {
      const button = buttons[i];
      const rect = button.getBoundingClientRect();
      if (rect.width < 8 || rect.height < 8) continue;
      const style = getComputedStyle(button);
      if (style.visibility !== "visible") continue;

      let effBg = colorRGBA(style.backgroundColor);
      if (!effBg || effBg[3] < 0.72) {
        let baseBg = null;
        for (let parent = button.parentElement; parent; parent = parent.parentElement) {
          const pbg = colorRGBA(getComputedStyle(parent).backgroundColor);
          if (pbg && pbg[3] >= 0.72) {
            baseBg = pbg;
            break;
          }
        }
        if (baseBg) {
          effBg = effBg && effBg[3] > 0.02
            ? [
                effBg[0] * effBg[3] + baseBg[0] * (1 - effBg[3]),
                effBg[1] * effBg[3] + baseBg[1] * (1 - effBg[3]),
                effBg[2] * effBg[3] + baseBg[2] * (1 - effBg[3]),
                1
              ]
            : baseBg;
        }
      }
      if (!effBg?.[3]) continue;

      const label = button.querySelector(".mdc-button__label, .label, .run-button-label") ||
        button.querySelector("span");
      let bestColor = null;
      let bestContrast = 0;
      for (const el of [button, label]) {
        if (!el) continue;
        const fg = colorRGBA(el === button ? style.color : getComputedStyle(el).color);
        if (!fg || contrastOn(fg, effBg) >= 2.5) continue;
        if (!bestColor) {
          for (const color of candidates) {
            const rgba = colorRGBA(color);
            const ratio = rgba ? contrastOn(rgba, effBg) : 0;
            if (ratio > bestContrast) {
              bestContrast = ratio;
              bestColor = color;
            }
          }
        }
        if (bestColor) writes.push({ el, properties: { color: bestColor } });
      }
    }
    applyWrites(writes, revision, true);
  }

  function scanNodes(roots) {
    if (!currentTheme || document.hidden) return;
    const revision = themeRevision;
    const writes = [];
    const seen = new WeakSet();
    let visits = 0;
    let blocks = 0;

    function inspect(el) {
      if (seen.has(el)) return true;
      seen.add(el);
      if (++visits > MAX_VISITS) return false;
      if (isExcluded(el)) return true;
      if (repaired.has(el)) return true;
      const style = getComputedStyle(el);
      if (
        style.display === "none" || style.visibility !== "visible" ||
        Number(style.opacity) < 0.72 ||
        !/^(block|flex|grid|inline-block|inline-flex|inline-grid|flow-root|table|list-item)/.test(style.display)
      ) return true;
      const rect = el.getBoundingClientRect();
      if (rect.width < 4 || rect.height < 4 ||
          rect.bottom < 0 || rect.top > innerHeight ||
          rect.right < 0 || rect.left > innerWidth) return true;
      if (++blocks > MAX_BLOCKS) return false;
      planRepair(el, style, writes);
      return true;
    }

    outer:
    for (const root of roots) {
      if (!root?.isConnected || root.nodeType !== Node.ELEMENT_NODE) continue;
      if (!inspect(root)) break;
      if (isExcluded(root)) continue;
      const walker = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT, {
        acceptNode(node) {
          if (node.matches(EXCLUDED)) return NodeFilter.FILTER_REJECT;
          return NodeFilter.FILTER_ACCEPT;
        }
      });
      let el;
      while ((el = walker.nextNode())) {
        if (!inspect(el)) break outer;
      }
      if (visits >= MAX_VISITS || blocks >= MAX_BLOCKS) break;
    }

    applyWrites(writes, revision);
  }

  function scanFullContrast() {
    if (!document.body || document.hidden) {
      pendingFullScan = true;
      return;
    }
    pendingFullScan = false;
    pendingNodes.clear();
    lastScanTime = performance.now();
    scanNodes([document.body]);
    ensurePromptButtonsReadable();
  }

  function refreshDiscoveredVariables() {
    if (document.hidden || !currentTheme) return;
    if (discoverCssVariables()) renderTheme();
  }

  function queueIncrementalScan() {
    if (document.hidden || idleHandle !== null || cooldownTimer !== null) return;
    const wait = Math.max(0, COOLDOWN - (performance.now() - lastScanTime));
    cooldownTimer = setTimeout(() => {
      cooldownTimer = null;
      if (document.hidden) return;
      const run = () => {
        idleHandle = null;
        if (document.hidden) return;
        lastScanTime = performance.now();
        refreshDiscoveredVariables();
        const roots = Array.from(pendingNodes);
        pendingNodes.clear();
        if (roots.length) scanNodes(roots);
        ensurePromptButtonsReadable();
      };
      idleHandle = typeof window.requestIdleCallback === "function"
        ? window.requestIdleCallback(run, { timeout: COOLDOWN })
        : window.setTimeout(run, 32);
    }, wait);
  }

  function collectNode(node) {
    if (node.nodeType !== Node.ELEMENT_NODE || isExcluded(node)) return;
    if (pendingNodes.has(node)) return;
    for (let parent = node.parentElement; parent; parent = parent.parentElement) {
      if (pendingNodes.has(parent)) return;
    }
    if (pendingNodes.size < MAX_PENDING) pendingNodes.add(node);
  }

  function markFakeSub(sub) {
    if (!sub || sub.getAttribute("data-ais-fake-sub") === "1") return;
    if (sub.closest(".katex, math, pre, code, .hljs, .token")) return;
    const text = (sub.textContent || "").trim();
    if (!text) return;
    if (/[\u4e00-\u9fff\u3000-\u303f\uff00-\uffef]/.test(text) || text.length >= 4) {
      sub.setAttribute("data-ais-fake-sub", "1");
    }
  }

  function fixFakeSubscripts(root) {
    if (!root || root.nodeType !== Node.ELEMENT_NODE) return;
    if (root.tagName === "SUB") {
      markFakeSub(root);
      return;
    }
    if (root.tagName === "PRE" || root.tagName === "CODE" || root.tagName === "SCRIPT" || root.tagName === "STYLE") {
      return;
    }
    const subs = root.getElementsByTagName("sub");
    for (let i = 0; i < subs.length; i++) {
      markFakeSub(subs[i]);
    }
  }

  const HISTORY_TURN_SELECTOR = "ms-chat-turn, ms-prompt-chunk, ms-text-chunk, ms-chunk-editor, .chat-turn-container, .turn-content, .user-prompt-container, .model-prompt-container";
  const EDITING_TURN_SELECTOR = "ms-chat-turn.is-editing, .chat-turn-container.edit";
  const COMPOSER_SELECTOR = "ms-prompt-box, ms-prompt-input-wrapper, footer";

  function isSoftKeyboardLikelyOpen() {
    const vv = window.visualViewport;
    // adjustResize 下 innerHeight 也会缩小，保留键盘弹起前的可视高度。
    return (vv?.height ?? window.innerHeight) < maxViewportHeight - 130 ||
      Boolean(vv && ((window.screen?.height &&
        vv.height < Math.min(window.innerHeight, window.screen.height) * 0.85) ||
        window.innerHeight - vv.height > 120));
  }

  function ensureEditingTurnVisible(targetEl) {
    if (!targetEl?.isConnected) return;
    const editingEl = targetEl.closest?.(EDITING_TURN_SELECTOR) || targetEl;
    const scroller = editingEl.closest?.("ms-autoscroll-container, .chat-view-container");
    const editingRect = editingEl.getBoundingClientRect();
    const bounds = scroller?.getBoundingClientRect();
    const vv = window.visualViewport;
    const top = vv?.offsetTop ?? 0;
    const containerTop = Math.max(bounds?.top ?? top, top);
    const containerBottom = Math.min(bounds?.bottom ?? Infinity, top + (vv?.height ?? window.innerHeight));
    if (!editingRect.height || containerBottom <= containerTop) return;

    // 吸顶转编辑时优先露出顶角，长文本不能为了显示底部再把顶部推回去。
    let delta = 0;
    if (editingRect.top < containerTop + 20) {
      delta = editingRect.top - (containerTop + 24);
    } else if (editingRect.bottom > containerBottom - 20) {
      delta = Math.min(editingRect.bottom - containerBottom + 24, editingRect.top - containerTop - 24);
    }
    if (!delta) return;
    if (scroller) scroller.scrollTop += delta;
    else editingEl.scrollIntoView({ block: "nearest", behavior: "auto" });
  }

  function scheduleEditingTurnVisible(targetEl) {
    if (historyEditScrollFrame !== null) cancelAnimationFrame(historyEditScrollFrame);
    clearTimeout(historyEditScrollTimer);
    historyEditScrollFrame = requestAnimationFrame(() => {
      historyEditScrollFrame = null;
      historyEditScrollTimer = setTimeout(() => {
        historyEditScrollTimer = null;
        ensureEditingTurnVisible(targetEl);
      }, 80);
    });
  }

  function isHistoryTurnEditor(el) {
    return el?.nodeType === Node.ELEMENT_NODE && el.isConnected &&
      !el.disabled && !el.matches(":disabled") && !el.readOnly &&
      (el.isContentEditable || el.matches('textarea, input[type="text"], input[type="search"], input:not([type]), [contenteditable="true"]')) &&
      !el.closest("ms-prompt-box, .prompt-box-container, ms-prompt-input-wrapper, .prompt-box, .prompt-input-wrapper, footer") &&
      !el.closest('mat-sidenav, .mat-drawer, .cdk-overlay-pane, [role="dialog"], ms-toolbar, ms-header, header, ms-system-instructions, ms-run-settings, ms-right-side-panel') &&
      Boolean(el.closest(`${HISTORY_TURN_SELECTOR}, .chat-session-content, .virtual-scroll-container, main`));
  }

  function enterHistoryEditMode(editorEl) {
    clearTimeout(historyEditExitTimer);
    historyEditExitTimer = null;
    activeHistoryEditor = editorEl;
    historyKeyboardOpen = isSoftKeyboardLikelyOpen();

    // Measure the composer ancestors before the hiding rules take effect.
    const wrapper = document.querySelector("ms-prompt-box, ms-prompt-input-wrapper");
    const shells = [];
    let parent = wrapper?.parentElement;
    for (let i = 0; i < 2 && parent; i++, parent = parent.parentElement) {
      if (parent.matches("html, body, main") || parent.contains(editorEl) ||
          parent.querySelector("ms-chat-turn, .chat-turn-container")) break;
      const rect = parent.getBoundingClientRect();
      if (rect.height > 0 && rect.height <= 300 && rect.bottom >= innerHeight * 0.55) {
        shells.push(parent);
      }
    }
    for (const shell of shells) shell.setAttribute("data-ais-edit-hidden", "1");
    document.documentElement.classList.add("ais-editing-history-turn");
    scheduleEditingTurnVisible(editorEl);
  }

  function exitHistoryEditMode() {
    clearTimeout(historyEditExitTimer);
    if (historyEditScrollFrame !== null) cancelAnimationFrame(historyEditScrollFrame);
    historyEditScrollFrame = null;
    clearTimeout(historyEditScrollTimer);
    historyEditExitTimer = historyEditScrollTimer = null;
    activeHistoryEditor = null;
    historyKeyboardOpen = false;
    document.documentElement.classList.remove("ais-editing-history-turn");
    for (const shell of document.querySelectorAll('[data-ais-edit-hidden="1"]')) {
      shell.removeAttribute("data-ais-edit-hidden");
    }
  }

  function scheduleExitHistoryEditMode(delayMs = 280) {
    if (!activeHistoryEditor || (historyEditExitTimer !== null && delayMs > 0)) return;
    clearTimeout(historyEditExitTimer);
    historyEditExitTimer = setTimeout(() => {
      historyEditExitTimer = null;
      const focused = document.activeElement;
      const editing = document.querySelector(EDITING_TURN_SELECTOR);
      if (editing && isSoftKeyboardLikelyOpen() && !focused?.closest?.(COMPOSER_SELECTOR)) return;
      if (!editing || !isHistoryTurnEditor(focused)) exitHistoryEditMode();
    }, delayMs);
  }

  function isHistoryTextarea(el) {
    return el?.nodeType === Node.ELEMENT_NODE && el.tagName === "TEXTAREA" && el.isConnected &&
      !el.closest("ms-prompt-box, .prompt-box-container, ms-prompt-input-wrapper, .prompt-box, .prompt-input-wrapper, footer") &&
      !el.closest('mat-sidenav, .mat-drawer, .cdk-overlay-pane, [role="dialog"], ms-toolbar, ms-header, header, ms-system-instructions, ms-run-settings, ms-right-side-panel') &&
      Boolean(el.closest(`${HISTORY_TURN_SELECTOR}, .chat-session-content, .virtual-scroll-container, main`));
  }

  function syncHistoryTextareaHeight(ta) {
    if (!isHistoryTextarea(ta) || ta.clientWidth < 20) return;
    const cs = getComputedStyle(ta);
    if (cs.display === "none" || cs.visibility === "hidden") return;
    const host = ta.closest("ms-autosize-textarea");
    if (host) {
      host.style.setProperty("max-height", "none", "important");
      host.style.setProperty("height", "auto", "important");
      host.style.setProperty("overflow", "visible", "important");
      if (host.getAttribute("data-value") !== ta.value) host.setAttribute("data-value", ta.value);
    }

    let scroller = ta.parentElement;
    while (scroller && scroller !== document.documentElement) {
      const ov = getComputedStyle(scroller).overflowY;
      if ((ov === "auto" || ov === "scroll") && scroller.scrollHeight > scroller.clientHeight) break;
      scroller = scroller.parentElement;
    }
    const savedScroll = scroller?.scrollTop;

    // 先让 inline-grid 的 ::after 自然撑高，仅在文本仍被裁切时补足高度。
    if (ta.dataset.aisExpanded === "1") {
      ta.style.removeProperty("height");
      ta.style.removeProperty("min-height");
      delete ta.dataset.aisExpanded;
    }
    const overflow = ta.scrollHeight - ta.clientHeight;
    if (overflow > 2) {
      // scrollHeight 含内边距，按原生盒模型换算为 min-height。
      const adjustment = cs.boxSizing === "border-box"
        ? (parseFloat(cs.borderTopWidth) || 0) + (parseFloat(cs.borderBottomWidth) || 0)
        : -((parseFloat(cs.paddingTop) || 0) + (parseFloat(cs.paddingBottom) || 0));
      ta.style.setProperty("min-height", `${Math.ceil(ta.scrollHeight + adjustment + 8)}px`, "important");
      ta.dataset.aisExpanded = "1";
    }
    if (scroller) scroller.scrollTop = savedScroll;
  }

  function scheduleHistoryTextareaSync(ta) {
    syncHistoryTextareaHeight(ta);
    requestAnimationFrame(() => syncHistoryTextareaHeight(ta));
    setTimeout(() => syncHistoryTextareaHeight(ta), 90);
    setTimeout(() => syncHistoryTextareaHeight(ta), 260);
  }

  function scanHistoryTextareas(root) {
    if (!root || root.nodeType !== Node.ELEMENT_NODE) return;
    const list = root.tagName === "TEXTAREA" ? [root] : root.getElementsByTagName("textarea");
    let first = null;
    for (const ta of list) {
      if (!isHistoryTextarea(ta)) continue;
      first ??= ta;
      scheduleHistoryTextareaSync(ta);
    }
    return first;
  }

  function setupHistoryEditFocusGuard() {
    document.addEventListener("focusin", ({ target }) => {
      if (isHistoryTextarea(target)) scheduleHistoryTextareaSync(target);
      if (isHistoryTurnEditor(target)) {
        enterHistoryEditMode(target);
      } else if (activeHistoryEditor) {
        if (target.closest?.(COMPOSER_SELECTOR)) exitHistoryEditMode();
        else scheduleExitHistoryEditMode();
      }
    }, true);
    document.addEventListener("input", ({ target }) => {
      if (isHistoryTextarea(target)) syncHistoryTextareaHeight(target);
    }, true);
    document.addEventListener("focusout", () => scheduleExitHistoryEditMode(280), true);
    // 铅笔、保存和取消可能只切换 class，点击后检查当前回合即可。
    document.addEventListener("click", ({ target }) => {
      const turn = target.closest?.("ms-chat-turn, .chat-turn-container");
      if (!turn && !activeHistoryEditor) return;
      const wasEditing = turn?.closest(EDITING_TURN_SELECTOR);
      requestAnimationFrame(() => {
        if (activeHistoryEditor && !activeHistoryEditor.contains(target)) scheduleExitHistoryEditMode(0);
        if (!turn?.isConnected || wasEditing) return;
        const editing = turn.closest(EDITING_TURN_SELECTOR) || turn.querySelector(EDITING_TURN_SELECTOR);
        if (editing) scheduleEditingTurnVisible(editing);
      });
    }, true);

    let viewportWidth = window.innerWidth;
    function onViewportResize() {
      const height = window.visualViewport?.height ?? window.innerHeight;
      // 横竖屏切换或分屏改变宽度时，重新建立高度基准。
      if (window.innerWidth !== viewportWidth) {
        viewportWidth = window.innerWidth;
        maxViewportHeight = height;
      } else {
        maxViewportHeight = Math.max(maxViewportHeight, height);
      }
      const keyboardOpen = isSoftKeyboardLikelyOpen();
      const focused = document.activeElement;
      if (!activeHistoryEditor) {
        if (keyboardOpen && isHistoryTurnEditor(focused)) enterHistoryEditMode(focused);
        return;
      }
      // Android 收起键盘后，历史输入框仍可能保留焦点。
      if (historyKeyboardOpen && !keyboardOpen) {
        exitHistoryEditMode();
        return;
      }
      historyKeyboardOpen = keyboardOpen;
      if (!activeHistoryEditor.isConnected || !isHistoryTurnEditor(focused)) scheduleExitHistoryEditMode(180);
    }
    window.visualViewport?.addEventListener("resize", onViewportResize);
    window.addEventListener("resize", onViewportResize);
    if (isHistoryTurnEditor(document.activeElement)) enterHistoryEditMode(document.activeElement);
    scanHistoryTextareas(document.body);
  }

  function observeBody() {
    if (!document.body || observedBody === document.body) return;
    observedBody = document.body;
    domObserver?.disconnect();
    domObserver = new MutationObserver((records) => {
      if (activeHistoryEditor && !activeHistoryEditor.isConnected) scheduleExitHistoryEditMode(0);
      let promptChanged = false;
      let editingTarget = null;
      for (const record of records) {
        if (!promptChanged && record.target.closest?.("ms-prompt-box, ms-prompt-input-wrapper, ms-run-button")) {
          promptChanged = true;
        }
        for (const node of record.addedNodes) {
          if (node.nodeType === Node.ELEMENT_NODE) {
            fixFakeSubscripts(node);
            const textarea = scanHistoryTextareas(node);
            if (!editingTarget) {
              editingTarget = node.matches(EDITING_TURN_SELECTOR) ? node :
                (node.childElementCount && node.querySelector(EDITING_TURN_SELECTOR)) || textarea;
            }
            if (!document.hidden && pendingNodes.size < MAX_PENDING) {
              collectNode(node);
            }
          }
        }
      }
      if (editingTarget) scheduleEditingTurnVisible(editingTarget);
      if (!document.hidden && (promptChanged || pendingNodes.size || document.styleSheets.length !== lastSheetCount)) {
        queueIncrementalScan();
      }
    });
    domObserver.observe(document.body, { childList: true, subtree: true });
    observeRoots();
  }

  function inputUsable(el) {
    if (!el || !el.isConnected || el.disabled || el.readOnly) return false;
    if (el.closest("[inert], [aria-hidden='true']")) return false;
    const rect = el.getBoundingClientRect();
    const style = getComputedStyle(el);
    return rect.width > 0 && rect.height > 0 &&
      style.display !== "none" && style.visibility !== "hidden";
  }

  function findInput() {
    const active = document.activeElement;
    if (active?.matches?.("textarea, input[type='text'], input[type='search'], input:not([type]), [contenteditable='true']") &&
        inputUsable(active)) return active;
    for (const selector of [
      "ms-prompt-box textarea",
      "ms-prompt-input-wrapper textarea",
      "ms-autosize-textarea textarea",
      ".prompt-box textarea",
      ".prompt-input-wrapper textarea",
      "textarea",
      '[contenteditable="true"][role="textbox"]',
      '[contenteditable="true"]',
      'input[type="text"]',
      "input:not([type])"
    ]) {
      for (const el of document.querySelectorAll(selector)) {
        if (inputUsable(el)) return el;
      }
    }
    return null;
  }

  function insertVoiceText(payload) {
    const text = typeof payload === "string"
      ? payload
      : payload?.text ?? payload?.transcript ?? payload?.value;
    if (typeof text !== "string" || !text) return { handled: false, ok: false, error: "Invalid text" };
    const input = findInput();
    if (!input) return { handled: false, ok: false, error: "Input not found" };

    input.focus({ preventScroll: true });
    const before = new InputEvent("beforeinput", {
      bubbles: true, cancelable: true,
      inputType: "insertText", data: text, composed: true
    });
    if (!input.dispatchEvent(before)) return { handled: false, ok: false, error: "Input cancelled" };

    if (input.matches("textarea, input")) {
      const start = input.selectionStart ?? input.value.length;
      const end = input.selectionEnd ?? start;
      const value = input.value.slice(0, start) + text + input.value.slice(end);
      const prototype = input.tagName === "TEXTAREA"
        ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      const setter = Object.getOwnPropertyDescriptor(prototype, "value")?.set;
      if (setter) setter.call(input, value);
      else input.value = value;
      try {
        input.setSelectionRange(start + text.length, start + text.length);
      } catch (_) {}
    } else {
      const selection = window.getSelection();
      let range;
      if (selection?.rangeCount && input.contains(selection.anchorNode)) {
        range = selection.getRangeAt(0);
      } else {
        range = document.createRange();
        range.selectNodeContents(input);
        range.collapse(false);
      }
      range.deleteContents();
      const node = document.createTextNode(text);
      range.insertNode(node);
      range.setStartAfter(node);
      range.collapse(true);
      selection?.removeAllRanges();
      selection?.addRange(range);
    }
    input.dispatchEvent(new InputEvent("input", {
      bubbles: true, composed: true, inputType: "insertText", data: text
    }));
    input.dispatchEvent(new Event("change", { bubbles: true }));
    return { handled: true, ok: true };
  }

  async function readDownloadBlob(url) {
    if (typeof url !== "string" || !/^(blob:|data:)/i.test(url)) {
      throw new Error("Unsupported download URL");
    }
    if (/^blob:/i.test(url)) {
      const origin = new URL(url).origin;
      if (origin !== location.origin) throw new Error("Untrusted blob origin");
    }
    if (/^data:/i.test(url)) {
      const comma = url.indexOf(",");
      if (comma < 0 || comma > 4096) throw new Error("Invalid data URL");
      const encodedLength = url.length - comma - 1;
      const base64 = /;base64(?:;|$)/i.test(url.slice(0, comma));
      if (encodedLength > MAX_DOWNLOAD_BYTES * (base64 ? 4 / 3 : 3) + 16) {
        throw new Error("Download exceeds 25 MB");
      }
    }

    const response = await fetch(url);
    if (!response.ok) throw new Error("Unable to read download");
    const declaredLength = Number(response.headers.get("content-length"));
    if (Number.isFinite(declaredLength) && declaredLength > MAX_DOWNLOAD_BYTES) {
      await response.body?.cancel();
      throw new Error("Download exceeds 25 MB");
    }

    if (!response.body?.getReader) {
      const blob = await response.blob();
      if (blob.size > MAX_DOWNLOAD_BYTES) throw new Error("Download exceeds 25 MB");
      return blob;
    }

    const reader = response.body.getReader();
    const chunks = [];
    let size = 0;
    try {
      while (true) {
        const { value, done } = await reader.read();
        if (done) break;
        size += value.byteLength;
        if (size > MAX_DOWNLOAD_BYTES) {
          await reader.cancel();
          throw new Error("Download exceeds 25 MB");
        }
        chunks.push(value);
      }
      return new Blob(chunks, {
        type: response.headers.get("content-type") || "application/octet-stream"
      });
    } finally {
      reader.releaseLock();
    }
  }

  function blobToBase64(blob) {
    return new Promise((resolve, reject) => {
      if (!(blob instanceof Blob) || blob.size > MAX_DOWNLOAD_BYTES) {
        reject(new Error("Download exceeds 25 MB"));
        return;
      }
      const reader = new FileReader();
      reader.onerror = () => reject(reader.error || new Error("Unable to read blob"));
      reader.onabort = () => reject(new Error("Download cancelled"));
      reader.onload = () => {
        const result = String(reader.result);
        const comma = result.indexOf(",");
        resolve(comma >= 0 ? result.slice(comma + 1) : result);
      };
      reader.readAsDataURL(blob);
    });
  }

  let downloadBusy = false;

  async function handleDownloadLink(event) {
    if (!runtime || event.defaultPrevented || event.button > 0 ||
        event.ctrlKey || event.metaKey || event.altKey || event.shiftKey) return;
    const anchor = event.composedPath().find((node) =>
      node instanceof HTMLAnchorElement &&
      node.hasAttribute("download") &&
      /^(blob:|data:)/i.test(node.getAttribute("href") || node.href || "")
    );
    if (!anchor) return;
    event.preventDefault();
    if (downloadBusy) return;
    downloadBusy = true;
    try {
      const blob = await readDownloadBlob(anchor.href);
      const base64 = await blobToBase64(blob);
      const filename = (anchor.download || "download")
        .replace(/[\u0000-\u001f\u007f/\\]/g, "_").slice(0, 240);
      const response = await send({
        type: "DOWNLOAD_BASE64",
        filename,
        mimeType: blob.type || "application/octet-stream",
        base64Data: base64
      });
      if (!response || response.ok === false) {
        alert("下载桥接暂不可用，请刷新页面后重试。");
      }
    } catch (_) {
      alert("导出文件读取失败，请重试。");
    } finally {
      downloadBusy = false;
    }
  }

  function handleMessage(message) {
    if (!message || typeof message !== "object") return undefined;
    switch (message.type) {
      case "APPLY_THEME":
      case "SET_THEME":
        applyTheme(message.theme ?? message.payload ?? message.data ?? message);
        return { ok: true };
      case "APPLY_FONT_SCALE":
      case "SET_FONT_SCALE":
        return {
          ok: true,
          fontScale: applyFontScale(
            message.fontScale ?? message.scale ?? message.payload ?? message.data
          )
        };
      case "INSERT_VOICE_TEXT":
        return insertVoiceText(message.text ?? message.payload ?? message.data ?? message);
      default:
        return undefined;
    }
  }

  if (runtime?.onMessage) {
    runtime.onMessage.addListener((message, sender) => {
      if (sender?.id && runtime.id && sender.id !== runtime.id) return undefined;
      try {
        const result = handleMessage(message);
        if (result !== undefined) return Promise.resolve(result);
      } catch (error) {
        return Promise.resolve({ handled: false, ok: false, error: String(error?.message || error) });
      }
      return undefined;
    });
  }

  function start() {
    if (started || !document.body) return;
    started = true;
    rootObserver = new MutationObserver(() => {
      if (!syncingRoot) syncRoot();
    });
    syncRoot();
    observeBody();
    setupHistoryEditFocusGuard();
    fixFakeSubscripts(document.body);
    if (discoverCssVariables()) renderTheme();
    scanFullContrast();

    window.setTimeout(() => {
      fixFakeSubscripts(document.body);
      if (document.hidden) {
        pendingFullScan = true;
        return;
      }
      refreshDiscoveredVariables();
      scanFullContrast();
    }, 800);

    window.setTimeout(refreshDiscoveredVariables, 900);
  }

  document.addEventListener("click", handleDownloadLink, true);
  document.addEventListener("visibilitychange", () => {
    if (document.hidden) return;
    refreshDiscoveredVariables();
    if (pendingFullScan) scanFullContrast();
    else if (pendingNodes.size) queueIncrementalScan();
  });

  window.addEventListener("load", refreshDiscoveredVariables, { once: true });
  document.addEventListener("load", (event) => {
    if (event.target instanceof HTMLLinkElement &&
        event.target.relList.contains("stylesheet")) {
      queueIncrementalScan();
    }
  }, true);

  applyFontScale();
  const cachedTheme = readStorage([THEME_KEY, "ais-theme", "ais_theme"]);
  if (cachedTheme && typeof cachedTheme === "object" && typeof cachedTheme.isLight === "boolean") {
    applyTheme(cachedTheme, { persist: false, scan: false });
  }

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", start, { once: true });
  } else {
    start();
  }

  send({ type: "BRIDGE_READY" }).then((response) => {
    if (!response || typeof response !== "object") return;
    if (response.theme) applyTheme(response.theme);
    if (response.fontScale !== undefined) applyFontScale();
  });
})();
