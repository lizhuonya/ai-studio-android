"use strict";

(function () {
  const NATIVE_APP = "aistudio_bridge";
  const AI_STUDIO_URL_PATTERN = "https://aistudio.google.com/*";

  const RECONNECT_INITIAL_MS = 500;
  const RECONNECT_MAX_MS = 10000;

  let cachedTheme = null;
  let cachedFontScale = null;

  let nativePort = null;
  let reconnectDelay = RECONNECT_INITIAL_MS;
  let reconnectTimer = null;
  let isConnecting = false;

  function safeSend(port, message) {
    try {
      if (!port) return false;
      port.postMessage(message);
      return true;
    } catch (e) {
      return false;
    }
  }

  function sendToNative(message) {
    try {
      return safeSend(nativePort, message);
    } catch (e) {
      return false;
    }
  }

  function queryAiStudioTabs() {
    try {
      // GeckoView 134 下 tabs.query({ url }) 可能返回空数组，改为全量查询并由 content.js 的 host 守卫过滤
      const p = browser.tabs.query({});
      if (p && typeof p.then === "function") {
        return p.then(function (tabs) {
          return Array.isArray(tabs) ? tabs : [];
        }).catch(function () {
          return [];
        });
      }
      return Promise.resolve([]);
    } catch (e) {
      return Promise.resolve([]);
    }
  }

  function broadcastToAiStudioTabs(message) {
    try {
      queryAiStudioTabs().then(function (tabs) {
        try {
          for (let i = 0; i < tabs.length; i++) {
            const tab = tabs[i];
            try {
              if (tab && typeof tab.id === "number") {
                const p = browser.tabs.sendMessage(tab.id, message);
                if (p && typeof p.catch === "function") {
                  p.catch(function () {});
                }
              }
            } catch (e) {}
          }
        } catch (e) {}
      }).catch(function () {});
    } catch (e) {}
  }

  function sendToTab(tabId, message) {
    try {
      if (typeof tabId !== "number" || tabId < 0) {
        return Promise.resolve({ handled: false });
      }
      const p = browser.tabs.sendMessage(tabId, message);
      if (p && typeof p.then === "function") {
        return p.then(function (response) {
          return response || { handled: false };
        }).catch(function () {
          return { handled: false };
        });
      }
      return Promise.resolve({ handled: false });
    } catch (e) {
      return Promise.resolve({ handled: false });
    }
  }

  function queryActiveTab() {
    try {
      const p = browser.tabs.query({ active: true });
      if (p && typeof p.then === "function") {
        return p.then(function (tabs) {
          if (Array.isArray(tabs) && tabs.length > 0) return tabs[0];
          return null;
        }).catch(function () {
          return null;
        });
      }
      return Promise.resolve(null);
    } catch (e) {
      return Promise.resolve(null);
    }
  }

  function scheduleReconnect() {
    try {
      if (reconnectTimer !== null) return;
      const delay = reconnectDelay;
      reconnectDelay = Math.min(reconnectDelay * 2, RECONNECT_MAX_MS);
      reconnectTimer = setTimeout(function () {
        reconnectTimer = null;
        connectNative();
      }, delay);
    } catch (e) {
      reconnectTimer = null;
    }
  }

  function handleNativeMessage(message) {
    try {
      if (!message || typeof message !== "object") return;

      const type = message.type;

      if (type === "SET_THEME") {
        const payload = message.payload || {};
        cachedTheme = {
          id: typeof payload.id === "string" ? payload.id : "",
          isLight: !!payload.isLight,
          bg: typeof payload.bg === "string" ? payload.bg : "",
          surface: typeof payload.surface === "string" ? payload.surface : "",
          card: typeof payload.card === "string" ? payload.card : "",
          surfaceHigh: typeof payload.surfaceHigh === "string" ? payload.surfaceHigh : "",
          surfaceHighest: typeof payload.surfaceHighest === "string" ? payload.surfaceHighest : "",
          border: typeof payload.border === "string" ? payload.border : "",
          accent: typeof payload.accent === "string" ? payload.accent : "",
          onAccent: typeof payload.onAccent === "string" ? payload.onAccent : "",
          accentContainer: typeof payload.accentContainer === "string" ? payload.accentContainer : "",
          textPrimary: typeof payload.textPrimary === "string" ? payload.textPrimary : "",
          textSecondary: typeof payload.textSecondary === "string" ? payload.textSecondary : ""
        };
        if (browser.storage && browser.storage.local) {
          browser.storage.local.set({ cachedTheme: cachedTheme }).catch(function () {});
        }
        broadcastToAiStudioTabs({
          type: "APPLY_THEME",
          payload: cachedTheme
        });
        return;
      }

      if (type === "SET_FONT_SCALE") {
        const factor = Number(message.factor);
        if (!isFinite(factor) || factor <= 0) return;
        cachedFontScale = factor;
        if (browser.storage && browser.storage.local) {
          browser.storage.local.set({ cachedFontScale: cachedFontScale }).catch(function () {});
        }
        broadcastToAiStudioTabs({
          type: "APPLY_FONT_SCALE",
          factor: cachedFontScale
        });
        return;
      }

      if (type === "INSERT_VOICE_TEXT") {
        const requestId = message.requestId;
        const text = typeof message.text === "string" ? message.text : "";

        queryActiveTab().then(function (tab) {
          try {
            const tabId = tab && typeof tab.id === "number" ? tab.id : -1;
            return sendToTab(tabId, {
              type: "INSERT_VOICE_TEXT",
              requestId: requestId,
              text: text
            });
          } catch (e) {
            return { handled: false };
          }
        }).then(function (response) {
          try {
            const handled = !!(response && response.handled);
            sendToNative({
              type: "VOICE_TEXT_RESULT",
              requestId: requestId,
              handled: handled
            });
          } catch (e) {}
        }).catch(function () {
          try {
            sendToNative({
              type: "VOICE_TEXT_RESULT",
              requestId: requestId,
              handled: false
            });
          } catch (e) {}
        });
        return;
      }
    } catch (e) {}
  }

  function connectNative() {
    try {
      if (isConnecting) return;
      isConnecting = true;

      if (nativePort) {
        try { nativePort.disconnect(); } catch (e) {}
        nativePort = null;
      }

      let port;
      try {
        port = browser.runtime.connectNative(NATIVE_APP);
      } catch (e) {
        isConnecting = false;
        scheduleReconnect();
        return;
      }

      if (!port) {
        isConnecting = false;
        scheduleReconnect();
        return;
      }

      nativePort = port;
      isConnecting = false;
      reconnectDelay = RECONNECT_INITIAL_MS;

      try {
        port.onMessage.addListener(function (message) {
          try {
            handleNativeMessage(message);
          } catch (e) {}
        });
      } catch (e) {}

      try {
        port.onDisconnect.addListener(function () {
          try {
            // Consume lastError to avoid unchecked runtime error.
            const lastError = browser.runtime.lastError;
            void lastError;
          } catch (e) {}
          try {
            nativePort = null;
            scheduleReconnect();
          } catch (e) {}
        });
      } catch (e) {}

      sendToNative({ type: "BRIDGE_CONNECTED" });
    } catch (e) {
      isConnecting = false;
      scheduleReconnect();
    }
  }

  function getTabIdFromSender(sender) {
    try {
      if (sender && sender.tab && typeof sender.tab.id === "number") {
        return sender.tab.id;
      }
    } catch (e) {}
    return -1;
  }

  function pushStateToTab(tabId) {
    try {
      if (typeof tabId !== "number" || tabId < 0) return;
      if (cachedTheme) {
        sendToTab(tabId, { type: "APPLY_THEME", payload: cachedTheme });
      }
      if (cachedFontScale !== null) {
        sendToTab(tabId, { type: "APPLY_FONT_SCALE", factor: cachedFontScale });
      }
    } catch (e) {}
  }

  function handleContentMessage(message, sender) {
    try {
      if (!message || typeof message !== "object") {
        return Promise.resolve(undefined);
      }

      const type = message.type;

      if (type === "BRIDGE_READY") {
        const tabId = getTabIdFromSender(sender);
        pushStateToTab(tabId);
        sendToNative({ type: "READY" });
        return Promise.resolve({
          ok: true,
          theme: cachedTheme,
          fontScale: cachedFontScale
        });
      }

      if (type === "GET_STATE") {
        return Promise.resolve({
          theme: cachedTheme,
          fontScale: cachedFontScale
        });
      }

      if (type === "DOWNLOAD_BASE64") {
        const sent = sendToNative({
          type: "DOWNLOAD_BASE64",
          filename: message.filename,
          mimeType: message.mimeType,
          base64Data: message.base64Data
        });
        return Promise.resolve({ ok: sent });
      }

      if (type === "PAGE_STATE") {
        sendToNative({
          type: "PAGE_STATE",
          title: message.title,
          url: message.url
        });
        return Promise.resolve({ ok: true });
      }
    } catch (e) {}
    return Promise.resolve(undefined);
  }

  function init() {
    try {
      try {
        browser.runtime.onMessage.addListener(function (message, sender) {
          try {
            return handleContentMessage(message, sender);
          } catch (e) {
            return Promise.resolve(undefined);
          }
        });
      } catch (e) {}

      if (browser.storage && browser.storage.local) {
        browser.storage.local.get(["cachedTheme", "cachedFontScale"]).then(function (res) {
          if (res && res.cachedTheme && typeof res.cachedTheme === "object" && !cachedTheme) {
            cachedTheme = res.cachedTheme;
          }
          if (res && typeof res.cachedFontScale === "number" && cachedFontScale === null) {
            cachedFontScale = res.cachedFontScale;
          }
        }).catch(function () {});
      }

      connectNative();
    } catch (e) {}
  }

  init();
})();
