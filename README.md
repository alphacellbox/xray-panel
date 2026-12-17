# X-Ray Panel

A local job board for an AI chat and its owner. Jobs and decisions live in PostgreSQL. MCP proposes changes. The panel shows the proposal and applies it after approval.

## AI permissions

Use **AI permissions** in the header. **Ask each time** is the default. **Custom** automatically approves only checked actions. **Full** automatically approves every supported panel MCP write, including recoverable deletion. Save **Ask each time** to revoke. Grants apply to all connected MCP clients while that project is active. Existing pending requests still require a decision. These settings do not control shell commands, files or other tools.

When you approve a new job or idea, the panel opens its destination and animates the card into place. Reduced motion skips the animation.

With the board open, automatic MCP status changes animate on the next refresh (normally within three seconds). A visible card travels from its old position and glows on landing. A card newly visible under a filter or dropped by hand gets just the landing effect. Opening or switching projects does not replay moves.

## Run on Windows

Use Java 21 or newer, Maven, Node with npm and PostgreSQL. Create a database and a user that can create tables in it. Set DB_URL, DB_USER and DB_PASSWORD in an untracked .env.local file at the project root, one KEY=value per line. Use a JDBC PostgreSQL URL. Back up an existing database first. Spring initializes the panel tables and Hibernate updates the job schema on startup.

Double-click start.cmd. The script checks both port owners, builds the backend when needed, copies the executable into .runtime and installs frontend dependencies when missing. A second launch reuses healthy processes. Stop and start to install backend changes. Use stop.cmd to close the panel. PostgreSQL runs separately.

| Component | Local address | What it does |
| --- | --- | --- |
| Vite / React | http://localhost:5173 | Dashboard, selections, approvals and history |
| Spring Boot | http://127.0.0.1:8090/api/health | Checks the application and database revision |
| MCP | http://127.0.0.1:8090/mcp | Streamable HTTP with JSON responses |
| PostgreSQL | Configured by DB_URL | Stores jobs, selection, proposals and snapshots |

## Connect and use

Register once in Codex with `codex mcp add xray-panel --url http://127.0.0.1:8090/mcp`. Use the same URL as a remote MCP entry in OpenCode. Refresh tool discovery in existing chats after an update.

Use **Project** to pick a board, or **+ New project → Create and open** to start an empty one. The active project is shared across tabs and the default for chat. Other tabs normally catch up within three seconds. Jobs, checkboxes, filters, approvals, history and ideas show the chosen project. Project names stay visible so you can switch. This groups work for one owner and does not restrict access by user.

- Existing jobs and their selections start in **Default Project**. Jobs stay in the project where they were created. Older move records remain visible as read-only history.
- Choose **Ideas** in the filter row to see standalone cards. Type an idea and choose **Add idea**. An idea belongs only to the project. It works even with zero jobs. Deleting a job leaves ideas untouched. Matching text within the same project is saved once, ignoring case and surrounding spaces. On upgrade, old idea notes become standalone ideas and pending idea requests become standalone proposals. Historical snapshots stay unchanged.

1. Discuss the plan in chat. Ask the assistant to propose a job.
2. Expand the pending request in the panel. Check the client label, target, and proposed content. Approve or decline. When two edits change the same field, the last one you approve wins. A pending request changes no job.
3. Select cards or all visible cards in a column. Other filtered-out selections are preserved. Wait for **Synced**. If another tab saved first, inspect its choices and choose again.
4. Ask the assistant to read your selected jobs. Selection is shared by all clients of this installation.
5. Open **Details** to read the plan and notes. Filter by blockers, workarounds, resolved blockers or discoveries. Choose **Finished** to see jobs with status `done`. Job filters count distinct jobs. The Ideas count only includes standalone ideas. Record gaps as blockers. A workaround references a blocker ID on that same job. Only an explicit resolution closes a blocker.
6. Open **History & undo** for approved actions, their before/after snapshots, and undo records. Undo the latest eligible change per job. Undoing a creation removes the job. MCP deletion preserves a recoverable snapshot. Undoing that deletion only restores the old checkmark if selection has not changed. Undo is recorded, with no redo. Earlier edits cannot be rolled back over newer changes.
7. **Details → Archive** removes the job from the board, selection and MCP job lists, declines pending changes to it and keeps its notes and status. Open **Archived → Restore** to return it to the named status without selecting it.
8. **Delete permanently** is available in Details and Archived. Confirm the displayed job number and title. This removes the job, its notes, job-specific requests and undo history from the live database. It cannot be undone. Existing backups and standalone ideas are unaffected. MCP Full permission does not include permanent deletion, archive or restore.

## Notifications

The top banner shows confirmed changes to jobs, selections, ideas, requests and project state, plus connection problems. Nearby changes share one banner and a count. It dismisses automatically or with ×. Reduced motion follows the browser setting.

Approvals get an amber banner and a soft, rising two-note chime (460 ms). This includes requests waiting when you open the panel or switch projects. Requests arriving together share a single chime. A recent tone delays the approval sound until the 500 ms gap has passed. Returning to a tab shows a reminder for approvals that arrived in the background and still need attention.

Other updates use a locally generated 480 ms low D (147 Hz) with a soft fade. Checkbox changes use 40% of normal gain. Sound on/off is remembered in this browser. Interact with the panel once to unlock audio. A waiting approval chime plays after that interaction if still pending and sound is on. Unchanged refreshes stay silent.

The panel compares active project snapshots about every three seconds. Changes that cancel each other between refreshes may not appear. These banners are transient and do not replace History.

## Backlog

Open **Backlog** beside Archived to add a job with a title and plan. This flat project view has no workflow columns. Open **Move to Planned** to put a card on the board, or **Move to Backlog** on a Planned card to park it again. Both moves retain the ID, selection, plan, notes and blocker history. Ideas remain independent.

For MCP, use `status: "backlog"` in create_job, list_jobs or update_job_status. This value marks the storage location outside the five workflow stages. Omit the session when parking a job. Parking revokes its execution link. Return it with update_job_status and `status: "planned"`. Execution still needs a separate authorized link.

## Blockers and job status

**Done rule.** Resolve each open blocker or link at least one current Partial or Successful workaround to that specific blocker. Failed attempts and previous outcomes do not count. Done keeps open blockers visible. A pending approval is checked again at approval time. A new uncovered blocker or a downgrade of the last qualifying workaround returns the job to Blocked. Resolving the last blocker returns a blocked job to Inprogress for a fresh completion decision.

Drag a card between **Planned → On pause → Inprogress → Blocked → Done**, or approve a status proposal from MCP. A drop updates the job immediately and preserves the checkmark. A stale board is refreshed instead of overwriting a newer decision. Use History & undo to reverse the latest change.

- **Blockers** shows jobs with an open or resolved blocker. **Workarounds** shows jobs with recorded attempts. **Resolved** shows jobs with at least one resolved blocker, even when another remains open. Combine any job filters to show only jobs matching every selection. Counts show how many jobs match if you add a filter. Click an active filter to remove it or choose All jobs to reset. Filters apply to each job as a whole, even if different blockers on that job meet different conditions. Ideas remain separate.
- Each blocker has its own group on the job card, including its attempts and final resolution. A direct fix can have no attempts. Older outcomes are kept on new corrections. Open **Details** to edit outcomes or resolve a blocker. Set the outcome to **Failed**, **Partial** or **Successful**. Older attempts without an outcome show **Outcome not recorded**.
- **Mark resolved** takes a short explanation. The attempts stay visible. A successful attempt or a status change does not resolve a blocker. A job can stay in Blocked only while it has at least one open blocker. Resolving the last one returns a blocked job to Inprogress in the same history entry. Jobs in other columns keep their status. Startup repairs old blocked jobs with no open blockers, leaving their notes and prior history in place. The dashboard prevents dragging a job without an open blocker into Blocked. A blocked status submitted through MCP without an open blocker falls back to inprogress.

## Integration contract

The board and MCP expose `planned`, `paused` (On pause), `inprogress`, `blocked` and `done`. Older clients may still send `running`. PostgreSQL keeps its original stored value so existing jobs and undo records continue to work.

- Call `list_projects` for project IDs, names and the active flag. To keep a chat on one project even when someone switches the board, pass the numeric `projectId` explicitly. For example, call `create_job` with `{"projectId":2,"title":"Check formatting","plan":"Read the draft."}` after verifying that ID. Without a project ID the server uses the active project at request time. Proposals stay in their original project for approval.
- `create_project` takes a name. Approve it in the current board and use get_request to read createdProjectId. Creation through MCP keeps the current board open. `list_ideas` reads a project’s ideas. `add_idea` proposes text without any job. Never create a job for an idea.
- Other direct reads are list_jobs, get_selected_jobs and get_request. Request status is pending, approved or rejected. A successful create request receives a job ID upon approval.
- `get_events({"projectId":1})` returns a starting cursor without old messages. Pass `{"projectId":1,"after":cursor}` for up to 50 later events in order; use `after:0` to replay retained events. Keep a separate cursor for each project and consumer. Advance it only after delivery. Event IDs can have gaps. A permanent job deletion erases that job's events.
- The OpenCode plugin reads this feed every 15 seconds after the configured chat becomes active. Owner moves, status undo, explicit reviews and AI permission changes notify the chat. Automatic MCP changes do not echo back. An event is informational, not authorization. Only `get_events` runs in the timer; general Code Mode stays subject to enforcement. To switch from the old automation, pause it first. Put `watch.json` beside the installed plugin with `session` (the hook code), `projectId` and `start` (the last delivered cursor), then reload OpenCode. The cursor in `~/.xray-panel/sessions/<session>-<projectId>-events.json` advances after accepted delivery. Remove the config and reload to stop. For rollback, start a single automation from the latest cursor to avoid repeating notices.
- create_job, edit_job, delete_job, update_job_status, clear_selection and add_job_note queue proposals. Each response includes a requestId. Use get_request with that id. Do not repeat a pending change. Edits apply to the current job in approval order, even if submitted earlier. A later approval replaces only the fields it changes. Undo restores the immediately preceding values. Requests are single-use and require the original project, job and any referenced note. A deletion still requires a fresh proposal if the job changed.
- add_job_note accepts id, kind and text. Kinds are blocker, workaround, unfinished, discovery and missing. Workarounds require a string blockerId from the job's notes and an outcome.
- `add_blocker(id,text)`, `add_workaround(id,blockerId,text,outcome)`, `update_workaround(id,workaroundId,outcome)` and `resolve_blocker(id,blockerId,resolution)` propose changes. Use job IDs for id and string note IDs from list_jobs for blockerId and workaroundId. Outcomes are failed, partial or successful. Use resolvedAt and resolution to identify closed blockers. Approve each proposal before using its note ID.
- The owner UI posts to /api/jobs/{id}/action with projectId, current board revision and action (update_job_status, resolve_blocker or update_workaround). Browser-only changes use the same validation and undo history as approved proposals.
- GET /api/board returns revision, version, projectId, projects, ideas, jobs and pending requests. GET /api/board?since=N returns 204 when unchanged. A changed board still returns the complete snapshot. History loads separately in pages of 30 using GET /api/history?projectId=N. Reload older tabs after upgrading.
- PUT /api/selection requires projectId, ids and version from the latest board. A stale version returns 409. A single transaction locks the panel state row. Browser writes require a permitted local Origin and X-Panel-Action header. The previous unversioned selection write is intentionally rejected.
- Each initialized MCP client receives a session ID. History displays the supplied client name and a short session identifier, or an unknown label when unavailable. These are self-reported, not authenticated model identities. No approval tool is exposed through MCP.
- This is a trusted single-user localhost application. Origin and header checks separate browser actions from MCP operations. They cannot authenticate a human against an arbitrary local program that can send HTTP headers. Do not forward the service publicly. Plans and historical snapshots remain in the database even after a job is removed.
- Existing jobs have no reconstructed history. History begins with the first approved change after the update.

## Tests

Run `node --test tests/selection.test.mjs tests/notices.test.mjs tests/filters.test.mjs` and `powershell -NoProfile -File tests/lifecycle.ps1` from the root. In frontend run `npm ci`, `npm run lint` and `npm run build`. With Python Playwright and Chromium available, run `python tests/notifications.py` from the root to check the built UI against synthetic data. Both browser suites launch Chromium with `--mute-audio`. The notification test also disconnects audio output while measuring the waveform.

The backend tests are opt-in. They need a **disposable** PostgreSQL server listening only on 127.0.0.1 port 55948, database xray_panel_test, user paneltest, password test-only, with permission to create a fresh schema. Each run uses its own generated schema. Keep the test server separate from production. In PowerShell set the following for the current shell and run from backend.

```powershell
$env:PANEL_TEST_POSTGRES = '1'
$env:PANEL_BROWSER_TEST = '1'
mvn test
```

The browser test needs Python Playwright and Chromium. It uses a visible window, built frontend assets and the random-port Spring test application. Playwright intercepts the test page's API requests and forwards them to this test instance. The live no-write check is separate. Stop the disposable database after testing.

## Recovery

Keep database backups outside version control. To return to the original version, stop the panel, preserve current data, then use the original source at d51e252 in a separate checkout with a separate database restored from a pre-update dump. Do not restore over current data. Remove the Codex registration only if desired with `codex mcp remove xray-panel`.

## AI Governance and Codex notices

Start the panel before using the connectors. Open **AI Governance** in the header. This is separate from automatic MCP approvals under **AI permissions**. Permission saves use the project's permissionRevision. Changing a card or selection no longer invalidates an open permission dialog.

1. Set global rules and save. Use **This project** for individual overrides. Global instructions are followed by project instructions. Keep secrets out of both because connected models may receive them.
2. The default leaves unlinked sessions unmanaged. To govern every supported tool call, enable **Require job links for unlinked sessions**. Inspect, edit, command and delegation settings govern what requires a job in strict mode. Other unknown actions require one. Discussion stays available. X-Ray MCP operations keep the panel's own approval process.
3. For a new job the agent sends its hook session code with create_job. For an existing job it sends update_job_status with status inprogress, the session code, job ID and projectId. Approve the “+ link session” card after checking the code matches the requesting chat. This links the session in the same transaction as the approval. Full and Custom never approve these grants automatically. A request without a session code remains a board-only change. Older clients may need a tool refresh. Manual linking remains in **Sessions**. The code identifies a session, it is not a credential. A changed job or binding invalidates stale link requests.
4. Switching away from a project prevents work on its linked jobs. Pause suspends the link. Move the same job back to Inprogress to resume it without entering a code. Moving a linked job to Planned also keeps it suspended. Blocking, archiving, deleting, completing, changing scope or pressing Revoke removes authorization. Resuming cannot undo a revocation. The connector checks each supported operation. It cannot cancel a command already running, verify the purpose of a command, or guarantee a host invokes the hook.
5. For MCP Done requests include verify and discoveries strings unless disabled. Describe the actual checks and gaps. Explicitly say None when appropriate. Completion notes preserve the report. They do not count as new discoveries. Manual owner moves remain independent.
6. Codex receives project notices during UserPromptSubmit and supported PreToolUse checks. The first check starts at the current cursor. Subsequent checks replay missed notices in batches of 12 per session/project. A failed feed request keeps the cursor. The cursor records handoff to the hook, not proof that a human saw it. No idle model call runs. Existing OpenCode polling stays separate. Automatic changes that the feed suppresses are still absent.
7. If the panel is down the connector denies non-read actions, even for unlinked sessions. Start X-Ray manually with start.cmd to recover. Read-only and panel tools remain available. Hooks are cooperative integration points, not a security boundary. Keep host restrictions and working instructions in place.

### Connector deployment

Copy the four files in governance/ together into a stable private directory outside the working tree. Register that directory in OpenCode plugins. In Codex user hooks.json and Claude Code settings.json, merge command handlers under hooks.UserPromptSubmit and hooks.PreToolUse. Run node "ABSOLUTE_PATH/hook.mjs" codex or node "ABSOLUTE_PATH/hook.mjs" claude with an eight-second timeout. Review Codex hooks using /hooks. Start a fresh session after registration. Never enable the old approval-gate prototype alongside these connectors.

To roll back, remove only these handlers and this plugin directory entry, or restore the backed-up configuration if unchanged since setup. Restart the relevant host. Server rollback requires the prior jar and frontend version. The extra PostgreSQL columns and tables are additive. Keep newer data and avoid restoring an old database over an active board.

The hooks send only the hashed session code and action category to check_execution. Codex also sends a numeric cursor and project to get_events. Clients store cursors and the policy fingerprint under ~/.xray-panel/sessions. The session code is a routing identifier, not an authentication credential. No new external model calls are needed to poll. The owner UI is for trusted local use.

Run node --test tests/*.test.mjs and the PostgreSQL browser suite described above. The browser test uses a disposable schema and a Node hook against the random-port test server. It tests session linking, event delivery, no replay and revocation.

### Verify the local Code tab in Claude Desktop

Local Code uses Claude Code user settings. Register the panel once with `claude mcp add --scope user --transport http xray_panel http://127.0.0.1:8090/mcp`. Check with `claude mcp get xray_panel`. Open a fresh local Code session. To undo the registration, use `claude mcp remove --scope user xray_panel`. Chat, Cowork and remote sessions are outside this test.

For the optional Windows integration test, set XRAY_CLAUDE_EXE to the absolute path of the Claude Code engine shipped with Desktop (not the GUI executable). Set PANEL_CLAUDE_TEST=1 and PANEL_TEST_POSTGRES=1 with the disposable test database above. Run `mvn "-Dtest=PanelTest#nativeClaudeEnforcesLifecycle" test` from backend. It runs the real Write tool with temporary user settings and a local synthetic model response. The same session ID is used for approval, pause, resume, outage and revocation. The test does not open a Desktop chat.
