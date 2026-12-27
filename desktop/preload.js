const { ipcRenderer, clipboard } = require('electron');
const fs = require('fs');
const path = require('path');
const LOG_DIR = path.join(process.env.APPDATA || process.env.HOME || process.cwd(), 'iXueBianCheng-desktop');
function logLine(message) {
  try {
    fs.mkdirSync(LOG_DIR, { recursive: true });
    fs.appendFileSync(path.join(LOG_DIR, 'desktop.log'), new Date().toISOString() + ' preload ' + String(message) + '\n');
  } catch (e) {}
}
logLine('start');
process.on('uncaughtException', function (e) { logLine('UNCAUGHT ' + (e && e.stack || e)); });

function openUrl(url) {
  try { ipcRenderer.invoke('desktop:open-url', String(url || '')); } catch (e) {}
}

window.AndroidSaver = {
  saveFile: function (name, base64, mime) {
    ipcRenderer.invoke('desktop:save-file', { name: String(name || 'export.bin'), base64: String(base64 || ''), mime: String(mime || '') }).catch(function () {});
  },
  openUrl: function (url) {
    openUrl(url);
  },
  openApiKeyPage: function () {
    openUrl('https://platform.deepseek.com/api_keys');
  },
  readClipboard: function () {
    try {
      const text = clipboard.readText();
      if (typeof window.__onClipboardRead === 'function') window.__onClipboardRead(String(text || ''));
    } catch (e) {}
  },
  fetchUrl: function (url, optsJson, id) {
    ipcRenderer.invoke('desktop:fetch-url', String(url || '')).then(function (payload) {
      try {
        if (typeof window.__onLearnFetch === 'function') window.__onLearnFetch(id, JSON.stringify(payload));
      } catch (e) {}
    }).catch(function (e) {
      try {
        if (typeof window.__onLearnFetch === 'function') {
          window.__onLearnFetch(id, JSON.stringify({ ok: false, status: 0, error: String(e && e.message || e) }));
        }
      } catch (err) {}
    });
  },
  setThemeIcon: function () {},
  setExamSecure: function () {},
  clearPersonalFiles: function () {},
  hasHardwareKeyboard: function () { return false; }
};
logLine('bridge ready');
