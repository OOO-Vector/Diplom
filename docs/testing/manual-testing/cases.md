# Manual test cases

Every case uses the [runbook](README.md) environment. “New project” means a disposable project created by the signed-in test account. Treat separately listed input rows as one case and record each row's outcome in evidence. A failed assertion fails the case. Use the actual browser locale when judging native validation.

## MT-01 — Account and session (Smoke)

**Preconditions** — Fresh browser profile with no demo account.

1. Open the application, select **Create an account**, and fill in the name, email and eight-character password from the runbook. Click **Register**.
2. Reload the Projects page. Open **Profile**, then select **Sign out**.
3. Open `/projects` directly on the same origin. Try the test email with a wrong password, then with the correct password.

**Expected** — Registration opens **Projects** and a reload keeps the session. Sign-out and direct access lead to **Sign in**. Wrong credentials display feedback and keep the sign-in form. Correct credentials reopen the workspace.

## MT-02 — Create, search and switch projects (Smoke)

**Preconditions** — Signed in.

1. Create `QA Library` and `QA Warehouse` from **New project** in the Projects sidebar. Open **Tasks** for Library and copy its URL.
2. Search the sidebar for `Warehouse`, select that project, and clear the search. Return to Library through the sidebar.
3. Reload the Library Tasks URL.

**Expected** — Both projects appear with distinct routes. The search narrows the visible projects and clearing it restores the list. Switching while on Tasks preserves the module and changes the project ID. The Library route still opens after reload.

## MT-03 — Password minimum and duplicate registration (High)

**Preconditions** — Signed out. Start with an unused synthetic email in the same profile.

1. Attempt registration with `QaPass7` (7 characters). Change only the password to `QaPass08` (8 characters), then submit.
2. Sign out. Attempt to register the same email with different letter case and a valid password.
3. Sign in using the original email and password.

**Expected** — The 7-character input is rejected and the 8-character input creates the account. The duplicate is rejected with visible feedback. The original login continues to work.

## MT-04 — Upload, replace and reload a specification (Smoke)

**Preconditions** — Signed in as Library owner, with its Tasks page open and no backlog. Configure DevTools using the runbook.

1. Select **Load document** and choose `requirements-v1.txt`. Wait for the loaded file label. Repeat with `requirements-v2.txt`.
2. Reload on the same origin, then open Warehouse Tasks and return to Library.
3. Inspect IndexedDB and Fetch/XHR for the upload and reload. Record the visible filename and storage evidence.

**Expected** — Each valid file is shown when selected. The latest Library file remains selected after reload and switching back. Warehouse does not display the Library file. The demo retains the data in browser storage and makes no application API upload request.

## MT-05 — File size, text length and TXT validation (High)

**Preconditions** — Signed in. A valid specification is already loaded in a disposable project. Generate the temp fixtures using the runbook.

1. Choose each file below using **Load document**. Use **All files** in the OS picker if needed to select the CSV.
2. Wait for validation between selections and record each result. If the error view hides **Load document**, reload first to restore the prior valid selection.
3. After the final rejection reload and verify the last accepted filename.

| File | Expected |
|---|---|
| `unsupported.csv` | Unsupported format feedback. |
| `empty.txt` | Empty file feedback. |
| `size-200000.txt` | Accepted, with the loaded filename displayed. |
| `size-200001.txt` | Extracted text length feedback. |
| `size-10485760.txt` | Accepted because trailing spaces are trimmed before the text length check. |
| `size-10485761.txt` | Size limit feedback. |

**Expected after reload** — `size-10485760.txt` is still the latest valid specification.

## MT-06 — Text-layer and image-only PDFs (High)

**Preconditions** — Signed in, new project, both PDF variants prepared per runbook.

1. Upload the text-layer PDF in Tasks, wait for the loaded filename and reload.
2. Upload the image-only PDF. Capture the rejection and reload.

**Expected** — The text-layer PDF loads and persists. The image-only version shows feedback requiring extractable text. Reload restores the text-layer PDF as the latest valid file.

## MT-07 — Failed decomposition and recovery (High)

**Preconditions** — Signed in, new project, valid TXT loaded in Tasks, no backlog.

1. Add `?decompositionDemo=error` to the project's Tasks URL. Click **Decompose into tasks** and wait for the simulated operation to finish.
2. Return to the project's base Tasks URL without the query. Verify the starting state, then click **Decompose into tasks** again. Wait until the tree appears and reload.

**Expected** — The first attempt displays local draft generation failure and saves no partial task tree. The specification remains available. The normal attempt displays progress and then a local draft with hierarchy and a valid DAG. The task tree survives reload.

## MT-08 — Detect and break a dependency cycle (High)

**Preconditions** — Signed in as owner with a disposable unconfirmed backlog. If empty, use **Create a task manually** to save an Epic named `QA Epic`, then two Tasks under it named `QA A` and `QA B`.

1. Double-click `QA B`, select `QA A` under **Blocked by**, and save. Check the graph and publication controls.
2. Edit `QA A`, select `QA B` under **Blocked by**, and save. Check graph feedback and **Confirm**.
3. Remove the second dependency, save, and choose **Confirm**. Try **Publish to GitHub** and reload.

**Expected** — The one-way dependency leaves the DAG valid, and publishing requires confirmation. The mutual dependency produces a cycle warning and disables confirmation. Removing the cycle restores confirmation. After confirmation, attempting publication displays the connection requirement and does not indicate remote synchronization. Confirmation survives reload.

## MT-09 — Proposal gates, conflict evidence and revision (High)

**Preconditions** — Signed in as owner, new project, empty **Decisions** list.

1. Choose **Create a proposal**, enter title `Keep SQLite`, rationale `Keep the prototype simple.` and decision `The project must use SQLite.` Confirm **Submit** is disabled before checking. Check for conflicts, submit, then approve from the list.
2. Create `Switch database` with rationale `Evaluate the replacement.` and decision `Replace SQLite with PostgreSQL.` Check for conflicts and inspect the source. Edit any field and observe **Submit** before checking again. Recheck and submit.
3. On the second proposal, select **Request revision** and enter `Explain how migration would work.` Open **Inbox**, follow the revision link, update the rationale, check again and submit. Return to Decisions and reload.

**Expected** — The initial check reports no active approved decisions. Approval persists. The replacement check identifies the conflict and shows the SQLite decision as evidence. Changing the draft requires a new check. Inbox contains a revision notification, and its link opens the form with the revision note. Resubmission returns the second proposal to a reviewable state and leaves the first approval intact.

## MT-10 — Local invitation and duplicate prevention (Medium)

**Preconditions** — Signed in as owner of a new project.

1. Open **Settings → User settings**, choose **Add new user to the project**, and submit the synthetic invite address from the runbook.
2. Repeat with the same address in uppercase. Return to the member list and reload.

**Expected** — One member entry shows **Invited**. The second submission shows duplicate feedback and does not add another entry. The original invitation survives reload.

## MT-11 — Local chat, document toggle and empty analytics (Medium)

**Preconditions** — Signed in. New project with a TXT specification loaded, no decomposition or messages yet.

1. Open **Analytics** and inspect the decomposition and answer time fields.
2. Open **Chat → Project docs**. Locate the specification, change whether it is used in replies, reload and reopen **Project docs**.
3. Return to the chat, send `Summarize this project.` and wait for the local reply. Reopen Analytics.

**Expected** — Unmeasured duration fields initially show **N/A**. The document is listed and its enablement setting persists. The message and a locally generated reply appear. Answer timings become numeric, and decomposition timings remain **N/A**.

## MT-12 — Keyboard and narrow viewport walkthrough (High)

**Preconditions** — Signed in, new project, desktop Chromium. Set zoom to 100%. Have a valid text fixture available.

1. Using Tab, Shift+Tab, Enter and Space, navigate from **Tasks** to **Create a task manually**. In the dialog choose Epic, enter a title, then close using the keyboard. Repeat and save.
2. Use DevTools responsive mode at 390 × 844 CSS pixels. In Tasks, inspect the task hierarchy and try **Load document**. Visit Decisions and open **Create a proposal**. Check visibility and reachability of primary controls.
3. Capture the focused element and any clipped controls. Record the first point where you need a mouse or cannot determine the next action.

**Expected** — Focus is visible and follows a usable order. The dialog offers a keyboard-operable exit and saving creates the epic. At the narrow viewport the main actions and feedback remain reachable. Record any unmet expectation as a finding with evidence.

## MT-13 — GitHub settings quota simulation (Medium)

**Preconditions** — Signed in as owner of a disposable project. No token or network call to GitHub is needed.

1. Open **Settings → GitHub settings** and append `?quotaDemo=1` to the URL. Record the quota and countdown.
2. Wait at least six seconds and compare the quota and countdown. Remove the query and reopen the same page.

**Expected** — The demo warning is labeled, the countdown advances and the remaining synthetic quota drops. Returning to the normal URL removes the simulated warning and shows no measured quota.
