# qits-agents-service

The **control plane of a project's long-running agents** (epic qits-2518). A project declares its
agents in a YAML file of this service, `domain/src/main/resources/agents/<projectslug>.yml` (see
[The roster files](#the-roster-files)), and this service turns each declaration into a row: which generation of it should run, what the
runtime last reported, the agent's credential, the items it holds and the turns waiting for it.

It runs no agent itself: its runtime (`eu.wohlben.qits.agents.runtime`, qits-2519, below) leases a
container per RUNNING agent from qits-system, and the daemon in it reads its `launch`, writes its
`report` and takes its turns; qits-2520's CLI asks `GET /me` who the caller is. The
design pages are on the epic's dossier (`design-and-boundaries`,
`qits-agents-service-skeleton-tables-and-doors`).

The application is `qits-agents`, image `qits/qits-agents`, served at
`https://agents.qits.<domain>/agents`: the API under `/agents/api`, health and the API document
under `/agents/q`. The deployment is `exposure: private`, because it calls qits-projects, which is
private (qits-1980). The service serves its own host, with its own TLS and its own credential check.
Every door takes a bearer.
It reaches qits-projects only through the `--dns` qits-deployments hands a private service
(qits-dns's VIP): a task created without one resolves `projects.qits.<domain>` to the public tunnel
address 100.96.0.1 (qits-2273), unreachable from qits-private, and every call times out (qits-2586).

```
 agents/<slug>.yml (RosterFiles) ──▶ RosterReconcile ──▶ agent / agent_turn (RECOVERY)
                                   │  slug → id: qits-projects GET /projects/api/projects
                                   │  credential: qits-idp POST/PUT/DELETE /idp/api/tokens
                                   ▼
                              ProjectAgentChanged ──▶ qits-events
 runtime (qits-2519) ──launch / report / turns──▶ /agents/api/projects/{project}/agents/{name}/…
```

## The roster files

A project's agents live in `domain/src/main/resources/agents/<projectslug>.yml`, one file per
project. The file name is the project's slug. The files are part of this service, so a change to
one is released, reviewed and deployed with it. The code that reads them is in the `domain`
module, package `eu.wohlben.qits.agents.service.roster`.

```yaml
agents:
  - name: developer             # required; [a-z][a-z0-9-]{0,31}, unique in the file
    description: One line.      # required; 1..200 characters, no line break
    brief: |-                   # required, not blank; appended to the harness system prompt
      Standing instructions.
    recoveryPrompt: |-          # required, not blank; the turn a restarted agent gets
      You were restarted.
    model: opus                 # optional, not blank; absent leaves it to the platform
    effort: high                # optional, not blank; absent leaves it to the platform
    disabledPlugins:            # optional; <plugin>@<marketplace>, no repeats
      - jdtls-lsp@claude-plugins-official
```

Use `|-` for the long texts: it keeps the line breaks and drops the final newline.

The reader is strict (`roster/RosterFiles`). An unknown key, at the top or in an agent, fails, so
a typo such as `disabledPlugin` cannot pass. So does a repeated key, a value that is not a string
(`model: 5`, `effort: true`: quote it), a missing `agents` list, or a file that breaks a rule above.
The error is an `InvalidAgentRosterException` that names the file and the field.

A native image cannot list a classpath directory, so the service reads only the projects named in
`qits.agents.roster-projects` (`service/src/main/resources/application.properties`, comma
separated). A named file that is missing fails the boot. `RosterFilesListedTest` fails the build
when a file on disk is not named there. `quarkus.native.resources.includes` carries `agents/*.yml`
into the native image.

**To add an agent**, add an entry to its project's file. **To add a project**, add
`agents/<slug>.yml` and add the slug to `qits.agents.roster-projects`; the project must exist in
qits-projects, or its roster is skipped with a WARN. **To change an agent**, edit its entry.

**Changing an agent restarts it.** The service compares each entry's hash with the hash stored on
its row. Any change to any field moves the hash, so the next deploy starts a new generation and
sends the agent its `recoveryPrompt`. Reordering `disabledPlugins` does not, and neither do
comments or YAML formatting that leaves every value the same. The qits roster pins its render in
`domain/src/test/resources/qits-roster.json` and the developer's hash in `QitsRosterTest`: update
both in the commit that changes the entry.

### The canonical JSON and the hash

The hash of an agent is the lowercase hex SHA-256 of the UTF-8 bytes of the agent's canonical JSON
object (`roster/AgentRosterDocument`). The object is written as follows, so another language can
produce the same bytes:

- No whitespace between tokens. No trailing newline.
- Keys in this order (sorted by code point): `brief`, `description`, `disabledPlugins`, `effort`,
  `model`, `name`, `recoveryPrompt`.
- `brief`, `description`, `name` and `recoveryPrompt` are always written, as strings.
- `effort` and `model` are left out when absent. They are never written as `null`.
- `disabledPlugins` is left out when absent or empty. Otherwise it is an array of strings sorted
  by code point (Java `String.compareTo`, which for these ASCII ids is byte order).
- Strings are escaped minimally: `"` as `\"`, `\` as `\\`, newline as `\n`, carriage return as
  `\r`, tab as `\t`, any other character below U+0020 as `\u00xx` with lowercase hex. Every other
  character, `/` and non-ASCII included, is written as itself.

For example, an agent with only the required fields:

```
{"brief":"Code.","description":"Writes code","name":"developer","recoveryPrompt":"Resume coding."}
```

The whole roster renders as `{"agents":[<agent>,...],"project":"<slug>","version":1}`, with the
agents sorted by name. Only the per-agent hash decides a restart; the roster render is what the
golden file pins.

## The roster reconcile

`control/RosterReconcile` reads and validates every roster file at boot (`RosterFiles.load`) and
logs `agent rosters on the classpath: [qits]`. A missing file, or one that breaks a rule, throws
`InvalidAgentRosterException` and **the process does not start**, so a broken roster never
deploys. `reconcile/RosterReadiness` (check `agent-rosters`, data `projects=qits`) is DOWN when no
roster is read.

With `qits.agents.roster-reconcile-at-boot=true` (off in `%test`, where the suites drive it), each
roster is then applied:

1. The project's id from qits-projects by slug (`GET /projects/api/projects`, with the `qits`
   client's bearer). An unknown slug is a WARN and the roster is skipped; an unreachable
   qits-projects changes nothing.
2. Each declared agent, by `hash = AgentRosterDocument.hash(agent)` (see above):
   - **no row**: insert at generation 1, RUNNING, reported UNKNOWN; no turn (a first start has no
     recovery);
   - **equal hash**: nothing is written, not even `updated_at`;
   - **different hash**: the declaration copied, generation + 1, a `RECOVERY` turn with the
     declaration's `recoveryPrompt`;
   - **RETIRED and declared again**: as a different hash, RUNNING again, and a new token.
3. Every RUNNING agent the roster no longer declares is RETIRED and its token revoked. Rows are
   never deleted; a retired agent's claims and turns stay for the record.
4. A row without a token gets one: `POST {qits.agents.idp.url}/api/tokens`, HTTP Basic as this
   service's own client, `{"contextKind":"project-agent","contextId":"<projectSlug>-<name>",
   "claims":{"project":"<projectId>"},"gitRefs":[<refs>]}`. qits-idp answers the fixed subject
   `tok-project-agent-<contextId>` (`tok-project-agent-qits-developer`); commissioning again
   rotates the value. Revocation is `DELETE {idp}/api/tokens/{tokenId}`.
5. **The Git refs follow the claims** (qits-2705). `<refs>` is what the agent's open claims grant
   (`control/AgentGitRefs`): a TICKET `refs/heads/ticket/<qid>` and `refs/heads/ticket/<qid>-*`, an
   EPIC the same under `epic/`, anything else nothing; sorted, at most 500. Every run then replaces
   the list of every other RUNNING agent holding a token, `PUT {idp}/api/tokens/{tokenId}/git-refs`
   `{"gitRefs":[…]}` — the backfill, and the retry of a replace an assignment could not make (a
   refused one leaves the run incomplete). Nothing is stored for it: the replace is idempotent.

Every write that moves a generation, a desired state or a reported state publishes
`ProjectAgentChanged` from `control/Agents`, in the row's transaction. qits-idp and qits-projects
are called outside it; a failed call is retried by the next run. `reconcile/RosterReconcileTrigger`
re-runs the reconcile every `qits.agents.roster-reconcile-interval` (10 minutes), which writes
nothing over an unchanged roster.

## The runtime: one AGENT lease per RUNNING agent (qits-2519)

qits-system maps tenants by client id, and this service's `qits` client is `qits-agents`
(`qits.system.targets.tenants.qits-agents=AGENT`), so the agents' lease client lives here. It reads
and writes rows only through `control/Agents`, never moves a generation and never queues a turn.

- **`AgentLeases.apply`**: a RUNNING agent with a token and no lease asks for one, `POST
  {qits.agents.system.url}/system/api/leases` `{slotType: AGENT, ownerRef: <agentId>, workKey:
  agent-<agentId>, priority: 0, spec}` with the `qits` client's bearer, and stores the id in
  `agent.lease_id`. A `LEASE_EXISTS` refusal adopts this tenant's live lease for the agent from `GET
  /system/api/leases` (a crash between the ask and the store).
- **`AgentLeases.observe`**: `GET …/leases/{id}`; EXITED or FAILED is ended and asked for again,
  ENDED or gone is forgotten and asked for again.
- **`AgentLeases.end`**: `DELETE …/leases/{id}`, then `lease_id` cleared. The work volume is never
  touched; the AGENT policy keeps it. Only a move purges it (Migration, below).
- **`AgentSpecRoll`**: a live lease whose `specHash` is not `AgentSpecs.hash(compose(agent))` gets
  `PUT …/leases/{id}/spec`; the container restarts on the same volume and the daemon resumes the same
  generation. qits-system hashes the spec it is sent exactly as `AgentSpecs.hash` does (sha256 of
  the canonical JSON); its answers redact env values, so the hash is how a rotated token is seen.
  A new image alone (a `qits-agents-daemon-protocol` bump) waits for a quiet moment (qits-3932):
  the agent's last report is not BUSY and none came within `qits.agents.runtime.roll-quiet-window`
  (30 min; zero or less is never quiet). The window covers background subagents, which the reports
  do not see. Any other change (a rotated token, new limits) rolls at once.
- **`AgentLeaseSweep`**: every `qits.agents.runtime.sweep-interval` (30 s) and at once after every
  committed `ProjectAgentChanged` (a CDI event fired beside the bus publish in `Agents.changed`): the
  RUNNING rows applied or observed and rolled, the RETIRED rows holding a lease ended. Idempotent.

**The spec** (`AgentSpecs.compose`): image `registry.qits.<domain>/qits/agent:<AgentImage.VERSION>`
from the pinned `qits-agents-daemon-protocol`; user `1000`; limits the front desk's (memory and
swap `6g`, `oomScoreAdj 800`); and exactly this env:

| Name | Value |
|---|---|
| `QITS_AGENTS_DAEMON_PROJECT` | the project slug |
| `QITS_AGENTS_DAEMON_AGENT_NAME` | the agent's name |
| `QITS_AGENTS_DAEMON_WRAPPER` | `<slug>-<slug>`, the wrapper repository |
| `QITS_AGENTS_DAEMON_GIT_BASE` | `https://githost.qits.<domain>/git/<slug>` |
| `QITS_AGENTS_DAEMON_SERVICE_URL` | `https://agents.qits.<domain>/agents` |
| `QITS_TOKEN` | the row's `token_value` |
| `QITS_DOMAIN` | the domain |
| `GIT_CONFIG_GLOBAL` | `/etc/qits-gitconfig` |
| `QITS_GIT_AUTH_HOST` | `githost.qits.<domain>` |

Never `HOME`, `CLAUDE_CONFIG_DIR` or `BUILDKIT_HOST`: the policy owns them and qits-system refuses a
spec naming one.

## The data

`domain/src/main/resources/db/agents/migration/V1__agents.sql` to `V7__agent_migration.sql`, schema
`agents`, diagram in `docs/database/`:

- `agent` — one declared agent: its declaration (`description`, `brief`, `recovery_prompt`,
  `model`, `effort`, `declaration_hash`), `generation`, `desired_state` (RUNNING, RETIRED), the
  runtime's report (`reported_state` UNKNOWN until the first, then STARTING, IDLE, BUSY, EXITED or
  FAILED; `reported_generation`, `session_id`, `reported_detail`, `reported_at`) and its credential
  (`token_id`, `token_subject`, `token_value`); `lease_id` (V2), the AGENT lease the runtime last
  asked for. Unique per project and name.
- `agent_claim` — an item the agent holds, open while `released_at` is null; at most one open per
  agent and item. Fed from qits-projects' `EntityAssigned` (below).
- `agent_turn` — the agent's inbox: RECOVERY (from the reconcile), ASSIGNED and COMMENTED (from
  qits-projects' events, keyed by `source_event_id`), acknowledged by `delivered_at`.
- `eval_*` (V4) — the evaluation ledger, below: raw facts only, every row keyed by its source.
- `agent_migration` (V7) — an agent's moves to another execution target (Migration, above): state,
  placement, the daemon's findings and its packed `bundle` (bytea, LAZY); at most one open per agent.

## The doors (`/agents/api`)

`{project}` is the project's slug or id, `{name}` the agent's name.

| Door | Answer | Roles |
|---|---|---|
| `GET /projects/{project}/agents` | the agents by name: `name, description, generation, desiredState, reportedState, reportedGeneration, sessionId, reportedAt, reportedDetail, declarationHash, tokenSubject, openClaims` | read |
| `GET /projects/{project}/agents/{name}` | one agent, plus `brief, recoveryPrompt, model, effort`; 404 unknown | read |
| `GET …/{name}/claims?state=open\|all` | the claims, newest first; `open` by default; 400 any other state | read |
| `GET …/{name}/turns?pending=true\|false` | the turns, oldest first; pending by default | runner |
| `POST …/{name}/turns/{turnId}/delivered` | 204, idempotent; 404 a turn of another agent | runner |
| `GET …/{name}/launch` | `project, projectId, name, generation, brief, model, effort, sessionId, token, tokenSubject`; 409 when RETIRED or no credential yet | runner |
| `PUT …/{name}/report` `{generation, state, sessionId?, detail?}` | 204; 400 no generation or an unreportable state; 409 a generation newer than the row's | runner |
| `POST …/{name}/usage` `{sessionId, messages: [{messageId, workQualifiedId?, model, inputTokens, outputTokens, cacheCreationTokens, cacheReadTokens, at}]}` | 204; each message recorded once per session (`eval_usage_message`, a resend is absorbed); 400 no session, no list, more than 500 messages, or a message without id, model or time | runner |
| `GET /projects/{project}/evaluation?since=&until=` | the evaluation report (below), JSON, or Markdown for `Accept: text/markdown`; 400 an unreadable instant or `until` not after `since`; 404 unknown project | read |
| `GET /me` | the caller's agent by `token_subject = sub`: `project, projectId, name, generation`; 404 for anyone else | `qits:agent`, `qits:admin-agent`, `qits:desk-admin`, `qits:admin`, `qits:system` |

- **read**: `qits:admin`, `qits:admin-agent`, `qits:desk-admin`, `qits:desk`, `qits:agent`,
  `qits:system`.
- **runner**: `qits:admin`, `qits:desk-admin`, `qits:system`, and **self** — a `qits:agent` caller
  whose `sub` is that row's `token_subject` (`api/SelfOrOperator`). Any other `qits:agent`,
  another agent's credential included, is 403. The agent's harness holds no `qits:system`
  credential, so its in-container daemon calls these doors with the agent's own token.

The token value is served by `launch` and nowhere else; besides that door it leaves this service
only in the agent's own lease spec, to qits-system.

## Migration: moving an agent to another execution target (qits-3212)

qits-system places an AGENT lease on the target that holds its work volume (`agent-<agentId>`), so
an agent stays where it first ran until its volume is gone. A move (`agent_migration`, V7, read and
written only by `control/Migrations`; stepped by `runtime/AgentMigrations` from every
`AgentLeaseSweep` pass) lets the daemon check and pack the agent's state, ends the lease, purges the
volume and asks for a new lease pinned to (or avoiding) a target, where the daemon restores it.

| Door (`…/agents/{name}/migration`) | Answer | Roles |
|---|---|---|
| `POST` `{targetId?, force?}` (body may be absent) | 202 `MigrationDto`, REQUESTED; 404 unknown agent; 409 below; 503 qits-system unreachable | `qits:admin`, `qits:desk-admin` only |
| `GET` | the newest `MigrationDto` (by `requestedAt`); 404 none | read |
| `PUT /report` `{migrationId, state: READY\|REFUSED\|RESTORED, findings?, sessionId?}` | 200 `MigrationDto`; 400 no id or another state; 409 not the open move, or a state that does not fit | runner |
| `PUT /bundle` (`application/octet-stream`) | 204; stored on the REQUESTED move (a second replaces it); 400 empty; 409 no REQUESTED move; 413 over the cap | runner |
| `GET /bundle` (`application/octet-stream`) | the open move's bundle; 404 none | runner |

`MigrationDto` is `id, state, pinTargetId, avoidTargetId, fromTargetId, force, findings,
detail, bundleSessionId, hasBundle, requestedBy, requestedAt, updatedAt` — never the bytes.
`launch` carries `migration: {id, state, force}` for the open move, else null.

**The request.** The agent's lease is read: its target is `fromTargetId`, and `avoidTargetId` when
no `targetId` is named (`targetId` becomes `pinTargetId`). Every 409 starts its `error` text with a
code: `AGENT_RETIRED`, `MIGRATION_IN_PROGRESS` (an open move exists; at most one per agent, by a
partial unique index), `ALREADY_THERE` (`targetId` is the RUNNING lease's target), `AGENT_BUSY`
(reported BUSY) and `AGENT_NOT_RUNNING` (no lease, or not RUNNING: no daemon to check and pack);
the daemon doors answer `NO_OPEN_MIGRATION` and `MIGRATION_STATE_MISMATCH`. A request, a REFUSED,
a FAILED and a DONE publish `ProjectAgentChanged`, so the daemon reads `launch` at once.

**The states**, one step per sweep, each restart-safe (the row moves only from the state it was
read in; every outbound call is idempotent):

- **REQUESTED** — the daemon checks and packs (`PUT /bundle`), then reports READY (→ PACKED,
  `sessionId` kept as `bundleSessionId` when a bundle is held) or REFUSED (→ REFUSED, final, the
  lease untouched). No answer within `qits.agents.migration.pack-timeout` (PT5M) → FAILED `the
  daemon did not answer`.
- **PACKED** — the lease is ended (`DELETE /system/api/leases/{id}`) and read until ENDED or gone,
  then forgotten; the volume is purged (`DELETE /system/api/work-volumes/agent-<agentId>`; 404 is
  as good, 409 `WORK_VOLUME_IN_USE` is asked again next sweep) → MOVING.
- **MOVING** — the new lease is asked for as `AgentLeases.apply` asks (spec, trust anchors,
  `LEASE_EXISTS` adoption) plus `pinTargetId`/`avoidTargetId` → RESTORING. It may sit QUEUED while
  qits-system finishes the purge.
- **RESTORING** — the ordinary runtime resumes (a failed container is re-leased with the same
  placement); the daemon fetches `GET /bundle`, restores and reports RESTORED → **DONE**, the
  bundle dropped. No timeout.

While a move is REQUESTED, PACKED or MOVING the runtime neither asks for, observes, re-asks nor
rolls the agent's lease. A RETIRED agent's open move FAILS.

**`force`** skips the `AGENT_BUSY` and `AGENT_NOT_RUNNING` checks; a forced move with no RUNNING
lease is PACKED at once (nothing checked or packed), and one whose daemon does not answer within
the timeout goes on as PACKED with whatever bundle it uploaded instead of FAILING. It never skips
`ALREADY_THERE`.

**Config**: `qits.agents.migration.pack-timeout` (PT5M) and `qits.agents.migration.bundle-max-bytes`
(16777216, 16 MiB). Quarkus has no per-route body limit, so `quarkus.http.limits.max-body-size` is
raised to 20M for the whole server (default 10 MiB): a bundle just over the cap still gets the
door's own 413.

## Claims and turns from qits-projects' events

Two durable consumptions (`bus/`), both consuming from now (no backfill), applied in `control/`:

- **`EntityAssigned`** (consumer `agents-assignments`, `control/Assignments`). An agent of the
  event's project *matches* a value equal to its name or its token subject. Previous assignee
  matches A and the new one does not: A's open claim on the item is released (`released_at` =
  `assignedAt`, `released_by` = `changedBy`). New assignee matches a RUNNING agent B: B claims the
  item and, unless `changedBy` is B's own subject, gets an ASSIGNED turn
  `(<changedByName> has assigned <qualifiedId> to you)`. A RETIRED agent gets neither. Once the
  claims have committed, every agent whose open claims moved and that holds a token gets its Git
  refs replaced at qits-idp (above, qits-2705); a failed replace is a WARN, the event is consumed
  anyway, and the next reconcile states the list again.
- **`EntityCommented`** (consumer `agents-comments`, `control/CommentNotices`). Every RUNNING agent
  holding `rootEntityId` (else `entityId`) open, and not the comment's `changedBy`, gets a
  COMMENTED turn `(<who> just commented on <the claim's qualifiedId>)`; `who` is
  `<authorAgentOf>'s agent`, else `authorName`, else `author`.

A redelivered event changes nothing: a claim opened at the event's `assignedAt` is never opened
again, and a turn is unique per agent and `source_event_id`. Nothing new is published.

## The evaluation: WORKSPACE against PROJECT_AGENT (epic qits-2521)

The two delivery models — per-ticket workspaces the desk dispatches (`WORKSPACE`) and a roster's
long-running agent (`PROJECT_AGENT`) — compared on the figures of the epic's page "Comparison
criteria". Read it with

    curl -H "Authorization: Bearer $QITS_TOKEN" -H 'Accept: text/markdown' \
      "https://agents.qits.$QITS_DOMAIN/agents/api/projects/qits/evaluation"

(`?since=<instant>&until=<instant>`; `since` defaults to `qits.agents.evaluation.since`,
`2026-11-25T00:00:00Z`, `until` to now; drop the `Accept` header for JSON).

**The ledger** keeps raw facts, and `control/Evaluation` derives every figure at read time, so a
changed definition needs a code change and no re-collection. Its writers (`control/EvaluationLedger`):

| consumerId | Event | Writes |
|---|---|---|
| `eval-transitions` | `EntityTransitioned` (projects) | `eval_item` (identity, `<slug>-<number>`), `eval_transition` per EPIC/TICKET status entered |
| `eval-assignments` | `EntityAssigned` (projects) | `eval_item.agent_taken_at` when the assignee is a roster agent (name or token subject) |
| `eval-blocks` | `EntityBlockChanged` (projects) | `eval_block` per `blocked=true` |
| `eval-requests` | `ReleaseRequestStateChanged` (projects) | `eval_request` (branches, last state), `eval_request_state` (first entry per state) |
| `eval-steps` | `ReleaseRequestStepChanged` (qits-release) | `eval_step` (first event, final event and state, request, build attempt: worktree and generation) |
| `eval-placements` | `AgentPlaced` (workspaces) | `eval_item.workspace_taken_at` |
| `eval-activity` | `AgentActivityChanged` (workspaces) | `eval_activity`, model WORKSPACE |
| `eval-exits` | `AgentHarnessExited` (workspaces) | `eval_exit` when `stoppedBy` is SELF or KILLED |
| `eval-waits` | `AgentWaitClosed`, `ProjectAgentWaitClosed` (workspaces) | `eval_wait` |
| `eval-usage` | `AgentUsageRecorded` (workspaces) | `eval_usage` |
| `eval-project-agents` | `ProjectAgentChanged` (this service's own) | `eval_activity`, model PROJECT_AGENT |

Every one replays from the epoch (the backfill) and settles an event older than
`qits.agents.evaluation.since` without a write. The project agent's own state is consumed off the
bus too (`eval-project-agents`, one row per `ProjectAgentChanged`), so the window before a deploy is
replayed like the rest; its usage arrives through `POST …/usage` into `eval_usage_message`.

**The rules** the door applies (see `control/Evaluation`): an EPIC or TICKET is WORKSPACE's when
placed, PROJECT_AGENT's when assigned to a roster agent, at or after `since`; both is BOTH,
listed as `doubleWorked` and left out of both models. A request is an item's by a branch
`ticket/<qid>` or `epic/<qid>` (or that plus `-<name>`); a terminal CI run of the request gives each
attributed item `1/n` of the run and its seconds, `n` being all its branches. A CI run is one
qits-release build attempt: the request's steps on one worktree at one generation, from its first
event to its last step's end, green when every step SUCCEEDED or was SKIPPED (an attempt that only
skipped is none; qits-4063). `eval_run` keeps the qits-ci runs recorded before qits-ci was retired,
and the report counts them too; `eval-builds`, their consumption, is gone. Nothing after `until`
counts. A project agent is idle only while it holds an open claim. Percentiles are nearest-rank,
null without data; per-verified figures are null with nothing verified; the project agent's
overhead (usage with no item) counts in its `tokensPerVerified`.

## The event

| Event | Payload |
|---|---|
| `ProjectAgentChanged` | `projectId, projectSlug, agentName, generation, desiredState, reportedState, declarationHash, changedAt` |

Published on a new agent, a generation change, a desired-state change, every report that
changes `reported_state`, and a move to another target requested, REFUSED, FAILED or DONE
(qits-3212; the payload is the row as it stands). The agent's name is `agentName`, never `name`: that is `QitsEvent.name()`,
the event's own name. `eventId` and `occurredAt` ride the envelope. `projectId` is the project's
slug (qits-2954); events published before 2026-12 carry its UUID there, and readers take either
form. `projectSlug` repeats the slug.

## Direct ingress (qits-3260)

The service serves `agents.qits.<domain>` itself, with `qits-ingress-core`. No edge sits in front of
it. `deployments.yml` sets two keys:

| `deployments.yml` | What happens |
| --- | --- |
| `tls: wildcard` | The deployer hands over the platform certificate from qits-certificates. At run time the library turns on TLS on 443, the gate on 8080 and 443, CORS, 421 for a TLS request to another name, and a 5 s shutdown delay. |
| `ingress: direct` | qits-dns points the name at the service. This is the only mode. |

**The gate** accepts a `qits-platform` JWT, a `qits_tok_` (as a bearer or a Basic password,
introspected at idp with this service's own idp client), `Basic oauth2:<JWT>` and a Basic client id
and secret. The routes always see `Authorization: Bearer <JWT>`, so `@RolesAllowed` judges as
before. Without a credential only `/agents/q/health/*` answers, and the paths below; anything else is
401. If idp cannot be reached, the answer is 503. Inbound `X-Qits-*` headers are dropped unless the
caller holds a `qits:system` JWT.

**No anonymous path; session paths for swagger-ui.** `/agents/q/swagger-ui` and `/agents/q/openapi`
open with the `qits-session` cookie alone. The API needs a bearer.

**What the native image resolves.** A native image reads `application.properties` (and
`META-INF/microprofile-config.properties`) at ordinal 0; the JVM build at 250. A line there for one
of the library's keys could hold in every test and not ship. `NativeConfigResolutionTest` resolves
the configuration the way the native image does and fails on such a line.

**Every caller, proven on 8080 and 443** (`ingress/IngressCallersTest`), in the credential form its
code sends:

| Caller | Credential | What the test does |
| --- | --- | --- |
| qits-agents-daemon (`HttpAgentsDoors`) | the agent's `qits_tok_` as a bearer | launch and the agent row: the route's own 404 |
| The `qits` CLI and its MCP service (`AgentsApi`) | a person's JWT; a `qits_tok_` in a container | `GET /me` (the route's 404 for no agent) and the agent list |
| A migration bundle (`PUT …/migration/bundle`, up to 16 MiB) | `qits:system` JWT | a 16 MiB body passes the gate |
| A signed-in browser (`api-docs`) | `qits-session` cookie | swagger-ui and the API document; the API stays refused |
| The deployer's probe | none | `/agents/q/health/ready`; everything else is 401 |

The gate's idp calls are in the idp pact, made by the library's own `IdpCalls` in
`IngressIdpPactTest`.

**Revert:** delete `tls: wildcard`, or set `QITS_INGRESS_TLS_ENABLED=false` with `qits deployments
settings set` and deploy again.

## Building

`./mvnw verify` on a clone alone, with the platform Maven repository reachable. No docker: the suite
spawns real postgres binaries (zonky) as a child process. See `AGENTS.md`.
