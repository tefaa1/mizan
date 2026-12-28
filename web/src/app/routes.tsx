import { Navigate, type RouteObject } from 'react-router'
import type { FeatureModule, FeatureRoute } from '@/app/feature'
import type { RouteHandle } from '@/app/route-handle'
import { RouteGate } from '@/app/RouteGate'
import { FullPageLoader } from '@/components/shell/FullPageStatus'
import { RequireAuth } from '@/features/auth/RequireAuth'
import { t } from '@/i18n'
import { NotFoundPage } from '@/pages/NotFoundPage'
import { RouteErrorPage } from '@/pages/RouteErrorPage'

/** A feature route as a react-router route: lazy page, handle, children, and a permission gate around it. */
export function toRouteObject(route: FeatureRoute): RouteObject {
  const lazy = async () => ({ Component: await route.page() })
  const inner: RouteObject = route.index
    ? { index: true, lazy, handle: route.handle }
    : { path: route.path, lazy, handle: route.handle, children: route.children?.map(toRouteObject) }
  return route.permission ? { element: <RouteGate permission={route.permission} />, children: [inner] } : inner
}

function collect(features: readonly FeatureModule[], pick: (feature: FeatureModule) => readonly FeatureRoute[] | undefined): RouteObject[] {
  return features.flatMap((feature) => (pick(feature) ?? []).map(toRouteObject))
}

/**
 * Route table, built from the features' routes.tsx files.
 * - `/`, `/login`        public pages (landing, persona picker)
 * - `/app/*`             back office inside the shell (back-office personas)
 * - `/app/...` print     print views under /app without the shell (evidence pack)
 * - `/portal/*`          employee and supplier portal inside the PortalShell (portal personas; `/m` redirects here)
 * - `/dev/skeleton`      stack diagnostics; the UI kit reference is /app/kit
 */
export function buildRoutes(features: readonly FeatureModule[]): RouteObject[] {
  return [
    {
      id: 'root',
      errorElement: <RouteErrorPage />,
      HydrateFallback: () => <FullPageLoader />,
      children: [
        ...collect(features, (feature) => feature.publicRoutes),
        {
          path: 'app',
          element: <RequireAuth app="backoffice" />,
          children: [
            {
              lazy: async () => ({ Component: (await import('@/components/shell/AppShell')).AppShell }),
              children: [
                {
                  errorElement: <RouteErrorPage inShell />,
                  children: [
                    ...collect(features, (feature) => feature.routes),
                    { path: '*', element: <NotFoundPage inShell home="/app" />, handle: { crumb: t('shell.notFound.title') } satisfies RouteHandle },
                  ],
                },
              ],
            },
            { errorElement: <RouteErrorPage />, children: collect(features, (feature) => feature.printRoutes) },
          ],
        },
        {
          path: 'portal',
          element: <RequireAuth app="portal" />,
          children: [
            {
              lazy: async () => ({ Component: (await import('@/components/shell/PortalShell')).PortalShell }),
              children: [
                {
                  errorElement: <RouteErrorPage inShell />,
                  children: [
                    { index: true, lazy: async () => ({ Component: (await import('@/components/shell/PortalShell')).PortalHome }) },
                    ...collect(features, (feature) => feature.portalRoutes),
                    { path: '*', lazy: async () => ({ Component: (await import('@/components/shell/PortalShell')).PortalNotFound }) },
                  ],
                },
              ],
            },
          ],
        },
        { path: 'm/*', element: <Navigate to="/portal" replace /> },
        { path: 'dev/kit', element: <Navigate to="/app/kit" replace /> },
        { path: 'dev/skeleton', lazy: async () => ({ Component: (await import('@/pages/SkeletonCheckPage')).SkeletonCheckPage }) },
        { path: '*', element: <NotFoundPage /> },
      ],
    },
  ]
}
