(() => {
  "use strict";

  const HOST = "aistudio.google.com";
  const LOGIN_HOSTS = [
    "accounts.google.com",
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

  const STYLE_ID = "ais-mobile-style";
  const THEME_STYLE_ID = "ais-theme-override";
  const THEME_KEY = "ais_client_theme";
  const FIXED_ATTR = "data-ais-theme-fixed";
  const FIXED_SELECTOR = '[data-ais-theme-fixed="1"]';
  const MAX_BLOB_BYTES = 25 * 1024 * 1024;
  const MAX_PENDING = 120;
  const MAX_FULL_VISIBLE = 160;
  const MAX_FULL_VISITED = 900;
  const COOLDOWN_MS = 1200;

  const SKIP = "pre, code, kbd, samp, .hljs, .token, img, video, svg, canvas, .cdk-overlay-backdrop, .mat-drawer-backdrop, .cdk-overlay-container, .cdk-global-overlay-wrapper";
  const BUTTON = 'button, [role="button"], input[type="button"], input[type="submit"], .mat-primary, .mat-accent, .mdc-button--raised, .mdc-button--unelevated';
  const CONTAINERS = "html, body, ms-app, app-root, mat-sidenav-container, mat-sidenav-content, .mat-drawer-container, .mat-drawer-content, .mat-drawer, header, mat-toolbar, footer, .mat-mdc-menu-panel, .mat-mdc-dialog-surface, .chat-container, .prompt-box, .input-area, textarea, input";
  const REPAIR_EXCLUDED = `${SKIP}, ${BUTTON}, [hidden], [inert]`;
  const NON_BLOCK_TAGS = new Set([
    "SPAN", "P", "A", "STRONG", "EM", "B", "I", "SMALL", "LI", "CODE", "PRE",
    "KBD", "SAMP", "BR", "HR", "SCRIPT", "STYLE", "LINK", "META", "TEMPLATE", "NOSCRIPT"
  ]);
  const FONT_EXCLUDED = 'pre, code, kbd, samp, .hljs, .token, .material-icons, .material-symbols-outlined, .material-symbols-rounded, .material-symbols-sharp, .google-symbols, [class*="material-symbols-"], [class*="symbol"], [class*="icon"]';
  const FONT_SAFE = `:not(:is(${FONT_EXCLUDED})):not(:is(${FONT_EXCLUDED}) *)`;

  const api = typeof browser !== "undefined"
    ? browser
    : (typeof chrome !== "undefined" ? chrome : null);
  const runtime = api && api.runtime;

  const send = async (msg) => {
    try {
      if (!runtime || !runtime.sendMessage) return null;
      return await runtime.sendMessage(msg);
    } catch (_) {
      return null;
    }
  };

  const CSS = `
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
:is(body, p, li, blockquote, textarea, input, [contenteditable="true"], ms-text-chunk, .model-response-text, .user-prompt-container, .turn-content, .chat-container)${FONT_SAFE} {
  font-family: "Google Sans", "Roboto", "Noto Sans SC", "Noto Sans CJK SC", "PingFang SC", "MiSans", "HarmonyOS Sans SC", "Microsoft YaHei", sans-serif;
  font-size-adjust: none !important;
}
:is(ms-text-chunk, .model-response-text, .user-prompt-container) :is(p, span, div)${FONT_SAFE} {
  font-size-adjust: none !important;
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
`;

  const ensureStyle = (id, css) => {
    const parent = document.head || document.documentElement;
    if (!parent) return;
    let style = document.getElementById(id);
    if (!style) {
      style = document.createElement("style");
      style.id = id;
      style.textContent = css;
      parent.appendChild(style);
    } else if (style.textContent !== css) {
      style.textContent = css;
    }
  };

  const applyFontScale = () => {
    if (document.documentElement) {
      document.documentElement.style.removeProperty("--ais-font-scale");
    }
  };

  let currentTheme = null;
  let currentThemeCSS = "";
  let themeSignature = "";
  let initialized = false;
  let fullScanDeferred = false;

  const repaired = new WeakMap();
  const pendingNodes = new Set();
  let wakeTimer = null;
  let workHandle = null;
  let workIsIdle = false;
  let nextRepairAt = 0;

  const normalizeTheme = (payload) => {
    if (!payload || typeof payload !== "object" || typeof payload.isLight !== "boolean") return null;
    const light = payload.isLight;
    const defaults = light
      ? { bg: "#F6F7FA", surface: "#FFFFFF", card: "#FFFFFF", border: "#DADCE0", accent: "#1967D2", textPrimary: "#202124", textSecondary: "#5F6368" }
      : { bg: "#0B0E14", surface: "#151922", card: "#1C2230", border: "#343B49", accent: "#A8C7FA", textPrimary: "#E3E3E3", textSecondary: "#B4B8C2" };

    const theme = {
      id: typeof payload.id === "string" ? payload.id : (light ? "light" : "dark"),
      isLight: light
    };

    for (const key of Object.keys(defaults)) {
      const color = payload[key];
      theme[key] = typeof color === "string"
        && color.length <= 256
        && !/[;{}<>]/.test(color)
        && !/var\(|\b(?:currentcolor|inherit|initial|unset|revert(?:-layer)?|transparent)\b/i.test(color)
        && window.CSS.supports("color", color)
        ? color : defaults[key];
    }
    return theme;
  };

  const themeCSS = (t) => {
    const variables = {
      "--mat-sys-background": t.bg, "--mat-sys-on-background": t.textPrimary,
      "--mat-sys-surface": t.surface, "--mat-sys-surface-dim": t.bg,
      "--mat-sys-surface-bright": t.card, "--mat-sys-surface-container-lowest": t.bg,
      "--mat-sys-surface-container-low": t.surface, "--mat-sys-surface-container": t.surface,
      "--mat-sys-surface-container-high": t.card, "--mat-sys-surface-container-highest": t.card,
      "--mat-sys-surface-variant": t.card, "--mat-sys-on-surface": t.textPrimary,
      "--mat-sys-on-surface-variant": t.textSecondary, "--mat-sys-outline": t.border,
      "--mat-sys-outline-variant": t.border, "--mat-sys-primary": t.accent,
      "--mdc-theme-background": t.bg, "--mdc-theme-surface": t.surface,
      "--mdc-theme-on-surface": t.textPrimary, "--mdc-theme-primary": t.accent,
      "--mdc-theme-text-primary-on-background": t.textPrimary,
      "--mdc-theme-text-secondary-on-background": t.textSecondary,
      "--color-surface": t.surface, "--color-background": t.bg,
      "--color-text": t.textPrimary, "--color-border": t.border, "--color-primary": t.accent
    };

    const safe = (selectors) => selectors.split(",").map((s) =>
      `${s.trim()}:not(:is(${SKIP}, ${BUTTON})):not(:is(${SKIP}, ${BUTTON}) *)`
    ).join(",\n");

    return `html, body { ${Object.entries(variables).map(([k, v]) => `${k}: ${v} !important;`).join("\n")} }
${safe(CONTAINERS)} {
  background-color: ${t.surface} !important;
  color: ${t.textPrimary} !important;
  border-color: ${t.border} !important;
  transition: background-color .2s ease, color .2s ease, border-color .2s ease;
}
${safe("html, body, ms-app, app-root")} { background-color: ${t.bg} !important; }
${safe(".mat-mdc-menu-panel, .mat-mdc-dialog-surface, .prompt-box, .input-area")} { background-color: ${t.card} !important; }
${safe("textarea, input")} { caret-color: ${t.accent} !important; }
`;
  };

  let syncingRoot = false;
  const syncDocumentTheme = () => {
    const t = currentTheme;
    if (syncingRoot || !t || !document.documentElement) return;
    syncingRoot = true;
    try {
      const scheme = t.isLight ? "light" : "dark";
      for (const el of [document.documentElement, document.body]) {
        if (!el) continue;
        if (el.style.getPropertyValue("color-scheme") !== scheme ||
            el.style.getPropertyPriority("color-scheme") !== "important") {
          el.style.setProperty("color-scheme", scheme, "important");
        }
        if (el.getAttribute("data-theme") !== scheme) el.setAttribute("data-theme", scheme);
        el.classList.toggle("light-theme", t.isLight);
        el.classList.toggle("dark-theme", !t.isLight);
      }
      ensureStyle(THEME_STYLE_ID, currentThemeCSS);
    } finally {
      syncingRoot = false;
    }
  };

  const syncThemeColor = () => {
    if (!currentTheme || !document.documentElement) return;
    let meta = document.querySelector('meta[name="theme-color"]');
    if (!meta) {
      meta = document.createElement("meta");
      meta.name = "theme-color";
      meta.content = currentTheme.bg;
      (document.head || document.documentElement).appendChild(meta);
    } else if (meta.content !== currentTheme.bg) {
      meta.content = currentTheme.bg;
    }
  };

  const rootObserver = new MutationObserver(syncDocumentTheme);

  const readRGB = (value) => {
    const match = /^rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:\s*[,/]\s*([\d.]+)(%)?)?\s*\)$/i.exec(value);
    if (!match) return null;
    return [
      Number(match[1]), Number(match[2]), Number(match[3]),
      match[4] === undefined ? 1 : Number(match[4]) / (match[5] ? 100 : 1)
    ];
  };

  const linearChannel = (value) => {
    const n = value / 255;
    return n <= 0.04045 ? n / 12.92 : ((n + 0.055) / 1.055) ** 2.4;
  };

  const luminance = (rgb) =>
    0.2126 * linearChannel(rgb[0]) + 0.7152 * linearChannel(rgb[1]) + 0.0722 * linearChannel(rgb[2]);

  const contrast = (a, b) => (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);

  const isVisible = (el, style) => {
    if (!el || !el.isConnected || el.hidden) return false;
    if (el.offsetParent === null && el !== document.body && el !== document.documentElement) {
      style = style || getComputedStyle(el);
      if (style.position !== "fixed") return false;
    }
    style = style || getComputedStyle(el);
    if (style.visibility !== "visible" || style.display === "none" || Number(style.opacity) === 0) {
      return false;
    }
    const rect = el.getBoundingClientRect();
    return rect.width > 0 && rect.height > 0;
  };

  const isCandidate = (el) =>
    !NON_BLOCK_TAGS.has(el.tagName) &&
    el.namespaceURI === "http://www.w3.org/1999/xhtml" &&
    !el.hidden;

  const readBlock = (el) => {
    if (!isCandidate(el) || !el.isConnected || el.closest(REPAIR_EXCLUDED)) return null;
    const style = getComputedStyle(el);
    const display = style.display;
    if (display.startsWith("inline") || display === "contents" ||
        display === "none" || display.startsWith("ruby")) {
      return null;
    }
    return isVisible(el, style) ? style : null;
  };

  const planRepair = (el, style, writes) => {
    if (repaired.has(el) || style.backgroundImage !== "none") return;

    const bg = readRGB(style.backgroundColor);
    if (!bg || bg[3] < 0.72) return;

    const chroma = Math.max(bg[0], bg[1], bg[2]) - Math.min(bg[0], bg[1], bg[2]);
    if (chroma >= 45) return;

    const bgLum = luminance(bg);
    const wrongSurface = currentTheme.isLight
      ? bgLum < 0.12
      : (bgLum > 0.72 || (currentTheme.id === "amoled_black" && bgLum < 0.03));
    if (wrongSurface) {
      const targetBg = currentTheme.id === "amoled_black" && bgLum < 0.015
        ? currentTheme.bg
        : currentTheme.surface;
      writes.push([el, targetBg, currentTheme.textPrimary]);
      return;
    }

    const fg = readRGB(style.color);
    if (!fg) return;
    const alpha = fg[3];
    const visibleFg = alpha === 1 ? fg : [
      fg[0] * alpha + bg[0] * (1 - alpha),
      fg[1] * alpha + bg[1] * (1 - alpha),
      fg[2] * alpha + bg[2] * (1 - alpha)
    ];

    if (contrast(luminance(visibleFg), bgLum) < 4.5) {
      const color = contrast(1, bgLum) >= contrast(0, bgLum) ? "#fff" : "#000";
      writes.push([el, null, color]);
    }
  };

  const commitRepairs = (writes) => {
    for (const [el, background, color] of writes) {
      if (!el.isConnected || repaired.has(el)) continue;
      const original = [];
      for (const [prop, value] of [["background-color", background], ["color", color]]) {
        if (value === null) continue;
        original.push([prop, el.style.getPropertyValue(prop), el.style.getPropertyPriority(prop)]);
        el.style.setProperty(prop, value, "important");
      }
      repaired.set(el, original);
      el.setAttribute(FIXED_ATTR, "1");
    }
  };

  const restoreRepairs = () => {
    for (const el of document.querySelectorAll(FIXED_SELECTOR)) {
      const original = repaired.get(el);
      if (original) {
        for (const [prop, value, priority] of original) {
          if (value) el.style.setProperty(prop, value, priority);
          else el.style.removeProperty(prop);
        }
        repaired.delete(el);
      }
      el.removeAttribute(FIXED_ATTR);
    }
  };

  const scanFullContrast = () => {
    if (!currentTheme || !document.body) return;
    if (document.hidden) {
      fullScanDeferred = true;
      return;
    }

    fullScanDeferred = false;
    const writes = [];
    const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_ELEMENT);
    let el = walker.currentNode;
    let visited = 0;
    let visible = 0;
    while (el && visited < MAX_FULL_VISITED && visible < MAX_FULL_VISIBLE) {
      visited++;
      const style = readBlock(el);
      if (style) {
        visible++;
        planRepair(el, style, writes);
      }
      if (visited >= MAX_FULL_VISITED || visible >= MAX_FULL_VISIBLE) break;
      el = walker.nextNode();
    }
    commitRepairs(writes);
    nextRepairAt = performance.now() + COOLDOWN_MS;
  };

  const discardPending = () => {
    pendingNodes.clear();
    if (wakeTimer !== null) {
      clearTimeout(wakeTimer);
      wakeTimer = null;
    }
    if (workHandle !== null) {
      if (workIsIdle) window.cancelIdleCallback(workHandle);
      else clearTimeout(workHandle);
      workHandle = null;
    }
  };

  const flushPending = (deadline) => {
    workHandle = null;
    if (document.hidden || !currentTheme) {
      discardPending();
      return;
    }
    if (performance.now() < nextRepairAt) {
      schedulePending();
      return;
    }

    const writes = [];
    const hasIdleBudget = deadline && !deadline.didTimeout;
    const limit = hasIdleBudget ? MAX_PENDING : 24;
    let count = 0;
    for (const el of pendingNodes) {
      if (count >= limit || (count > 0 && hasIdleBudget && deadline.timeRemaining() <= 2)) break;
      pendingNodes.delete(el);
      count++;
      if (repaired.has(el)) continue;
      const style = readBlock(el);
      if (style) planRepair(el, style, writes);
    }
    commitRepairs(writes);
    nextRepairAt = performance.now() + COOLDOWN_MS;
    schedulePending();
  };

  function schedulePending() {
    if (!pendingNodes.size || document.hidden || !currentTheme ||
        wakeTimer !== null || workHandle !== null) return;

    const remaining = nextRepairAt - performance.now();
    if (remaining > 0) {
      wakeTimer = setTimeout(() => {
        wakeTimer = null;
        schedulePending();
      }, Math.ceil(remaining));
      return;
    }

    workIsIdle = typeof window.requestIdleCallback === "function" &&
      typeof window.cancelIdleCallback === "function";
    workHandle = workIsIdle
      ? window.requestIdleCallback(flushPending, { timeout: 1200 })
      : setTimeout(flushPending, 700);
  }

  const domObserver = new MutationObserver((mutations) => {
    if (document.hidden || !currentTheme) return;

    collect:
    for (const mutation of mutations) {
      for (const node of mutation.addedNodes) {
        if (pendingNodes.size >= MAX_PENDING) break collect;
        if (node.nodeType === Node.ELEMENT_NODE && isCandidate(node) &&
            node.isConnected && !repaired.has(node)) {
          pendingNodes.add(node);
        }
      }
    }
    schedulePending();
  });

  const applyTheme = (payload) => {
    const theme = normalizeTheme(payload);
    if (!theme) return;

    const signature = JSON.stringify(theme);
    const changed = signature !== themeSignature;
    if (changed) {
      discardPending();
      restoreRepairs();
      currentTheme = theme;
      currentThemeCSS = themeCSS(theme);
      themeSignature = signature;
      try {
        localStorage.setItem(THEME_KEY, signature);
      } catch (_) {}
    }

    syncDocumentTheme();
    syncThemeColor();
    if (changed && initialized) scanFullContrast();
  };

  const findInput = () => {
    const active = document.activeElement;
    if (active) {
      if ((active.tagName === "TEXTAREA" || active.tagName === "INPUT") &&
          !active.disabled && !active.readOnly) return active;
      if (active.isContentEditable) return active;
    }

    let best = null;
    let bestScore = -Infinity;
    for (const selector of [
      "textarea:not([disabled]):not([readonly])",
      '[contenteditable="true"]',
      'input[type="text"], input:not([type])'
    ]) {
      for (const el of document.querySelectorAll(selector)) {
        if (el.disabled || el.readOnly || !isVisible(el)) continue;
        const label = (el.getAttribute("aria-label") || el.getAttribute("placeholder") || "").toLowerCase();
        const rect = el.getBoundingClientRect();
        const score = (/prompt|type|ask|message|chat|输入|提问/.test(label) ? 10 : 0)
          + Math.min(5, rect.width / 200) + Math.min(5, rect.top / 200);
        if (score > bestScore) {
          best = el;
          bestScore = score;
        }
      }
    }
    return best;
  };

  const setNativeValue = (el, text) => {
    const proto = el.tagName === "TEXTAREA"
      ? HTMLTextAreaElement.prototype
      : HTMLInputElement.prototype;
    const desc = Object.getOwnPropertyDescriptor(proto, "value");
    if (desc && desc.set) desc.set.call(el, text);
    else el.value = text;
    el.dispatchEvent(new Event("input", { bubbles: true, composed: true }));
    el.dispatchEvent(new Event("change", { bubbles: true, composed: true }));
  };

  const insertVoiceText = (text) => {
    const value = typeof text === "string" ? text : "";
    if (!value) return { handled: false };
    const el = findInput();
    if (!el) return { handled: false };

    try {
      el.focus();
      if (el.tagName === "TEXTAREA" || el.tagName === "INPUT") {
        const cur = el.value || "";
        const start = typeof el.selectionStart === "number" ? el.selectionStart : cur.length;
        const end = typeof el.selectionEnd === "number" ? el.selectionEnd : cur.length;
        setNativeValue(el, cur.slice(0, start) + value + cur.slice(end));
        const pos = start + value.length;
        try { el.setSelectionRange(pos, pos); } catch (_) {}
        return { handled: true };
      }

      if (el.isContentEditable) {
        const sel = window.getSelection();
        if (sel && (!sel.rangeCount || !el.contains(sel.anchorNode) || !el.contains(sel.focusNode))) {
          const range = document.createRange();
          range.selectNodeContents(el);
          range.collapse(false);
          sel.removeAllRanges();
          sel.addRange(range);
        }

        let ok = false;
        try { ok = document.execCommand("insertText", false, value); } catch (_) {}
        if (!ok) {
          const selection = window.getSelection();
          const node = document.createTextNode(value);
          if (selection && selection.rangeCount &&
              el.contains(selection.anchorNode) && el.contains(selection.focusNode)) {
            const range = selection.getRangeAt(0);
            range.deleteContents();
            range.insertNode(node);
            range.setStartAfter(node);
            range.collapse(true);
            selection.removeAllRanges();
            selection.addRange(range);
          } else {
            el.appendChild(node);
          }
          el.dispatchEvent(new InputEvent("input", {
            bubbles: true, composed: true, inputType: "insertText", data: value
          }));
        }
        return { handled: true };
      }
    } catch (_) {}
    return { handled: false };
  };

  const readDownloadBlob = async (res) => {
    if (Number(res.headers.get("content-length")) > MAX_BLOB_BYTES) {
      if (res.body) void res.body.cancel().catch(() => {});
      return null;
    }

    if (!res.body || typeof res.body.getReader !== "function") {
      const blob = await res.blob();
      return blob.size <= MAX_BLOB_BYTES ? blob : null;
    }

    const reader = res.body.getReader();
    const chunks = [];
    let size = 0;
    try {
      while (true) {
        const { done, value } = await reader.read();
        if (done) break;
        size += value.byteLength;
        if (size > MAX_BLOB_BYTES) {
          void reader.cancel().catch(() => {});
          return null;
        }
        if (value.byteLength) chunks.push(value);
      }
      return new Blob(chunks, { type: res.headers.get("content-type") || "" });
    } finally {
      reader.releaseLock();
    }
  };

  const blobToBase64 = (blob) => new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => {
      const result = reader.result;
      const comma = typeof result === "string" ? result.indexOf(",") : -1;
      if (comma < 0) reject(new Error("Invalid data URL"));
      else resolve(result.slice(comma + 1));
    };
    reader.onerror = () => reject(reader.error);
    reader.onabort = () => reject(new Error("File read aborted"));
    reader.readAsDataURL(blob);
  });

  const handleDownloadLink = async (a) => {
    const href = a.getAttribute("href") || "";
    if (!/^(blob:|data:)/i.test(href)) return;
    const filename = a.getAttribute("download") || "download.bin";

    try {
      const res = await fetch(href);
      if (!res.ok) throw new Error("Download fetch failed");
      const blob = await readDownloadBlob(res);
      if (!blob) {
        alert("文件超过 25MB，暂不支持通过应用内桥接直接保存。");
        return;
      }

      const resp = await send({
        type: "DOWNLOAD_BASE64",
        filename,
        mimeType: blob.type || res.headers.get("content-type") || "application/octet-stream",
        base64Data: await blobToBase64(blob)
      });
      if (!resp || resp.ok === false) alert("下载桥接暂不可用，请刷新页面后重试。");
    } catch (_) {
      alert("导出文件读取失败，请重试。");
    }
  };

  document.addEventListener("click", (ev) => {
    const path = ev.composedPath ? ev.composedPath() : [ev.target];
    for (const node of path) {
      if (!node || node.tagName !== "A" || !node.hasAttribute("download")) continue;
      const href = node.getAttribute("href") || "";
      if (/^(blob:|data:)/i.test(href)) {
        ev.preventDefault();
        ev.stopPropagation();
        void handleDownloadLink(node);
      }
      break;
    }
  }, true);

  if (runtime && runtime.onMessage) {
    runtime.onMessage.addListener((msg) => {
      if (!msg || typeof msg !== "object") return;
      switch (msg.type) {
        case "APPLY_THEME":
        case "SET_THEME":
          applyTheme(msg.payload || msg.theme);
          break;
        case "APPLY_FONT_SCALE":
        case "SET_FONT_SCALE":
          applyFontScale();
          break;
        case "INSERT_VOICE_TEXT":
          return Promise.resolve(insertVoiceText(msg.text));
        default:
          break;
      }
    });
  }

  const initialize = () => {
    if (initialized || !document.body || !document.documentElement) return;
    initialized = true;
    ensureStyle(STYLE_ID, CSS);
    applyFontScale();
    syncDocumentTheme();
    syncThemeColor();

    const rootOptions = {
      attributes: true,
      attributeFilter: ["class", "data-theme"],
      subtree: false
    };
    rootObserver.observe(document.documentElement, rootOptions);
    rootObserver.observe(document.body, rootOptions);
    domObserver.observe(document.body, { childList: true, subtree: true });

    document.addEventListener("visibilitychange", () => {
      if (document.hidden) discardPending();
      else if (fullScanDeferred) scanFullContrast();
    });

    scanFullContrast();
  };

  ensureStyle(STYLE_ID, CSS);
  applyFontScale();
  try {
    const cached = localStorage.getItem(THEME_KEY);
    if (cached) {
      const theme = normalizeTheme(JSON.parse(cached));
      if (theme) {
        currentTheme = theme;
        themeSignature = JSON.stringify(theme);
        currentThemeCSS = themeCSS(theme);
        syncDocumentTheme();
        syncThemeColor();
      }
    }
  } catch (_) {}

  if (document.readyState === "loading") {
    document.addEventListener("DOMContentLoaded", initialize, { once: true });
  } else {
    initialize();
  }
  send({ type: "BRIDGE_READY" }).then((response) => {
    if (!response || typeof response !== "object") return;
    if (response.theme) applyTheme(response.theme);
    if (response.fontScale !== undefined) applyFontScale();
  }).catch(() => {});
})();