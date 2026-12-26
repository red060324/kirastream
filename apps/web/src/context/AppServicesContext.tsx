import { createContext, useContext, type ReactNode } from 'react';
import { webApiClient, type WebApiClient } from '../api/webClient';
import { sharedCoverFallbackLimiter, type CoverFallbackLimiter } from '../domain/coverUrl';
import { safeLocalStorage, safeSessionStorage, type SafeStorage } from '../domain/safeStorage';
import { HlsPlaybackController } from '../media/hlsController';

export interface AppServices {
  apiClient: WebApiClient;
  coverLimiter: CoverFallbackLimiter;
  localStorage: SafeStorage;
  sessionStorage: SafeStorage;
  createHlsController: () => HlsPlaybackController;
  WebSocketCtor: typeof WebSocket;
}

export const defaultAppServices: AppServices = {
  apiClient: webApiClient,
  coverLimiter: sharedCoverFallbackLimiter,
  localStorage: safeLocalStorage,
  sessionStorage: safeSessionStorage,
  createHlsController: () => new HlsPlaybackController(),
  WebSocketCtor: WebSocket,
};

const AppServicesContext = createContext<AppServices>(defaultAppServices);

export function AppServicesProvider({
  services,
  children,
}: {
  services?: Partial<AppServices>;
  children?: ReactNode;
}) {
  const merged: AppServices = {
    ...defaultAppServices,
    ...services,
  };
  return <AppServicesContext.Provider value={merged}>{children}</AppServicesContext.Provider>;
}

export function useAppServices(): AppServices {
  return useContext(AppServicesContext);
}
