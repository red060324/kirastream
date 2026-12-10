import { app, BrowserWindow, ipcMain, shell } from 'electron';
import path from 'node:path';
import { IPC_CHANNELS, type AppInfo } from '@kirastream/shared-types';
import { isSafeExternalUrl } from './security';

const API_BASE_URL = process.env.KIRASTREAM_API_URL || 'http://127.0.0.1:8080';
const DEV_SERVER_URL = process.env.VITE_DEV_SERVER_URL;

function createMainWindow(): BrowserWindow {
  const win = new BrowserWindow({
    width: 1280,
    height: 820,
    minWidth: 960,
    minHeight: 640,
    backgroundColor: '#090b10',
    titleBarStyle: 'hiddenInset',
    webPreferences: {
      preload: path.join(__dirname, 'preload.cjs'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
    },
  });

  if (DEV_SERVER_URL) {
    void win.loadURL(DEV_SERVER_URL);
  } else {
    void win.loadFile(path.join(__dirname, '../dist/index.html'));
  }

  return win;
}

function registerIpcHandlers(): void {
  ipcMain.handle(IPC_CHANNELS.APP_GET_INFO, (): AppInfo => ({
    version: app.getVersion(),
    platform: process.platform,
    apiBaseUrl: API_BASE_URL,
  }));

  ipcMain.handle(IPC_CHANNELS.SHELL_OPEN_EXTERNAL, async (_event, url: unknown): Promise<boolean> => {
    if (typeof url !== 'string' || !isSafeExternalUrl(url)) {
      return false;
    }
    await shell.openExternal(url);
    return true;
  });
}

app.whenReady().then(() => {
  registerIpcHandlers();
  createMainWindow();

  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) {
      createMainWindow();
    }
  });
});

app.on('window-all-closed', () => {
  if (process.platform !== 'darwin') {
    app.quit();
  }
});
