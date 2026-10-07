# 0015. Token-based theme engine

- Status: Accepted
- Date: 2026-10-07 (built in the MVP; this ADR records it)
- Related: PRD §12 Experience design principles, FR-UX-001, FR-UX-018; ADR-0011 (glass tiers), ADR-0014

## Context
v1.0 ships one design direction, Quiet glass, in dark and light (PRD §12). More themes are likely later (high
contrast, AMOLED black, accent packs). If screens read raw colors and fonts, every new theme touches every screen.

## Decision
- **`OsThemeSpec` is pure data:** `ColorTokens` (semantic roles: paper, ink, ink-muted, accent, on-accent, glass
  tint, rim, scrim, error, success…), `TypeTokens` (font family, axes such as `wdth`, scale, tabular figures),
  `ShapeTokens`, `GlassTokens` (tint, rim and grain per tier), `PaperTokens` (texture resource, opacity) and
  `MotionTokens` (springs per interaction class).
- **A theme family** has a light and a dark variant. The camera always uses the family's dark variant.
- **`ThemeResolver`** combines the user's choice (theme id; system, dark or light), the system dark setting and
  the glass policy (API level, battery saver, reduced transparency, RAM class; ADR-0011) into a resolved `OsThemeSpec`.
  It is provided through a `CompositionLocal` and mapped onto `MaterialTheme`, so Material 3 components follow it.
- **Rules:** components read tokens only (`OsTheme.colors.accent`), never hex values or raw fonts. Konsist enforces
  it. Screenshot tests are parameterized over the registry, so a new theme gets full screenshot coverage
  automatically.
- **v1.0:** one family, Quiet glass (dark, light). Settings offers system, dark or light, plus the glass tier.
  A theme picker appears when a second family is registered, so no picker code exists until then.
- **Adding a theme:** a `theme:<name>` module that contributes one `OsThemeSpec` family through a Metro map
  multibinding keyed by `ThemeId`, plus its font and texture assets. No screen changes. The multibinding itself is
  added with the second family; until then `ThemeResolver` resolves Quiet glass directly.

## Consequences
- + New themes are a module, with screenshot coverage for free.
- + Glass tiers and reduce-motion are resolved in one place.
- − Every component must go through tokens, including one-off screens; the Konsist rule catches slips.

## Alternatives considered
- **Material 3 `ColorScheme` alone:** has no roles for glass, paper texture, rim or grain, and no motion tokens.
- **Hard-coded Quiet glass, refactor later:** cheaper now, but every screen would be touched when the second
  theme lands.
