# Use VyuhaTrace from an MCP agent

Start VyuhaTrace on your VDI and open its dashboard. You can then use the same stories, local application guidance, Word files and Allure reports from an MCP-capable agent. Node.js 18 or later is required for this optional bridge. The packaged dashboard and browser tests use Java.

## Connect VS Code

1. In VS Code, open the folder you extracted from the ZIP. Select **MCP: Open User Configuration** for a personal connection or open the workspace’s `.vscode/mcp.json`.
2. Add the `sanjaya-qa` entry under `servers`. Adjust the path to your extracted folder. Keep any existing Playwright entry. If you changed the dashboard port, enter its number in `AURA_PORT`.
3. Run **MCP: List Servers**, select **sanjaya-qa**, and start it. In agent chat, enable the VyuhaTrace tools. [VS Code MCP configuration reference](https://code.visualstudio.com/docs/agents/reference/mcp-configuration)

```json
{
  "servers": {
    "sanjaya-qa": {
      "type": "stdio",
      "command": "node",
      "args": ["C:\\Projects\\VyuhaTrace\\scripts\\sanjaya-mcp.mjs"],
      "env": { "AURA_PORT": "8080" }
    }
  }
}
```

The bridge connects to `127.0.0.1` on the specified port, on the machine where the MCP process runs. A remote VS Code session must run the bridge on the same VDI as VyuhaTrace. The agent receives the content its tools read, including stories and evidence links. Use a local model/client deployment if your QA data must stay on the VDI.

## Try a story

Ask the agent: **“Check the connection. Show me the available stories and read the rules for DEMO-101. Then create and run its plan. Show me the failing scenario and open its Allure link.”** Use your own story key for a real project. To repeat a single case, say **“Retry only TC-006 for DEMO-101, with the comment ‘Recheck the saved order after the fix’. Compare the two attempts.”**

| Tool | What it does |
| --- | --- |
| `vyuhatrace_explore_application` | Explore the application URL you supply and save its page map for a project. Use this before creating a story. |
| `vyuhatrace_applications` | Read saved pages, observed controls and learning from test runs. |
| `sanjaya_connection` | Checks the running QA service. |
| `sanjaya_dashboard` | Reads the story list or a selected story’s scenarios, evidence links and run history. |
| `sanjaya_story_guidance` | Reads the project rules, story notes, added scenarios and mapped action choices. |
| `sanjaya_story_action` | Queues `plan`, `validate` (plan and run), `run` (saved plan), or `retry` (one specified case). |

The agent supplies a fresh UUID as `requestId` for each deliberate action. If a response gets lost, it reuses the same UUID and identical inputs. A new intentional retest uses a new UUID. A queued acknowledgement means VyuhaTrace accepted the request. Read the dashboard again for the verdict and evidence.

VyuhaTrace executes saved workflows using its local Java Playwright runner. Microsoft Playwright MCP can also remain available to the agent for interactive page inspection in its own browser session. Account sessions, exploratory clicks and screenshots from that browser are separate from VyuhaTrace’s recorded run. [Microsoft Playwright MCP](https://github.com/microsoft/playwright-mcp)

If the bridge says the service is unavailable, open the dashboard on the VDI, check its port and retry the connection. If VS Code cannot start the bridge, run `node --version` and check the absolute script path in the server configuration.
