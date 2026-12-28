import { createBrowserRouter } from 'react-router'
import { FEATURES } from '@/app/features'
import { buildRoutes } from '@/app/routes'

/** The browser router of the web app (route table in ./routes.tsx, built from the features' routes.tsx files). */
export const router = createBrowserRouter(buildRoutes(FEATURES))
