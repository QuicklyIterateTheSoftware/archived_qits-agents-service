package eu.wohlben.qits.agents.service.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.quarkus.runtime.annotations.RegisterForReflection;
import java.time.Instant;
import java.util.UUID;

/**
 * <b>Consumed, not published</b>: this service's copy of qits-release's {@code
 * ReleaseRequestStepChanged}, read off the durable consumption {@code eval-steps} ({@code
 * bus/EvalStepsListener}) into the evaluation ledger (epic qits-2521; qits-4063, since qits-ci and
 * its {@code BuildStatusChanged} are retired). A step run of a release request moved to {@code
 * state}; the steps of one worktree at one {@code generation} are one build attempt.
 *
 * <p>Bound by name and lenient to fields this copy does not know; a field the producer leaves out
 * binds as null. It is deliberately not a {@code QitsEvent}: nothing here publishes it.
 */
@RegisterForReflection
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReleaseRequestStepChanged(
    UUID eventId,
    Long stepRunId,
    String projectId,
    String releaseRequestId,
    String releaseRequestQualifiedId,
    Long worktreeId,
    Integer generation,
    String phase,
    String step,
    Integer attempt,
    String state,
    Instant changedAt) {}
