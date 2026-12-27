const { app, BrowserWindow, ipcMain, dialog, shell, Menu, net } = require('electron');
const path = require('path');
const fs = require('fs');

let mainWindow = null;

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 1440,
    height: 900,
    minWidth: 1024,
    minHeight: 700,
    backgroundColor: '#0b0f14',
    title: 'i学编程',
    icon: path.join(__dirname, 'build', 'icon.ico'),
    autoHideMenuBar: true,
    show: false,
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: false,
      nodeIntegration: false,
      sandbox: false,
      spellcheck: false,
      webSecurity: false,
      backgroundThrottling: false
    }
  });

  mainWindow.once('ready-to-show', function () {
    mainWindow.show();
  });

  mainWindow.webContents.setWindowOpenHandler(function (details) {
    try {
      if (/^https?:\/\//i.test(details.url)) shell.openExternal(details.url);
    } catch (e) {}
    return { action: 'deny' };
  });

  mainWindow.webContents.on('will-navigate', function (event, url) {
    if (!url.startsWith('file://')) {
      event.preventDefault();
      try {
        if (/^https?:\/\//i.test(url)) shell.openExternal(url);
      } catch (e) {}
    }
  });

  try {
    mainWindow.webContents.session.setPermissionRequestHandler(function (wc, permission, callback) {
      callback(permission === 'clipboard-read' || permission === 'clipboard-sanitized-write');
    });
  } catch (e) {}

  mainWindow.loadFile(path.join(__dirname, 'assets', 'index.html'));
}

ipcMain.handle('desktop:save-file', async function (event, payload) {
  try {
    const win = BrowserWindow.fromWebContents(event.sender);
    let name = String(payload && payload.name || 'export.bin');
    name = name.replace(/[\\/:*?"<>|]/g, '_');
    const result = await dialog.showSaveDialog(win, { defaultPath: name });
    if (result.canceled || !result.filePath) return { ok: false, canceled: true };
    const buf = Buffer.from(String(payload && payload.base64 || ''), 'base64');
    await fs.promises.writeFile(result.filePath, buf);
    return { ok: true, path: result.filePath };
  } catch (e) {
    return { ok: false, error: String(e && e.message || e) };
  }
});

ipcMain.handle('desktop:open-url', async function (event, url) {
  try {
    if (!/^https?:\/\//i.test(String(url || ''))) return { ok: false, error: '仅支持 http/https 链接' };
    await shell.openExternal(String(url));
    return { ok: true };
  } catch (e) {
    return { ok: false, error: String(e && e.message || e) };
  }
});

ipcMain.handle('desktop:fetch-url', async function (event, url) {
  try {
    if (!/^https?:\/\//i.test(String(url || ''))) return { ok: false, status: 0, error: '仅支持 http/https 链接' };
    const controller = new AbortController();
    const timer = setTimeout(function () { controller.abort(); }, 45000);
    let res;
    try {
      res = await net.fetch(String(url), {
        method: 'GET',
        headers: {
          'Accept': 'text/html,application/xhtml+xml,application/json,text/plain,*/*',
          'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36'
        },
        signal: controller.signal
      });
    } finally {
      clearTimeout(timer);
    }
    const text = await res.text();
    if (text.length > 20 * 1024 * 1024) return { ok: false, status: res.status, error: '网页内容超过 20MB' };
    return { ok: res.ok, status: res.status, body: text, error: res.ok ? '' : ('HTTP ' + res.status) };
  } catch (e) {
    return { ok: false, status: 0, error: String(e && e.message || e) };
  }
});

const gotLock = app.requestSingleInstanceLock();
if (!gotLock) {
  app.quit();
} else {
  app.on('second-instance', function () {
    if (mainWindow) {
      if (mainWindow.isMinimized()) mainWindow.restore();
      mainWindow.show();
      mainWindow.focus();
    }
  });

  app.whenReady().then(function () {
    Menu.setApplicationMenu(null);
    createWindow();
    app.on('activate', function () {
      if (BrowserWindow.getAllWindows().length === 0) createWindow();
    });
  });

  app.on('window-all-closed', function () {
    if (process.platform !== 'darwin') app.quit();
  });
}
