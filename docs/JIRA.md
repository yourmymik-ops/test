# Connect VyuhaTrace to Jira Cloud

VyuhaTrace polls one configured Jira Software Cloud board for stories and bugs. Ready to Test queues plan creation. Ready for Beta queues execution from the current saved plan. Explore your test URL in **Application setup** first, using the Jira project key. For a visibility requirement the resulting map can supply a read-only browser check. Configure approved workflows for further actions. [Application setup and testing](WORKSPACE.md). Use this guide for Jira setup and more extensive browser actions. The connector tests use simulated Jira responses. Verify your board, field IDs, status names, and test environment using a designated test story.

## Stories screen

Opening or refreshing Stories requests a board check. Test and Beta show active-sprint stories and bugs in the corresponding Jira statuses. Bugs shows active-sprint bugs across statuses. Moving an item to Ready to Test creates its master. Run TEST cases opens the saved scenarios on TEST. Ready for Beta uses the same plan on the configured BETA origin. Open the item and switch between TEST results and BETA results to retry one scenario or download its Word report. A missing Beta target or an out-of-date master requires attention.

Configure the two landing URLs once in Application setup. Both environments must use the same page paths on distinct origins. The local settings file is `application-memory/<PROJECT>/Application.md` under AURA_HOME. It supports lines such as `TEST URL: https://test.example.com/events` and `BETA URL: https://beta.example.com/events`. If that file is absent the runner also checks the existing per-project `application-memory/<PROJECT>.md` for these lines. Put the tokens only in local credential settings. An expired Jira credential requires a replacement token and a restart. Browser login sessions are separate from Jira credentials.

## Configure the test target

Choose a local AURA data folder. This example uses PowerShell from the extracted AURA project directory. If you already ran the demo and want its history in the same dashboard, use the same data folder.

Use a separate data folder for each Jira site and board. AURA binds the folder to the source of the first Jira transition it processes.

```powershell
if (-not $env:AURA_HOME) { $env:AURA_HOME = Join-Path $env:USERPROFILE 'AURA-Data' }
New-Item -ItemType Directory -Force -Path $env:AURA_HOME | Out-Null
$workflowFile = Join-Path $env:AURA_HOME 'workflows.json'
if (-not (Test-Path -LiteralPath $workflowFile)) {
    Copy-Item -LiteralPath '.\config\workflows.example.json' -Destination $workflowFile
}
notepad.exe $workflowFile
```

The file at `%AURA_HOME%\workflows.json` is a JSON array. Edit the example's `APP-123`, `https://test.example.com`, page path, selector, and expected result to match your approved test story and application. The example is illustrative. Its three browser operations open a page, check the heading is visible, and compare its text to an explicit requirement. The story must supply the expected result. Copy its criterion into the case's `expected` field so the master plan can associate the two.

Set an explicit `environment` for each mapping. Match a story to one mapping. Every automated case needs a unique ID, manual steps, expected result, and browser recipe. Use `"recipe": []` for a manual case. The page uses the configured origin, and each case gets a fresh browser context. The sample uses read-only operations. Applications requiring an external login, redirects, or a previously signed-in employee browser may need additional integration before their cases can run. Enter test data rather than customer records, passwords, or session tokens in mappings and screenshots.

## Start the reader on Windows

Use a Jira Cloud account that can view the board, browse the relevant stories, and read their changelogs. Use your organization's approved token mechanism. Atlassian documents the tenant URL for classic tokens and the cloud-ID API gateway URL for scoped tokens. [Atlassian API token and base URL guide](https://support.atlassian.com/atlassian-account/docs/manage-api-tokens-for-your-atlassian-account/)

Set these values in the PowerShell window where AURA will run. Replace the example REST base, board number, and account email. For a scoped token, set the base to `https://api.atlassian.com/ex/jira/YOUR-CLOUD-ID`.

```powershell
$env:AURA_JIRA_ENABLED = 'true'
$env:AURA_JIRA_URL = 'https://your-tenant.atlassian.net'
$env:AURA_JIRA_BOARD_ID = '42'
$env:AURA_JIRA_EMAIL = 'tester@example.com'
```

You can supply the exact board name with `AURA_JIRA_BOARD_NAME` when the board ID is unset. A duplicate name requires a board number. On Windows, **Enable VDI startup.cmd** saves the selection for the current user. Jira discussions are cached under `application-memory/<project>/jira-comments`. Keep the same data folder across upgrades.

The following settings are optional.

| Environment variable | When to use it |
| --- | --- |
| `AURA_JIRA_AC_FIELD` | ID such as `customfield_12345` for acceptance criteria. The planner uses the story description when the separate field is empty. |
| `AURA_JIRA_SPRINT_FIELD` | Defaults to the board's `sprint` field. Set the actual custom field ID if your instance exposes sprint data through another field. |
| `AURA_JIRA_DEVELOPER_FIELD` | Jira field for the master document's Developer name. Set it to `assignee` if that field identifies the developer on your board, or use your board's `customfield_…` ID. |
| `AURA_JIRA_TESTER_FIELD` | Jira field for the master document's Tester name. Use `assignee` or the `customfield_…` ID that identifies the tester on your board. |
| `AURA_JIRA_PLAN_STATUS` | Defaults to `Ready to Test`. Set the label used for plan creation on your board. |
| `AURA_JIRA_RUN_STATUS` | Defaults to `Ready for Beta`. Set a distinct label for execution. |
| `AURA_JIRA_POLL_SECONDS` | Default 60. Allowed range is 10 to 86,400 seconds between completed polls. Jira indexing and rate limits can add delay. |
| `AURA_JIRA_START_AT` | UTC instant such as `2026-01-10T09:00:00Z` to deliberately include earlier transitions on first activation. Default is the first activation time. Existing checkpoints keep their original start time. |

Both report names are optional. AURA leaves a role blank when its mapping or Jira value is missing. For a people picker it prints display names in the order Jira returns them. A text field supplies the name entered by your team.

Run this after installing Java, Maven and Playwright Chromium per the project README. PowerShell prompts for the token with hidden entry. The running process inherits the token from the current shell. The final block clears the temporary token variable when the backend exits.

```powershell
Push-Location '.\backend'
try {
    $jiraSecret = Read-Host 'Jira API token' -AsSecureString
    $env:AURA_JIRA_TOKEN = [System.Net.NetworkCredential]::new('', $jiraSecret).Password
    mvn spring-boot:run
} finally {
    Remove-Item Env:AURA_JIRA_TOKEN -ErrorAction SilentlyContinue
    if ($jiraSecret) { $jiraSecret.Dispose() }
    Pop-Location
}
```

## Verify one story

1. Open AURA and check the Jira status, board number and last check time. With an empty list, verify the board filter, status-to-column mapping, issue type, and the account's read access. Jira returns only issues visible to the polling account. [Jira board API](https://developer.atlassian.com/cloud/jira/software/rest/api-group-board/)
2. Choose one test story with one identifiable active sprint. Confirm the story's acceptance criterion, local workflow key and target environment match. Move it to the plan status in Jira. At the next successful poll, look for the story's master document under its sprint folder.
3. Move the same story to the execution status after the intended test build is available. Open its local case documents and check the screenshots and verdicts. A missing executable recipe or unavailable target is a coverage gap. The Jira status change alone supplies no evidence that a build was deployed.
4. Continue polling or restart AURA with the same data folder. A duplicate notification should reuse the same job. A later genuine transition back to the execution status should produce a new run and retain earlier evidence.

## Catch-up and troubleshooting

The reader uses outbound GET requests. Jira receives no test results or transitions from AURA. It pages through the enhanced board endpoint and reads per-issue changelogs in chronological order. Persistent checkpoints under `%AURA_HOME%\.jira` record its position for each board. Events can be replayed after an interruption with the same delivery ID so the local queue can deduplicate them. [Jira board API](https://developer.atlassian.com/cloud/jira/software/rest/api-group-board/) and [Jira changelog API](https://developer.atlassian.com/cloud/jira/platform/rest/v3/api-group-issues/#api-rest-api-3-issue-issueidorkey-changelog-get)

- **Laptop asleep or offline.** AURA catches up when it runs again, provided the issue is visible on the configured board and its changelog remains accessible. It uses the description, criteria and active sprint returned at read time. Historical field values or an issue that has since left the board require independent reconciliation.
- **Sprint missing or ambiguous.** Correct the active sprint assignment or configure the right field. AURA retries that story and continues reading independent stories.
- **HTTP 401 or 403.** Check the account, token expiry, token-specific REST base, and board/changelog access. Keep the token outside the project files and support messages.
- **HTTP 429 or 503.** The reader delays subsequent polling according to the numeric retry interval Jira supplies or its configured polling interval.
- **Scope.** This connector targets Jira Software Cloud. Jira Data Center, custom proxies, enterprise SSO, and the company Appian instance require separate integration verification.

## Reuse a mapping for related stories

An exact Jira issue key in `storyKeys` selects that story. For recurring coverage, a local workflow may also set both `projectKey` and `titlePrefix`. For example, the values `APP` and `Task ordering:` select stories in the APP project whose titles start with that exact prefix. If two mappings match the same story, planning pauses with an explanation. Uncovered acceptance criteria appear as manual cases. Every executable recipe ends with an assertion for its business outcome.

The optional `actions` catalog in the example gives a local model a set of known UI operations and verification steps for this workflow. A suggestion may combine their IDs in order. AURA uses only the steps defined locally, checks the final action's expected result, and checks the catalog again before execution. Suggestions that cannot be verified this way remain manual. Keep each catalog limited to the test records, actions and assertions appropriate for the chosen environment.
