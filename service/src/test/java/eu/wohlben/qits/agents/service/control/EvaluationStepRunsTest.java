package eu.wohlben.qits.agents.service.control;

import static eu.wohlben.qits.agents.service.support.LedgerRows.step;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import eu.wohlben.qits.agents.service.entity.EvalRun;
import eu.wohlben.qits.agents.service.entity.EvalStep;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * {@link Evaluation#stepRuns} (qits-4063): qits-release's step runs read as the CI runs qits-ci
 * used to report, one per build attempt (a request's worktree at one generation).
 */
class EvaluationStepRunsTest {

  static final Instant T = Instant.parse("2026-12-17T21:00:00Z");

  static Instant s(long seconds) {
    return T.plusSeconds(seconds);
  }

  static List<EvalRun> runs(List<EvalStep> steps) {
    return Evaluation.stepRuns(steps).stream()
        .sorted(Comparator.comparing((EvalRun r) -> r.runId))
        .toList();
  }

  @Test
  void theStepsOfOneAttemptAreOneRunFromTheFirstEventToTheLastEnd() {
    List<EvalRun> runs =
        runs(
            List.of(
                step(1, "rr-1", "8251/1", s(10), s(40), "SUCCEEDED"),
                step(2, "rr-1", "8251/1", s(0), s(90), "SKIPPED"),
                step(3, "rr-1", "8251/1", s(5), s(60), "SUCCEEDED")));

    assertEquals(1, runs.size());
    EvalRun run = runs.get(0);
    assertEquals("rr-1/8251/1", run.runId);
    assertEquals("rr-1", run.requestId);
    assertEquals(s(0), run.firstAt);
    assertEquals(s(90), run.terminalAt);
    assertEquals("SUCCESS", run.terminalStatus);
  }

  @Test
  void anAttemptIsRedWithTheStateOfItsFirstStepThatDidNotSucceed() {
    EvalRun run =
        runs(
                List.of(
                    step(1, "rr-1", "8251/1", s(0), s(30), "SUCCEEDED"),
                    step(2, "rr-1", "8251/1", s(0), s(80), "SUPERSEDED"),
                    step(3, "rr-1", "8251/1", s(0), s(50), "FAILED")))
            .get(0);
    assertEquals("FAILED", run.terminalStatus);
    assertEquals(s(80), run.terminalAt);
  }

  @Test
  void anAttemptWithAStepStillOpenHasNotEnded() {
    EvalRun run =
        runs(
                List.of(
                    step(1, "rr-1", "8251/1", s(0), s(30), "FAILED"),
                    step(2, "rr-1", "8251/1", s(0), null, null)))
            .get(0);
    assertNull(run.terminalAt);
    assertNull(run.terminalStatus);
  }

  @Test
  void eachGenerationAndEachRequestIsAnAttemptOfItsOwn() {
    List<EvalRun> runs =
        runs(
            List.of(
                step(1, "rr-1", "8251/1", s(0), s(30), "SUPERSEDED"),
                step(2, "rr-1", "8251/2", s(40), s(90), "SUCCEEDED"),
                step(3, "rr-2", "8251/2", s(40), s(90), "SUCCEEDED")));
    assertEquals(
        List.of("rr-1/8251/1", "rr-1/8251/2", "rr-2/8251/2"),
        runs.stream().map(r -> r.runId).toList());
    assertEquals(
        List.of("SUPERSEDED", "SUCCESS", "SUCCESS"),
        runs.stream().map(r -> r.terminalStatus).toList());
  }

  @Test
  void anAttemptThatOnlySkippedRanNothingAndIsNoRun() {
    assertEquals(
        List.of(),
        Evaluation.stepRuns(
            List.of(
                step(1, "rr-1", "8256/1", s(0), s(1), "SKIPPED"),
                step(2, "rr-1", "8256/1", s(0), s(1), "SKIPPED"))));
  }
}
