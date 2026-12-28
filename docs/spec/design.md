# Mizan web design system

Owner: design lane. Code: `web/src/styles`, `web/src/components/{kit,shell,ui}`, `web/src/app`, `web/src/i18n`,
`web/src/lib`. Live examples of every kit component: `/app/kit` (any persona; user menu, "UI kit").

This page is the contract for feature lanes: how screens look, which components to use, how a feature plugs into the
shell, and the rules every string, amount and status follows.

## 1. Principles

1. **Forest ground, white sheets.** A deep forest green carries the navigation, the landing hero and the cockpit's cash
   band; the work happens on white panels over a pale canvas. Mizan green (`money`) marks the primary action, focus,
   selection and money that arrived. Brass (`brass`) is used on forest only: the active nav entry, the landing action,
   the mark. Caution amber and negative red exist only as status signals.
2. **Numbers line up.** Tabular figures everywhere (set on `html`), amounts end-aligned in tables, exact decimals of
   the currency (EGP 2, KWD 3, JPY 0). Money is integer minor units end to end; the UI never does float maths.
3. **A negative amount has a real minus sign** (U+2212 `−`), never red alone and never parentheses.
4. **Status is never colour alone.** Every status is icon + word (StatusChip); every chart has its figures in text.
5. **Honest labels.** "Simulated data" is always on screen in the back office; print documents say so in their
   footer; demo companies are marked "(fictional)".
6. **Light theme only.** No dark mode in R1. Motion is short and functional and is switched off entirely under
   `prefers-reduced-motion` (global CSS rule plus `usePrefersReducedMotion` for JS-driven animation).
7. **English UI, Arabic data.** Every UI string is English through `t()`. Arabic appears as data (names, bank
   narrations, courier file headers) and in Arabic print documents, set in IBM Plex Sans Arabic with `dir="auto"`.

## 2. Tokens

Defined in `web/src/styles/index.css` (`:root`, mapped to Tailwind in `@theme inline`). Tailwind's default palette is
switched off (`--color-*: initial`), so only these colours exist: a stray `text-blue-500` does not compile to anything.

| Token | Value | Use | Contrast on white |
|---|---|---|---|
| `canvas` | `#f2f5f2` | page background | |
| `surface` | `#ffffff` | panels, tables, fields, header, popovers | |
| `subtle` | `#eef2ee` | table heads, wells | |
| `hover` | `#e7ede8` | row and item hover | |
| `line` / `line-strong` | `#dfe6e0` / `#bfcac2` | hairlines; totals rules, sticky edges | |
| `ink` / `ink-2` / `ink-3` | `#10201a` / `#3d4d46` / `#56645d` | text; secondary; captions and placeholders | AA on every light surface |
| `money` | `#0a6b4d` | primary buttons, focus ring, emphasised money, selection | AA (white on it too) |
| `money-hover` | `#07543c` | primary hover | |
| `money-subtle` / `money-line` | `#e1f3e9` / `#a5d6bd` | positive chip fill and border, selection | |
| `forest` / `forest-2` / `forest-line` | `#0c2b23` / `#163d32` / `#2a5446` | dark ground; raised on it; borders on it | |
| `forest-ink` | `#b9cfc4` | secondary text on forest (primary text is white) | AA on forest |
| `brass` / `mint` | `#f3bf4f` / `#6fd3a4` | active nav, landing action, cash at couriers; cash at banks (on forest only) | AA on forest |
| `caution` | `#8a5300` | caution status text and icon | AA |
| `caution-subtle` / `caution-line` | `#fbf3e2` / `#e9cf9c` | caution fills | |
| `negative` | `#a3271b` | negative status, destructive actions, form errors | AA |
| `negative-subtle` / `negative-line` | `#fbeeec` / `#ebc0ba` | negative fills | |
| `--input` | `#7f8c84` | form control borders | non-text 3:1 |
| `chart-1..5` | money, `#163d32`, `#5b8574`, `#a3c1b3`, negative | charts: one green family plus the signal | |

Radius 8px for controls (`--radius`), 14px for panels, 20px for the cash band. Panels carry one faint shadow; a panel
inside a panel is flat. shadcn's semantic names are mapped onto these (`primary` = money,
`accent` = the neutral hover fill, `destructive` = negative), so `components/ui` work unchanged.

Utilities in the stylesheet: `panel` (surface + line border + radius), `eyebrow` (quiet label), `code-id`
(Geist Mono for codes and ids), `bidi-isolate` (see 4), `scroll-thin` (quiet scrollbars inside panels),
`mizan-bar-grow` (waterfall bars).

## 3. Typography

| Face | Package | Use |
|---|---|---|
| Geist (variable) | `@fontsource-variable/geist` | all UI text |
| Geist Mono (variable) | `@fontsource-variable/geist-mono` | codes and ids (`CodeId`, `code-id`): `SWC-R-1180`, `demo.reset` |
| IBM Plex Sans Arabic 400/500/600 | `@fontsource/ibm-plex-sans-arabic` | Arabic data and Arabic documents (`font-arabic`) |

All fonts are bundled by Vite from npm; nothing loads from a CDN. The sans stack falls back to IBM Plex Sans Arabic,
so Arabic inside English UI text renders in Plex without extra markup.

Scale: body 14px/20px; dense tables 13px; captions 11-12px; page title 28px semibold (`PageHeader`); section
titles 18px; eyebrows 12px medium, sentence case. Landing headlines go up to 60px. One face throughout.

## 4. Bidirectional text

- Data that may be Arabic or English goes in `BidiText` (`dir="auto"`, `unicode-bidi: isolate`): it never reorders
  the surrounding English, and as a block it aligns with its column (`text-align: match-parent`) instead of jumping to
  the right edge, so a column of mixed names still scans as one column.
- Truncation (`truncate`) on a `dir="auto"` block puts the ellipsis at the logical end in either script.
- Icons that point (back, next) flip with `rtl:rotate-180`. Use logical utilities (`ms-`, `pe-`, `text-start`).
- Print documents (`PrintLayout lang="ar"`) are the only place the kit sets `dir="rtl"` on a container. English
  passages inside an Arabic document go in `lang="en" dir="ltr"`; in a bilingual document use `<Bilingual en ar>`.

## 5. Money, numbers and dates

`@/lib/money` (also re-exported from `@/i18n`):

- `formatMoney(minor, currency, { display: 'code' | 'none', sign: 'auto' | 'always' | 'never' })` gives
  "EGP 1,250.00", "EGP −1,250.00", "KWD 1,234.567". Minor units may be number, bigint or a digit string (BigInt
  inside: no float rounding, amounts beyond 2^53 stay exact).
- `moneySpeech()` gives the screen-reader text ("minus 347.30 Egyptian pounds"); `Money` renders it as `sr-only`.
- `parseMoneyToMinor()` / `minorToInputString()` for inputs (Arabic-Indic digits are normalised).
- `sumMinor()` for totals.

Components: `<Money minor currency />` (inline), `<MoneyCell />` (table cell: end-aligned, no wrap). `emphasis="money"`
makes an amount green when it is the point (recovered, banked); negatives are never coloured, the minus carries it.
A value that is not an integer of minor units is shown as received, never guessed.

Dates: business dates are `LocalDate` strings (`2026-12-02`) and are never shifted by a time zone:
`<BusinessDate value format="short|medium|long|weekday" />` or `formatLocalDate()`. Instants (`createdAt`) render in
the entity's time zone (set by the shell from the demo clock): `formatDateTime()`, `<TimeAgo />`.

## 6. Status vocabulary

Six tones, each with its own icon (`TONE_ICONS`), so they differ without colour:

| Tone | Icon | Meaning |
|---|---|---|
| `neutral` | dashed circle | not started, excluded, unknown |
| `info` | info | informational |
| `progress` | dotted circle | proposed, in review, running |
| `positive` | check circle | matched, approved, done (money green) |
| `caution` | triangle | unmatched, due soon, needs attention |
| `negative` | x circle | rejected, failed, dead, overdue |

Each feature declares its codes once, next to its API types:

```ts
import { defineStatuses, statusChipProps, StatusChip } from '@/components/kit'

export const MATCH_STATUSES = defineStatuses({
  PROPOSED: { tone: 'progress', label: 'banking.match.status.PROPOSED' },
  CONFIRMED: { tone: 'positive', label: 'banking.match.status.CONFIRMED' },
  REJECTED: { tone: 'negative', label: 'banking.match.status.REJECTED' },
})

<StatusChip {...statusChipProps(MATCH_STATUSES, match.status)} />
```

Unknown codes render as a neutral chip with the code humanised, never as an empty chip. Categories that are not
states (actor kinds, channels) use one neutral chip with a specific `icon`.

## 7. Kit components

Import from `@/components/kit`. If a screen needs something the kit lacks, ask the design lane; do not fork a one-off.

| Component | Use | Rules |
|---|---|---|
| `PageHeader` | title, eyebrow, summary, actions of every screen | one per page; actions end-aligned; sets the document title |
| `DataTable` | every list | real `<table>`; virtualized; one tab stop, arrows / `j` `k` / Home / End / PageUp / PageDown, Enter or click opens a row; `numeric` columns end-aligned; `totals` footer; server sort via `sort` + `onSortChange`; `hasMore` + `onLoadMore` for cursor pages; flexible columns keep a 160px floor (`minWidth`) and the table scrolls sideways below it |
| `Money`, `MoneyCell`, `Num` | amounts and counts | see 5 |
| `StatusChip` | any status | see 6 |
| `Drawer` | detail of a row without leaving the list | end edge; focus returns to the row on close |
| `KeyValue` | label/value facts in drawers and headers | values end-aligned when numeric |
| `EmptyState` | nothing to show | says why and what to do next; never just "No data" |
| `ProblemAlert` | any API error | renders `ProblemError`: title, detail, code, field errors, retry |
| `ConfirmDialog` | consequential actions | verb label ("Reset demo"), `tone="danger"` for destructive; stays open with a spinner while the promise runs; shows the problem on failure; focus starts on Cancel |
| `PrintLayout`, `PrintLanguageSwitch`, `Bilingual` | printable documents (evidence pack, statements) | A4 sheet on screen; toolbar never prints; footer states simulated data in the document language(s) |
| `BusinessDate`, `TimeAgo` | dates | see 5 |
| `BidiText` | Arabic-or-English data | see 4 |
| `CodeId`, `CopyButton` | ids, references, codes | mono; copy where people will paste it elsewhere |
| `KbdHint` | keyboard hints | renders platform modifiers (Ctrl / Cmd) |
| `CommandPalette` | the shell's Cmd/Ctrl-K | navigation only (no actions) |
| `SpreadsheetGrid` | raw cells of an imported file | merged regions, column selection (click or Space on a letter, Ctrl+Space in a cell), header rows (Space on a row number, Shift+Space in a cell), mapped-column tags; arrow-key grid navigation |
| `ConnectorLines` | two lists with lines between matched rows (bank lines and remittances) | solid green = confirmed, dashed graphite = proposed; lines start on the lists' facing edges, and an end whose row scrolled out clamps to the list edge and fades; lines are decorative (aria-hidden), the connections are also listed in text |
| `Waterfall` | total broken into bands (collected, fees, remitted, banked, unexplained) | checks bands against the total and says so when they do not add up; unexplained band hatched; figures in a table for screen readers and, below 32rem, on screen instead of truncated bar labels |
| `PlaceholderScreen` | "Built in R1" placeholders | replace with the real page |

Forms (`@/components/form`): `useZodForm`, `<Form>` (maps problem `errors[]` onto fields, the rest above the form),
`TextField`, `NumberField`, `MoneyField` (minor units), `SelectField`, `DateField` (LocalDate), `TextareaField`.

## 8. Shell

- **Sidebar** (`AppSidebar`): sections Overview, Onboarding, Commerce, Statements, Settlement, Banking, Disputes,
  Ledger, Reports, Admin. An entry shows only when the session holds its permission; empty sections disappear.
  `data-testid="nav-<id>"`. Collapsible; a sheet on phones.
- **Header**, two rows: breadcrumbs, "Go to page" (Cmd/Ctrl-K), live status, persona switcher, account menu (kebab);
  then the business context strip: entity (code + name from `GET /api/entities/current`, tenant name as fallback),
  business date (demo clock, entity time zone in the tooltip), the "Simulated data" badge, and the demo controls:
  "Advance" (1 to 30 business days, `demo:clock` only) and "Reset demo" (`demo:reset`).
- **Persona switcher**: back-office personas switch in place (same sandbox, same page, new permissions); portal
  personas are listed, disabled, with "Portal arrives in R2a".
- **Command palette**: every page the persona may open, searchable by name and keywords; `g` + letter shortcuts are
  shown next to entries; `?` lists all shortcuts.
- **Landing** `/` pitches the product and opens the demo at `/login`. **Portal** `/portal` is a placeholder until R2a
  (`/m` redirects there). **Print views** render outside the shell under `/app/...`.
- Accessibility: skip link to the main content; visible focus ring (money green) on everything; focus returns to the
  invoking element when a drawer or dialog closes (`useReturnFocus`, also for dialogs opened from code); the sticky
  header is kept clear of focused elements with `scroll-padding-top`; one `<main>`.

## 9. Adding a feature screen

Each feature folder owns `routes.tsx`, `messages.ts` and its pages. The shell reads them; lanes edit only their folder.

```tsx
// src/features/banking/routes.tsx
import { ArrowLeftRight } from 'lucide-react'
import { defineFeature } from '@/app/feature'

export const feature = defineFeature({
  id: 'banking',
  routes: [
    { path: 'workbench', permission: 'banking:read', page: () => import('./WorkbenchPage').then((m) => m.WorkbenchPage) },
  ],
  nav: [
    { id: 'workbench', section: 'banking', order: 10, label: 'banking.nav.workbench', to: '/app/workbench',
      icon: ArrowLeftRight, permission: 'banking:read', shortcut: 'g w', keywords: ['match', 'bank lines'] },
  ],
})
```

- `routes` mount under `/app` inside the shell; `printRoutes` under `/app` without the shell; `publicRoutes` at `/`.
- `permission` on a route wraps it in `RouteGate`: without the permission the page shows "not part of your role" with
  the missing permission named (at `/app` itself the persona is sent to its first permitted page instead). Use the
  same rule on the nav entry. A rule can be one permission or a list (any of).
- Deeper pages set `handle: { crumb: 'Order' | (match) => string }` for the breadcrumb.
- Messages: `export const messages = defineMessages('banking', { 'nav.workbench': 'Workbench', ... })`.
- A **new** feature folder is registered once, by the design lane: one line in `src/app/features.ts` (FEATURES) and
  one in `src/i18n/catalog.ts` (catalogParts). The R1 folders are already registered.
- API calls go through `api` from `@/lib/api` (cookie session, CSRF, `X-Mizan-Entity`, `ifMatch`,
  `idempotencyKey`; errors arrive as `ProblemError`). Generated types: `web/src/api/README.md`.

## 10. Strings (i18n)

- Every UI string goes through `t(key, vars)` from `@/i18n`; keys are namespaced by feature and type-checked.
- Message syntax: `{name}`, `{count, plural, one {# day} other {# days}}`, `{kind, select, a {...} other {...}}`.
  Never build sentences by concatenation; pass variables.
- Keys built at run time (`intake.status.${code}`) use `tOr(key, fallback)`.
- Formatting helpers live next to `t()`: `formatMoney`, `formatLocalDate`, `formatDateTime`, `formatNumber`,
  `formatPercent`, `formatRelative`.
- Arabic print documents need their own Arabic strings (the screens are English-only): keep them as separate keys
  (`kit.print.footerAr`, `disputes.evidence.titleAr`) until an Arabic catalog exists.

## 11. Tests and checks

From `web/`:

```sh
npx tsc --noEmit -p tsconfig.app.json
npx vitest run
npx oxlint
npm run build
```

Vitest runs in Node; component tests opt into jsdom with `// @vitest-environment jsdom` and use Testing Library.
`src/test/dom.ts` stubs layout (client sizes, scroll) for the virtualized table and reduced motion; `src/test/personas.ts`
holds the SPEC 3.4 permission sets per persona. Covered: money formatting, DataTable keyboard navigation (including
End into the virtual window), StatusChip, SpreadsheetGrid selection and merges, ConnectorLines geometry, Waterfall
band sums, the router permission filter and redirects, `t()` and the catalog, palette filtering, the API client.

## 12. Decisions

| Decision | Why |
|---|---|
| Forest ground for navigation and headline figures, money green for actions, brass on forest only | the product is recognisable at a glance while the work surfaces stay white and quiet |
| Tailwind default palette disabled | stray colours cannot creep into screens |
| Status = tone + icon + word; tones limited to six | colour-blind safe; one vocabulary across lanes |
| Negative amounts: U+2212 minus, ink colour | parentheses and red-only fail screen readers and greyscale print |
| Money as minor units in BigInt | exactness beyond 2^53; KWD 3-decimal and JPY 0-decimal currencies |
| Waterfall drawn with HTML boxes, not a scaled SVG | text stays legible at every width; figures fall back to a table when narrow |
| Lenient readers for platform contracts: personas `available` or derived from `app` ('backoffice'/'portal' or legacy 'web'/'mobile'); clock `{asOfDate, entityTimeZone, nextBusinessDay}` or legacy `{now, timezone}`; entity `nameEn`/`name`/`displayName` | the backend moves to the SPEC shapes during R1; the web works before and after |
| `/portal` placeholder; `/m` redirects there; portal personas disabled at login | the portal is R2a; the R1 demo stays on the back office |
| `/dev/kit` redirects to `/app/kit` | the kit now uses the shell and needs a session for realistic chrome |
| Demo guide at `/app/demo` (palette only, not in the sidebar) | reachable by every persona without cluttering the nav |
| Background jobs at `/app/admin/jobs`, gated by `admin:settings`, palette only | an admin diagnostic, not a business screen |
| Sanf components removed (StatusBadge, TopBar, MobileShell, old data-table, common/) | one kit; no dead code with a second look |
| `status.ts` split from `StatusChip.tsx` | React Fast Refresh needs component-only modules |
| openapi-typescript via a TypeScript 5 alias and a Node resolve hook | the app compiles with TypeScript 7, which has no compiler API; see `web/src/api/README.md` |
| Dialogs remember and restore focus themselves | Radix returns focus only to a Radix Trigger; ours open from rows, hotkeys and state |
