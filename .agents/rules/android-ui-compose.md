---
trigger: glob
globs: "core/ui/**/*.kt, feature/**/*.kt"
description: "Jetpack Compose, Material 3, WCAG AA accessibility, design token, and modal focus/Back rules for LiteBox UI."
---

# Android UI & Jetpack Compose Rules

- **WCAG 2.2 AA accessibility:**
  - Keep foreground/background contrast `>= 4.5:1` across Light, Dark, Incognito, and themed toolbars (verify via `ColorContrast.contrastRatio` in JVM tests).
  - Keep interactive touch targets `>= 48.dp`.
  - Mark titles and section headers with `semantics { heading() }`, live status banners with `LiveRegionMode.Polite`, and interactive icon buttons with meaningful `contentDescription`.
- **Design system & geometry:**
  - Use `LiteBoxTheme`, `LiteBoxTypography`, `LiteBoxShapes`, `LiteBoxMotion`, `LiteBoxGroupCard`, and `LiteBoxInsetDivider` instead of ad-hoc colors, durations, or raw `HorizontalDivider` styling.
  - Pass `startInset = 0.dp, endInset = 0.dp` to `LiteBoxInsetDivider` inside already-padded containers, and pass explicit `startInset` when a leading avatar differs from a standard `22.dp` icon.
  - Use concentric `RoundedCornerShape(12.dp)` for standard action buttons and apply `0.38f` disabled alpha via `graphicsLayer` on disabled interactive rows.
- **Modal isolation & Back LIFO safety:**
  - Isolate background subtrees behind in-window modals/sheets using `clearAndSetSemantics { hideFromAccessibility() }` and `focusProperties { canFocus = false; onEnter = { cancelFocusChange() } }`.
  - Narrow and respect `LocalInWindowModalBackEnabled` so higher-priority browser dialogs and the sandbox lock shield always win hardware Back handling in LIFO order.
- **Compose stability & testability:**
  - Register cross-module immutable models and UniFFI structs used in UI in `compose_compiler_config.conf`.
  - Collect only the narrowest `StateFlow` slices needed at child composables rather than passing broad root state everywhere.
  - Extract pure layout and UI-policy decisions into `internal val` / `internal fun` helpers covered by host JVM unit tests.
