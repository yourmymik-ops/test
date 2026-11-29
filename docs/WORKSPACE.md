# From application knowledge to a verified case

## Start with the application

1. From **Story workspace**, open **Application setup**. Enter a project key such as **APP**, an environment such as **TEST**, and a landing URL. Choose **Explore and save**. You can do this before adding a story or connecting Jira. To try the included application, use the sample URL on the form.
2. When the status becomes **Ready**, the page inventory is saved in the local project JSON file. VyuhaTrace records page paths, headings, navigation links and labeled controls. It follows eligible visible links on the same site for up to two link levels and ten pages. It skips forms, sign-in flows and links that appear to change data. A page behind single sign-on needs an accessible landing page and an existing Playwright session configured with `AURA_BROWSER_STATE_PATH`. If the site requires blocked network requests to render, the map may be partial.
3. Edit `application-memory/<PROJECT>.md` in your data folder to add a confirmed rule before a story exists. For example, “After Save, Event Summary must show the same task order as Event Details.” A screen can show where the two lists appear. The business owner or a story supplies the requirement that they agree.
4. Create or import a story with the same project key. **Create master** uses the current application map. The planner reads the saved map and previous checks in the background. A straightforward requirement such as “The Task status control is visible on Task review” can run directly against a discovered control. To test saving and reopening an actual event, configure the relevant actions and expected result in the workflow.
5. During an executed case VyuhaTrace records relevant page structure and check outcomes with the story, case and run. A later plan can use those observations. **Re-explore** refreshes the navigation map after a redesign. A changed baseline indicates something to investigate. A failed check against a confirmed requirement carries the failed result and its evidence.

On Windows, active application profiles and recent learning are saved in `%USERPROFILE%\AURA-Data\application-memory\<PROJECT>.json`. This profile retains the latest 240 page observations from test cases. The project rules are in `application-memory/<PROJECT>.md`. Story guidance is in `knowledge.json`. Sprint and story folders hold the master, individual runs, Word evidence and Allure reports. Restart with the same `AURA_HOME` to reload them. Changing the project's URL or environment archives the previous target's profile. A new plan picks up the current knowledge. Existing runs retain their original evidence.

## Work on a story

1. Choose a project and story in **Story workspace**. Jira supplies visible active-sprint stories after a successful board check. For a project without Jira, choose **Add local story** and enter a key such as OPS-15, the title, sprint and acceptance criteria.
2. Open **Knowledge & steps**. Put reusable guidance in the project Markdown file. Put story exceptions, the test role, relevant screens and prerequisites in **Story-specific rules**. These notes live in your local data folder. A project shares its rules across its stories.
3. Use **Add scenario** to give one scenario a title. Use **Add step** for each action, in order, and enter the expected result. Example: open an existing test event, move task C to the top, save, then reopen Event Summary. If the requirement says Summary must reflect the saved order, enter the expected order. If the rule is unknown, record the question.
4. Click **Save guidance**. For a new project, expand **Connect a test page** to configure an initial read-only browser check. Enter the test environment, full page URL, CSS selector (for example, h1), actual text you expect the element to show, and a sentence describing that expected result. Saving adds an open-page action and a verification action to this story. A URL alone cannot supply the expected behavior. For multi-page actions, sign-in and editable fixtures see the local workflow example in config/workflows.example.json and docs/JIRA.md.
5. For a custom scenario to run automatically, choose the established browser actions in order. Its last verification action must match the scenario's expected result. Leave the action list empty for a manual scenario. **Create master** generates the master and planned case documents. **Plan and run** does both. An optional local comment records context for that request. A change to saved guidance calls for a fresh plan.
6. Open **Allure** beside the scenario to inspect the executed steps, screenshot attachments, timings and failed assertion. **Word** opens its compact scenario document. **Retry** runs the chosen case again. The master shows the latest result for each case, and Run history preserves the previous attempts.

The planner uses acceptance criteria, applicable rules and user-added scenarios. It can use an explicitly configured local Ollama model to propose further checks. Historical results describe what happened in a particular run. A manual scenario with no browser actions receives BLOCKED on an automated run. No confidence score can substitute for evidence.

## Starting again after shutdown

On Windows, extract the complete ZIP into a stable folder. Double-click **Start VyuhaTrace.cmd** for normal use. To have it start at your next sign-in, run **Enable VDI startup.cmd** once in the Windows profile you use for testing. It installs a current-user shortcut and, if enabled, stores the Jira token as a Windows-encrypted SecureString. It can use the Jira settings you have already set in that PowerShell session. To supply them programmatically, run scripts/set-sign-in.ps1 from that configured session. Use the same persistent data folder at every start. To disable sign-in startup and remove the saved sign-in settings, run scripts/set-sign-in.ps1 -Remove.

When the computer or VDI is off, the local runner is off. After sign-in it resumes its queue and checks Jira's available changelog from its saved checkpoint. **Check Jira now** requests a check. Reloading the dashboard also requests a catch-up check when Jira is enabled. A page refresh does not launch the same completed validation again. Use Retry or Plan and run for an intentional new validation. If shutdown interrupted a browser change, inspect the recorded case before retrying. A nonpersistent VDI needs a persistent profile or data location. A reset that removes the startup shortcut or encrypted credential requires setting them up again.

## Starting from developer changes

Use Jira transitions or the optional Git trigger for a workflow. Using both for the same delivery can produce separate runs. Jira **Ready to Test** creates the master and scenario documents. **Ready for Beta** runs the saved cases.

For the Git trigger, use a branch whose head advances when the matching test build becomes available. On the tester's computer, create push-watches.json under the AURA_HOME data folder. Each entry associates one local clone, named remote and branch with an existing local or Jira story.

```json
[
  {
    "storyKey": "OPS-15",
    "repository": "C:\\Projects\\operations",
    "remote": "origin",
    "branch": "qa/OPS-15"
  }
]
```

The first successful check saves the current commit as the starting point. Subsequent checks run every 60 seconds and read the remote tip through the local Git installation. A changed tip queues a plan and a run for the selected story. If several pushes happen during shutdown, the next check validates the latest visible tip. The watcher reads the branch and tests the locally configured application URL. The deployment pipeline determines which build that URL serves. A shared deployment branch should be mapped only to the stories you intend to validate on every change. If your only deployment signal is a Jira transition, use that trigger.

For interactive use from an MCP-enabled agent, see [the MCP bridge setup](MCP.md). The background worker runs its saved browser recipes through Java Playwright. The optional bridge lets an agent inspect guidance and request a specific validation from the same local worker.

## Report locations

The default Windows folder is %USERPROFILE%\\AURA-Data. New Word and Allure filenames begin with the story key and title. The application keeps the existing AURA_HOME setting so upgrades can read older runs.

```text
Sprint 90/
  DEMO-101/
    DEMO-101 - Keep task order in sync across event views - Master.docx
    Plans/Plan-001/
    Run-001/
      DEMO-101 - Keep task order in sync across event views - TC-006.docx
      Allure/TC-006/
        DEMO-101 - Keep task order in sync across event views - TC-006.html
        allure-results/
      Screenshots/TC-006/
```

The standalone Allure HTML embeds the evidence for that scenario and opens offline. The adjacent raw results and attachments can also be used with Allure tooling. Older completed runs retain their original evidence format.

### Follow-up checks during execution

Explore the target first and save its project rules. When a configured browser assertion fails on the matching application profile and environment, the runner can perform one additional investigation. For a read-only case, a project rule such as “The approval button reads Approve after refresh” can trigger a reload and a second check of the same assertion. The rule matcher looks for refresh or reload wording and a shared word from the scenario title or expected value. Otherwise the runner checks whether the same control is visible or whether a single matching control exists. Observed-control baseline changes and blocked steps keep their existing handling.

Open **Failure details and review** for the investigation summary and **Allure report** for the step evidence. The original case verdict is preserved. The application profile saves a short observation with the case and run identifiers. A later plan can cite it when the same page is relevant. This runtime decision uses local rules and requires no model service.
