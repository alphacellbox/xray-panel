# X-Ray Panel
<img width="1807" height="946" alt="image" src="https://github.com/user-attachments/assets/a2d95e78-79bf-42ba-8ffd-a578c0b939bd" />

## Plans and current work

Click a job card or its **Zoom in** button to open it in a near-full-screen view. You can also focus the card and press **Enter** or **Space**. This works on the board, in Backlog and in Archived. The plan, notes, blockers, progress, gaps and activity use two columns on wider screens and stack on small screens. Scroll down for earlier updates and use **Older updates** for another page.

**Close** stays at the top. It and **Escape** return you to the same place on the board. Filters, open details and drafts for plans and blocker resolutions stay in this tab. Opening a card makes no changes to the job or its permissions. Use the card's other buttons directly, drag its heading to change status or highlight text in the plan to copy it.

The job card shows the latest public step, when it was saved and what comes next. Open **Details → Activity & evidence** to see completed steps, checks, failures and earlier updates. Blockers and open gaps stay on the same card. **Archived → Plan and activity** keeps the history readable. Older jobs may have no step yet.

- **Delayed** means the report arrived more than two minutes after the reported time, including time waiting for review. **Stale** means the last running update is at least ten minutes old. **Offline** marks the last saved view while the panel reconnects. None of these labels changes permissions.
- Open **Details → Edit plan** to correct the plan. Saving ends the current execution approval. Review the new scope before approving another start. **Plan history** shows the original plan where available, revisions and restorations. After a transfer the receiving project sees the incoming plan and its own history. Earlier project activity stays in its original project.
- If another tab saves a change, review it before updating your draft. Your draft stays in this tab through a refresh of the board, a filter change or a pause. Save before reloading or closing the tab. Drafts are held in memory.
- Once you or **Auto mode** approve a job, the AI can post public steps, milestones and failures for that job without another prompt. This also applies under **Ask each time**. Reports require the job to be Inprogress with current execution approval. A report cannot start work, expand scope or resume a job.
- **AI permissions → Custom → Automatically report tool categories** lets connectors report categories such as file reads or commands. This is off under **Ask each time** and on under **Full**. Existing settings and earlier approval decisions are preserved.

### Gaps and estimates

**Overall progress** above the Done heading averages the measured Done jobs in the current project. Each job counts equally. For example, estimates of 100% and 80% give 90%. A third Done job without an estimate appears in the unmeasured count. Its open gaps still count. The average uses the adjusted percentages on the cards, so each gap penalty applies once. Filters leave this summary unchanged. Archived jobs and other statuses are excluded. If no Done job has an estimate, the panel shows a message instead of a percentage.

Use **Open gaps** beside the board filters. Open items from this project (including archived jobs) appear high priority first. Filter by job, importance or reason. Record a reason to accept, drop or turn a gap into a linked planned job. These are owner-only decisions through `POST /api/gaps` (`decide_gap`), never MCP model permissions. Expand the card estimate for retained decisions and previous values. Existing notes starting with `GAP:` can be imported once from that view as medium / other; the source stays intact.

Owners can drag a job to Done without a prior model declaration. The panel includes current open gaps automatically and keeps them visible on the completed card. Resolve pending gap requests and uncovered blockers first.

Models: immediately call `add_gap` for skipped, unread or unverifiable units. Supply projectId, job id (`id`), text, evidence path or URL, reason, importance and measured units if available. At milestones and completion, use `set_job_progress` with percent (integer or null), evidence-based reason and counted units. Explain decreases if the scope grows. Never increase an estimate without evidence. Use `list_gaps` with `status: "open"` and the job ID; pass all open IDs as `gaps` on Done, explicitly `[]` when none. Refresh MCP tools after upgrading. Check **AI permissions** for the two new write permissions, which require review by default.

Unmeasured jobs start without a score. The displayed estimate subtracts 1, 5 or 10 percentage points per open low, medium or high gap. Adjust these per project in **Penalty settings**. Scores are bounded at zero and open gaps cap the result at 99%. Estimates are not probabilities. Closed gaps no longer deduct points. For rollback set `PANEL_GAPS=false` in the backend environment and restart. Stored gap data remains available after re-enabling.

A local job board for an AI chat and its owner. Jobs and decisions live in PostgreSQL. MCP proposes changes. The panel shows the proposal and applies it after approval.

## AI permissions

Use **AI permissions** in the header. **Ask each time** is the default. **Custom** approves checked board actions. **Full** approves board changes, including recoverable deletion. Only **Auto mode** can approve eligible job starts automatically. Grants apply to the specified project regardless of the dashboard view. Existing pending requests still require a decision. Host permissions still apply.

When you approve a new job or idea, the panel opens its destination and animates the card into place. Reduced motion skips the animation.

With the board open, automatic MCP status changes animate on the next refresh (normally within three seconds). A visible card travels from its old position and glows on landing. A card newly visible under a filter or dropped by hand gets just the landing effect. Opening or switching projects does not replay moves.

## Run on Windows

Use Java 21 or newer, Maven, Node with npm and PostgreSQL. Create a database and a user that can create tables in it. Set DB_URL, DB_USER and DB_PASSWORD in an untracked .env.local file at the project root, one KEY=value per line. Use a JDBC PostgreSQL URL. Back up an existing database first. Spring initializes the panel tables and Hibernate updates the job schema on startup.

Double-click start.cmd. The script checks both port owners, builds the backend when needed, copies the executable into .runtime and installs frontend dependencies when missing. A second launch reuses healthy processes. Stop and start to install backend changes. Use stop.cmd to close the panel. PostgreSQL runs separately.

| Component | Local address | What it does |
| --- | --- | --- |
| Vite / React | http://localhost:5173 | Dashboard, job details, approvals and history |
| Spring Boot | http://127.0.0.1:8090/api/health | Checks the application and database revision |
| MCP | http://127.0.0.1:8090/mcp | Streamable HTTP with JSON responses |
| PostgreSQL | Configured by DB_URL | Stores jobs, proposals and snapshots |

## Connect and use

Register once in Codex with `codex mcp add xray-panel --url http://127.0.0.1:8090/mcp`. Use the same URL as a remote MCP entry in OpenCode. Refresh tool discovery in existing chats after an update.

Use **Viewing Project** to pick a board, or **+ New project → Create and open** to start an empty one. The dashboard view is shared across tabs, independent of chat sessions. Other tabs normally catch up within three seconds. Jobs, filters, history and ideas show the chosen project. The approval inbox covers all projects. Project names stay visible so you can switch. This groups work for one owner and does not restrict access by user.

Open **⋯** beside the picker to rename or delete the current project. Check the name and ID before confirming. Deletion opens another project, declines pending requests and revokes execution approvals. Keep at least one project. **⋯ → Deleted projects → Restore and open** brings the same ID, jobs, ideas, history and settings back. Previously running jobs need fresh approval. Deleted names stay reserved until restored and renamed. These controls belong to the owner dashboard, including when AI permissions are Full.

Use **⋯ → Project folders** to group projects by website. For the first folder, enter a name, check projects such as **Reco**, **QA** and **Triage**, then choose **Create folder**. For another folder, choose **New folder**. The project picker and job move menu show the same groups, with ungrouped projects at the end.

- **Edit** changes the folder name or membership. Each project can have one parent folder. Check a project to move it here, or uncheck it to ungroup it. **Save changes** applies everything together. Jobs follow their project automatically. Project IDs, project names, permissions and approvals stay the same.
- **Remove → Remove folder** ungroups its projects and keeps every project and job. A deleted project keeps its folder on restore unless that folder was removed. Empty folders stay available in **Project folders**.

- **Right-click a job** and choose a destination project. You can also focus a card and press **Shift+F10**, or use **Details → Move to project** on a touch screen. Archived cards show the same action beside Restore. The current and deleted projects are excluded. Press **Esc** to cancel. Your view stays on the original project.
- Jobs can move in any status, including Backlog. The ID, status, archive flag, plan, notes, progress and gaps travel together. The destination’s gap penalties determine the displayed estimate. Ideas and linked jobs stay where they are. Moving declines the job’s pending requests and ends its execution approval. Inprogress jobs need fresh approval to resume work. Both projects record the move. To reverse it, move the job back. Only the owner can transfer jobs, even with Full AI permissions.
- Choose **Ideas** in the filter row to see standalone cards. Type an idea and choose **Add idea**. An idea belongs only to the project. It works even with zero jobs. Deleting a job leaves ideas untouched. Matching text within the same project is saved once, ignoring case and surrounding spaces. On upgrade, old idea notes become standalone ideas and pending idea requests become standalone proposals. Historical snapshots stay unchanged.

1. Discuss the plan in chat. Ask the assistant to propose a job.
2. **Approvals · All projects** shows requests from every board. Check the project name and ID in the colored badge and review the proposed content. **Approve** submits immediately with one click. **Decline** asks for confirmation. Decisions apply to the project stored with the request without switching boards. History and undo are local to the project you’re viewing. New requests pulse briefly unless reduced motion is enabled.
3. Click the card or **Zoom in** for the full job. Use **Close** or **Escape** to return to the board.
4. When asking the assistant about a job, give its project and job number. You can name several jobs in one message.
5. Open **Details** to read the plan and notes. Filter by blockers, workarounds, resolved blockers or discoveries. Choose **Finished** to see jobs with status `done`. Job filters count distinct jobs. The Ideas count only includes standalone ideas. Record gaps as blockers. A workaround references a blocker ID on that same job. Only an explicit resolution closes a blocker.
6. Open **History & undo** for approved actions, their before/after snapshots, and undo records. Undo the latest eligible change per job. Undoing a creation removes the job. MCP deletion preserves a recoverable snapshot. Undo is recorded, with no redo. Earlier edits cannot be rolled back over newer changes.
7. **Archive** in Details or the large view removes the job from the board and MCP job lists, declines pending changes to it and keeps its notes and status. Open **Archived → Restore** to return it to the named status.
8. **Delete permanently** is available in Details, the large view and Archived. Confirm the displayed job number and title. This removes the job, its notes, job-specific requests and undo history from the live database. It cannot be undone. Existing backups and standalone ideas are unaffected. MCP Full permission does not include permanent deletion, archive or restore.

## Notifications

The banner covers all projects. Nearby updates share a banner and count. Open **Alerts** for the latest 100 events received since this page opened, labeled by project name and ID. Reduced motion follows your browser setting.

Approvals get an amber banner and a two-note chime. Pending approvals are shown on opening the panel. Switching projects does not replay activity. Choose all sounds, approval requests only, or other updates only, and adjust volume under **Alerts**. These settings are saved in this browser.

Other updates use a locally generated 480 ms low D (147 Hz) with a soft fade. Sound on/off is remembered in this browser. Interact with the panel once to unlock audio. A waiting approval chime plays after that interaction if still pending and sound is on. Unchanged refreshes stay silent.

The dashboard checks for new events about every three seconds, including intermediate changes between refreshes. The server keeps roughly 10,000 recent events. Use History for a project’s change log.

For Windows notifications, enable **Alerts → Desktop alerts** and allow notifications in the browser and Windows. Keep the dashboard open. Desktop alerts show project names, activity and job titles when the tab is hidden or minimized. Browser suspension can delay delivery and Windows Do Not Disturb can hide it. Sound uses the panel controls.

## Backlog

Open **Backlog** beside Archived to add a job with a title and plan. This flat project view has no workflow columns. Open **Move to Planned** to put a card on the board, or **Move to Backlog** on a Planned card to park it again. Both moves retain the ID, plan, notes and blocker history. Ideas remain independent.

For MCP, use `status: "backlog"` in create_job, list_jobs or update_job_status. Parking stops work. Return it with update_job_status and `status: "planned"`.

## Blockers and job status

**Done rule.** Resolve each open blocker or link at least one current Partial or Successful workaround to that specific blocker. Failed attempts and previous outcomes do not count. Done keeps open blockers visible. A pending approval is checked again at approval time. A new uncovered blocker or a downgrade of the last qualifying workaround returns the job to Blocked. Resolving the last blocker returns a blocked job to Inprogress for a fresh completion decision.

Drag a card between **Planned → On pause → Inprogress → Blocked → Done**, or approve a status proposal from MCP. A drop updates the job immediately. A stale board is refreshed instead of overwriting a newer decision. Use History & undo to reverse the latest change.

- **Blockers** shows jobs with an open or resolved blocker. **Workarounds** shows jobs with recorded attempts. **Resolved** shows jobs with at least one resolved blocker, even when another remains open. Combine any job filters to show only jobs matching every selection. Counts show how many jobs match if you add a filter. Click an active filter to remove it or choose All jobs to reset. Filters apply to each job as a whole, even if different blockers on that job meet different conditions. Ideas remain separate.
- Each blocker has its own group on the job card, including its attempts and final resolution. A direct fix can have no attempts. Older outcomes are kept on new corrections. Open **Details** to edit outcomes or resolve a blocker. Set the outcome to **Failed**, **Partial** or **Successful**. Older attempts without an outcome show **Outcome not recorded**.
- **Mark resolved** takes a short explanation. The attempts stay visible. A successful attempt or a status change does not resolve a blocker. A job can stay in Blocked only while it has at least one open blocker. Resolving the last one returns a blocked job to Inprogress in the same history entry. Jobs in other columns keep their status. Startup repairs old blocked jobs with no open blockers, leaving their notes and prior history in place. The dashboard prevents dragging a job without an open blocker into Blocked. A blocked status submitted through MCP without an open blocker falls back to inprogress.

## Integration contract

The board and MCP expose `planned`, `paused` (On pause), `inprogress`, `blocked` and `done`. Older clients may still send `running`. PostgreSQL keeps its original stored value so existing jobs and undo records continue to work.

- `list_projects` returns IDs, names and a dashboard-only `viewing` flag. Ask which project to use when unclear. All calls except `list_projects` and `get_request` require `projectId`. Check the returned project on request lookups. Proposals stay in their original project for approval.
- In Claude Code or Codex, start a message with `Use X-Ray project #1` or `Use X-Ray project "Default Project" for this session`. You can include a task: `Use X-Ray project #1. Check the notes.` or `Use project 1, check the notes.` Short commands accept a numeric ID with or without `#`. Quote a project name when adding a task. Repeat to switch. A rejected switch clears the old choice and explains how to select again. Project work stays blocked until a valid selection.
- OpenCode uses `xray_followup` with `action: "select"` and `projectId`. Preferences are stored per harness and hashed chat ID under `~/.xray-panel/sessions/`, separate from event cursors. They grant no permissions. Multiple chats may choose the same project. MCP-only clients must retain the choice in their own chat context; a transport connection may serve several chats.
- `create_project` takes a name. Approve it in the global inbox and use get_request to read createdProjectId. Creation through MCP keeps the current board open. `list_ideas` reads a project's ideas. `add_idea` proposes text without any job. Never create a job for an idea.
- Other direct reads are list_jobs and get_request. Request status is pending, approved or rejected. A successful create request receives a job ID upon approval.
- `get_events({"projectId":1})` returns a starting cursor without old messages. Pass `{"projectId":1,"after":cursor}` for up to 50 later events in order; use `after:0` to replay retained events. Keep a separate cursor for each project and consumer. Advance it only after delivery. Event IDs can have gaps. A permanent job deletion erases that job's events.
- OpenCode checks the session project when it prepares context. Notices are informational and do not wake idle chats. Old watch configuration is ignored.
- create_job, edit_job, delete_job, update_job_status and add_job_note queue proposals. Use get_request with the returned requestId. Do not repeat a pending change. For title or plan edits send the current `planRevision` from `get_job_activity` or the job's `activity` in `list_jobs`. Missing revisions require owner review even with Full permission. The panel rejects stale edits and completions against a superseded plan. Undo restores the preceding values. Requests are single-use and require the original project, job and any referenced note. A deletion needs a fresh proposal if the job changed.
- On start, reconnect, conflict or context reset, read `get_job_activity({projectId,id})`. It returns the current plan, public activity, plan history, blockers, gaps when enabled and the newest 30 events. For older events pass the `before` cursor. Check `check_execution` separately. `GET /api/jobs/{id}/activity?projectId=N` serves the dashboard for the viewed project only. The board includes a compact `activity` map keyed by job ID.
- On an initialized MCP connection, call `report_job_activity` with `projectId`, `id`, the latest activity `revision`, a new lowercase UUID `eventId`, `kind` (`step`, `milestone` or `failure`), `step` and `next`. A milestone requires `completed` and `evidence`. Use short single lines of up to 180 characters each, or 300 for evidence. Use `reportedAt` for a delayed report (ISO timestamp). Never include secrets, prompts, raw commands, output or internal reasoning. The server checks common sensitive formats; the sender must also review the text.
- A valid step, milestone or failure returns an `approved` receipt with `activityRevision` immediately. The saved `report_job_activity` permission controls only connector reports (`tool` and `toolFailure`). Progress estimates and other board changes still follow their own permissions.
- If delivery is uncertain, retry the **identical** payload including `eventId`. A replay returns the original receipt. A report pending from an earlier version still needs an owner decision; check it with `get_request`. A competing update invalidates the old revision. Reread the job, reconcile what changed and send a fresh report only if appropriate. Supply `revision` on `set_job_progress` to guard estimates too. Connection labels identify a connection, not an authenticated person. Reinitialize an expired connection after HTTP 404.
- OpenCode: use `xray_followup` with `action: "report"`, `projectId`, `jobId` and `report` containing the report fields above except `projectId` and `id`. This sends MCP reports over the connector's separate connection for this chat. Category updates carry only an action category and reporting metadata. The OpenCode wrapper can report immediate tool errors. CLI hooks see requests before execution; report the actual outcome explicitly. Use separate MCP connections when distinct labels are needed in other clients.
- add_job_note accepts id, kind and text. Kinds are blocker, workaround, unfinished, discovery and missing. Workarounds require a string blockerId from the job's notes and an outcome.
- `add_blocker(id,text)`, `add_workaround(id,blockerId,text,outcome)`, `update_workaround(id,workaroundId,outcome)` and `resolve_blocker(id,blockerId,resolution)` propose changes. Use job IDs for id and string note IDs from list_jobs for blockerId and workaroundId. Outcomes are failed, partial or successful. Use resolvedAt and resolution to identify closed blockers. Approve each proposal before using its note ID.
- The owner UI posts to /api/jobs/{id}/action with projectId, current board revision and action (including update_job_status, edit_job with plan and planRevision, resolve_blocker or update_workaround). Browser-only changes use the same validation and undo history as approved proposals.
- GET /api/board returns revision, projectId, projects, folders, ideas, jobs and pending requests. GET /api/board?since=N returns 204 when unchanged. A changed board still returns the complete snapshot. History loads separately in pages of 30 using GET /api/history?projectId=N. Reload older tabs after upgrading.
- Each folder has `id`, `name` and `projectIds`, including any deleted members. The dashboard sends `create`, `update` or `remove` to POST /api/project/folder with the viewed `projectId` and board `revision`. Updates and removals require `folderId` and `confirmName`. Creation and update require a unique name and the entire list of active member IDs. A stale board or unavailable project returns 409 and rolls back the whole change. MCP keeps its flat `list_projects` response and has no folder controls.
- Browser writes require a permitted local Origin and X-Panel-Action header. A stale job action returns 409. After upgrading, decline any pending **Retired action** requests. Older database snapshots are preserved.
- Each initialized MCP client receives a session ID. History displays the supplied client name and a short session identifier, or an unknown label when unavailable. These are self-reported, not authenticated model identities. No approval tool is exposed through MCP.
- This is a trusted single-user localhost application. Origin and header checks separate browser actions from MCP operations. They cannot authenticate a human against an arbitrary local program that can send HTTP headers. Do not forward the service publicly. Plans and historical snapshots remain in the database even after a job is removed.
- Plan versions are recovered from available snapshots. If the original snapshot is missing, the first available version is labeled **Earliest recorded plan**. Activity begins with the first recorded event after the upgrade.

## Tests

Install connector dependencies with `npm ci --ignore-scripts` in governance. Run `node --test "tests/*.test.mjs"` and `powershell -NoProfile -File tests/lifecycle.ps1` from the root. In frontend run `npm ci`, `npm run lint` and `npm run build`. With Python Playwright and Chromium available, run `python tests/notifications.py` from the root to check the built UI against synthetic data. The browser suites launch Chromium with `--mute-audio`. The notification test also disconnects audio output while measuring the waveform.

The backend tests are opt-in. They need a **disposable** PostgreSQL server listening only on 127.0.0.1 port 55948, database xray_panel_test, user paneltest, password test-only, with permission to create a fresh schema. Each run uses its own generated schema. Keep the test server separate from production. In PowerShell set the following for the current shell and run from backend.

```powershell
$env:PANEL_TEST_POSTGRES = '1'
$env:PANEL_BROWSER_TEST = '1'
mvn test
```

The browser tests need Python Playwright and Chromium. They use a visible window, built frontend assets and the random-port Spring test application. Playwright intercepts the test page's API requests and forwards them to this test instance. `PanelTest#syntheticZoomBrowser` checks both ways of opening a busy job at normal zoom, keyboard access, drafts, scrolling and actions. The live no-write check is separate. Stop the disposable database after testing.

## Recovery

Keep database backups outside version control. To return to the original version, stop the panel, preserve current data, then use the original source at d51e252 in a separate checkout with a separate database restored from a pre-update dump. Do not restore over current data. Remove the Codex registration only if desired with `codex mcp remove xray-panel`.

## AI Governance and Codex notices

Start the panel before using the connectors. Open **AI Governance** in the header. This is separate from automatic MCP approvals under **AI permissions**. Permission saves use the project's permissionRevision. Changing a card keeps an open permission dialog valid.

**AI permissions → Auto mode** defaults to off. When enabled it approves explicit Inprogress requests in that project for new jobs or unblocked planned jobs without previous starts or stops. Existing requests and resumes still need review. Turning it off affects future approvals. Pause or revoke to stop current work.

1. Set global rules and save. Use **This project** for individual overrides. Global instructions are followed by project instructions. Keep secrets out of both because connected models may receive them.
2. **Revising a Planned card:** confirm the project and job with `list_jobs`, then call `edit_job({projectId, id, planRevision, title, plan})` directly for the requested fields. Read `planRevision` from `job.activity`. Omit unchanged fields. Keep the job Planned. `check_execution(action: "edit")` checks file edits and is expected to deny them here. Verify `get_request` using the returned request ID. Wait on pending without resubmitting; stop on rejection. After approval read back the fields and status with `list_jobs`. Even an automatically approved edit grants no execution rights. Editing an Inprogress job revokes its existing execution approval.

   **Executing work:** Request Inprogress using `create_job` or `update_job_status` with an explicit `projectId`. Verify the request, title, plan and `check_execution({projectId,jobId,action})`. The job must be approved and running. A visible Inprogress card alone is insufficient. The chat never needs a code.
3. In OpenCode use `xray_action` with `projectId`, `jobId`, `tool` and `input` for one job operation. Host tool checks still run. CLI hooks accept `XRAY_PROJECT_ID` and `XRAY_JOB_ID` in the invocation environment. Strict mode applies the session project's restrictions to unscoped calls. A supplied job always requires current approval and must match any session choice.
4. Switching boards does not change job permissions. Pause, completion, blocking, parking, archiving, deletion, scope changes and **Revoke** stop authorization. To restart, request Inprogress again. Hooks cannot cancel work already running or determine intent.
5. For MCP Done requests include verify and discoveries strings unless disabled. Describe the actual checks and gaps. Explicitly say None when appropriate. Completion notes preserve the report. They do not count as new discoveries. Manual owner moves remain independent.
6. Codex receives notices during UserPromptSubmit and supported PreToolUse checks. The first check starts at the current cursor. Subsequent checks replay missed notices in batches of 12. A failed feed request keeps the cursor.
7. If the panel is down the connector denies non-read actions. Start X-Ray manually with start.cmd to recover. Hooks are cooperative integration points, not a security boundary.

### Connector deployment

Copy the governance modules, package.json and package-lock.json to a stable private directory. Run `npm ci --ignore-scripts` there. Register that directory in OpenCode plugins. Reload OpenCode and refresh MCP tools. For CLI hooks register `node "ABSOLUTE_PATH/hook.mjs" codex` or `node "ABSOLUTE_PATH/hook.mjs" claude` on UserPromptSubmit and PreToolUse.

For rollback stop the verified backend, restore the previous JAR, frontend and matching connector together and restart both hosts. Old chat records are archived as legacy_chat_history. The prior version starts with empty links; review permissions again rather than reactivating stale records. Keep newer job data.

The hooks send project ID, job ID and action category to check_execution. Local notification cursors and policy fingerprints never authorize work.

Run `npm ci --ignore-scripts` in governance, then `node --test tests/*.test.mjs` from the repository root and the PostgreSQL browser suite described above. The browser test uses a disposable schema and a Node hook against the random-port test server. It tests job approval, event delivery, no replay and revocation.

### Verify the local Code tab in Claude Desktop

Local Code uses Claude Code user settings. Register the panel once with `claude mcp add --scope user --transport http xray_panel http://127.0.0.1:8090/mcp`. Check with `claude mcp get xray_panel`. Open a fresh local Code session. To undo the registration, use `claude mcp remove --scope user xray_panel`. Chat, Cowork and remote sessions are outside this test.

For the optional Windows integration test, set XRAY_CLAUDE_EXE to the absolute path of the Claude Code engine shipped with Desktop (not the GUI executable). Set PANEL_CLAUDE_TEST=1 and PANEL_TEST_POSTGRES=1 with the disposable test database above. Run `mvn "-Dtest=PanelTest#nativeClaudeEnforcesLifecycle" test` from backend. It runs the real Write tool with temporary user settings and a local synthetic model response. The same session ID is used for approval, pause, resume, outage and revocation. The test does not open a Desktop chat.
