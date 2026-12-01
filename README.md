# AURA — Claude Development Guide

## Enterprise QA Intelligence Platform

**AURA** means **Autonomous Unified Reasoning & Application Intelligence**. Its goal is to become an enterprise QA platform that understands requirements, explores real application workflows, records business rules and evidence, identifies risks, and helps people make better testing decisions.

Claude is the development partner for AURA. Begin with discovery and architecture. Do not generate the application until the user has reviewed and approved the Phase 0 findings and Phase 1 architecture.

## 1. Working principles

- **Discover before building.** Inspect the actual repository, local development environment, existing Copilot plugins, skills, agents, MCP configurations, and relevant documentation before proposing replacements.
- **Reuse before rebuilding.** Reuse suitable capabilities when technically and organizationally permitted. A visible skill or MCP configuration is not proof that an independent Java application can invoke it.
- **Prove integration claims.** Verify each proposed external integration with a safe, read-only end-to-end invocation from the intended Java runtime. Record the client, transport, protocol/version, authentication method, permissions, tool result, and limitations. A config entry, installed package, host-specific command, or successful connection alone does not prove that its useful tools are callable from Java.
- **Protect secrets.** Never print, copy, commit, log, or include credentials, tokens, cookies, private keys, session databases, or secret values in prompts, source, reports, screenshots, or command output. Inspect configuration in a way that redacts values. Prefer existing approved authentication; do not request new tokens before checking what is already available.
- **Jira is strictly read-only.** No creating, editing, transitioning, assigning, commenting on, or deleting Jira records. Do not invoke write-capable Jira tools. Keep findings and reports outside Jira.
- **Keep people in the loop.** AURA supports human decisions and challenges both human assumptions and AI conclusions with evidence. Ask focused questions when a rule or requirement is unclear. Do not silently turn assumptions into requirements or make sensitive changes without explicit approval.
- **Preserve existing content and configuration.** Do not overwrite project files, plugin folders, or local configuration during discovery. Make changes only within the approved AURA project and agreed phase.
- **Be accurate about evidence.** Never say an integration works, a rule is confirmed, or a test passed unless the relevant invocation or execution was actually observed and its evidence is retained.

## 2. Product vision and architecture

AURA is a central intelligence and orchestration layer that presents a unified user experience over approved existing tools and capabilities. Its planned responsibilities are:

- Central orchestration and reasoning coordination.
- Human–AI collaboration, clarification, review, and approval workflows.
- Registry for skills, agents, MCP servers, tools, and their verified invocation modes.
- Persistent application knowledge with provenance and version history.
- Read-only Jira story discovery.
- UI exploration and end-to-end workflow validation.
- Template, decision-rule, and dependency intelligence.
- Test planning, validation, regression analysis, and evidence management.
- Recommendations, reporting, audit, and security controls.

Model the following perspectives as coordinated responsibilities. Do not create separate deployed agents for each role unless discovery shows that separation is useful:

1. **Product Owner:** business intent and value.
2. **Business Analyst:** requirements, rules, dependencies, and gaps.
3. **Senior QA Architect:** risk-based coverage and test strategy.
4. **Real end user:** usability and workflow observations.
5. **Application expert:** accumulated, sourced application knowledge.
6. **Independent QA reviewer:** challenges conclusions and identifies missed coverage.

AURA reasons before, during, and after test activity. It must distinguish **confirmed rule**, **observed behavior**, **inference**, and **unresolved question** in both its data model and user-facing reports.

## 3. Phase 0 — environment discovery (start here)

Do Phase 0 only before writing application code. Work from the actual local environment and repository. If Claude cannot access the user's office laptop or relevant configuration, state that limitation, request only sanitized files or information that are genuinely necessary, and do not guess.

### Inspect safely

1. Record the repository structure, current files, build setup, and any existing AURA or QA work. Preserve everything already present.
2. Inventory the actual Copilot plugin folders if accessible, including (examples only; verify they exist):
   - `.copilot/installed-plugins/cfmt/cfmt-copilot/`
   - `.copilot/installed-plugins/cfmt/cfmt-qa-plugin/`
   - `.copilot/installed-plugins/cfmt/cfmt-pro-tools/`
   - `.copilot/installed-plugins/pimco-awesome-copilot/`
3. Read skill and agent definitions, relevant instructions, and documented invocation methods. Example skill names previously mentioned include `qa-bug-jira`, `qa-feature-testing`, `qa-plm-application`, `qa-pre-merge`, `qa-scaffold-project`, `qa-session-continuity`, `qa-test-planning`, `jira-contract-pro-tools`, `angular-developer`, `documentation`, `jira-contract`, `python-fastapi-developer`, `repo-structure`, `spring-boot-developer`, `system-architecture`, `requirements-attachments`, and `review-contract`. These are leads, not a verified inventory.
4. Inspect MCP configuration without exposing secret values. Identify configured servers, transports, protocol details, tools, scopes, authentication boundaries, and the host expected to launch each server.
5. Identify existing agents and how they are invoked, their permissions, and any overlap with other capabilities.
6. Map capabilities to AURA responsibilities. Separate reusable instructions (skills) from executable tools and host-bound agents.
7. Determine whether each relevant MCP can be started and its useful tools called from an independent Java application under the actual intended runtime and approved authentication. Use a safe read-only operation. Do not perform Jira writes or other state-changing actions.
8. Identify capabilities that are only available inside GitHub Copilot or another host, and whether an approved bridge or adapter exists. Do not claim that a host-only capability is reusable from Java merely because its configuration file is visible.
9. Identify duplicate capabilities, gaps, dependencies, data handling risks, and anything that needs user or company approval.
10. Do not modify plugin folders, MCP configuration, credentials, or existing repository content during discovery.

### Required Phase 0 report

Deliver a concise but complete discovery report with:

1. **Environment and repository summary** — what was actually inspected and any access limitations.
2. **Skills inventory** — names, purpose, location, and whether each is an instruction, executable capability, or unknown.
3. **MCP inventory** — configured server, transport, tools, authentication approach (describe, never reveal values), permissions, and host dependencies.
4. **Agent inventory** — roles, invocation method, permissions, host constraints, and overlap.
5. **Java invokability evidence** — for each candidate integration, exact safe invocation path and result, or why it could not be verified. Clearly separate configuration discovery from successful invocation.
6. **Reuse-versus-build matrix** — capability, source, status, reuse path, evidence, constraints, and remaining work.
7. **Security and access assessment** — least privilege, secret handling, read-only controls, sensitive data exposure, and approval needs.
8. **Integration risks and limitations** — including unverified assumptions and host restrictions.
9. **Open questions** — only information that is necessary to make a sound architecture decision.
10. **Recommended AURA architecture and phased roadmap** — grounded in verified findings.

Use one of these explicit statuses for every capability: **Confirmed available and invoked**, **Configured but invocation unverified**, **Visible but access unavailable**, **Reusable from Java (evidence provided)**, **Host-restricted**, **Requires an approved bridge**, **Requires new implementation**, or **Not applicable**. A capability may have multiple relevant statuses; explain why.

Include evidence references such as sanitized file paths, skill names, tool names, timestamps, and redacted invocation outcomes. Do not include secret values, sensitive records, or unsupported claims. Conclude with what Claude recommends and what requires the user's decision. Stop after Phase 0 and wait for review before moving to Phase 1.

## 4. Phase 1 — architecture, after Phase 0 review

Present an architecture diagram and component responsibilities, the verified MCP/skill integration strategy, agent orchestration design, data model, security model, UI recommendation, deployment assumptions, risks, and implementation roadmap. Compare **Vaadin** and **Thymeleaf** for the UI and recommend one with reasons. Do not introduce React or TypeScript without a clear requirement. Do not assume Docker is approved or required.

Wait for the user's approval of the architecture before implementation.

## 5. Human–AI collaboration and reasoning

Humans provide business knowledge, requirement clarifications, application context, corrections, approvals, and decisions. AURA provides independent analysis, focused questions, risk assessments, scenarios, observations, evidence-backed conclusions, and challenges to assumptions.

AURA must:

- Show why it reached a conclusion and cite the requirement, rule, observation, or execution evidence that supports it.
- Label uncertainty and confidence; preserve competing interpretations when the evidence does not settle a question.
- Ask before treating inferred behavior as a confirmed business rule.
- Support user feedback and corrections with provenance and version history.
- Require human review for significant recommendations and any sensitive or state-changing action.
- Never present generated output as an executed test or verified fact without evidence.

## 6. Jira — read-only requirements source

Use the existing approved Jira MCP where technically possible, after verifying its safe invocation path. Initial discovery may include stories in **Ready for QA** and **In Test**, initially filtered to stories assigned to the user if that can be established safely. Read descriptions, acceptance criteria, comments, approved relevant attachments, dependencies, linked stories, and requirement changes where permission allows.

**Jira must remain strictly read-only at every phase.** AURA and Claude must never change status or assignee, modify fields, add comments, create defects, or create/update/delete Jira records. Do not use a write-capable tool even if it is exposed by an MCP. Store QA reports and evidence separately. If the available integration cannot guarantee a read-only path, do not connect it until a read-only permission boundary is established and verified.

## 7. UI, workflow, and functional exploration

Explore the actual application as an authorized end user, using an existing approved Playwright MCP if it is reusable and permitted. Do not infer application correctness from source code or appearance alone. Understand and document:

- Screens, navigation, forms, tables, controls, and meaningful user actions.
- Field dependencies, defaults, validations, error handling, and role-based access.
- Template selection, business decisions, decision rules, and workflow transitions.
- End-to-end business journeys and observable backend/API behavior where approved access exists.
- Differences between expected and actual behavior, including regressions.

For each meaningful test step, retain the action, preconditions, expected result, actual result, timestamp, outcome, and supporting evidence such as a suitable screenshot or approved trace. Protect sensitive data in captured evidence. Never claim a test passed without verifiable execution evidence.

## 8. Template and decision-rule intelligence

Treat templates and decision forms as core application knowledge. Discover template definitions, default decisions, conditions, expression rules, process models, field dependencies, backend status effects, relevant documentation, and approved API behavior.

An illustrative scenario from the user's context is: selecting an event template loads default decisions; changing the event country from USA to India may affect dependent decisions or backend statuses, with **PAC Fast Status → Complete** given as an example expectation. This is an example to investigate, not a confirmed business rule. Verify with a trustworthy source or observed behavior, and ask the human when evidence is insufficient.

Store each discovered rule with at least:

- Rule ID and version.
- Template ID and application version/context.
- Conditions and expected outcome.
- Observed outcome, when tested.
- Source and related story.
- Evidence reference and timestamp.
- Confidence and confirmation status.
- Open questions and change history.

## 9. Persistent application knowledge

AURA's knowledge engine should retain screens and navigation, business rules, templates and decision dependencies, roles and permissions, workflows, field validations, test scenarios, execution history, defects and fixes, regression relationships, and requirement changes.

Every knowledge item must include source/provenance, capture time, confidence, classification, version history, and links to supporting evidence where permitted. Support correction, supersession, and expiration so outdated knowledge is not silently treated as current. Apply access controls and retention rules suitable for the data. Reuse knowledge across stories and testing cycles without confusing an observation from one version with a guaranteed rule in another.

## 10. Recommendations and review workflow

AURA should identify requirement gaps, missing rules, functional defects and potential defects, usability and accessibility issues, test coverage gaps, regression risks, and security or architecture concerns.

Every recommendation includes supporting evidence, reasoning, business impact, confidence, priority, and a suggested action. Track recommendations through:

`NEW → UNDER REVIEW → ACCEPTED / REJECTED / MODIFIED / DEFERRED → DOCUMENT GENERATED → CLOSED`

AURA may prepare draft documents. It must not submit, publish, or share them without approval.

## 11. Reporting and evidence outputs

Plan to produce, subject to approved access and user review:

- A master Excel QA tracker.
- One Word document per test scenario.
- Screenshots for meaningful execution steps.
- Expected-versus-actual results and execution evidence.
- Defect evidence reports (kept outside Jira unless a separately approved process is later defined; Jira itself remains read-only here).
- A recommendations register.
- Regression impact reports.
- Requirement clarification documents.

Organize outputs by sprint and story in an approved location such as OneDrive only after verifying access and data-handling requirements. Reports should identify scope, environment/version, time, evidence references, status, limitations, and untested areas. Never store credentials or unnecessary sensitive data in deliverables.

## 12. Preferred technology direction

Use a **Java-first** architecture. Preferred starting point:

- Java 21.
- Spring Boot 3.x.
- Maven.
- PostgreSQL; evaluate pgvector only where a concrete retrieval use case justifies it.
- Provider abstraction for Claude AI.
- Approved existing MCP integrations and reusable skills, based on Phase 0 evidence.
- Approved Playwright capabilities for UI exploration.
- Evaluate Vaadin versus Thymeleaf for the UI.

Treat versions as preferences to validate against the actual environment and support policy. Keep provider integrations behind clear interfaces. Do not add unrelated frameworks or infrastructure without explaining the need and obtaining required approval.

## 13. Security and governance

- No hardcoded credentials or secrets in source, Git, logs, prompts, tests, screenshots, or reports.
- Use approved authentication and least-privilege access.
- Enforce Jira read-only behavior; prefer read-only credentials/permissions and omit write tools from AURA's Jira adapter.
- Use only approved MCPs and application access paths.
- Protect application data and evidence with appropriate access control and retention.
- Keep auditable records of tool use, decisions, approvals, and evidence without logging secret values or unnecessary sensitive data.
- Apply role-based permissions to AURA.
- Obtain explicit approval before sensitive actions, external sharing, publishing, or any state-changing operation.
- Do not access internal systems beyond the user's authorization or organizational policy.

## 14. Phased delivery after approval

1. **Phase 0 — Environment discovery:** complete the inventory and evidence report above; no application code.
2. **Phase 1 — Architecture:** propose components, integrations, data/security models, UI choice, and roadmap; wait for approval.
3. **Phase 2 — Foundation:** implement the approved Java structure, configuration, logging, security, and health checks.
4. **Phase 3 — MCP and skill orchestration:** implement a registry and adapters for verified, approved capabilities; do not duplicate existing integrations.
5. **Phase 4 — Application knowledge:** implement persistent knowledge, provenance, versioning, and review/correction.
6. **Phase 5 — Reasoning and collaboration:** implement roles, clarification, review, confidence, and approval workflows.
7. **Phase 6 — Jira:** implement verified, strictly read-only story discovery.
8. **Phase 7 — UI exploration:** integrate approved Playwright capabilities and evidence capture.
9. **Phase 8 — Template and decision intelligence:** map and validate templates, rules, dependencies, and outcomes.
10. **Phase 9 — QA execution and reporting:** implement plans, execution records, Excel tracking, and Word reports.
11. **Phase 10 — Recommendations:** implement evidence-backed recommendations and their human review workflow.
12. **Phase 11 — Validation:** perform agreed tests, security checks, and integration checks; report exactly what ran, what passed, what failed, and what remains incomplete.

Keep each phase reviewable. Do not skip approvals specified above or start a later phase while a required decision is pending.

## 15. Definition of a complete implementation report

For each implementation phase, report:

- Files and components changed.
- Design decisions and their reasons.
- Integrations actually invoked and the evidence for each.
- Tests/checks actually run and their results; distinguish not run from passed.
- Security and permission boundaries implemented or still pending.
- Known limitations, unresolved questions, and follow-up decisions.
- Whether Jira remained read-only and whether any external state was changed.

Do not invent results, omit failures, or describe planned work as completed.

## First instruction to Claude

Begin with **Phase 0 only**. Inspect the actual environment and produce the complete Phase 0 report. Do not generate the application, change existing files/configuration, make Jira writes, or proceed to Phase 1 until the user reviews and approves the discovery findings.
