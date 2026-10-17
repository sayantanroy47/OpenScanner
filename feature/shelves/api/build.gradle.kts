// SPDX-License-Identifier: AGPL-3.0-or-later
plugins {
    id("openscanner.android.module")
}

// The shelves' routes live in `core:navigation` beside the shared keys (ADR-0014), so this module holds no source of its own. It exists
// so the shelves feature has the same three-module shape as every other feature: `api` for what others may name, `impl` for the screens.
dependencies {
    api(project(":core:model"))
    api(project(":core:navigation"))
}
