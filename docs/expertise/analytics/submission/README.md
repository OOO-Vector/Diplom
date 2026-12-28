# Real-time Analytics: examiner entry point

Read the [academic report](REAL_TIME_ANALYTICS_REPORT.md), [PDF](REAL_TIME_ANALYTICS_REPORT.pdf), [criterion-to-evidence matrix](EVIDENCE_INDEX.md) and [submission checklist](SUBMISSION_CHECKLIST.md). The matrix states **what is claimed for each of the 19 criteria, direct immutable source links, how to verify it, and links to measured evidence and tests**.

Reviewed application revision: `9fd7a0208a1e48b89d443b4636c8176e53f48733`. The 3 December backend pilot used 20 concurrent authenticated SSE clients across two projects, but only two distinct terminal events. Domain-to-client p95 was 77 ms (maximum 85 ms) against a five-second freshness target. This measured backend delivery with a controlled AI provider; it does not measure browser rendering or production-scale load.

Frontend integration is implemented: authenticated SSE, full-snapshot replacement, watchdog, reconnect/reset, UTC range persistence, metrics and a daily table. Fixture tests verify replacement and loss indication. A production Caddy browser run verified connection and reload recovery. Live provider-driven update of two browsers remains pending, as does unrestricted external access; current production access is private IAP.

Start with the matrix for a criterion-by-criterion examination. Original artifacts require repository read access and may expire. The target grade is at least 7/10; the examiner decides the grade.
