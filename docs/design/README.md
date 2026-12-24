# Design reference

`qlipbod-redesign-v2.html` is the approved visual design for the new Qlipbod UI. It is a single self-contained file: open it in a
browser and resize the window to see both layouts (a sidebar on wide screens, a bottom navigation bar under 780 px).

Rules for this folder:

- **Do not edit the file.** It is the reference that the app is compared against. A change to the design is a new file
  (`qlipbod-redesign-v3.html`), added next to it, so the history of decisions stays visible.
- Implementation guidance is in `docs/new-ui/ui-architecture.md`; the design tokens extracted from it are in
  `docs/new-ui/tokens.json`.
- Anything in the design that the real app cannot honour yet is listed under "Gaps between the design and the app" in that
  document, not patched into the HTML.
