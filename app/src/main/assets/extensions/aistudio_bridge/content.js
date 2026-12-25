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
  if (host !== HOST) return;
  if (LOGIN_HOSTS.some((h) => host === h || host.endsWith("." + h))) return;

  const STYLE_ID = "ais-mobile-style";
  const MAX_BLOB_BYTES = 25 * 1024 * 1024;
  const api = typeof browser !== "undefined" ? browser : chrome;
  const runtime = api && api.runtime;

  const send = (msg) => {
    try {
      if (!runtime || !runtime.sendMessage) return Promise.resolve(null);
      const r = runtime.sendMessage(msg);
      return r && typeof r.then === "function" ? r : Promise.resolve(r);
    } catch (_) {
      return Promise.resolve(null);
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
/* 统一中英文无衬线回退字体栈，防止 GeckoView 混用 CJK 度量导致同一行汉字大小不一；严格避开图标字体与代码字体 */
:is(body, p, li, blockquote, textarea, input, [contenteditable="true"], ms-text-chunk, .model-response-text, .user-prompt-container, .turn-content, .chat-container):not(pre):not(code):not(kbd):not(samp):not(.hljs):not(.token):not(.material-icons):not(.material-symbols-outlined):not(.material-symbols-rounded):not(.google-symbols):not([class*="symbol"]):not([class*="icon"]) {
  font-family: "Google Sans", "Roboto", "Noto Sans SC", "Noto Sans CJK SC", "PingFang SC", "MiSans", "HarmonyOS Sans SC", "Microsoft YaHei", sans-serif;
  font-size-adjust: none !important;
}
/* 防止流式渲染或富文本粘贴片段在气泡内出现字号/基线撕裂 */
:is(ms-text-chunk, .model-response-text, .user-prompt-container) :is(p, span, div):not(pre):not(code):not(.hljs):not(.token):not(.material-icons):not(.material-symbols-outlined):not(.material-symbols-rounded):not(.google-symbols):not([class*="symbol"]):not([class*="icon"]) {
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
    if (!document.documentElement) return;
    let style = document.getElementById(id);
    if (!style) {
      style = document.createElement("style");
      style.id = id;
      (document.head || document.documentElement).appendChild(style);
    }
    if (style.textContent !== css) style.textContent = css;
  };
  const injectStyle = () => ensureStyle(STYLE_ID, CSS);

  // Reading size is owned by GeckoView.fontSizeFactor.
  const applyFontScale = () => {
    if (document.documentElement) document.documentElement.style.removeProperty("--ais-font-scale");
  };

  const THEME_KEY = "ais_client_theme";
  const SKIP = 'pre, code, .hljs, .token, img, video, svg, canvas';
  const BUTTON = 'button, [role="button"], input[type="button"], input[type="submit"], .mat-primary, .mat-accent, .mdc-button--raised, .mdc-button--unelevated';
  const CONTAINERS = 'html, body, ms-app, app-root, mat-sidenav-container, mat-sidenav-content, .mat-drawer-container, .mat-drawer-content, .mat-drawer, header, mat-toolbar, footer, .mat-mdc-menu-panel, .mat-mdc-dialog-surface, .chat-container, .prompt-box, .input-area, textarea, input';
  let currentTheme = null;
  let isApplying = false;
  let debounceTimer;
  let refreshTimers = [];
  const repaired = new Map();
  const observerOptions = { childList: true, subtree: true, attributes: true, attributeFilter: ["class", "style", "data-theme"] };

  const normalizeTheme = (payload) => {
    if (!payload || typeof payload !== "object" || typeof payload.isLight !== "boolean") return null;
    const light = payload.isLight;
    const defaults = light
      ? { bg: "#F6F7FA", surface: "#FFFFFF", card: "#FFFFFF", border: "#DADCE0", accent: "#1967D2", textPrimary: "#202124", textSecondary: "#5F6368" }
      : { bg: "#0B0E14", surface: "#151922", card: "#1C2230", border: "#343B49", accent: "#A8C7FA", textPrimary: "#E3E3E3", textSecondary: "#B4B8C2" };
    const theme = { id: typeof payload.id === "string" ? payload.id : (light ? "light" : "dark"), isLight: light };
    for (const key of Object.keys(defaults)) {
      const color = payload[key];
      theme[key] = typeof color === "string" && !/[;{}<>]/.test(color) && window.CSS.supports("color", color)
        && !/var\(|currentcolor|inherit|initial|unset|transparent/i.test(color) ? color : defaults[key];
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
      `${s.trim()}:not(:is(${SKIP}, ${BUTTON})):not(:is(${SKIP}, ${BUTTON}) *)`).join(",\n");
    return `html, body { ${Object.entries(variables).map(([k, v]) => `${k}: ${v} !important;`).join("\n")} }
${safe(CONTAINERS)} {
  background-color: ${t.surface} !important;
  color: ${t.textPrimary} !important;
  border-color: ${t.border} !important;
  transition: background-color .2s ease, color .2s ease, border-color .2s ease;
}
html, body, ms-app, app-root { background-color: ${t.bg} !important; }
${safe('.mat-mdc-menu-panel, .mat-mdc-dialog-surface, .prompt-box, .input-area')} { background-color: ${t.card} !important; }
${safe('textarea, input')} { caret-color: ${t.accent} !important; }
`;
  };

  const applyDocumentTheme = () => {
    const t = currentTheme;
    if (!t || !document.documentElement) return;
    for (const el of [document.documentElement, document.body]) {
      if (!el) continue;
      const scheme = t.isLight ? "light" : "dark";
      el.style.setProperty("color-scheme", scheme, "important");
      el.setAttribute("data-theme", scheme);
      el.classList.toggle("light-theme", t.isLight);
      el.classList.toggle("dark-theme", !t.isLight);
    }
    let meta = document.querySelector('meta[name="theme-color"]');
    if (!meta) {
      meta = document.createElement("meta");
      meta.name = "theme-color";
      (document.head || document.documentElement).appendChild(meta);
    }
    if (meta.content !== t.bg) meta.content = t.bg;
    ensureStyle("ais-theme-override", themeCSS(t));
  };

  const readRGB = (value) => {
    const match = /^rgba?\(\s*([\d.]+)[,\s]+([\d.]+)[,\s]+([\d.]+)(?:\s*[,/]\s*([\d.]+)(%)?)?\s*\)$/.exec(value);
    if (!match) return null;
    const alpha = match[4] === undefined ? 1 : Number(match[4]) / (match[5] ? 100 : 1);
    return alpha >= 0.72 ? match.slice(1, 4).map(Number) : null;
  };

  const refreshTheme = () => {
    if (isApplying || !currentTheme || !document.documentElement) return;
    isApplying = true;
    observer.disconnect();
    try {
      injectStyle();
      applyFontScale();
      applyDocumentTheme();
      if (!document.body) return;
      const t = currentTheme;
      const walker = document.createTreeWalker(document.body, NodeFilter.SHOW_ELEMENT);
      let el = document.body;
      let visible = 0;
      let visited = 0;
      while (el && visible < 260 && visited++ < 1800) {
        if (!el.closest(`${SKIP}, ${BUTTON}`) && isVisible(el)) {
          visible++;
          const st = getComputedStyle(el);
          const rgb = readRGB(st.backgroundColor);
          if (rgb && /^(block|flex|grid|inline-flex|inline-grid|flow-root|table)/.test(st.display)) {
            const brightness = rgb[0] * 0.299 + rgb[1] * 0.587 + rgb[2] * 0.114;
            const neutral = Math.max(...rgb) - Math.min(...rgb) < 45;
            if (neutral && ((t.isLight && brightness < 68) || (!t.isLight && brightness > 218)
                || (t.id === "amoled_black" && brightness < 45))) {
              if (!repaired.has(el)) {
                repaired.set(el, ["background-color", "color", "border-color", "transition"].map((key) =>
                  [key, el.style.getPropertyValue(key), el.style.getPropertyPriority(key)]));
              }
              const background = el === document.body || brightness < 24 ? t.bg : (brightness < 45 ? t.surface : t.card);
              el.style.setProperty("transition", "background-color .2s ease, color .2s ease, border-color .2s ease");
              el.style.setProperty("background-color", background, "important");
              el.style.setProperty("color", t.textPrimary, "important");
              el.style.setProperty("border-color", t.border, "important");
            }
          }
        }
        el = walker.nextNode();
      }
      for (const node of repaired.keys()) if (!node.isConnected) repaired.delete(node);
    } finally {
      observer.observe(document.documentElement, observerOptions);
      isApplying = false;
    }
  };

  const observer = new MutationObserver(() => {
    if (isApplying) return;
    clearTimeout(debounceTimer);
    debounceTimer = setTimeout(refreshTheme, 180);
  });

  const applyTheme = (payload) => {
    const theme = normalizeTheme(payload);
    if (!theme) return;
    observer.disconnect();
    for (const [el, properties] of repaired) {
      for (const [key, value, priority] of properties) {
        if (value) el.style.setProperty(key, value, priority);
        else el.style.removeProperty(key);
      }
    }
    repaired.clear();
    currentTheme = theme;
    try { localStorage.setItem(THEME_KEY, JSON.stringify(theme)); } catch (_) {}
    refreshTimers.forEach(clearTimeout);
    clearTimeout(debounceTimer);
    refreshTheme();
    refreshTimers = [setTimeout(refreshTheme, 180), setTimeout(refreshTheme, 700)];
  };

  const isVisible = (el) => {
    if (!el) return false;
    const r = el.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) return false;
    const st = getComputedStyle(el);
    return st.visibility !== "hidden" && st.display !== "none" && st.opacity !== "0";
  };

  const findInput = () => {
    const active = document.activeElement;
    if (active) {
      if (active.tagName === "TEXTAREA" && !active.disabled && !active.readOnly) return active;
      if (active.tagName === "INPUT" && !active.disabled && !active.readOnly) return active;
      if (active.isContentEditable) return active;
    }
    const cands = [];
    document.querySelectorAll('textarea:not([disabled]):not([readonly])').forEach((el) => {
      if (isVisible(el)) cands.push(el);
    });
    document.querySelectorAll('[contenteditable="true"]').forEach((el) => {
      if (isVisible(el)) cands.push(el);
    });
    document.querySelectorAll('input[type="text"], input:not([type])').forEach((el) => {
      if (!el.disabled && !el.readOnly && isVisible(el)) cands.push(el);
    });
    if (!cands.length) return null;
    const scored = cands.map((el) => {
      const label = (el.getAttribute("aria-label") || el.getAttribute("placeholder") || "").toLowerCase();
      let score = 0;
      if (/prompt|type|ask|message|chat|输入|提问/.test(label)) score += 10;
      const r = el.getBoundingClientRect();
      score += Math.min(5, r.width / 200);
      score += Math.min(5, r.top / 200);
      return { el, score };
    });
    scored.sort((a, b) => b.score - a.score);
    return scored[0].el;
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
        const next = cur.slice(0, start) + value + cur.slice(end);
        setNativeValue(el, next);
        const pos = start + value.length;
        try { el.setSelectionRange(pos, pos); } catch (_) {}
        return { handled: true };
      }
      if (el.isContentEditable) {
        const sel = window.getSelection();
        if (sel && !sel.rangeCount) {
          const range = document.createRange();
          range.selectNodeContents(el);
          range.collapse(false);
          sel.removeAllRanges();
          sel.addRange(range);
        }
        let ok = false;
        try { ok = document.execCommand("insertText", false, value); } catch (_) { ok = false; }
        if (!ok) {
          const sel2 = window.getSelection();
          if (sel2 && sel2.rangeCount) {
            const range = sel2.getRangeAt(0);
            range.deleteContents();
            const node = document.createTextNode(value);
            range.insertNode(node);
            range.setStartAfter(node);
            range.collapse(true);
            sel2.removeAllRanges();
            sel2.addRange(range);
          } else {
            el.textContent = (el.textContent || "") + value;
          }
          el.dispatchEvent(new InputEvent("input", { bubbles: true, composed: true, inputType: "insertText", data: value }));
        }
        return { handled: true };
      }
    } catch (_) {
      return { handled: false };
    }
    return { handled: false };
  };

  const arrayBufferToBase64 = (buf) => {
    const bytes = new Uint8Array(buf);
    const chunk = 0x8000;
    let bin = "";
    for (let i = 0; i < bytes.length; i += chunk) {
      bin += String.fromCharCode.apply(null, bytes.subarray(i, i + chunk));
    }
    return btoa(bin);
  };

  const handleDownloadLink = async (a) => {
    const href = a.getAttribute("href") || "";
    if (!/^(blob:|data:)/i.test(href)) return;
    const filename = a.getAttribute("download") || "download.bin";
    try {
      const res = await fetch(href);
      const blob = await res.blob();
      if (blob.size > MAX_BLOB_BYTES) {
        alert("文件超过 25MB，暂不支持通过应用内桥接直接保存。");
        return;
      }
      const buf = await blob.arrayBuffer();
      const base64Data = arrayBufferToBase64(buf);
      const resp = await send({
        type: "DOWNLOAD_BASE64",
        filename,
        mimeType: blob.type || res.headers.get("content-type") || "application/octet-stream",
        base64Data
      });
      if (!resp || resp.ok === false) {
        alert("下载桥接暂不可用，请刷新页面后重试。");
      }
    } catch (_) {
      alert("导出文件读取失败，请重试。");
    }
  };

  document.addEventListener("click", (ev) => {
    const path = ev.composedPath ? ev.composedPath() : [ev.target];
    for (const node of path) {
      if (node && node.tagName === "A" && node.hasAttribute("download")) {
        const href = node.getAttribute("href") || "";
        if (/^(blob:|data:)/i.test(href)) {
          ev.preventDefault();
          ev.stopPropagation();
          handleDownloadLink(node);
        }
        break;
      }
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
          applyFontScale(msg.factor !== undefined ? msg.factor : msg.fontScale);
          break;
        case "INSERT_VOICE_TEXT":
          return Promise.resolve(insertVoiceText(msg.text));
        default:
          break;
      }
    });
  }

  injectStyle();
  applyFontScale();
  try { applyTheme(JSON.parse(localStorage.getItem(THEME_KEY) || "null")); } catch (_) {}
  if (document.documentElement) observer.observe(document.documentElement, observerOptions);
  document.addEventListener("DOMContentLoaded", refreshTheme, { once: true });
  send({ type: "BRIDGE_READY" }).then((response) => {
    if (!response || typeof response !== "object") return;
    if (response.theme) applyTheme(response.theme);
    if (response.fontScale !== undefined) applyFontScale(response.fontScale);
  }).catch(() => {});
})();

