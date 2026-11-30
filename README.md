# VyuhaTrace

VyuhaTrace is a local QA workspace. Give it the starting URL for your application and it can explore the visible pages before you have a story. When you add a story or connect Jira, the planner uses the saved application map, relevant test evidence, your application rules and the story requirements. Each executed case produces a Word report and an Allure report. [Application knowledge and testing guide](docs/WORKSPACE.md).

## Run the Windows ZIP

1. Extract the **entire portable ZIP** into a folder you can write to, such as `C:\Projects\AURA`. Keep `runtime`, `scripts`, and any `runtime\lib` directory together. Java 17 or later and a compatible Chromium browser are required for the demo run.
2. Double-click **Start VyuhaTrace.cmd** in the extracted folder. Alternatively, open PowerShell in that folder and run the following command.

   ```powershell
   .\scripts\start-aura.ps1
   ```

3. Once VyuhaTrace has started, open **http://127.0.0.1:8080**. Keep PowerShell open while it works. Press Ctrl+C to stop. The launcher detects common Chrome and Edge installations or uses an existing Playwright Chromium installation. It installs no software.
4. Open **Application setup**. Enter the project key you will use for stories, the environment and the application landing URL. Click **Explore and save**. For a local trial, use the built-in sample link with project **LAB**. The local application-memory folder holds the page inventory and the editable project Markdown file.
5. For a separate, preconfigured example, open **Story workspace**, select DEMO-101 and click **Create master** and open the master for `DEMO-101`. It lists six scenarios. Click a scenario to open its manual steps and expected outcome. Click **Run cases** to execute those cases against the included training application. Open the case documents from the dashboard as results arrive.

The demo moves task C ahead of A, saves the sequence, and checks both Event Details and Event Summary. **TC-006 deliberately fails** because the seeded Summary view shows A, B, C after Details saved C, A, B. Expect five passes and one failure on a functioning browser. A BLOCKED verdict points to a setup or execution problem and includes the reason.

The portable ZIP includes a completed example under `example-results`. See [release verification](docs/VERIFICATION.md) for the tested paths and outstanding environment checks.

## Find your reports

AURA binds to Windows loopback. By default its results and state are in `%USERPROFILE%\AURA-Data`. Set `AURA_HOME` before launch to choose a different local folder. Reuse the same folder to keep plans, run history and Jira checkpoints.

```text
AURA-Data/
  application-memory/<PROJECT>.json
  knowledge.json
  Sprint 90/
    DEMO-101/
      DEMO-101 - Keep task order in sync across event views - Master.docx
      Plans/Plan-001/
        <story key and title> - TC-001.docx … TC-006.docx
      Run-001/
        <story key and title> - TC-001.docx … TC-006.docx
        Allure/TC-006/
        Screenshots/
```

The master shows the story, sprint, environment, requirements, developer, tester, totals, and one row per case. Developer and tester use the optional Jira field mappings. Empty values stay blank. Click a scenario to see its numbered steps. After execution the case report places each captured screenshot beside its step and ends with the verdict. A failed assertion shows the expected and observed values on that step. The dashboard provides a developer suggestion alongside the failed case. Earlier runs remain available in the dashboard history. Open a complete folder locally to follow relative links. A single Word download opened in a different directory may need its companion files.

The saved master is generated from the local plan. AURA checks its case IDs and file fingerprint before execution. Keep annotations in a separately named copy and change executable cases in the workflow configuration. Close the working Word files during execution so AURA can save updates on Windows. Opening a downloaded copy is fine. Local JSON files retain the run queue and results, so PostgreSQL is optional for this MVP. Browser automation runs through Java Playwright directly. The packaged dashboard runs on the same local server.

## Connect a real story

The Jira reader is opt-in. Configure the board, the two status labels, and a local mapping from story to test cases and environment. **Ready to Test** builds a plan. **Ready for Beta** runs the saved cases on the paired BETA application. Set both URLs in Application setup. Stories and bugs appear in the active-sprint views. A matching application map can supply read-only checks even without an explicit workflow. Cases that still need an executable recipe appear as manual and are blocked during automated execution. The laptop must be running for live polling. Startup catches up from the saved board checkpoints where issue history is still accessible. See [Jira Cloud setup and workflow mapping](docs/JIRA.md).

Optional `AURA_LOCAL_MODEL` selects an installed local Ollama model served at `127.0.0.1:11434`. AURA supplies story criteria, local workflow rules and prior observations from that Jira project. The model can suggest manual cases and combine actions from a locally configured catalog into executable variations. AURA validates the selected actions, their target and final expected result before saving them. Other suggestions stay manual. The built-in planner also works without a model. It selects related risks from the story, such as correcting one item in a list or checking a saved status on a second screen. With a local model enabled the planner explicitly asks for the business outcome, the developer’s data and state concerns, the tester’s boundaries, and the end user’s recovery path. A proposed scenario needs a verified expectation and a configured browser recipe before it can produce a pass or fail.

Each executed scenario also gets a standalone offline Allure HTML report. A single-scenario retry writes another attempt and updates that case in the master. The optional agent bridge is documented in [MCP setup](docs/MCP.md).

Each case opens a fresh browser context restricted to the configured test origin. Use `AURA_BROWSER_STATE_PATH` only for an approved local Playwright storage-state file for the authorized test account. Treat the file as a credential and keep it outside the reports and distribution. `AURA_SCREENSHOT_MASK` takes additional comma-separated CSS selectors for fields to mask in screenshots. Review captured evidence before sharing. Applications depending on cross-origin SSO, redirects, or other blocked traffic may require an adapted integration.

## Build from source

Build with Maven and a JDK version 17 or later. On Windows, run `javac -version` and `mvn -version` in the clone to check the compiler and the Java installation Maven uses. The frontend is included in the backend build. After a successful build, double-click **Start VyuhaTrace.cmd** in the clone.

```powershell
Push-Location .\backend
try {
    mvn clean package
} finally {
    Pop-Location
}
```

A successful build creates `backend\target\aura-1.0.0.jar`. For a source-only checkout run the launcher as above. To start the JAR you just built even when a portable runtime is present:

```powershell
java -jar .\backend\target\aura-1.0.0.jar --server.address=127.0.0.1
```

## Common startup checks

- **Browser missing.** Set `AURA_CHROMIUM_PATH` to the full path of your approved `chrome.exe` or `msedge.exe` before launching. Alternatively install the Playwright-managed browser using the command below from the source `backend` folder when approved, then restart AURA. The source build and browser download require access to their dependency servers.

  ```powershell
  mvn exec:java "-Dexec.mainClass=com.microsoft.playwright.CLI" "-Dexec.args=install chromium"
  ```

- **Port occupied.** Set `$env:AURA_PORT = '8081'` before launching and open the matching local URL.
- **Script policy.** Use your organization's approved way to run PowerShell scripts. For the packaged distribution you can also start Java directly from the extracted AURA directory. Set `AURA_CHROMIUM_PATH` first if you use installed Chrome or Edge. The launcher normally handles browser discovery.

  ```powershell
  if (Test-Path '.\runtime\lib') {
      java -cp '.\runtime\aura.jar;.\runtime\lib\*' local.aura.qa.Aura --server.address=127.0.0.1
  } else {
      java -jar .\runtime\aura.jar --server.address=127.0.0.1
  }
  ```

- **Health check.** `Invoke-RestMethod http://127.0.0.1:8080/api/health` should return `status = UP` and `application = AURA`.
