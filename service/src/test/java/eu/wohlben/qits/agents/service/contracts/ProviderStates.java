package eu.wohlben.qits.agents.service.contracts;

import eu.wohlben.qits.agents.service.api.Roles;
import eu.wohlben.qits.agents.service.entity.MigrationState;
import eu.wohlben.qits.agents.service.entity.ReportedState;
import eu.wohlben.qits.agents.service.entity.TurnKind;
import eu.wohlben.qits.agents.service.support.ContractCallers;
import eu.wohlben.qits.agents.service.support.Fixtures;
import eu.wohlben.qits.agents.service.support.LedgerRows;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * <b>qits-agents' provider states</b>: each one clears the store, stages what one consumer
 * situation needs and hands back its parameters. Two callers: {@link GoldenMasterRecordingTest}
 * runs a state before each operation that names it, and {@link ConsumerPactVerificationTest}'s
 * {@code @State} methods delegate here.
 *
 * <p>Both states stage the same agent: qits' {@code developer} at generation 2, RUNNING, last
 * reported IDLE with a session, holding one open and one released claim, one RECOVERY turn pending
 * and one ASSIGNED turn delivered. {@value #A_RUNNING_AGENT_CALLING_AS_ITSELF} also grants the
 * agent's own credential as {@code authorization}, the bearer qits-2519's in-container daemon
 * sends, so every runner door and {@code GET /me} is recorded for the self-caller.
 *
 * <p>Every state starts from an empty store, so applying it twice is the same state, and the ids
 * it stages are fixed.
 */
@ApplicationScoped
public class ProviderStates {

  public static final String A_RUNNING_AGENT = "a running agent";

  public static final String A_RUNNING_AGENT_CALLING_AS_ITSELF =
      "a running agent calling as itself";

  /** qits' developer, holding one pending WAIT turn and nothing else (qits-2597). */
  public static final String A_RUNNING_AGENT_WITH_A_PENDING_WAIT_TURN =
      "a running agent with a pending wait turn";

  /** The same, and its own credential granted as {@code authorization} (qits-2597). */
  public static final String A_RUNNING_AGENT_WITH_A_PENDING_WAIT_TURN_CALLING_AS_ITSELF =
      "a running agent with a pending wait turn calling as itself";

  /**
   * A small evaluation ledger (qits-2521) in the window 2026-11-25T00:00Z to 12:00Z: one WORKSPACE
   * ticket verified with one CI run, one PROJECT_AGENT ticket with usage, the overseer's overhead,
   * and both models' busy and idle states.
   */
  public static final String AN_EVALUATION_LEDGER = "an evaluation ledger";

  /**
   * qits' developer as {@value #A_RUNNING_AGENT} stages it — IDLE, no lease, never moved — and a
   * target to move it to, {@code targetId} (qits-3212). With no lease there is no daemon to check,
   * so the recorded request is forced.
   */
  public static final String A_RUNNING_AGENT_TO_MIGRATE = "a running agent to migrate";

  /**
   * qits' developer as {@value #A_RUNNING_AGENT} stages it, with a REQUESTED move to {@code
   * targetId} from another target, holding no bundle yet (qits-3212).
   */
  public static final String A_RUNNING_AGENT_WITH_A_REQUESTED_MIGRATION =
      "a running agent with a requested migration";

  /**
   * The same move holding a bundle, and the agent's own credential granted as {@code
   * authorization}: what its daemon sees and does while it checks and packs (qits-3212).
   */
  public static final String A_RUNNING_AGENT_WITH_A_REQUESTED_MIGRATION_CALLING_AS_ITSELF =
      "a running agent with a requested migration calling as itself";

  /**
   * qits' developer with a RESTORING move holding the bundle {@link #BUNDLE}, and its own credential
   * granted as {@code authorization}: what the daemon in the new container restores (qits-3212).
   */
  public static final String A_RUNNING_AGENT_WITH_A_RESTORING_MIGRATION_CALLING_AS_ITSELF =
      "a running agent with a restoring migration calling as itself";

  /** The bundle the migration states hold, and the one the recorded upload sends. */
  public static final String BUNDLE = "contract-bundle\n";

  /** Who the operator recordings call as. */
  public static final String OPERATOR = "operator";

  /** The bearer the self-caller presents: the agent's own commissioned token. */
  public static final String SELF_BEARER = "Bearer qits_tok_contract-developer";

  static final UUID AGENT = UUID.fromString("7d4ef290-a4b5-46d7-8273-8e9fa0b1c2d3");

  static final UUID PENDING_TURN = UUID.fromString("8e5f03a1-b5c6-47e8-9384-9fa0b1c2d3e4");

  static final UUID DELIVERED_TURN = UUID.fromString("9f6014b2-c6d7-48f9-a495-a0b1c2d3e4f5");

  static final UUID OPEN_ITEM = UUID.fromString("a07125c3-d7e8-490a-b5a6-b1c2d3e4f5a6");

  static final UUID RELEASED_ITEM = UUID.fromString("b18236d4-e8f9-4a1b-86b7-c2d3e4f5a6b7");

  static final UUID WAIT_TURN = UUID.fromString("c29347e5-f9a0-4b2c-97c8-d3e4f5a6b7c8");

  static final UUID MIGRATION = UUID.fromString("d3a458f6-0ab1-4c3d-88d9-e4f5a6b7c8d9");

  /** The target a move goes to. */
  static final UUID TARGET = UUID.fromString("e4b56907-1bc2-4d4e-99ea-f5a6b7c8d9ea");

  /** The target the moved agent ran on. */
  static final UUID FROM_TARGET = UUID.fromString("f5c67a18-2cd3-4e5f-8afb-a6b7c8d9eafb");

  /** What a state hands back: its parameters, keys sorted, and no unique tokens. */
  public record Setup(Map<String, String> params) {
    public List<String> uniqueTokens() {
      return List.of();
    }
  }

  private final Map<String, Supplier<Setup>> states = new LinkedHashMap<>();

  @Inject Fixtures fixtures;

  public ProviderStates() {
    states.put(A_RUNNING_AGENT, this::aRunningAgent);
    states.put(A_RUNNING_AGENT_CALLING_AS_ITSELF, this::aRunningAgentCallingAsItself);
    states.put(
        A_RUNNING_AGENT_WITH_A_PENDING_WAIT_TURN, this::aRunningAgentWithAPendingWaitTurn);
    states.put(
        A_RUNNING_AGENT_WITH_A_PENDING_WAIT_TURN_CALLING_AS_ITSELF,
        this::aRunningAgentWithAPendingWaitTurnCallingAsItself);
    states.put(AN_EVALUATION_LEDGER, this::anEvaluationLedger);
    states.put(A_RUNNING_AGENT_TO_MIGRATE, this::aRunningAgentToMigrate);
    states.put(
        A_RUNNING_AGENT_WITH_A_REQUESTED_MIGRATION, this::aRunningAgentWithARequestedMigration);
    states.put(
        A_RUNNING_AGENT_WITH_A_REQUESTED_MIGRATION_CALLING_AS_ITSELF,
        this::aRunningAgentWithARequestedMigrationCallingAsItself);
    states.put(
        A_RUNNING_AGENT_WITH_A_RESTORING_MIGRATION_CALLING_AS_ITSELF,
        this::aRunningAgentWithARestoringMigrationCallingAsItself);
  }

  public Set<String> names() {
    return Collections.unmodifiableSet(states.keySet());
  }

  public Setup setUp(String state) {
    Supplier<Setup> setup = states.get(state);
    if (setup == null) {
      throw new IllegalArgumentException(
          "No provider state '" + state + "' — this provider answers for " + states.keySet());
    }
    return setup.get();
  }

  public Map<String, String> params(String state) {
    return setUp(state).params();
  }

  /** The state's slug: lower-cased, every run of non-alphanumerics replaced by {@code -}. */
  public static String slug(String state) {
    return state.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-");
  }

  // --- the states ------------------------------------------------------------------------------

  /** qits' developer at generation 2, with claims and turns. */
  private Setup aRunningAgent() {
    stage();
    return new Setup(Collections.unmodifiableMap(params()));
  }

  /** The same agent, and its own credential granted as {@code authorization}. */
  private Setup aRunningAgentCallingAsItself() {
    stage();
    ContractCallers.bearer(SELF_BEARER, Fixtures.subject(Fixtures.PROJECT, "developer"), Roles.AGENT);
    Map<String, String> params = params();
    params.put("authorization", SELF_BEARER);
    return new Setup(Collections.unmodifiableMap(params));
  }

  /**
   * qits' developer, generation 2, RUNNING, holding one pending WAIT turn and nothing else — the
   * text {@code control.WaitNotices} renders for a MATCHED wait with a {@code matchedEventId}
   * (qits-2597).
   */
  private Setup aRunningAgentWithAPendingWaitTurn() {
    stageWaitTurn();
    return new Setup(Collections.unmodifiableMap(waitTurnParams()));
  }

  /** The same, and its own credential granted as {@code authorization}. */
  private Setup aRunningAgentWithAPendingWaitTurnCallingAsItself() {
    stageWaitTurn();
    ContractCallers.bearer(SELF_BEARER, Fixtures.subject(Fixtures.PROJECT, "developer"), Roles.AGENT);
    Map<String, String> params = waitTurnParams();
    params.put("authorization", SELF_BEARER);
    return new Setup(Collections.unmodifiableMap(params));
  }

  /** See {@link #AN_EVALUATION_LEDGER}. */
  private Setup anEvaluationLedger() {
    fixtures.clear();
    fixtures.agent(AGENT, "developer", 2);
    Instant t = Instant.parse("2026-11-25T00:00:00Z");
    fixtures.claim(AGENT, LedgerRows.work("qits-202"), "qits-202", t.plusSeconds(7200), null);
    fixtures.persist(
        LedgerRows.item("qits-201", "TICKET", t.plusSeconds(3600), null),
        LedgerRows.transition("qits-201", "IMPLEMENTING", t.plusSeconds(3600)),
        LedgerRows.transition("qits-201", "VERIFIED", t.plusSeconds(5 * 3600)),
        LedgerRows.request("rr-201", "FINALIZED", t.plusSeconds(6 * 3600), "ticket/qits-201"),
        LedgerRows.requestState("rr-201", "FINALIZED", t.plusSeconds(6 * 3600)),
        // qits-4063: one qits-release build attempt, two steps, read as the one CI run.
        LedgerRows.step(201, "rr-201", "9201/1", t.plusSeconds(2 * 3600), t.plusSeconds(2 * 3600 + 600), "SUCCEEDED"),
        LedgerRows.step(202, "rr-201", "9201/1", t.plusSeconds(2 * 3600 + 60), t.plusSeconds(2 * 3600 + 1800), "SUCCEEDED"),
        LedgerRows.usage("qits-201", "claude-opus-5-5", 2, 100, 10, 5, 1000, t.plusSeconds(7200)),
        LedgerRows.activity("WORKSPACE", "ws-agent-201", "BUSY", t.plusSeconds(3600)),
        LedgerRows.activity("WORKSPACE", "ws-agent-201", "IDLE", t.plusSeconds(3 * 3600)),
        LedgerRows.activity("WORKSPACE", "ws-agent-201", "ENDED", t.plusSeconds(5 * 3600)),
        LedgerRows.item("qits-202", "TICKET", null, t.plusSeconds(7200)),
        LedgerRows.transition("qits-202", "IMPLEMENTING", t.plusSeconds(7200)),
        LedgerRows.message(AGENT, "qits-202", "claude-opus-5-5", 12, 340, 0, 51234, t.plusSeconds(3 * 3600)),
        LedgerRows.message(AGENT, null, "claude-opus-5-5", 3, 20, 100, 0, t.plusSeconds(3600)),
        LedgerRows.activity("PROJECT_AGENT", "developer", "BUSY", t.plusSeconds(7200)),
        LedgerRows.activity("PROJECT_AGENT", "developer", "IDLE", t.plusSeconds(4 * 3600)));
    Map<String, String> params = new TreeMap<>();
    params.put("project", Fixtures.PROJECT);
    return new Setup(Collections.unmodifiableMap(params));
  }

  /** See {@link #A_RUNNING_AGENT_TO_MIGRATE}. */
  private Setup aRunningAgentToMigrate() {
    stage();
    Map<String, String> params = agentParams();
    params.put("targetId", TARGET.toString());
    return new Setup(Collections.unmodifiableMap(params));
  }

  /** See {@link #A_RUNNING_AGENT_WITH_A_REQUESTED_MIGRATION}. */
  private Setup aRunningAgentWithARequestedMigration() {
    stageMigration(MigrationState.REQUESTED, null);
    return new Setup(Collections.unmodifiableMap(migrationParams()));
  }

  /** See {@link #A_RUNNING_AGENT_WITH_A_REQUESTED_MIGRATION_CALLING_AS_ITSELF}. */
  private Setup aRunningAgentWithARequestedMigrationCallingAsItself() {
    stageMigration(MigrationState.REQUESTED, BUNDLE.getBytes(StandardCharsets.UTF_8));
    return new Setup(Collections.unmodifiableMap(asItself(migrationParams())));
  }

  /** See {@link #A_RUNNING_AGENT_WITH_A_RESTORING_MIGRATION_CALLING_AS_ITSELF}. */
  private Setup aRunningAgentWithARestoringMigrationCallingAsItself() {
    stageMigration(MigrationState.RESTORING, BUNDLE.getBytes(StandardCharsets.UTF_8));
    return new Setup(Collections.unmodifiableMap(asItself(migrationParams())));
  }

  /** qits' developer as {@link #stage} leaves it, with one move in {@code state}. */
  private void stageMigration(MigrationState state, byte[] bundle) {
    stage();
    var migration =
        fixtures.migration(
            MIGRATION, AGENT, state, TARGET, null, false, bundle,
            Instant.parse("2026-11-20T11:00:00Z"));
    fixtures.migrationFrom(migration.id, FROM_TARGET);
  }

  /** Grants the agent's own credential and names it as {@code authorization}. */
  private static Map<String, String> asItself(Map<String, String> params) {
    ContractCallers.bearer(SELF_BEARER, Fixtures.subject(Fixtures.PROJECT, "developer"), Roles.AGENT);
    params.put("authorization", SELF_BEARER);
    return params;
  }

  private static Map<String, String> agentParams() {
    Map<String, String> params = new TreeMap<>();
    params.put("project", Fixtures.PROJECT);
    params.put("name", "developer");
    return params;
  }

  private static Map<String, String> migrationParams() {
    Map<String, String> params = agentParams();
    params.put("migrationId", MIGRATION.toString());
    return params;
  }

  private void stageWaitTurn() {
    fixtures.clear();
    fixtures.agent(AGENT, "developer", 2);
    fixtures.turn(
        WAIT_TURN,
        AGENT,
        2,
        TurnKind.WAIT,
        "(wait \"ci green\" for qits-2518 matched BuildStatusChanged"
            + " 0f3c2a4e-5b6c-47d8-8e9f-a0b1c2d3e4f5)",
        Instant.parse("2026-11-23T10:00:00Z"),
        null);
  }

  private static Map<String, String> waitTurnParams() {
    Map<String, String> params = new TreeMap<>();
    params.put("project", Fixtures.PROJECT);
    params.put("name", "developer");
    params.put("turnId", WAIT_TURN.toString());
    return params;
  }

  private void stage() {
    fixtures.clear();
    Instant claimed = Instant.parse("2026-11-20T09:00:00Z");
    fixtures.agent(AGENT, "developer", 2);
    fixtures.reported(AGENT, ReportedState.IDLE, 2, "session-contract");
    fixtures.claim(AGENT, OPEN_ITEM, "qits-101", claimed, null);
    fixtures.claim(AGENT, RELEASED_ITEM, "qits-100", claimed.minusSeconds(3600), claimed);
    fixtures.turn(
        DELIVERED_TURN,
        AGENT,
        1,
        TurnKind.ASSIGNED,
        "(a person has assigned qits-101 to you)",
        claimed,
        claimed.plusSeconds(5));
    fixtures.turn(
        PENDING_TURN,
        AGENT,
        2,
        TurnKind.RECOVERY,
        "You were restarted; read your claims and carry on.",
        claimed.plusSeconds(60),
        null);
  }

  private static Map<String, String> params() {
    Map<String, String> params = new TreeMap<>();
    params.put("project", Fixtures.PROJECT);
    params.put("name", "developer");
    params.put("turnId", PENDING_TURN.toString());
    return params;
  }
}
