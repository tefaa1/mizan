# Generated API types

`schema.d.ts` in this folder is generated from the backend's OpenAPI document by
[openapi-typescript](https://openapi-ts.dev) 7.13.0. Neither `openapi.json` nor `schema.d.ts` is checked in by the
design lane: the backend contract is still moving in R1, and a stale generated file is worse than none. Until a lane
generates them, screens type their payloads by hand next to their API calls (`src/features/<feature>/api.ts`).

## Regenerate

With the backend running (`/api/openapi` is the springdoc JSON; Swagger UI is at `/api/docs`):

```sh
cd web
curl -s http://127.0.0.1:8082/api/openapi -o src/api/openapi.json   # or through the dev proxy: http://localhost:5174/api/openapi
npm run gen:api                                                       # writes src/api/schema.d.ts
```

Then use the types with the shared client, for example:

```ts
import type { components } from '@/api/schema'
import { api } from '@/lib/api'

type BankLine = components['schemas']['BankLineView']
const line = await api.get<BankLine>(`/api/bank-lines/${id}`)
```

`api` (from `src/lib/api.ts`) stays the only way to call the backend: it sends the session cookie, the CSRF header,
`X-Mizan-Entity`, `If-Match` and `Idempotency-Key` when asked, and turns problem+json errors into `ProblemError`.

## Why `gen:api` looks odd

The web app compiles with TypeScript 7 (the native compiler), which has no JavaScript compiler API. openapi-typescript
7.13.0 needs that API (it builds its output with `ts.factory`), so `package.json`:

- installs TypeScript 5.9 next to TypeScript 7 under the alias `typescript-5` (`"typescript-5": "npm:typescript@5.9.3"`),
- and `gen:api` starts Node with a one-line module resolve hook (`module.registerHooks`, Node 22.15 or newer) that
  resolves openapi-typescript's `import 'typescript'` to `typescript-5`.

Nothing else in the build sees TypeScript 5. Drop the alias and the hook once openapi-typescript supports TypeScript 7 or
ships its own compiler dependency.
