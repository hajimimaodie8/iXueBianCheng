const { ipcRenderer, clipboard } = require('electron');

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
