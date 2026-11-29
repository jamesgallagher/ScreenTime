import {
  createRootRoute,
  createRoute,
  createRouter,
  Navigate,
  Outlet,
  useRouterState,
} from '@tanstack/react-router';
import { Loader2 } from 'lucide-react';
import { AppShell } from '@/components/app-shell';
import { SosBanner } from '@/components/sos-banner';
import { useAuth } from '@/lib/auth';
import { parseInboxSearch } from '@/lib/messages';
import { parseReportSearch } from '@/lib/reports';
import { AdminPage } from '@/pages/admin';
import { DownloadPage } from '@/pages/download';
import { InboxPage } from '@/pages/inbox';
import { KidPage } from '@/pages/kid';
import { KidsPage } from '@/pages/kids';
import { NotFoundPage } from '@/pages/not-found';
import { ReportsPage } from '@/pages/reports';
import { SearchesPage } from '@/pages/searches';
import { WebsitesPage } from '@/pages/websites';
import { SettingsPage } from '@/pages/settings';
import { SignInPage } from '@/pages/sign-in';
import { TodayPage } from '@/pages/today';

function FullScreenSpinner() {
  return (
    <div className="flex min-h-dvh items-center justify-center text-muted" aria-label="Loading">
      <Loader2 className="size-8 animate-spin" />
    </div>
  );
}

/** Every page but sign-in: signed-out visitors go to /sign-in; a super admin with no family only has /admin. An active SOS shows on top of every page. */
function SignedInLayout() {
  const auth = useAuth();
  const path = useRouterState({ select: (s) => s.location.pathname });
  if (auth.status === 'loading') return <FullScreenSpinner />;
  if (auth.status === 'signedOut') return <Navigate to="/sign-in" />;
  if (!auth.me.family && path !== '/admin') return <Navigate to="/admin" />;
  return (
    <AppShell me={auth.me}>
      <SosBanner />
      <Outlet />
    </AppShell>
  );
}

function AdminOnly() {
  const auth = useAuth();
  if (auth.status !== 'signedIn' || !auth.me.roles.includes('superadmin')) return <Navigate to="/" />;
  return <AdminPage />;
}

const rootRoute = createRootRoute({ component: Outlet, notFoundComponent: NotFoundPage });

const signInRoute = createRoute({ getParentRoute: () => rootRoute, path: '/sign-in', component: SignInPage });

/** The download page (docs/SPEC.md §12.5): public, no sign-in. */
const downloadRoute = createRoute({ getParentRoute: () => rootRoute, path: '/app', component: DownloadPage });

const appRoute = createRoute({ getParentRoute: () => rootRoute, id: 'signed-in', component: SignedInLayout });

const todayRoute = createRoute({ getParentRoute: () => appRoute, path: '/', component: TodayPage });
/** docs/SPEC.md §12.13: the tab and the open conversation are in the address, so Today's message button can open one. */
const inboxRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/inbox',
  validateSearch: parseInboxSearch,
  component: function InboxRoute() {
    return <InboxPage search={inboxRoute.useSearch()} />;
  },
});
const kidsRoute = createRoute({ getParentRoute: () => appRoute, path: '/kids', component: KidsPage });
const kidRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/kids/$kidId',
  component: function KidRoute() {
    const { kidId } = kidRoute.useParams();
    // Keyed by kid, so unsaved edits never carry over to another kid's page.
    return <KidPage key={kidId} kidId={kidId} />;
  },
});
/** docs/SPEC.md §12.9: the choices are in the address, so a report can be bookmarked or sent to the other parent. */
const reportsRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/reports',
  validateSearch: parseReportSearch,
  component: function ReportsRoute() {
    return <ReportsPage search={reportsRoute.useSearch()} />;
  },
});
/** docs/SPEC.md §12.10: the Websites report, next to Apps, with the same choices in the address. */
const websitesRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/reports/websites',
  validateSearch: parseReportSearch,
  component: function WebsitesRoute() {
    return <WebsitesPage search={websitesRoute.useSearch()} />;
  },
});
/** docs/SPEC.md §12.12: the Searches report, next to Apps and Websites, with the same choices in the address. */
const searchesRoute = createRoute({
  getParentRoute: () => appRoute,
  path: '/reports/searches',
  validateSearch: parseReportSearch,
  component: function SearchesRoute() {
    return <SearchesPage search={searchesRoute.useSearch()} />;
  },
});
const settingsRoute = createRoute({ getParentRoute: () => appRoute, path: '/settings', component: SettingsPage });
const adminRoute = createRoute({ getParentRoute: () => appRoute, path: '/admin', component: AdminOnly });

const routeTree = rootRoute.addChildren([
  signInRoute,
  downloadRoute,
  appRoute.addChildren([todayRoute, inboxRoute, kidsRoute, kidRoute, reportsRoute, websitesRoute, searchesRoute, settingsRoute, adminRoute]),
]);

export const router = createRouter({ routeTree, defaultPreload: 'intent' });

declare module '@tanstack/react-router' {
  interface Register {
    router: typeof router;
  }
}
