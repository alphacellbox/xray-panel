<h1 align="center">X-Ray Panel</h1>

<p align="center">
  <strong>Your coding agent says “done.” What did it actually check?</strong><br>
  Review your agent’s plans, test results, and skipped checks on one local board.
</p>

<p align="center">
  <a href="#run-on-windows"><strong>Run on Windows →</strong></a> &nbsp;·&nbsp; Works with Codex, OpenCode, and other MCP clients
</p>

<picture>
  <source media="(max-width: 960px)" srcset="docs/images/board-mobile.png">
  <img src="docs/images/board.png" alt="X-Ray Panel shows the mobile checkout fix in Done with one open gap: Safari is untested.">
</picture>

**Done, with one open gap.** In this sample project, checkout passed in Chrome and Firefox. Nobody tested Safari.

## Try it in chat

> Use X-Ray Panel to propose a Safari test on iPhone. Show me whether the keyboard hides the Pay button at checkout. Stop before payment.

<picture>
  <source media="(max-width: 960px)" srcset="docs/images/approval-mobile.png">
  <img src="docs/images/approval.png" alt="The agent proposes a screenshot of the Pay button before payment. The request has Approve and Reject buttons.">
</picture>

With **Ask each time**, review the plan and choose **Approve** or **Reject**.

## Run on Windows

[Download the ZIP](https://github.com/alphacellbox/xray-panel/archive/refs/heads/main.zip) and extract it. You’ll need JDK 21+, Maven, Node.js 22.12+ with npm, and PostgreSQL.

<details>
<summary><strong>1. Connect your database</strong></summary>

Create an empty PostgreSQL database named `xray_panel`. Save the following as `.env.local` beside `start.cmd`, using the database owner’s login:

```dotenv
DB_URL=jdbc:postgresql://localhost:5432/xray_panel
DB_USER=your_username
DB_PASSWORD=your_password
```

</details>

<details>
<summary><strong>2. Start the board and connect your agent</strong></summary>

Double-click `start.cmd`. The board opens at `http://localhost:5173`. Keep it local: anyone who can reach it has owner access.

**Codex CLI**

```sh
codex mcp add xray-panel --url http://127.0.0.1:8090/mcp
```

**OpenCode or another HTTP MCP client:** add `http://127.0.0.1:8090/mcp` as a remote server.

Start a new chat and use the prompt above. If asked, give your agent the number under **Viewing Project**. Use `stop.cmd` to shut down the panel.

</details>
