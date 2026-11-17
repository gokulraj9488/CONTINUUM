# CONTINUUM console: design system

| Item | Value |
|---|---|
| Status | Implemented in `console/src/components/ui.tsx` and `console/src/app/globals.css` (post-audit UI pass, 2026-11-17) |
| Scope | Every screen of the operator console. No new design library: Tailwind CSS 4 and the existing lucide icons |
| Screenshots | `docs/ui/screens/before/` (console as audited, build of `d11f39c`) and `docs/ui/screens/after/`, rendered by `console/e2e/screens.spec.ts` (`SCREENS=1`) against the synthetic environment, 1440 x 900 viewport. The "before" set was rendered on a freshly started environment; the "after" set after the full browser suite had run on it, so some records differ (investigations progressed, findings consumed). Compare the presentation, not the data |

## 1. Principles

1. **The rule's result and the AI's opinion never look alike.** Deterministic findings sit in plain cards. Every AI-generated card has a violet left border, a sparkle icon and the badge "AI-generated, advisory". Hypotheses keep a dashed amber frame, everywhere, including in text copied into a closing summary.
2. **Status never depends on colour alone.** Every status badge has an icon and a text label.
3. **An action looks like an action.** Important actions are buttons, never plain text. Navigation that is also an action ("Open inbox", "View all") uses the tertiary link style, which has a 32 px target and a hover background.
4. **Every interaction gives feedback.** Every button has a busy state (spinner, label kept, `aria-busy`), a disabled state and a visible keyboard focus ring. Success and refusal go through the existing toast and `FormError`. Destructive actions ask first.

## 2. Component inventory

| Component | Variants and states | Notes |
|---|---|---|
| `Button` | `primary` (solid indigo: the main action of a view), `secondary` (white, bordered), `tertiary` (indigo text, hover background), `danger` (solid red: confirms a destructive action), `danger-subtle` (red outline: the row button that opens the confirmation), `ghost` (toolbars, icons). Sizes: default (min 36 px) and `small` (min 32 px). `busy`, `disabled` | Focus ring on every variant; disabled is 50% opacity and not-allowed cursor |
| `linkAction` | Class for `next/link` actions | Same look as the tertiary button |
| `Field` | label, `hint`, `required` (asterisk, `aria-required` on the control) | Labels are always visible; placeholders are not used as labels |
| `Input`, `Textarea` | default, hover, focus (2 px indigo ring), `aria-invalid` (red ring), disabled | `datetime-local` inputs use the same frame |
| `Select` | Native `<select>` with a visible chevron | Native keyboard and screen-reader behaviour is kept |
| `Checkbox` | label and hint, 36 px row target, disabled | Product-coloured `accent-color` for all checkboxes and radios |
| `Tabs` | Selected (indigo underline and tint), hover, focus ring; arrow keys move between tabs; roving `tabIndex` | Counts in a pill |
| `Dialog` | Escape closes; focus moves in, is kept inside (Tab and Shift+Tab), and returns to the opener | `ConfirmDialog` for destructive actions; the reason dialog of a withdrawal is destructive |
| `Badge` | 9 tones, optional icon | |
| `SeverityBadge` / `PriorityBadge` | CRITICAL (solid red, octagon), HIGH (orange, strong signal), MEDIUM (amber, medium signal), LOW (slate, low signal) | One scale for finding severity and investigation priority |
| `StateBadge` | See section 3 | Investigations, actions and finding assessments |
| `ResultBadge` | VERIFIED, FAILED, INCONCLUSIVE, APPROVED, REJECTED, not yet verified | |
| `OutdatedBadge` | "Potentially outdated" (amber, history icon) | |
| `ErrorPanel`, `FormError`, `EmptyState`, `Loading` | 403 is shown as "not permitted"; "Try again" is a real button | Unchanged contract |

## 3. Semantic colours

| Meaning | Tone | Icon | Label |
|---|---|---|---|
| Critical | solid red | octagon alert | Critical |
| High | orange | signal high | High |
| Medium | amber | signal medium | Medium |
| Low | slate | signal low | Low |
| Open | sky | dot | Open |
| In progress (investigating, action in progress) | blue | play | In progress |
| Awaiting approval | violet | user check | Awaiting approval |
| Awaiting action | amber | clock | Awaiting action |
| Claimed, not yet verified | amber | hourglass | Claimed, not yet verified |
| Awaiting verification | indigo | shield with question mark | Awaiting verification |
| Verified | green | shield check | Verified |
| Closed | slate | check | Closed |
| Failed (verification failed, rejected) | red | x | Failed |
| Potentially outdated (stale, pending reassessment) | amber | history | Potentially outdated |

Badge text uses the 800 or 900 shade of its tone on the 50 tint, with a 300 ring. Badge text and the tertiary link (indigo 700 on white) meet WCAG AA contrast for small text (4.5:1). This was checked against the Tailwind palette values, not with an automated audit tool.

## 4. Screen-specific changes

| Screen | Change |
|---|---|
| Finding detail | "Open investigation" is a primary button instead of a text link. The rule's evidence column is wider (2:3 instead of 1:2), so relationship paths no longer wrap word by word |
| AI panels (finding and investigation) | Violet left border. The rating controls have visible labels ("What you are rating", "Your rating", "Correction (optional)") instead of unlabelled dropdowns and a placeholder; "Record rating" is secondary, because rating is not the page's main action |
| Draft narrative | "Use as draft" keeps the labels and citations. A hypothesis-only draft shows why it cannot be used, instead of offering the button |
| Dashboard | "Open inbox" and "View all" use the tertiary link style |
| Approval card | "Show the package as recorded" is a tertiary button with `aria-expanded` |
| Actions tab | "Withdraw" is a subtle danger button; its reason dialog confirms with a solid red button; the reason is required |
| All dialogs | "Cancel" is a secondary button (it was ghost), focus is kept inside and returned afterwards |

## 5. Accessibility and responsiveness

Done:
- Visible focus on every interactive element.
- Arrow-key tabs.
- Focus kept inside dialogs.
- Labelled controls.
- Text with every status icon.
- 32 to 36 px click targets.
- `prefers-reduced-motion` respected.

Tested: the 48 browser tests (`console/e2e`) run at 1440 x 900.

Not done:
- No automated accessibility audit (axe or similar) has been run.
- No screen-reader session has been run.
- No tablet-width screenshots have been reviewed.

The layouts use responsive grids (`xl:` breakpoints) and horizontally scrollable tables. Narrow widths have not been reviewed screen by screen.

## 6. Public introduction and demonstration (2026-11-17)

New screens, using the same tokens (indigo actions, slate text, amber for "demonstration", violet for AI). Screenshots are in `docs/ui/screens/demo/`, rendered against the `demo`-profile rehearsal:
- `20-landing`, `21-demo-introduction`;
- `22-demo-dashboard-with-tour`, `23-demo-finding-with-tour`;
- `24-demo-approver-inbox`;
- phone width (390 px): `25-landing-phone`, `26-demo-introduction-phone`.

| Element | Design |
|---|---|
| Product introduction (`/`) | Plain-language hero with one primary action ("Explore the interactive demo") and one secondary; the problem; the three capabilities as cards with check icons; the leaver example as eight numbered steps; what can be explored; an amber "What is real and what is synthetic" box. No GRC jargon without explanation |
| Demonstration introduction (`/demo`) | One card: four short points (fictional organisation, scenario, predefined people, isolation and restart), then **Start the demo** (busy state with what is happening) or **Continue my demonstration** and **Start again**; a way back to the introduction |
| DEMO strip | Amber band above the application on every page: DEMO badge (text, not colour only), the organisation and its end time, an **Acting as** select, **Guided tour** (pressed state), **Start again** (confirmation dialog) and **Exit demo** |
| Guided tour | A right-hand panel on wide screens (2xl and up) or a bottom sheet beside the sidebar. Each step has a done toggle (`aria-pressed`), the person to act as (one-click switch), **Go there** (primary) and a short "why it matters" line in italics |
| Dashboard route | Moved to `/dashboard`; `/` is the public introduction |

Not done:
- No accessibility audit tool (axe or similar) has been run on the new pages.
- The phone layout of the application pages beyond the introduction and `/demo` was not reviewed screen by screen. The compact navigation scrolls horizontally, and the tour is a bottom sheet.

