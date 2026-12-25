# New UI: research, decision and build instructions

Design reference: `docs/design/qlipbod-redesign-v2.html` (approved look, never edited). Tokens extracted from it:
`docs/new-ui/tokens.json`. Status: **proposal for approval**, no app code has been changed on this branch.

Note on wording: this document reads the request "instructions on how to structure components, make them reusable, keep it DRY"
as instructions for the component architecture of the real app, with the HTML as the visual contract. If React was meant as
the implementation target for the desktop/web side, section 6 covers it.

## 1. Can Kotlin use CSS like JavaFX? (research)

Kotlin is a language, not a UI toolkit, so the answer depends on the toolkit under it.

| Toolkit | Real CSS? | Runs on | State (checked Dec 2026) | Fit here |
| --- | --- | --- | --- | --- |
| **JavaFX** (with Kotlin) | Yes. Plain `.css` files, and TornadoFX adds a type-safe Kotlin DSL that generates CSS | Desktop JVM only | TornadoFX is old; its own README says it was not compatible with Java 9/10 and Oracle decoupled JavaFX from the JDK; a Java 10 port exists as a fork | Cannot run on Android; would be a third UI for the desktop only |
| **Android Views** (XML) | No. Themes and styles in XML (CSS-like ideas, different syntax) | Android | Mature, legacy | Possible but verbose; poor fit for a token-driven design |
| **Jetpack Compose** | No stylesheet files. Styling is code: `MaterialTheme`, `CompositionLocal`, modifiers | Android (and desktop/iOS/web through Compose Multiplatform) | Stable; recommended by Google for new UI | **Best fit** |
| **Compose Styles API** | A new CSS-like `Style` API (properties, states such as pressed/focused, overridable, themeable) | Android | **Alpha** (docs say Compose `1.12.0-alpha03` and a snapshot repository) | Not yet: revisit when it reaches stable |
| **Compose StyleSheet** (community library) | A stylesheet-like layer over Compose | Android | `0.0.3`, "under development, all APIs may change" | No: too immature to depend on |
| **Compose Multiplatform** | Same as Compose | Android, iOS, desktop stable; web (Wasm) beta | Compose Multiplatform docs list Android/iOS/desktop as supported and web as beta; a 1.13 beta is out | Option for a shared desktop GUI later |
| **HTML/CSS in a browser** | Yes, fully | Any device with a browser | Already used by the desktop browser companion | The desktop UI can be the reference HTML itself |

Sources: Compose Styles API (developer.android.com/develop/ui/compose/styles); Custom design systems in Compose
(developer.android.com/develop/ui/compose/designsystems/custom); Anatomy of a theme
(developer.android.com/develop/ui/compose/designsystems/anatomy); Compose StyleSheet (github.com/mori-atsushi/compose-stylesheet);
TornadoFX type-safe CSS (github.com/edvin/tornadofx/wiki/Type-Safe-CSS); Compose Multiplatform
(kotlinlang.org/compose-multiplatform and kotlinlang.org/docs/multiplatform/whats-new-compose-113.html).

What was not verified: the Styles API's release date for stable, and how Compose Multiplatform web performs for this app.
Neither blocks the decision below.

## 2. Decision

1. **Android UI: Jetpack Compose with a small custom design system** (tokens, theme, component library). It gets "CSS-like"
   behaviour from structure and discipline, not from CSS files: one token file, one theme, components that take no raw colours.
2. **Do not adopt the Styles API or a community stylesheet library yet.** Isolate styling behind our own component layer so that
   moving to the Styles API later changes component internals only.
3. **Desktop UI: reuse the reference HTML/CSS** as the browser companion's UI (it already has a sidebar layout and a mobile
   layout). No JavaFX, no third toolkit.
4. **One source of truth for look: `tokens.json`**, from which both `tokens.css` (web) and `Tokens.kt` (Android) are generated.
5. **Keep Compose Multiplatform as a later option** for a native desktop GUI that shares the same component library.
6. **Theme: ship dark and light palettes together**, with dark as the default and an explicit light/system option. The approved
   reference remains the visual contract; its palette is extended with a tested dark counterpart.

## 3. One source of truth (DRY at the design level)

```
docs/new-ui/tokens.json  --generate-->  web/tokens.css        (CSS variables, used by the HTML UI)
                         --generate-->  ui/theme/Tokens.kt    (Kotlin constants, used by Compose)
```

- A small script (`scripts/ui/generate-tokens.py`) writes both files; CI runs it and fails if the committed output differs, so
  the two can never drift.
- Nobody types a colour, radius or font size anywhere else. A lint-style CI check greps composables for `Color(0x` and raw
  `.dp` radii outside `ui/theme` and fails.
- Dark theme is included at launch. `tokens.json` keeps parallel `light` and `dark` palettes; dark is the default.

## 4. Android code structure

```
android-app/src/main/kotlin/dev/qlipbod/app/android/ui/
  theme/        Tokens.kt (generated), QlipbodTheme.kt, QlipbodType.kt, QlipbodShapes.kt
  components/   one file per component; stateless; previewable
  navigation/   Destinations.kt, AppScaffold.kt (bottom bar on phones, rail/sidebar on wide screens)
  screens/
    overview/   OverviewScreen.kt (wires state), OverviewContent.kt (pure UI), OverviewViewModel.kt
    clipboard/  ...
    devices/    ...
    settings/   SettingsScreen, SettingDetailScreen, one SettingsContent
    pairing/    PairSheet (scan, nearby, code), JoinCompleted
    setup/      SetupScreen (the permission gate, restyled)
  state/        UiModels.kt, UiStateMapper.kt
  engineering/  the current technical screens, moved here unchanged, behind a switch
  strings: res/values/strings.xml (all user-facing wording)
```

Layering rule: `components` knows nothing about the app; `screens` knows nothing about `QlipbodRuntime` except through its
ViewModel; only `UiStateMapper` knows how runtime state becomes words.

## 5. Rules that keep it clean and DRY

1. **Tokens only.** Composables reference `QlipbodTheme.colors.accent`, `QlipbodTheme.shapes.panel`, never literals.
2. **Components are stateless and slot-based.** Data and callbacks go in, no ViewModel access inside. Example:
   `DeviceRow(icon, title, subtitle, trailing: @Composable () -> Unit)`.
3. **One component per concept.** The design repeats `.panel`, `.pill`, `.device`, `.clip`, `.settingrow`: each becomes exactly one
   composable; variants are parameters (`PillTone.Ok/Warn/Bad/Neutral`, `ButtonStyle.Primary/Secondary/Danger/Ghost`), never copies.
4. **Wording lives in one place.** Strings in `strings.xml`; status sentences are produced by `UiStateMapper` so that "Connected",
   "Searching", "Paused" are defined once and tested.
5. **No business logic in composables.** Anything with an `if` about connections or trust belongs in the mapper or ViewModel.
6. **Adaptive, not duplicated.** One screen set; `AppScaffold` picks bottom navigation (under 780 dp wide, matching the CSS
   breakpoint) or a side rail. Two-column areas (`.layout2`, `.layout3`) are one `AdaptiveColumns` component.
7. **Accessibility is part of the component.** Touch targets are at least 48 dp even where the drawing is smaller (the design's
   29 px icon button becomes a 29 dp circle inside a 48 dp hit area); every icon-only button has a content description; colour is
   never the only signal (pills carry text).
8. **Every component has a `@Preview`** in light mode (and dark when it exists), and each screen content composable has previews
   for its states: empty, loading, error, normal.
9. **Icons come from one set** (a single `QlipbodIcons` object); the design's inline SVG paths become vector drawables once.
10. **No technical identifiers in normal UI**: fingerprints, device IDs, IP addresses, ports. They exist only under
    `engineering/`. The mapper has no field for them, so a screen cannot show one by accident.

## 6. Component contract (HTML class to Compose)

| Design (HTML class) | Composable | Parameters / variants | Used on |
| --- | --- | --- | --- |
| `.brand` + `.mark` | `BrandMark` | size | sidebar, mobile header |
| `.nav button`, `.bottomnav button` | `NavItem` | icon, label, selected | `AppScaffold` |
| `.eyebrow` | `Eyebrow` | text | page headers, hero |
| `.topline` (+ h1 + `.sub`) | `PageHeader` | eyebrow, title, subtitle, action slot | every page |
| `.hero` + `.herodata` | `StatusHero` | device name/type, state pill, 3 data cells | Overview, Settings |
| `.stat` | `StatTile` | label, value, caption, tone | Overview |
| `.panel` + `.sectionhead` | `Panel`, `SectionHeader` | title, action slot | everywhere |
| `.pill` (`ok/warn/bad/neutral`) | `StatusPill` | tone, text | rows, hero |
| `.btn` (+ `secondary/ghost/danger`) | `QlipbodButton` | style, enabled, leading icon | everywhere |
| `.iconbtn` | `IconAction` | icon, description | clip rows |
| `.clip` | `ClipRow` | kind icon, text, meta, actions, `protected` | Overview, Clipboard |
| `.filter` | `FilterChip` | label, selected | Clipboard |
| `.field` | `QlipbodTextField` | label, hint | Clipboard search, Pair |
| `.device` | `DeviceRow` | icon, name, subtitle, trailing slot | Overview, Devices |
| `.settinglink` | `SettingLink` | icon, title, subtitle | Settings |
| `.settingrow` + `.toggle` | `SettingRow`, `QlipbodSwitch` | title, subtitle, trailing (switch/select/pill/button) | Settings details |
| `.notice` | `NoticeBanner` | text, tone | Overview, Devices, details |
| `.modalback` + `.modal` | `QlipbodDialog` | title, body, confirm/dismiss | pair, confirm |
| `.toast` | `QlipbodSnackbar` | text | feedback |
| `.empty` | `EmptyState` | text, action | lists |

A new screen is assembled only from this table. If something is missing, add one component here first, then use it.

If React is used for the web side, the same table applies one-to-one (a component per row, props as above, tokens from
`tokens.css`), with page components in `pages/`, no inline styles, and no colours outside the CSS variables.

## 7. State: from runtime to words

`UiStateMapper` turns `QlipbodRuntime.Snapshot` (and settings) into plain models the screens render:

```
OverviewUi(deviceName, health: Connected | Searching | Paused | NeedsSetup, lastSync: String?,
           trustedCount, computers: List<ComputerUi(name, status: Online | Away, lastSeen)>)
```

- A computer's friendly name comes from the computer/device peer name. Do not add a phone-side rename unless an existing core API supports it without a protocol change; do not create a divergent local-only label.
- "Connection" and "sync" are separate in the design's own notice; the mapper exposes both (`reachable`, `lastSyncAt`).
- Anything the app cannot know is omitted from the model, not faked.

## 8. Engineering mode

The current technical UI moves unchanged to `ui/engineering/`. It is reached from Settings, About, through an explicit switch
(`Engineering mode`), kept in `SyncSettings`. It is the only place that shows fingerprints, addresses, ports, the live log, manual
connect, the network probe and diagnostics export. Because it is a separate package, removing or hiding it later is one switch.

## 9. Gaps between the design and the app (decide before building)

1. **Device ID** (`QPB-••••-A92F`) is shown on Overview, Devices and Settings. The rule is no technical IDs outside engineering
   mode, so those lines show the device type only.
2. **Pairing form** asks for a device name and a typed code. The real flow is scan, nearby computer, or a code, and the name is
   taken from the computer. The modal is redesigned in the same style (QR first), not copied.
3. **Clipboard history** screen needs history on the phone. Core keeps a short history; stage 11 added the
   separately tested expansion: persisted `history.json` (bounded at 50), case-insensitive search that never
   matches sensitive payloads, per-item delete, clear, timestamped retention pruning (default 30 days; 7 / 30 /
   90 days or Forever), and an Android Clipboard tab with search, Text/Code/Protected filters, masked sensitive
   previews, delete/clear confirmation, and a Settings retention selector. Still open: no Linux history UI
   and no encryption at rest for local plaintext history.
4. **Stats**: "Clipboard history 128" and "Pending changes" need real sources (history count; an outbox that does not exist).
   Proposed: show Trusted devices, Last sync, and History only once history exists; drop Pending changes.
5. **Settings pages** contain controls the app does not have (exclusions; retention is now wired in Settings →
   Clipboard & history). The real settings are: sync passwords and secret copies (off by default), history
   retention, start after restart, background permission status, notifications, send-from-anywhere tile/share.
   Controls marked "Not wired" in the design are hidden until they exist.
6. **Revoke trust** copy says credentials are invalidated. Today unpair removes trust and closes the connection; wording follows
   what happens.
7. **Desktop**: the design's sidebar layout is the desktop web UI. It needs a local web server surface for status, devices,
   history and settings (the browser companion exists; these views are new work).
8. **Theme:** dark is the default, and light/system modes ship alongside it. Add and verify dark tokens without changing the approved layout.
9. **Touch size and type size**: 10 to 12 px text and 29 px buttons are small for phones; the mobile theme scales up
   (minimum 12 sp body, 48 dp targets) while keeping the look.

## 10. Install-on-first-connection (second request) and the UI

The join page (scan or link without the app) is a web page served by the desktop daemon and a public fallback, styled from the
same tokens. It is designed separately, after this UI is approved, because it shares the component table (`StatusHero`,
`NoticeBanner`, `QlipbodButton`) in its web form. Scope: Android open-or-install with the app opened through an intent and an
APK offered from the computer, browser use as a fallback, install instructions for a desktop that lacks the app, and a pairing
link carried in the URL fragment so the secret never reaches a server.

## 11. Verification and delivery

- **Visual check without a phone**: the emulator job takes screenshots of every screen and stores them on the diagnostics
  branch; they are reviewed against the reference at the same size. This is added with the first screen.
- **Unit tests**: `UiStateMapper` is pure and fully tested; components get previews, screens get state-driven previews.
- **Order, one commit each**: (1) `tokens.json` generator and generated files, with the CI drift check; (2) theme and type;
  (3) components and previews; (4) navigation scaffold; (5) Overview; (6) Devices and pairing sheet; (7) Settings and details;
  (8) setup/permission screen restyled; (9) engineering mode move; (10) Clipboard history screen backed by the currently available core/runtime history; (11) Clipboard history expansion (persistence, search, filters, delete/clear, retention) backed by tested core/runtime state.
- Each step keeps the app working: the old screens stay until their replacement ships.

## 12. Approved decisions

These decisions were supplied by the project owner and are implementation constraints, not open questions:

1. **Android:** Jetpack Compose with the small custom design system described above; keep the Styles API deferred.
2. **Theme:** dark and light ship together; dark is the default.
3. **Device identity:** derive the initial displayed device name from the computer/device peer name. Do not invent phone-side rename behaviour or a protocol change.
4. **Clipboard:** include History in the core screens now. Display the copied content currently available from runtime/core history; until persistence is configured, the current copied item may appear in History. Use an honest empty state when there is no item. Do not claim durable history, search, retention, or deletion.
   *Amended by stage 11:* history now persists locally in plaintext and supports search, filters, per-item
   delete, confirmed clear-all, and configurable retention backed by tested core/runtime state; sensitive
   previews stay hidden and sensitive payloads are never searched. The UI states the local plaintext storage.
5. **Desktop:** reuse the reference HTML/CSS in the existing browser companion and extend its local server API. Do not build a native desktop GUI now.

## 13. Testing constraints

- Use the existing GitHub Actions workflows and their current required checks as the source of truth. Do not weaken, replace, or bypass them.
- Preserve the existing Gradle build/test, Xvfb-backed Linux integration test, CLI smoke test, bundled JavaScript syntax check, and JaCoCo 80% per-module line-coverage standards.
- Add mapper unit tests for all real runtime states and unavailable data; Compose previews for light/dark and empty/loading/error/normal states; and browser tests for the desktop companion's navigation and interactions.
- Inspect the workflow definitions before adding jobs or assuming task names. If emulator screenshots cannot run in current CI, keep them optional rather than introducing a failing hardware dependency.
- The approved `docs/design/qlipbod-redesign-v2.html` remains the visual reference and must not be edited as part of implementation.
