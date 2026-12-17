# qits-agents — working notes

Read `README.md` first: it is the design. This file is the conventions on top of it. Grow it with
the code.

## The rule that shapes everything

**A clone of this repo alone builds and tests green** — no monorepo, no docker, no prior
`mvn install` elsewhere. `./mvnw verify` is the gate. The store is postgres and costs no docker:
`service/src/test/.../testdb/EmbeddedPg` spawns zonky's real binaries as a child process. **Never
Testcontainers, never a Quarkus dev service.**

The one address that is an exception is the platform Maven repository (`<repositories>` in the root
pom), where the qits-* jars live. Their versions are pinned in the root pom, exactly, and moved by
qits-maintenance's bumps — never by hand.

## Layout

- `domain/` — entities (`entity`), the roster files `agents/<slug>.yml` and the code that reads,
  validates and hashes them (`roster`, see README.md), the agent reads and writes, the roster
  reconcile and the
  claims and turns from qits-projects' events (`control`: `Assignments`, `CommentNotices`,
  `BlockNotices` (qits-3085: a block or unblock of an item an agent filed or its held work needs), and
  `ClaimClosures`, which closes a claim with its item and gives it back on a reopen, qits-2718), the
  published event and the consumer copies of `EntityAssigned` and `EntityCommented` (`events`).
  Owns the `agents` datasource, persistence unit and the Flyway lineage at `db/agents/migration`
  (schema `agents`). `control/ProjectDirectory` and
  `control/AgentCredentials` are the reconcile's two outbound dependencies, as interfaces.
- `service/` — the deployable: the REST surface (`api`), the two durable listeners (`bus`), the
  qits-projects client behind `ProjectDirectory` (`projects`), the qits-idp client behind
  `AgentCredentials` (`idp`), the periodic reconcile (`reconcile`), and every database-backed test.
- `service/.../eu/wohlben/qits/agents/runtime` (qits-2519): the AGENT leases at qits-system
  (`AgentLeases`, `AgentLeaseSweep`, `AgentSpecs`, `AgentSpecRoll`, the REST client `SystemLeasesApi`
  behind `SystemLeasesClient`). It reads and writes agents through `control/Agents` (`running()`,
  `byId()`, `retiredWithLease()`, `storeLease()`, `clearLease()`), never publishes
  `ProjectAgentChanged` itself and never moves a generation or queues a turn. `AgentMigrations`
  (qits-3212) moves an agent to another target: `request` behind `api/MigrationResource`, `step`
  from every sweep, over `control/Migrations` (the one reader/writer of `agent_migration`). It sits outside
  `eu.wohlben.qits.agents.service`, so every ArchUnit sweep here (`ArchRulesTest`,
  `EntityExposureTest`, `OutboundCallGuardTest`) names both packages.

## Conventions

- New ids are UUIDv7: mint them with `eu.wohlben.qits.id.Ids.newId()`; a SQL backfill that mints
  ids uses `uuidv7()`. `UUID.randomUUID()` only for secrets, nonces or kept prefixes, under
  `@RandomUuid` (qits-2910).
- **Agent rows are read and written through `control/Agents`**, and `ProjectAgentChanged` is
  published from its one private `changed` method, inside the write transaction, after the flush.
  No payload field may be called `name` (it is `QitsEvent.name()`): the agent's is `agentName`.
- **The listeners are thin**: decode with `CanonicalJson.payloadTo`, hand to `control`, WARN and
  return on a payload that will not bind (poison), let a database failure throw (the event stays
  owed). Their `consumerId`s (`agents-assignments`, `agents-comments`, `agents-claim-closures`, `agents-blocks`, `agents-needs`) are storage keys: never
  rename them. Every listener is passed to `EventstreamPactTest`, every consumed record is listed in
  `api/ApiWireReflection`. The evaluation ledger's `eval-*` consumptions (qits-2521, `bus/Eval*Listener`
  over `control/EvaluationLedger`) are the exception to "consume from now": they replay from the
  epoch and settle events older than `qits.agents.evaluation.since` unwritten; their writes are
  native `insert … on conflict` keyed by the source, so a replay gives the same ledger. The report
  (`control/Evaluation.compute`) is a pure function over the rows, tested in memory
  (`EvaluationReportTest`). Redelivery is idempotent by a read first, never by catching the unique
  index's violation (which would poison the claiming transaction).
- **A move (qits-3212) owns the agent's lease while REQUESTED, PACKED or MOVING**: the sweep skips
  those agents and `AgentLeases.apply(agent)` holds off; only `AgentLeases.apply(agent, Placement)`
  asks for them. A RESTORING move's placement rides every re-lease. A step never sleeps: one move per
  state per sweep, `Migrations.move(id, from, to, …)` writes only from the state it read, so a step
  repeated after a crash converges. The bundle column is LAZY; read `hasBundle` (a `@Formula`), never
  `bundle`, outside the bundle door. Refusals are 409 `CODE: why` (`AgentsException.conflict(code, …)`).
- **The reconcile is idempotent**: an unchanged roster writes nothing, not even `updated_at`
  (`RosterReconcileTest.anUnchangedRosterWritesNothingAtAll`). qits-idp and qits-projects are
  called outside a row's transaction; a failure is retried by the next run.
- **Roles** are spelled out in each `@RolesAllowed` (see `api/Roles`): the READ set at class level,
  the runner set on each runner door, which REPLACES it, then `api/SelfOrOperator`. Where
  `qits:admin-agent` is admitted, so is `qits:desk-admin` (`DeskAdminParityTest`). `RoleMatrixTest`
  pins the matrix, the foreign-agent 403 included.
- **The caller** is the token's `sub` (`api/Callers`), never the principal name.
- **The token value** leaves this service in `launch` and in the agent's own lease spec
  (`QITS_TOKEN`, to qits-system) and nowhere else; never log it, nor a spec (`LeaseSpec.toString`
  prints the env's names only).
- **Outbound calls** go through a MicroProfile REST client whose every method is a row of that
  provider's consumer pact (`contracts/consumer/OutboundCallGuardTest`); the bearer to
  qits-projects is the `qits` client's (`projects/ServiceBearer`, the one class allowed an
  `OidcClient`); qits-idp is asked with this service's client id and secret as HTTP Basic.
- **Every served type** is a nested record of `api/AgentsWire` and is listed in
  `api/ApiWireReflection` (`ApiWireReflectionTest`), as are the outbound clients' records.
- **Tests with several callers** name each by its `Authorization` value
  (`support/ContractCallers`): `caller(subject, roles…)` for a plain caller, `bearer(value,
  subject, roles…)` for a token (an agent's own credential). A test with one caller uses
  `@TestSecurity`. qits-projects and qits-idp are stubbed by `support/StubDirectory` and
  `support/StubCredentials`, installed with `QuarkusMock`; qits-system's lease doors by
  `support/FakeSystem`.
- **`ProjectAgentChanged` in process**: `Agents.changed` fires it as a CDI event too, and
  `AgentLeaseSweep` observes it `AFTER_SUCCESS` and sweeps on its own thread. `%test` turns the
  runtime's triggers off (`qits.agents.runtime.enabled`); a suite drives `sweep()` or flips
  `enabledOverride`.

## Generated files, and how to regenerate each

Every one of these compares by default and fails with a diff; `-Dgolden.update=true` rewrites.

| File | Written by |
|---|---|
| `docs/openapi.yml` | `OpenApiSchemaExportTest` (always rewrites; the diff is the review) |
| `docs/entities.json` | `EntityExposureTest` |
| `golden-masters/**` | `contracts/GoldenMasterRecordingTest` |
| `pacts/*_qits-idp-service.json` | `contracts/consumer/IdpPactTest` (rows run by `IdpTokenMintPactTest`, `IdpTokensPactTest`) |
| `pacts/*_qits-projects-goservice.json` | `contracts/consumer/ProjectsPactTest` |
| `pacts/*_qits-system-goservice.json` | `contracts/consumer/SystemPactTest` (`purgeWorkVolume` needs qits-system golden masters carrying `an unused agent work volume`, qits-3212) |
| `pacts/*_qits-events-service.json` | `EventstreamPactTest` |
| `docs/database/agents.md` | `qits database diagram` (below) |

The entity diagram:

    ./mvnw -q -Dmaven.test.skip=true test-compile dependency:build-classpath \
      -Dmdep.outputFile=target/qits-classpath.txt -DincludeScope=runtime
    qits database diagram

A binary door records as qits-artifacts' and qits-projects' do: `.sending(contentType)` puts
`contentType` and the text `body` in the index; `.answeringBytes()` records `"file": null` with
`responseHeaders` (`Content-Type`, `Content-Length`). A JSON body's string value that is exactly
`{param}` is expanded from the state's params and recorded unexpanded.

A new door needs a golden master in the same commit: the release gate fails any operation of
`docs/openapi.yml` that `golden-masters/index.json` does not cover. A new provider state needs its
`@State` method on `ConsumerPactVerificationTest` (`ProviderStateCoverageTest`).

**The idp token rows' bodies are qits-idp's literals.** A request body comes from the recording,
and only its `{param}`s are matched by type. `IdpPactTest.COMMISSION` (`a project agent's token
being commissioned`) records `"gitRefs":[]`, so the row pins the commission of an agent holding no
claim; `REPLACE_GIT_REFS` (`a commissioned token`) records `{"gitRefs":["refs/heads/contract/run-1"]}`,
and `IdpTokensPactTest` sends exactly that. A commission stating a non-empty list needs a qits-idp
state that records the list as a param (qits-2705).

## The userflow catalogue

`stories/**IT` boot the PACKAGED service (`-DskipITs=false`) against `idp.MockIdp` with the OIDC
tenant on and the boot reconcile off, and write their reports under `service/target/userstories/`.
The java-service release recipe requires that directory and publishes it as `@userflows/qits-agents`.

## What the JVM suite cannot see

Three things broke only once deployed (qits-2518), each green in `./mvnw verify`. Keep the guards:

- **The roster in the native image.** 2026.1123.194720 shipped with no roster at all ("agent
  rosters on the classpath: []"). The rosters are now YAML files, `agents/<slug>.yml`. A native
  image carries only the resources it is told to, and it cannot list a directory: the files ride
  `quarkus.native.resources.includes=agents/*.yml`, and the service reads the slugs named in
  `qits.agents.roster-projects`. A named file that is missing fails the boot. `RosterReadiness`
  (`agent-rosters`) is DOWN when no roster loads, and `AgentRuntimeIT` asserts it against the
  packaged artifact.
- **`exposure: private`.** qits-projects is private (qits-1980); a public deployment timed out on
  `projects.qits.<domain>` → 100.96.0.1. Never move this service back to public while it calls a
  private peer.
- **Listener writes in their own transaction.** qits-eventstream calls a durable listener inside
  its claim transaction on the `eventstream` datasource; joining it from the `agents` datasource
  failed every event. `Assignments`, `CommentNotices` and `BlockNotices` are `REQUIRES_NEW`;
  `ClaimsAndTurnsFromEventsTest.aListenerCalledInsideTheClaimingTransactionStillWrites` reproduces
  the outer transaction. Any new listener follows the same rule.
