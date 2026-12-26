import { useState } from 'react';
import { BrowserRouter, Route, Routes } from 'react-router-dom';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { AppServicesProvider, type AppServices } from './context/AppServicesContext';
import { AppShell } from './components/AppShell';
import { CatalogPage } from './pages/CatalogPage';
import { CalendarPage } from './pages/CalendarPage';
import { SearchPage } from './pages/SearchPage';
import { AnimeDetailPage } from './pages/AnimeDetailPage';
import { WatchPage } from './pages/WatchPage';
import { WatchPartyPage } from './pages/WatchPartyPage';
import { SyncPage } from './pages/SyncPage';
import { NotFoundPage } from './pages/NotFoundPage';

export function createWebQueryClient(): QueryClient {
  return new QueryClient({
    defaultOptions: {
      queries: {
        retry: false,
        refetchOnWindowFocus: false,
        staleTime: 60_000,
      },
    },
  });
}

export function AppRoutes() {
  return (
    <Routes>
      <Route element={<AppShell />}>
        <Route path="/" element={<CatalogPage />} />
        <Route path="/calendar" element={<CalendarPage />} />
        <Route path="/search" element={<SearchPage />} />
        <Route path="/anime/:bgmId" element={<AnimeDetailPage />} />
        <Route path="/watch/:episodeId" element={<WatchPage />} />
        <Route path="/watch-party" element={<WatchPartyPage />} />
        <Route path="/watch-party/:code" element={<WatchPartyPage />} />
        <Route path="/sync" element={<SyncPage />} />
        <Route path="*" element={<NotFoundPage />} />
      </Route>
    </Routes>
  );
}

export function App({ services }: { services?: Partial<AppServices> }) {
  const [queryClient] = useState(createWebQueryClient);
  return (
    <QueryClientProvider client={queryClient}>
      <AppServicesProvider services={services}>
        <BrowserRouter>
          <AppRoutes />
        </BrowserRouter>
      </AppServicesProvider>
    </QueryClientProvider>
  );
}
