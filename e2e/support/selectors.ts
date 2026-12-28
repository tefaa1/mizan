/**
 * Test ids of the shell (landing, login, header), used by the session helpers and by every tour. SPEC 7 fixes them:
 * the shell's own ids belong to the design lane and keep the names the shell shipped with (web/src/components/shell,
 * web/src/features/landing and web/src/features/auth).
 */
export const SHELL = {
  landingPage: 'landing-page',
  openDemo: 'landing-open-demo',
  loginPage: 'login-page',
  /** Persona card on the login page. */
  persona: (key: string) => `persona-${key}`,
  appShell: 'app-shell',
  header: 'app-header',
  /** Header persona switcher; carries `data-persona` with the current persona key. */
  currentPersona: 'current-persona',
  personaMenu: 'persona-menu',
  switchPersona: (key: string) => `switch-persona-${key}`,
  /** Carries `data-date` with the ISO business date. */
  businessDate: 'business-date',
  /** The "Simulated data" badge; carries `data-kind` with the tenant kind. */
  tenantBadge: 'tenant-badge',
  entityName: 'entity-name',
  resetDemo: 'reset-demo',
  resetDemoConfirm: 'reset-demo-confirm',
  /** Rendered only for a persona holding `demo:clock` (the admin). */
  advanceClock: 'advance-clock',
  advanceClockDialog: 'advance-clock-dialog',
  advanceClockDays: 'advance-clock-days',
  advanceClockSubmit: 'advance-clock-submit',
  liveStatus: 'live-status',
  noAccess: 'no-access',
  nav: (id: string) => `nav-${id}`,
  /** R2 (r2-integration 6.4): the landing scenario picker. */
  scenario: (key: string) => `landing-scenario-${key}`,
  /** R2a portal shell (WEB-D); it carries the same `current-persona` switcher as the app header. */
  portalShell: 'portal-shell',
  /** R2c entity switcher (r2c 8.5, seam G9). */
  entitySwitcher: 'shell-entity-switcher',
  entityOption: (code: string) => `shell-entity-option-${code}`,
  /** R2a step-up (r2a 6.1, 8): the kit's StepUpDialog and DemoAuthenticatorPanel (ids chosen by the E2E lane). */
  stepUpDialog: 'stepup-dialog',
  stepUpCode: 'stepup-code',
  stepUpSubmit: 'stepup-submit',
  demoAuthenticatorCode: 'demo-authenticator-code',
} as const

/** Attribute every AI control carries (ADR-014); with the switch off none may be rendered. */
export const AI_CONTROL_SELECTOR = '[data-ai-control]'

/** Installation-level AI UI (r3.md 3.12): the landing badge, the nav entry, the AI usage screen. None with AI off. */
export const AI_ADMIN_SELECTOR = '[data-ai-admin]'
