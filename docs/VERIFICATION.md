# VyuhaTrace release verification

The packaged Java 21 application was exercised on macOS using local test applications and the installed Chrome browser.

| Check | Observed outcome |
| --- | --- |
| Build | All 35 Java tests passed with Chrome enabled, including saved work recovery, per-case retry, application guidance, Jira reading and evidence generation. |
| Training story | DEMO-101 produced six case documents and six Allure reports. Five passed. TC-006 expected C, A, B on Event Summary and observed A, B, C. |
| Learn before a story | An empty LAB project explored the included training site and saved three linked pages. Its inventory identified the Task status control on Task review. |
| Reuse verified evidence | LAB-101 located that control in Chrome. TC-001 passed and produced Word and Allure evidence. Its four other suggested checks remained blocked and were reported individually as manual. LAB-102 cited the page and the passing case when planned. |
| Restart | A second isolated workspace was shut down and reopened. Its three pages, confirmed rule, test evidence, case history and reports persisted. A new story used the previous passing check. |
| Changed control | A Chrome regression test renamed a control while preserving its selector. A check against the confirmed original name failed. |
| Isolated retry | A new attempt ran only TC-006. The dashboard and Word master retained the earlier results for the other five cases. Older Word evidence remained accessible. |
| New project through the local API | A local story connected to its test page through the five-field setup. Its initial browser check and a user-added four-action scenario both passed. After guidance changed, execution of the stale plan returned a conflict pending a new plan. |
| Disconnected Git trigger | A developer pushed to a local test remote during shutdown. The service restarted, retried when the remote was unavailable, and queued the latest change once after reconnection. Restarting again did not duplicate the run. |
| Offline Allure | The standalone Allure 2.46.2 report opened directly at the case in an offline browser. The failed assertion and screenshot attachment were visible. |
| Dashboard and agent | Browser tests covered project and story selection, knowledge editing, local story creation, single-case retry, report links and narrow-screen layout. A Node client exercised the optional stdio MCP bridge and its idempotent action requests. |
| Windows setup | The PowerShell scripts passed syntax checks. Sign-in, Windows credential protection and company VDI profile persistence still need verification on the target VDI. |

The Windows ZIP includes example story reports, the LAB application map, and screenshots of the knowledge workspace. Real Jira permissions, deployment branch semantics, APP authentication, selectors and expected outcomes depend on your environment. The Jira connector has fixture coverage, including changelog catch-up. Company Jira and APP were not accessed for this release.
