# X-Ray Panel

A local job board for an AI chat and its owner. Jobs and decisions live in PostgreSQL. MCP proposes changes. The panel shows the proposal and applies it after approval. It does not install OpenCode tool hooks.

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
5. Open **Details** to read the plan and notes. Filter by blockers, workarounds, resolved blockers, coverage discoveries or missing evidence. Choose **Finished** beside **Missing** to see jobs with status `done`. Job filters count distinct jobs. The Ideas count only includes standalone ideas. A workaround references a blocker ID on that same job. Notes are observations, not a claim that a blocker is resolved.
6. Open **History & undo** for approved actions, their before/after snapshots, and undo records. Undo the latest eligible change per job. Undoing a creation removes the job. Deletion preserves a recoverable snapshot. A restored job only regains its old checkmark if the selection has not changed in the meantime. Undo is recorded, with no redo. Earlier edits cannot be rolled back over newer changes.

## Notifications

The top banner shows confirmed changes to jobs, selections, ideas, requests and project state, plus connection problems. Nearby changes share one banner and a count. It dismisses automatically or with ×. Reduced motion follows the browser setting.

Approvals get an amber banner and a soft, rising two-note chime (460 ms). This includes requests waiting when you open the panel or switch projects. Requests arriving together share a single chime. A recent wave delays the approval sound until the 500 ms gap has passed. Returning to a tab shows a reminder for approvals that arrived in the background and still need attention.

Other updates use a locally generated 480 ms ocean wave. Checkbox changes use 40% of normal gain. Sound on/off is remembered in this browser. Interact with the panel once to unlock audio. A waiting approval chime plays after that interaction if still pending and sound is on. Unchanged refreshes stay silent.

The panel compares active project snapshots about every three seconds. Changes that cancel each other between refreshes may not appear. These banners are transient and do not replace History.

## Blockers and job status

Drag a card between **Planned → On pause → Inprogress → Blocked → Done** or change Status under Details. A drop updates the job immediately and preserves the checkmark. A stale board is refreshed instead of overwriting a newer decision. Use History & undo to reverse the latest change.

- **Blockers** shows jobs with an open or resolved blocker. **Workarounds** shows jobs with recorded attempts. **Resolved** shows jobs with at least one resolved blocker, even when another remains open. Combine any job filters to show only jobs matching every selection. Counts show how many jobs match if you add a filter. Click an active filter to remove it or choose All jobs to reset. Filters apply to each job as a whole, even if different blockers on that job meet different conditions. Ideas remain separate.
- Each blocker has its own group on the job card, including its attempts and final resolution. A direct fix can have no attempts. Older outcomes are kept on new corrections. Open **Details** to edit outcomes or resolve a blocker. Set the outcome to **Failed**, **Partial** or **Successful**. Older attempts without an outcome show **Outcome not recorded**.
- **Mark resolved** takes a short explanation. The attempts stay visible. A successful attempt or a status change does not resolve a blocker. A job can stay in Blocked only while it has at least one open blocker. Resolving the last one returns a blocked job to Inprogress in the same history entry. Jobs in other columns keep their status. Startup repairs old blocked jobs with no open blockers, leaving their notes and prior history in place. The dashboard prevents dragging a job without an open blocker into Blocked. A blocked status submitted through MCP without an open blocker falls back to inprogress.

## Integration contract

The board and MCP expose `planned`, `paused` (On pause), `inprogress`, `blocked` and `done`. Older clients may still send `running`. PostgreSQL keeps its original stored value so existing jobs and undo records continue to work.

- Call `list_projects` for project IDs, names and the active flag. To keep a chat on one project even when someone switches the board, pass the numeric `projectId` explicitly. For example, call `create_job` with `{"projectId":2,"title":"Check formatting","plan":"Read the draft."}` after verifying that ID. Without a project ID the server uses the active project at request time. Proposals stay in their original project for approval.
- `create_project` takes a name. Approve it in the current board and use get_request to read createdProjectId. Creation through MCP keeps the current board open. `list_ideas` reads a project’s ideas. `add_idea` proposes text without any job. Never create a job for an idea.
- Other direct reads are list_jobs, get_selected_jobs and get_request. Request status is pending, approved or rejected. A successful create request receives a job ID upon approval.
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

Run `node --test tests/selection.test.mjs tests/notices.test.mjs tests/filters.test.mjs` and `powershell -NoProfile -File tests/lifecycle.ps1` from the root. In frontend run `npm ci`, `npm run lint` and `npm run build`. With Python Playwright and Chromium available, run `python tests/notifications.py` from the root to check the built UI against synthetic data. The test disconnects audio output while measuring the waveform.

The backend tests are opt-in. They need a **disposable** PostgreSQL server listening only on 127.0.0.1 port 55948, database xray_panel_test, user paneltest, password test-only, with permission to create a fresh schema. Each run uses its own generated schema. Keep the test server separate from production. In PowerShell set the following for the current shell and run from backend.

```powershell
$env:PANEL_TEST_POSTGRES = '1'
$env:PANEL_BROWSER_TEST = '1'
mvn test
```

The browser test needs Python Playwright and Chromium. It uses a visible window, built frontend assets and the random-port Spring test application. Playwright intercepts the test page's API requests and forwards them to this test instance. The live no-write check is separate. Stop the disposable database after testing.

## Recovery

Keep database backups outside version control. To return to the original version, stop the panel, preserve current data, then use the original source at d51e252 in a separate checkout with a separate database restored from a pre-update dump. Do not restore over current data. Remove the Codex registration only if desired with `codex mcp remove xray-panel`.
