# Submission package validation

Performed on 4 December 2026 (Europe/Vilnius), before publication.

- All local Markdown file/directory link targets in the submission and Backend specialist pages resolved.
- The PDF rendered to 9 page images. All nine pages were visually inspected after the final report update; headings, architecture diagram, repeated table headers, margins and page numbers were checked. No clipped or overlapping content was observed.
- PDF text extraction confirmed sections 1-17 and the key 275-case, 91.65% and CVE-2026-6653 disclosures. The PDF contains 80 clickable links.
- Retained evidence JSON parsed successfully. JUnit totals and JaCoCo counters were recomputed from downloaded XML. The image severity counts were recomputed from downloaded Trivy JSON; monitoring fields were inspected directly.
- Git whitespace validation (`git diff --check`) passed. The submission changes are restricted to `docs/expertise/BACKEND.md` and `docs/expertise/backend/`, including documentation-only rendering/recount scripts.
- No application test suite was rerun for this documentation change. Historical CI success is explicitly attributed to its original source head and actual synthetic merge checkout. No production service, database, image registry or model was changed.

PDF build environment: Python 3.14; ReportLab 5.1.3, Pillow 13.0.0, charset-normalizer 3.5.3 and PyMuPDF 2.2. Dependencies and preview images reside outside the Git worktree. The renderer accepts an optional preview directory; retain generated previews locally if further report edits are made.
