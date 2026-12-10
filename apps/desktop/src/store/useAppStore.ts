import { create } from 'zustand';

export type NavTab = 'calendar' | 'search' | 'theater';

interface AppState {
  activeTab: NavTab;
  selectedWeekday: number;
  selectedBgmId: number | null;
  activeStreamUrl: string | null;
  activeStreamTitle: string;
  setActiveTab: (tab: NavTab) => void;
  setSelectedWeekday: (day: number) => void;
  openAnimeDetail: (bgmId: number) => void;
  closeAnimeDetail: () => void;
  playStream: (url: string, title: string) => void;
}

function getTodayWeekday(): number {
  const jsDay = new Date().getDay();
  return jsDay === 0 ? 7 : jsDay;
}

export const useAppStore = create<AppState>((set) => ({
  activeTab: 'calendar',
  selectedWeekday: getTodayWeekday(),
  selectedBgmId: null,
  activeStreamUrl: null,
  activeStreamTitle: '',
  setActiveTab: (tab) => set({ activeTab: tab, selectedBgmId: null }),
  setSelectedWeekday: (day) => set({ selectedWeekday: day }),
  openAnimeDetail: (bgmId) => set({ selectedBgmId: bgmId }),
  closeAnimeDetail: () => set({ selectedBgmId: null }),
  playStream: (url, title) =>
    set({ activeStreamUrl: url, activeStreamTitle: title, activeTab: 'theater', selectedBgmId: null }),
}));
