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
html, body { max-width: 100vw; overflow-x: hidden; }
html { -webkit-text-size-adjust: 100%; }
body {
  min-height: 100dvh;
  padding-bottom: env(safe-area-inset-bottom, 0px);
  overscroll-behavior-x: none;
}
* { scrollbar-width: thin; }
::-webkit-scrollbar { width: 4px; height: 4px; }
::-webkit-scrollbar-thumb { background: rgba(128,128,128,.35); border-radius: 4px; }
::-webkit-scrollbar-track { background: transparent; }
body, textarea, input, [contenteditable="true"] {
  font-size: calc(1em * var(--ais-font-scale, 1));
}
@media (max-width: 768px) {
  .mat-drawer, .mat-drawer-container, .mat-mdc-drawer, .cdk-overlay-pane,
  [role="dialog"], .mat-mdc-dialog-surface {
    max-width: 100vw !important;
  }
  .mat-mdc-dialog-surface, [role="dialog"] { width: 100vw !important; }
  button, [role="button"], a { min-height: 40px; }
  textarea, [contenteditable="true"] {
    padding: 10px 12px !important;
    line-height: 1.5 !important;
  }
  .cdk-overlay-pane { max-height: 100dvh; }
}
`;

  const injectStyle = () => {
    if (document.getElementById(STYLE_ID)) return;
    const s = document.createElement("style");
    s.id = STYLE_ID;
    s.textContent = CSS;
    (document.head || document.documentElement).appendChild(s);
  };

  const applyFontScale = (scale) => {
    const n = Number(scale);
    const root = document.documentElement;
    if (!isFinite(n) || n <= 0 || Math.abs(n - 1) < 0.001) {
      root.style.removeProperty("--ais-font-scale");
      return;
    }
    const clamped = Math.min(1.6, Math.max(0.8, n));
    root.style.setProperty("--ais-font-scale", String(clamped));
  };

  const applyTheme = (payload) => {
    const isLight = payload && typeof payload === "object"
      ? !!payload.isLight
      : String(payload || "").toLowerCase() === "light";
    const bgHex = payload && typeof payload === "object" && typeof payload.bg === "string" && payload.bg
      ? payload.bg
      : (isLight ? "#F6F7FA" : "#0B0E14");
    let meta = document.querySelector('meta[name="theme-color"]');
    if (!meta) {
      meta = document.createElement("meta");
      meta.setAttribute("name", "theme-color");
      (document.head || document.documentElement).appendChild(meta);
    }
    meta.setAttribute("content", bgHex);
    const root = document.documentElement;
    root.style.transition = "background-color .2s ease";
    root.style.backgroundColor = bgHex;
    if (document.body) document.body.style.backgroundColor = bgHex;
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
  send({ type: "BRIDGE_READY" });
})();
