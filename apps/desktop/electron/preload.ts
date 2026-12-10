import { contextBridge, ipcRenderer } from 'electron';
import { IPC_CHANNELS, type AppInfo, type KiraStreamBridge } from '@kirastream/shared-types';

const bridge: KiraStreamBridge = {
  getAppInfo: (): Promise<AppInfo> => ipcRenderer.invoke(IPC_CHANNELS.APP_GET_INFO),
  openExternal: (url: string): Promise<boolean> =>
    ipcRenderer.invoke(IPC_CHANNELS.SHELL_OPEN_EXTERNAL, url),
};

contextBridge.exposeInMainWorld('kirastream', bridge);
