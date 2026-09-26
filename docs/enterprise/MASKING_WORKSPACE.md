# Unified Masking workspace

The sidebar now has one **Data Masking** entry. `/masking` defaults to Masking policies; Masking functions and Custom scripts are URL-addressable tabs (`?tab=functions`, `?tab=scripts`). All three retain the existing policy.read gate and existing write permissions. The existing backend policies, scripts and masking APIs remain unchanged.

Legacy `/masking-policies`, `/masking-studio` and `/masking-scripts` links redirect to the corresponding tab, preserving other query parameters. Navigation search recognizes the old names. Saved navigation favorites/recent paths normalize to the single Masking entry without duplicating it.

Tabs mount lazily and remain mounted after first visit. Unsaved policy rule forms, function configuration and script source survive tab switches and same-page browser history. They are not persisted across a refresh or leaving the workspace. The script editor still warns about unsaved edits when leaving. No policy/script is saved automatically by changing tabs.

An open policy editor offers **Browse & test functions** and **Open custom scripts**. Returning to Policies restores that editor and its table/column draft. Function preview's **Use in policy** transfers function/parameters through existing in-memory handoff, then **Use tested configuration** explicitly applies them to the unsaved rule. Samples and preview seed are not transferred. Scripts and policies used by Entity Architecture remain the same shared backend objects, not copies.

The workspace uses a scoped CSS module, avoiding the older global `.masking-workspace` two-column layout. Title and tabs share a compact header, and policy search, count, refresh and New policy share the inventory toolbar; there is no second large policy heading.

Verification includes mocked-browser checks for legacy links, permissions, favorite migration, preserved drafts, explicit function handoff, browser history and desktop/mobile width. This UI consolidation requires no backend change or migration.
