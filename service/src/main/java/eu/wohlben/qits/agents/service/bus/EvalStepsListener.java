package eu.wohlben.qits.agents.service.bus;

import eu.wohlben.qits.agents.service.events.ReleaseRequestStepChanged;
import eu.wohlben.qits.eventstream.control.EventFrame;
import jakarta.enterprise.context.ApplicationScoped;

/**
 * qits-release's {@code ReleaseRequestStepChanged}: each release step run's states and its request,
 * the CI runs the evaluation counts since qits-ci is retired (qits-4063). Consumed durably into the
 * evaluation ledger (epic qits-2521), the way every {@link EvalListener} is.
 */
@ApplicationScoped
public class EvalStepsListener extends EvalListener<ReleaseRequestStepChanged> {

  /** The storage key, not a label (see {@link AssignmentListener#CONSUMER_ID}). */
  static final String CONSUMER_ID = "eval-steps";

  static final String SIGNATURE = "ReleaseRequestStepChanged";

  public EvalStepsListener() {
    super(CONSUMER_ID, SIGNATURE, ReleaseRequestStepChanged.class);
  }

  @Override
  void apply(ReleaseRequestStepChanged event, EventFrame frame) {
    ledger.stepChanged(event, frame.occurredAt());
  }
}
