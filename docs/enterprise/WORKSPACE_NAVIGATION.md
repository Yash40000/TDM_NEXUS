# Workspace navigation

The shell keeps all existing URLs and permission rules. Navigation configuration
and route authorization share `frontend/src/components/navigation-model.ts`.

- **Find a page / Ctrl+K (Cmd+K on macOS):** searches permitted page names and
  curated task aliases (for example, mask XML, generate records, find logs).
  Arrow keys and Enter open results; Escape dismisses the dialog. This is local
  navigation search, not an AI call or a search of customer data.
- **Task groups:** Data & architecture, Discover & mask, Design & automate,
  Request & deliver, Mainframe, Operations. Groups are collapsible, retain their
  expansion state and open the destination group on navigation.
- **Favorites:** pin/unpin from expanded groups or search results; up to eight.
- **Recent pages:** up to three previous destinations shown; Clear removes the
  history. Only known base page paths are retained, never query strings, IDs,
  customer records or API credentials. Recent *saved objects* remain in the
  dashboard's Saved work view, not this navigation history.
- **Administration:** anchored at the sidebar bottom and permission filtered.
- **Canvas mode:** architecture, API/agent flows and mapping pages default to a
  compact category rail on desktop. Click a category for its labeled menu, or
  Expand sidebar for full navigation. Canvas width preference is independent of
  ordinary pages. Mobile retains the full labeled drawer and closes on navigation.

Favorites, history and group settings are browser-local, namespaced by the signed-in
username (`scenara.navigation.v1.*`). They are filtered again when permissions
change. No preferences are synchronized to a server. Storage failures fall back
to memory. Cross-tab updates use the browser storage event without re-recording
the same route, avoiding competing-tab update loops. Width settings are browser
preferences; existing `forgetdm.shell.collapsed` remains supported.

No functionality was merged or removed: Business Entities and Entity Architecture,
Request Data and Self-Service keep their separate existing routes. No backend
migration or restart is needed for this navigation change.

Browser verification: `workspace-navigation.spec.ts` covers group persistence,
keyboard search, favorites, history privacy, access restrictions, canvas width
and mobile behavior. Dashboard regression tests run alongside it with mocked APIs.
