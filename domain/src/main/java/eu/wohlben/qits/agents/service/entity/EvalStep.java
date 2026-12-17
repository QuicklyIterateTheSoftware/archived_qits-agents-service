package eu.wohlben.qits.agents.service.entity;

import eu.wohlben.qits.db.exposure.Technical;
import eu.wohlben.qits.eventstream.Uncaused;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * A release step run ({@code eval_step}, V8), from qits-release's {@code ReleaseRequestStepChanged}
 * (qits-4063): the first event seen for it, its final one, the release request it ran for and the
 * build attempt it belongs to ({@code runKey}: its worktree and generation). The report reads the
 * steps of one attempt as one CI run.
 *
 * <p><b>Technical, uncaused.</b> A raw fact of the evaluation ledger (epic qits-2521): no door
 * serves the row; {@code GET /projects/{project}/evaluation} serves only figures derived from it.
 * Keyed by the step run's id.
 */
@Entity
@Table(name = "eval_step")
@Uncaused
@Technical(
    reason =
        "Evaluation ledger (qits-2521): a raw fact the evaluation door derives its figures from;"
            + " never served as a row.")
public class EvalStep extends PanacheEntityBase {

  @Id
  @Column(name = "step_run_id")
  public Long stepRunId;

  @Column(name = "project_id")
  public UUID projectId;

  @Column(name = "request_id")
  public String requestId;

  @Column(name = "run_key", nullable = false)
  public String runKey;

  @Column(name = "first_at", nullable = false)
  public Instant firstAt;

  @Column(name = "terminal_at")
  public Instant terminalAt;

  @Column(name = "terminal_status")
  public String terminalStatus;
}
