# Technical report — Qualitative evaluation of Team AI Orchestrator

**Status** — The tester reported completion of the baseline manual run and both exploratory sessions. The detailed findings and run metadata must be reconciled with the saved session and execution records before submission.

Team AI Orchestrator organizes project specifications, task backlogs, architectural decisions, chat and project activity. This study evaluates the browser-based local demo and the ability to complete or recover from core workflows. The local demo uses browser storage and simulates selected integration behavior. The full-stack boundaries and relevant SRS requirements are mapped in the [scope and design](diploma-criteria.md).

## Method

The package includes 13 manual cases (3 Smoke, 7 High and 3 Medium), two time-boxed exploratory charters, synthetic document data and a traceability map. The tests combine functional acceptance, negative validation, state recovery, persistence, keyboard access and responsive usability. Chromium DevTools supports targeted inspection and repeatable viewport checks. The [runbook](manual-testing/README.md) defines the environment and evidence capture.

| Method | Question answered | Evidence and limits |
|---|---|---|
| Manual scripted tests | Can a tester complete the documented flow and observe the expected state? | Repeatable steps and screenshots. Manual time grows with test variations. |
| Exploratory sessions and walkthrough | Can a first-time user discover the flow, understand feedback and recover? | Observation notes and annotated evidence. Findings describe the sessions and participants actually observed. |
| Existing Vitest and Playwright in CI | Does the configured regression suite pass on the tested revision? | Commit-linked reports and traces. Use the documented scopes when citing coverage. |

Existing automation and its published artifact configuration are recorded in [implementation status](implementation-status.md). Include the matching run URL and SHA when reporting any automated result.

## Consolidated cycle summary

| Indicator | C1 baseline | C2 retest or regression |
|---|---|---|
| Revision and evidence links | Baseline commit reported as `8edae5430ef5438f47721d8fa300261930ae9f85` with local changes. [Execution report](manual-testing/execution-report.md) and [screenshots](manual-testing/screenshots/). | Not performed |
| Pass / Fail / Blocked / Not run | 12 / 1 / 0 / 0 | Not performed |
| Pass rate among evaluated cases | 92.3% (12 of 13) | N/A |
| Execution coverage | 100% (13 of 13 planned cases evaluated) | N/A |
| Traceability groups evaluated (out of 9) | 9 of 9 represented by at least one evaluated case | N/A |
| Smoke time and number of blocked cases | All three Smoke cases passed. No cases were blocked. Elapsed time pending reconciliation. | N/A |
| Open defects and retest outcomes | MT-07 failed. No retest recorded. | Not performed |
| Exploratory sessions and UX findings | EX-01 and EX-02 completed as reported by the tester. Findings pending reconciliation with the [session records](manual-testing/exploratory.md). | Not performed |

Pass rate uses evaluated cases as its denominator. Execution coverage uses the 13 planned manual cases. A traceability group counts as evaluated when at least one linked manual case reached Pass or Fail.

## Findings and conclusions

The baseline did not meet the manual exit criteria because the high-priority MT-07 failed. The tester reported that the attempt to trigger a simulated decomposition error produced a local task tree. The screenshot shows the resulting tree after navigation returned to Tasks. The simulated failure and subsequent recovery remain unverified. [MT-07 result](manual-testing/screenshots/1-MT-07-1.png)

The other 12 scripted cases passed based on the tester's report. Existing CI checks provide complementary automated regression coverage within their configured scopes. The local demo results leave live integrations and full-stack behavior outside the scope of this assessment.
