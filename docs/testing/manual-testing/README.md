# Manual testing runbook

The diploma study uses qualitative testing with manual functional, negative, usability, exploratory and regression checks. Report execution counts as supporting evidence. See [scope, risks and design](../diploma-criteria.md), [cases](cases.md), [exploratory sessions](exploratory.md), and the [technical report](../technical-report.md).

## Start a cycle

1. From the repository root, record `git rev-parse HEAD` and `git status --short`. Record the OS, Chromium browser and version, viewport, date and time zone, `node --version` and `npm --version`. Use Node.js 20 or newer, as required by the frontend package.
2. Run the following in a terminal and keep it open.

   ```powershell
   cd frontend
   npm ci
   npm run dev
   ```

3. Open the localhost URL printed by Vite in a fresh Chromium profile or private window. Use that exact origin throughout the cycle because changing the host or port changes browser storage. Keep the same window for persistence checks. Use synthetic data only. No backend, Docker, credentials or provider account is required.
4. Copy the [execution report template](execution-report.md) for the cycle. Run the Smoke cases in listed order, then High and Medium cases, respecting preconditions. Always use a new project for cases that require an empty backlog or decision list.
5. Log actual results immediately. Capture defects and usability observations with their case/session IDs. Retest a fix on its new commit and run the affected cases plus the smoke set. Preserve each cycle's original results. Close the private window or discard the test profile after exporting evidence.

## Test data

Use `qa-owner@example.test` with `QaPass08`, and `qa-member@example.test` as a synthetic invite address. Suffix account and project names per cycle if reusing the profile. The two TXT fixtures are in [fixtures](fixtures/).

Run this PowerShell snippet from the repository root to generate disposable boundary files in the OS temp directory. The encoding is ASCII, so character and byte counts are reproducible.

```powershell
$fixtureDir = Join-Path ([System.IO.Path]::GetTempPath()) 'diplom-manual-fixtures'
New-Item -ItemType Directory -Force $fixtureDir | Out-Null
[IO.File]::WriteAllText((Join-Path $fixtureDir 'empty.txt'), '', [Text.Encoding]::ASCII)
[IO.File]::WriteAllText((Join-Path $fixtureDir 'unsupported.csv'), 'name,value', [Text.Encoding]::ASCII)
foreach ($length in 200000, 200001, 10485760, 10485761) {
    $content = if ($length -gt 200001) { 'A'.PadRight($length) } else { 'A' * $length }
    [IO.File]::WriteAllText((Join-Path $fixtureDir "size-$length.txt"), $content, [Text.Encoding]::ASCII)
}
Get-ChildItem $fixtureDir | Select-Object Name, Length
```

For the PDF case, print the text from `requirements-v1.txt` to PDF and confirm the text can be selected in a PDF viewer. Then screenshot the same text and print the image to a second PDF. Confirm its text cannot be selected with automatic OCR turned off.

## Professional diagnostic tool

Use Chromium DevTools for MT-04 and MT-12. Open it with **F12**. In **Network** enable **Preserve log** and **Disable cache**, clear the log before the action, and inspect **Fetch/XHR**. In **Application → Storage → IndexedDB**, expand the database whose name begins with `team-ai-project-documents`, then open the `specifications` store. Refresh the tree after uploading and compare records before and after reload. Capture only the relevant project records and visible UI. For MT-12 open the device toolbar with **Ctrl+Shift+M**, select a responsive viewport, and enter the specified dimensions. Undock DevTools for the desktop keyboard check so it does not reduce the desktop viewport. Save evidence paths in the cycle report. Store artifacts with the cycle ID and case or charter ID, for example `C1/MT-04-reload.png`. Remove credentials and unrelated storage or network data from evidence before sharing.

Existing Vitest and Playwright checks and GitHub Actions artifact details are documented in [automated implementation status](../implementation-status.md).
