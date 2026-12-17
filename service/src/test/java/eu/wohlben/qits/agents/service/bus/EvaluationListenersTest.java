package eu.wohlben.qits.agents.service.bus;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.agents.service.control.Agents;
import eu.wohlben.qits.agents.service.control.ProjectDirectory;
import eu.wohlben.qits.agents.service.entity.EvalActivity;
import eu.wohlben.qits.agents.service.entity.EvalBlock;
import eu.wohlben.qits.agents.service.entity.EvalExit;
import eu.wohlben.qits.agents.service.entity.EvalItem;
import eu.wohlben.qits.agents.service.entity.EvalRequest;
import eu.wohlben.qits.agents.service.entity.EvalRequestState;
import eu.wohlben.qits.agents.service.entity.EvalStep;
import eu.wohlben.qits.agents.service.entity.EvalTransition;
import eu.wohlben.qits.agents.service.entity.EvalUsage;
import eu.wohlben.qits.agents.service.entity.EvalWait;
import eu.wohlben.qits.agents.service.entity.ReportedState;
import eu.wohlben.qits.agents.service.events.ProjectAgentChanged;
import eu.wohlben.qits.agents.service.support.Fixtures;
import eu.wohlben.qits.agents.service.support.ProjectForms;
import eu.wohlben.qits.agents.service.support.StubDirectory;
import eu.wohlben.qits.eventstream.QitsDurableEventListener;
import eu.wohlben.qits.eventstream.QitsEvent;
import eu.wohlben.qits.eventstream.control.CanonicalJson;
import eu.wohlben.qits.eventstream.control.EventFrame;
import io.agroal.api.AgroalDataSource;
import io.quarkus.agroal.DataSource;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The evaluation ledger's consumptions (qits-2521), each driven with a frame shaped as its producer
 * publishes it (plus a field this copy does not know) and called directly, without the library's
 * claim on the event, so a redelivery here proves the ledger's own idempotency. Every consumption
 * replays from the epoch, and an event older than {@code qits.agents.evaluation.since} is settled
 * without a write.
 */
@QuarkusTest
class EvaluationListenersTest {

  static final UUID DEVELOPER = UUID.fromString("d0000000-0000-4000-8000-000000000021");

  static final UUID TICKET = UUID.fromString("e0000000-0000-4000-8000-000000000021");

  static final Instant AT = Instant.parse("2026-11-25T10:00:00.123456Z");

  static final Instant BEFORE = Instant.parse("2026-11-24T23:59:59Z");

  @Inject EvalTransitionsListener transitions;

  @Inject EvalAssignmentsListener assignments;

  @Inject EvalBlocksListener blocks;

  @Inject EvalRequestsListener requests;

  @Inject EvalStepsListener steps;

  @Inject EvalPlacementsListener placements;

  @Inject EvalActivityListener activity;

  @Inject EvalExitsListener exits;

  @Inject EvalWaitsListener waits;

  @Inject EvalUsageListener usage;

  @Inject EvalProjectAgentsListener projectAgents;

  @Inject Agents agents;

  @Inject Fixtures fixtures;

  @Inject
  @DataSource("eventstream")
  AgroalDataSource eventstream;

  List<QitsEvent> events;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    events = Fixtures.recordEvents();
    fixtures.agent(DEVELOPER, "developer", 1);
  }

  static EventFrame frame(String name, Instant occurredAt, Map<String, Object> payload) {
    payload.put("aFieldFromTheFuture", "ignored");
    return new EventFrame(
        String.valueOf(payload.getOrDefault("eventId", UUID.randomUUID())),
        name,
        occurredAt,
        CanonicalJson.canonicalize(payload),
        null,
        null,
        "dev");
  }

  static Map<String, Object> payload(Object... pairs) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("eventId", UUID.randomUUID().toString());
    for (int i = 0; i < pairs.length; i += 2) {
      p.put((String) pairs[i], pairs[i + 1]);
    }
    return p;
  }

  static EventFrame transitioned(String archetype, String status, String before, Instant at) {
    Map<String, Object> entity = new LinkedHashMap<>();
    entity.put("entityId", TICKET.toString());
    entity.put("projectId", Fixtures.PROJECT_ID.toString());
    entity.put("archetype", archetype);
    entity.put("slug", "ticket");
    entity.put("title", "A ticket");
    entity.put("status", status);
    entity.put("statusBefore", before);
    entity.put("changedBy", "ben");
    entity.put("number", 2565);
    return frame(
        "EntityTransitioned",
        at,
        payload("entities", List.of(entity), "transitionedAt", at.toString()));
  }

  static EventFrame assigned(String assignee, Instant at) {
    return frame(
        "EntityAssigned",
        at,
        payload(
            "entityId", TICKET.toString(),
            "projectId", Fixtures.PROJECT_ID.toString(),
            "archetype", "TICKET",
            "number", 2565,
            "qualifiedId", "qits-2565",
            "assignee", assignee,
            "claimed", true,
            "changedBy", "ben",
            "assignedAt", at.toString()));
  }

  static EventFrame placed(Instant at) {
    return frame(
        "AgentPlaced",
        at,
        payload(
            "agentId", "agent-1",
            "workId", TICKET.toString(),
            "workspaceId", "ws-1",
            "repositoryId", "repo-1",
            "occurredAt", at.toString()));
  }

  <T> List<T> rows(Class<T> type) {
    return fixtures.rows(type);
  }

  EvalItem item() {
    List<EvalItem> items = rows(EvalItem.class);
    assertEquals(1, items.size());
    return items.get(0);
  }

  @Test
  void everyConsumptionReplaysFromTheEpochUnderItsOwnId() {
    List<QitsDurableEventListener> all =
        List.of(transitions, assignments, blocks, requests, steps, placements, activity, exits,
            waits, usage, projectAgents);
    assertTrue(all.stream().allMatch(QitsDurableEventListener::replayFromEpoch));
    assertEquals(
        List.of(
            "eval-transitions", "eval-assignments", "eval-blocks", "eval-requests", "eval-steps",
            "eval-placements", "eval-activity", "eval-exits", "eval-waits", "eval-usage",
            "eval-project-agents"),
        all.stream().map(QitsDurableEventListener::consumerId).toList());
  }

  @Test
  void aTransitionRecordsTheItemAndTheStatusItEntered() {
    EventFrame frame = transitioned("TICKET", "IMPLEMENTING", "READY_FOR_DEV", AT);
    transitions.onFrame(frame);
    transitions.onFrame(frame); // redelivered
    transitions.onFrame(transitioned("TICKET", "IMPLEMENTING", "IMPLEMENTING", AT.plusSeconds(60)));

    EvalItem item = item();
    assertEquals(TICKET, item.workId);
    assertEquals(Fixtures.PROJECT_ID, item.projectId);
    assertEquals("qits-2565", item.qualifiedId, "the slug from the project's agent rows");
    assertEquals("TICKET", item.archetype);
    List<EvalTransition> moves = rows(EvalTransition.class);
    assertEquals(1, moves.size(), "a reshape without a status move is no transition");
    assertEquals("IMPLEMENTING", moves.get(0).status);
    assertEquals(AT, moves.get(0).at);
  }

  @Test
  void aTaskAnOldEventAndAnUnreadablePayloadWriteNothing() {
    transitions.onFrame(transitioned("TASK", "IMPLEMENTING", "READY_FOR_DEV", AT));
    transitions.onFrame(transitioned("TICKET", "IMPLEMENTING", "READY_FOR_DEV", BEFORE));
    transitions.onFrame(
        new EventFrame(UUID.randomUUID().toString(), "EntityTransitioned", AT, "not json", null,
            null, "dev"));
    assertEquals(List.of(), rows(EvalItem.class));
    assertEquals(List.of(), rows(EvalTransition.class));
  }

  @Test
  void anAssignmentToARosterAgentIsTheProjectAgentsTakeTheFirstOneWins() {
    assignments.onFrame(assigned("ben", AT.minusSeconds(60))); // a person: not taken
    assignments.onFrame(assigned("developer", AT.plusSeconds(60)));
    assignments.onFrame(assigned(Fixtures.subject("qits", "developer"), AT));

    EvalItem item = item();
    assertEquals(AT, item.agentTakenAt);
    assertEquals("developer", item.agentName);
    assertEquals("qits-2565", item.qualifiedId);
    assertNull(item.workspaceTakenAt);
  }

  @Test
  void aPlacementIsTheWorkspacesTakeTheFirstOneWins() {
    placements.onFrame(placed(AT.plusSeconds(60)));
    placements.onFrame(placed(AT));
    placements.onFrame(placed(BEFORE));

    EvalItem item = item();
    assertEquals(AT, item.workspaceTakenAt);
    assertNull(item.projectId, "named by a qits-projects event later");
    transitions.onFrame(transitioned("TICKET", "IMPLEMENTING", "READY_FOR_DEV", AT));
    assertEquals("qits-2565", item().qualifiedId);
    assertEquals(AT, item().workspaceTakenAt);
  }

  @Test
  void aBlockSetCountsAndAClearedOneDoesNot() {
    Map<String, Object> set =
        payload(
            "entityId", TICKET.toString(),
            "projectId", Fixtures.PROJECT_ID.toString(),
            "archetype", "TICKET",
            "number", 2565,
            "qualifiedId", "qits-2565",
            "status", "IMPLEMENTING",
            "blocked", true,
            "reason", "waiting for the owner",
            "changedAt", AT.toString());
    EventFrame frame = frame("EntityBlockChanged", AT, set);
    blocks.onFrame(frame);
    blocks.onFrame(frame);
    Map<String, Object> cleared = new LinkedHashMap<>(set);
    cleared.put("eventId", UUID.randomUUID().toString());
    cleared.put("blocked", false);
    blocks.onFrame(frame("EntityBlockChanged", AT, cleared));

    List<EvalBlock> rows = rows(EvalBlock.class);
    assertEquals(1, rows.size());
    assertEquals(TICKET, rows.get(0).workId);
  }

  static EventFrame request(String state, Instant at, List<String> branches) {
    Map<String, Object> p =
        payload(
            "releaseRequestId", "rr-7",
            "releaseRequestQualifiedId", "qits-rr-7",
            "projectId", Fixtures.PROJECT_ID.toString(),
            "repoName", "qits-agents-service",
            "state", state,
            "changedAt", at.toString());
    p.put("branches", branches);
    return frame("ReleaseRequestStateChanged", at, p);
  }

  @Test
  void aRequestKeepsItsBranchesAndTheFirstEntryOfEachState() {
    requests.onFrame(request("OPEN", AT, List.of("ticket/qits-2565", "maintenance/bump")));
    requests.onFrame(request("CONFLICTED", AT.plusSeconds(60), null));
    requests.onFrame(request("CONFLICTED", AT.plusSeconds(120), List.of("ticket/qits-2565")));

    EvalRequest request = rows(EvalRequest.class).get(0);
    assertEquals("CONFLICTED", request.state);
    assertArrayEquals(new String[] {"ticket/qits-2565"}, request.branches);
    assertEquals(AT.plusSeconds(120), request.changedAt);
    List<EvalRequestState> states =
        rows(EvalRequestState.class).stream()
            .sorted(Comparator.comparing(s -> s.at))
            .toList();
    assertEquals(List.of("OPEN", "CONFLICTED"), states.stream().map(s -> s.state).toList());
    assertEquals(AT.plusSeconds(60), states.get(1).at, "the first entry");
  }

  static EventFrame step(long stepRunId, String state, Instant envelope) {
    // changedAt left out: the envelope's occurredAt is the time.
    return frame(
        "ReleaseRequestStepChanged",
        envelope,
        payload(
            "stepRunId", stepRunId,
            "projectId", Fixtures.PROJECT_ID.toString(),
            "releaseRequestId", "rr-7",
            "releaseRequestQualifiedId", "qages-rr-7",
            "worktreeId", 8251,
            "generation", 2,
            "phase", "build",
            "step", "build and test",
            "attempt", 1,
            "state", state));
  }

  @Test
  void aStepKeepsItsFirstEventItsFinalOneAndItsBuildAttempt() {
    steps.onFrame(step(108974, "RUNNING", AT.plusSeconds(10)));
    steps.onFrame(step(108974, "QUEUED", AT));
    steps.onFrame(step(108974, "FAILED", AT.plusSeconds(300)));
    steps.onFrame(step(108974, "ENDING", AT.plusSeconds(200))); // late, and not final

    EvalStep row = rows(EvalStep.class).get(0);
    assertEquals(108974L, row.stepRunId);
    assertEquals(AT, row.firstAt);
    assertEquals(AT.plusSeconds(300), row.terminalAt);
    assertEquals("FAILED", row.terminalStatus);
    assertEquals("rr-7", row.requestId);
    assertEquals("8251/2", row.runKey);
  }

  @Test
  void aStepRerunKeepsItsLaterEnd() {
    steps.onFrame(step(108974, "FAILED", AT));
    steps.onFrame(step(108974, "SUCCEEDED", AT.plusSeconds(60)));
    steps.onFrame(step(108974, "FAILED", AT.plusSeconds(30))); // redelivered, older

    EvalStep row = rows(EvalStep.class).get(0);
    assertEquals(AT.plusSeconds(60), row.terminalAt);
    assertEquals("SUCCEEDED", row.terminalStatus);
  }

  @Test
  void aStepWithNoWorktreeIsAnAttemptOfItsOwn() {
    steps.onFrame(
        frame(
            "ReleaseRequestStepChanged",
            AT,
            payload("stepRunId", 5, "releaseRequestId", "rr-7", "state", "SKIPPED")));
    EvalStep row = rows(EvalStep.class).get(0);
    assertEquals("step/5", row.runKey);
    assertEquals("SKIPPED", row.terminalStatus);
  }

  @Test
  void aStepBeforeTheWindowOrWithoutAnIdIsNotWritten() {
    steps.onFrame(step(108974, "SUCCEEDED", BEFORE));
    steps.onFrame(frame("ReleaseRequestStepChanged", AT, payload("state", "SUCCEEDED")));
    assertEquals(List.of(), rows(EvalStep.class));
  }

  @Test
  void activityExitsWaitsAndUsageAreRecordedOnce() {
    EventFrame busy =
        frame(
            "AgentActivityChanged",
            AT,
            payload(
                "agentId", "agent-1",
                "workId", TICKET.toString(),
                "projectId", Fixtures.PROJECT_ID.toString(),
                "activity", "BUSY",
                "at", AT.toString()));
    activity.onFrame(busy);
    activity.onFrame(busy);
    exits.onFrame(
        frame(
            "AgentHarnessExited",
            AT,
            payload("agentId", "agent-1", "workId", TICKET.toString(), "status", "EXITED",
                "exitCode", 1, "stoppedBy", "SELF")));
    exits.onFrame(
        frame(
            "AgentHarnessExited",
            AT,
            payload("agentId", "agent-1", "workId", TICKET.toString(), "status", "EXITED",
                "exitCode", 0, "stoppedBy", "DAEMON_YIELD")));
    waits.onFrame(
        frame(
            "AgentWaitClosed",
            AT,
            payload("agentId", "agent-1", "workId", TICKET.toString(), "waitId", "wait-1",
                "state", "BROKEN", "occurredAt", AT.toString())));
    waits.onFrame(
        frame(
            "ProjectAgentWaitClosed",
            AT,
            payload("waitId", UUID.randomUUID().toString(), "workId", TICKET.toString(),
                "state", "TIMED_OUT", "occurredAt", AT.toString())));
    EventFrame used =
        frame(
            "AgentUsageRecorded",
            AT,
            payload(
                "agentId", "agent-1",
                "workId", TICKET.toString(),
                "projectId", Fixtures.PROJECT_ID.toString(),
                "sessionId", "session-1",
                "model", "claude-opus-5-5",
                "messages", 3,
                "inputTokens", 10,
                "outputTokens", 20,
                "cacheReadTokens", 40,
                "occurredAt", AT.toString()));
    usage.onFrame(used);
    usage.onFrame(used);

    EvalActivity state = rows(EvalActivity.class).get(0);
    assertEquals(1, rows(EvalActivity.class).size());
    assertEquals("WORKSPACE", state.model);
    assertEquals("agent-1", state.subject);
    assertEquals("BUSY", state.state);
    assertEquals(TICKET, state.workId);
    List<EvalExit> exited = rows(EvalExit.class);
    assertEquals(1, exited.size(), "a daemon's yield is no session exit");
    assertEquals(
        List.of("PROJECT_AGENT:TIMED_OUT", "WORKSPACE:BROKEN"),
        rows(EvalWait.class).stream().map(w -> w.model + ":" + w.state).sorted().toList());
    List<EvalUsage> usages = rows(EvalUsage.class);
    assertEquals(1, usages.size());
    assertEquals(3, usages.get(0).messages);
    assertEquals(0, usages.get(0).cacheCreationTokens);
    assertEquals(40, usages.get(0).cacheReadTokens);
  }

  static EventFrame projectAgentChanged(String reportedState, Instant at) {
    return frame(
        "ProjectAgentChanged",
        at,
        payload(
            "projectId", Fixtures.PROJECT_ID.toString(),
            "projectSlug", "qits",
            "agentName", "developer",
            "generation", 1,
            "desiredState", "RUNNING",
            "reportedState", reportedState,
            "declarationHash", "sha256:abc",
            "changedAt", at.toString(),
            "occurredAt", at.toString()));
  }

  @Test
  void aProjectAgentsReportedStateIsRecordedOffItsChangeOncePerEvent() {
    EventFrame busy = projectAgentChanged("BUSY", AT);
    projectAgents.onFrame(busy);
    projectAgents.onFrame(busy); // redelivered
    projectAgents.onFrame(projectAgentChanged("EXITED", AT.plusSeconds(60)));
    projectAgents.onFrame(projectAgentChanged("IDLE", BEFORE)); // before the window

    List<EvalActivity> states =
        rows(EvalActivity.class).stream().sorted(Comparator.comparing(a -> a.at)).toList();
    assertEquals(List.of("BUSY", "EXITED"), states.stream().map(a -> a.state).toList());
    assertEquals("PROJECT_AGENT", states.get(0).model);
    assertEquals("developer", states.get(0).subject);
    assertEquals(Fixtures.PROJECT_ID, states.get(0).projectId);
    assertEquals(AT, states.get(0).at);
    assertNull(states.get(0).workId);
  }

  @Test
  void aReportPublishesTheChangeAndWritesNoLedgerRowItself() {
    agents.report(DEVELOPER, 1, ReportedState.BUSY, "session-1", null);

    assertEquals(1, Fixtures.of(events, ProjectAgentChanged.class).size());
    assertEquals(List.of(), rows(EvalActivity.class), "the ledger is written off the bus only");
  }

  // --- projectId as the project's UUID or its slug (epic qits-2909, qits-3078) ---------------

  static EventFrame busy(Instant at) {
    return frame(
        "AgentActivityChanged",
        at,
        payload(
            "agentId", "agent-1",
            "workId", TICKET.toString(),
            "projectId", Fixtures.PROJECT_ID.toString(),
            "activity", "BUSY",
            "at", at.toString()));
  }

  static EventFrame used(Instant at) {
    return frame(
        "AgentUsageRecorded",
        at,
        payload(
            "agentId", "agent-1",
            "workId", TICKET.toString(),
            "projectId", Fixtures.PROJECT_ID.toString(),
            "sessionId", "session-1",
            "model", "claude-opus-5-5",
            "messages", 3,
            "inputTokens", 10,
            "outputTokens", 20,
            "occurredAt", at.toString()));
  }

  @Test
  void everyLedgerEventStoresTheProjectsUuidWhetherItNamesItByUuidOrSlug() {
    for (String project : ProjectForms.BOTH) {
      arrange();
      transitions.onFrame(
          ProjectForms.naming(transitioned("TICKET", "IMPLEMENTING", "READY_FOR_DEV", AT), project));
      assignments.onFrame(ProjectForms.naming(assigned("developer", AT), project));
      requests.onFrame(ProjectForms.naming(request("OPEN", AT, List.of("ticket/qits-2565")), project));
      steps.onFrame(ProjectForms.naming(step(108974, "QUEUED", AT), project));
      activity.onFrame(ProjectForms.naming(busy(AT), project));
      usage.onFrame(ProjectForms.naming(used(AT), project));
      projectAgents.onFrame(ProjectForms.naming(projectAgentChanged("BUSY", AT), project));

      EvalItem item = item();
      assertEquals(Fixtures.PROJECT_ID, item.projectId, project);
      assertEquals("qits-2565", item.qualifiedId, project);
      assertEquals(AT, item.agentTakenAt, "EntityAssigned naming " + project + " is the agent's take");
      assertEquals("developer", item.agentName, project);
      assertEquals(Fixtures.PROJECT_ID, rows(EvalRequest.class).get(0).projectId, project);
      assertEquals(Fixtures.PROJECT_ID, rows(EvalStep.class).get(0).projectId, project);
      List<EvalActivity> states =
          rows(EvalActivity.class).stream().sorted(Comparator.comparing(a -> a.model)).toList();
      assertEquals(List.of("PROJECT_AGENT", "WORKSPACE"), states.stream().map(a -> a.model).toList());
      states.forEach(a -> assertEquals(Fixtures.PROJECT_ID, a.projectId, project + " " + a.model));
      assertEquals(Fixtures.PROJECT_ID, rows(EvalUsage.class).get(0).projectId, project);
    }
  }

  @Test
  void aSlugNoAgentRowKnowsResolvesThroughQitsProjectsAndIsNeverDropped() {
    String slug = "elsewhere-" + UUID.randomUUID().toString().substring(0, 8);
    UUID elsewhere = UUID.randomUUID();
    StubDirectory directory = Fixtures.directory(new StubDirectory().with(slug, elsewhere));
    directory.down = true;
    EventFrame frame = ProjectForms.naming(step(108974, "QUEUED", AT), slug);

    assertThrows(
        ProjectDirectory.Unavailable.class,
        () -> steps.onFrame(frame),
        "qits-projects down: the event stays owed, offered again");
    assertEquals(List.of(), rows(EvalStep.class));

    directory.down = false;
    steps.onFrame(frame); // offered again
    assertEquals(elsewhere, rows(EvalStep.class).get(0).projectId);
  }

  @Test
  void aSlugNeitherKnowsStoresNoProjectButKeepsTheRow() {
    Fixtures.directory(new StubDirectory());
    steps.onFrame(ProjectForms.naming(step(108974, "QUEUED", AT), "nobody-knows-me"));
    assertNull(rows(EvalStep.class).get(0).projectId);
  }

  /** As qits-eventstream really calls a listener: inside its claiming transaction (see AGENTS.md). */
  @Test
  void aListenerCalledInsideTheClaimingTransactionStillWrites() {
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              enlistEventstream();
              transitions.onFrame(transitioned("TICKET", "VERIFIED", "IMPLEMENTED", AT));
            });
    assertEquals(1, rows(EvalTransition.class).size());
  }

  private void enlistEventstream() {
    try (Connection connection = eventstream.getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute("select 1");
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
