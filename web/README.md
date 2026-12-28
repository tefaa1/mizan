# Mizan web

React 19 + Vite 8 + TypeScript, Tailwind 4 with shadcn (radix-nova), TanStack Query and Table, zod. Fonts are bundled
(Geist, Geist Mono, IBM Plex Sans Arabic); nothing loads from a CDN.

```sh
npm run dev      # http://localhost:5174, /api proxied to http://127.0.0.1:8082 (override: MIZAN_API_URL=...)
npm run build    # tsc -b && vite build
npm run lint     # oxlint
npm test         # vitest
npm run gen:api  # src/api/openapi.json -> src/api/schema.d.ts (the backend's OpenApiContractIT writes the JSON)
```

The design system, routes, feature-module contract, kit and test-id rules are documented in
[docs/spec/design.md](../docs/spec/design.md); the screens and tours are in [docs/SPEC.md](../docs/SPEC.md) section 7.

Short version for a new feature folder `src/features/<feature>/`:

1. `routes.tsx` exports `feature = defineFeature({ id, routes, printRoutes, publicRoutes, nav })`; register it with one
   line in `src/app/features.ts` and its messages with one line in `src/i18n/catalog.ts`.
2. Strings go through `defineMessages('<feature>', {...})` and `t()`; keys are namespaced `<feature>.*`.
3. API calls use `api` from `src/lib/api.ts` with the generated types in `src/api/schema.d.ts` (never hand-written
   types); errors are `ProblemError` (problem+json).
4. Money is `<Money minor currency />` (integer minor units, tabular figures; `data-minor` and `data-currency` carry
   the exact value); statuses are `<StatusChip {...statusChipProps(MAP, code)} />` (icon + word; `data-state` carries
   the code).
5. Every element a tour clicks or asserts has a `data-testid` named `<feature>-<element>[-<qualifier>]`, listed in the
   feature's `TESTIDS.md`.
