# Manual test execution report

| Field | Value |
|---|---|
| Cycle ID, tester, date and time zone | 1, Ilya Yakubski, from 16:10 3.12.2026 |
| Git SHA and working-tree status | 8edae5430ef5438f47721d8fa300261930ae9f85  M README.md M docs/testing/testing-strategy.md ?? docs/testing/diploma-criteria.md ?? docs/testing/manual-testing/ ?? docs/testing/technical-report.md |
| OS, browser/version, viewport and zoom | Windows 11 Home 64, Microsoft Edge 158.0.4370.45 (64), 1528*732 px, 100% zoom |
| Node/npm, Vite origin and runtime mode | node v20.11.1, npm 10.2.4, vite --mode local-demo, VITE v5.4.21, Local: http://127.0.0.1:5173/ |
| Fixture version and build/startup evidence | Fixtures: requirements-v1.txt, requirements-v2.txt. Startup evidence is 1-startup.png |
| CI run and artifacts for the tested SHA, if available | https://github.com/OOO-Vector/Diplom/actions/runs/46452814561 and https://github.com/OOO-Vector/Diplom/actions/runs/46452814519z |
| Smoke start/end and cases blocked by Smoke | 16:10 - 20:10 (Vilnius time), no cases blocked by Smoke |
| Final exit assessment and residual risk | Exit criteria not met. 12 of 13 manual cases passed. High-priority case MT-07 failed (D-01). Recovery after a simulated decomposition failure remains unverified |



| Case | Status | Actual result or blocker | Evidence or defect ID |
|---|---|---|---|
| MT-01 | Passed | Account creation and logging in work correctly. WHen logged out, the app doesn't let go to other page before logging in again | 1-MT-01-1 - /projects after signing out, 1-MT-01-2 - incorrect password attempt, 1-MT-01-3 - corrects password attempt |
| MT-02 | Passed | Library tasks URL http://127.0.0.1:5173/projects/4094971155-3613318820-3505547773-2475355578/tasks It is possible to create a new project and find in using projects search, URLs of projects dont change | 1-MT-02-1 - using the search, 1-MT-02-2 - projects list|
| MT-03 | Passed | Impossible to register using a password shorter than 8 symbols, name and email qa1-owner@example.test was used. Also impossible to register another account on QA1-OWNER@example.test email | 1-MT-03-1 - impossible to use password shorter than 8 symbols, 1-MT-03-2 - attempt to register another account on same email |
| MT-04 | Passed | Both specifications remained in IndexedDB after reload. Library showed requirements-v2, Warehouse did not show it and no upload API request was observed | 1-MT-04-1 - after loading V2, 1-MT-04-2 - DevTools after loading both files and reloading the page, 1-MT-04-3 - file wasn't uploaded to other project |
| MT-05 | Passed | File loader works correctly - files supported are only txt and pdf with text layer, no longer than 200000 symbols and no heavier that 10 MB | 1-MT-05-1 - start position, 1-MT-05-2 - unsupported format, 1-MT-05-3 - empty file, 1-MT-05-4 - size-200000 loaded, 1-MT-05-5 - 200001 characters above the limit, 1-MT-05-6 - size-10485760 loaded, 1-MT-05-7 - size-10485761 too heavy |
| MT-06 | Passed | pdf with text layers files are loaded correctly, while pdf with no text layer cannot be loaded | 1-MT-06-1 - with text layer, 1-MT-06-2 - without text layer |
| MT-07 | Failed | ?decompositionDemo=error was added to the link after loading a valid document but before decomposing. The decomposition was started and was expected to fail, but it worked with no errors | 1-MT-07-1 - normal decomposition |
| MT-08 | Passed | Epics, tasks and subtasks can be created and edited manually. The system correctly detects dependency cycles and their absence, the Confirmed state is saved even after reloading the page | 1-MT-08-1 - dependency cycle, 1-MT-08-2 - cycle removed |
| MT-09 | Passed | 1st decision is approved, but conflict check for the 2nd says there's a conflict with the 1st. Revision functionality is working correctly | 1-MT-09-1 - 1st proposal ready to be published, 1-MT-09-2 - 2nd proposal changed, conflict found, 1-MT-09-3 - notification for revision |
| MT-10 | Passed | Invitaion of new members works correctly, it does not let inviting one email twice | 1-MT-10-1 - new member invited, 1-MT-10-2 - duplicate invitation error |
| MT-11 | Passed | Document loaded is shown in Documents for project chats. AI system can have access to them. Analytics work correctly | 1-MT-11-1 - document loaded, decomposition not started, 1-MT-11-2 - the loaded document stays, 1-MT-11-3 - 1 document is active for AI answers, 1-MT-11-4 - analytics change |
| MT-12 | Passed | In Edge keyboard navigation showed visible focus and allowed to close the task dialog and save an epic. At 390*844 CSS px document was uploaded, the loaded filename was visible, the proposal form could be opened | 1-MT-12-1 - task creation window closing with keyboard, 1-MT-12-2 and 1-MT-12-3 - successfully working on mobile screens |
| MT-13 | Passed | adding ?quotaDemo=1 to URL in GitHub settings launched a demonstration of quota shortage which was progressing with time | 1-MT-13-1 - immediately after, 1-MT-13-2 - after few seconds, 1-MT-13-3 - without appendix |

## Defects and usability findings

S1 blocks workspace use or causes data loss. S2 materially prevents a core workflow or serious usability objective. S3 is localized with a workaround or minor impact. 

| ID | Case or charter | Severity and impact | Preconditions and reproduction steps | Expected | Actual | Evidence or issue link | State |
|---|---|---|---|---|---|---|---|
| D-1 | MT-07 | S3 - The simulated failure does not trigger, so the recovery path cannot be verified through this scenario | Local demo in Edge. Created a new project with an empty backlog, uploaded requirements-v1, added ?decompositionDemo=error to the tasks URL, clicked Decompose into tasks | App shows "Local draft generation failed" and saves no draft | Decomposition completed successfully and showed a task tree | 1-MT-07-1.png | Open |
