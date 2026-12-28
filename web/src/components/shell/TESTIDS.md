# Shell test ids (lane WEB-D, R2 additions)

R1 shell ids (`app-header`, `business-context`, `current-persona`, `switch-persona-<key>`, `tenant-badge`, ...) are
unchanged. R2 adds:

| Test id | Where | Notes |
|---|---|---|
| `shell-entity-switcher` | back-office header, context row | only when `me.entities` has more than one entity; `data-entity` = active code |
| `shell-entity-option-<code>` | entity menu item (`EG01`, `SA01`) | picking one sends `X-Mizan-Entity`, kept per tab, refetches every query |
| `shell-entity-currency` | inside the switcher trigger | functional currency of the active entity |
| `landing-scenario-going-live`, `landing-scenario-month-end` | landing page (links to `/login?scenario=`) and persona picker (toggles, `aria-pressed`) | the persona click passes `scenario` to `POST /api/auth/demo-login` |
| `scenario-picker` | both pages | the fieldset |
| `portal-shell` | `/portal/*` layout | portal sessions only (back-office personas are sent to `/app`) |
| `portal-party-name`, `portal-entity-name` | portal header | party from `GET /api/portal/me`, entity from `me.entities[0]` |
| `portal-nav-<id>`, `portal-tab-<id>` | portal header links (md and up), bottom bar (phones) | from the features' `portalNav` |
| `portal-sign-out`, `portal-not-found` | portal | |
| `stepup-dialog`, `stepup-code`, `stepup-submit`, `stepup-problem` | kit `StepUpHost` (both shells) | opens on 403 `step_up_required` from a command wrapped in `useStepUp()` |
| `demo-authenticator`, `demo-authenticator-code`, `demo-authenticator-use` | inside the step-up dialog | demo mode only (`GET /api/auth/me` `demoAuthenticator`) |
