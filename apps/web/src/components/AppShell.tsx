import { NavLink, Outlet, useLocation } from 'react-router-dom';
import { Compass, History, Search, Users } from 'lucide-react';

const NAV_ITEMS = [
  { to: '/', label: '番剧', icon: Compass, matchAnime: true },
  { to: '/search', label: '搜索', icon: Search, matchAnime: false },
  { to: '/watch-party', label: '一起看', icon: Users, matchAnime: false },
  { to: '/sync', label: '同步历史', icon: History, matchAnime: false },
] as const;

export function AppShell() {
  const location = useLocation();

  const renderLinks = () =>
    NAV_ITEMS.map(({ to, label, icon: Icon, matchAnime }) => {
      const isCatalogGroup =
        matchAnime && (location.pathname === '/' || location.pathname.startsWith('/calendar'));
      return (
        <NavLink
          key={to}
          to={to}
          end={to === '/'}
          className={({ isActive }) =>
            `ks-nav-link${isActive || isCatalogGroup ? ' active' : ''}`
          }
        >
          <Icon size={18} aria-hidden="true" />
          <span>{label}</span>
        </NavLink>
      );
    });

  return (
    <div className="ks-shell">
      <aside className="ks-sidebar" aria-label="主导航">
        <div className="ks-brand">KiraStream</div>
        <nav className="ks-nav-list">{renderLinks()}</nav>
      </aside>

      <main className="ks-main">
        <Outlet />
      </main>

      <nav className="ks-mobile-nav" aria-label="移动主导航">
        {renderLinks()}
      </nav>
    </div>
  );
}
