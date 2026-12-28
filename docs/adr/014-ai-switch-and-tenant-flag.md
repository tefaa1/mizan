# ADR-014: The AI switch and the tenant flag

- Status: accepted (R1 contract; amended at the R3 merge: the default stays `off`)

## Context
The portfolio's rule is that each platform is complete without AI and that AI, where it exists, is optional, switched
and honest (`_shared/AI_GATEWAY_SPEC.md` section 3). Mizan has at most two AI assists, both in R3, each with a manual
path. The switch must exist and be testable from R1 so that every tour can assert that the product works with AI off.

## Decision
- **Global mode** `app.ai.mode=auto|live|mock|off`. R1 and R2 contain no AI code, so `application.yaml` and compose
  default to `off`. R3 keeps `off` as the default of both (the first draft of this ADR planned `auto`): nobody gets an
  AI feature, not even a replayed one, without asking for it. `APP_AI_MODE=mock` turns the replay demo on.
- **Off means absent.** With `off`, no AI bean or route is registered (AI endpoints answer 404), no fixture is
  replayed, and no `ai_call` row can be written.
- **Honest configuration.** Startup fails if the mode is not `off` and no `AiStatusProvider` bean exists, so a
  build cannot claim an AI mode it does not have. With `app.demo.hosted=true` only `mock` and `off` start.
- **Status endpoint.** `GET /api/meta/ai` (public) returns `{mode, model, effortDefaults, fixtureSetVersion}` from the
  provider, or `{"mode":"off"}` in lowercase. The UI shows a mode badge only when AI is on.
- **Tenant flag.** `tenant.ai_enabled`, default false, set by the tenant admin and audited (column present from R1,
  editable from R3 through `PUT /api/ai/settings`). With the global mode on and the flag off, AI endpoints answer 409 problem+json with code
  `ai-disabled` and the UI renders no AI control. Demo sandboxes inherit it from the
  seed company, which has it on; while the global mode is off the flag has no effect.
- **Marking.** Every AI control in the web app carries `data-ai-control`, so the tours can assert their absence.

## Consequences
- Every R1 and R2 tour asserts AI is off in its first step; the R3 gate reruns them all with `off` and asserts zero
  `ai_call` rows and no `data-ai-control` element.
- An architecture test (R3) keeps `AiGateway` out of every module except the two feature services.
