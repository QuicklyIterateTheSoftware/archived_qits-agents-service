package eu.wohlben.qits.agents.service.api;

import eu.wohlben.qits.agents.runtime.SystemLeasesApi;
import eu.wohlben.qits.agents.service.events.AgentActivityChanged;
import eu.wohlben.qits.agents.service.events.AgentHarnessExited;
import eu.wohlben.qits.agents.service.events.AgentPlaced;
import eu.wohlben.qits.agents.service.events.AgentUsageRecorded;
import eu.wohlben.qits.agents.service.events.AgentWaitClosed;
import eu.wohlben.qits.agents.service.events.EntityAssigned;
import eu.wohlben.qits.agents.service.events.EntityBlockChanged;
import eu.wohlben.qits.agents.service.events.EntityCommented;
import eu.wohlben.qits.agents.service.events.ReleaseRequestThreadCommented;
import eu.wohlben.qits.agents.service.events.EntityTransitioned;
import eu.wohlben.qits.agents.service.events.ProjectAgentChanged;
import eu.wohlben.qits.agents.service.events.ProjectAgentWaitClosed;
import eu.wohlben.qits.agents.service.events.ProjectAgentWaitNotice;
import eu.wohlben.qits.agents.service.events.ReleaseRequestStateChanged;
import eu.wohlben.qits.agents.service.events.ReleaseRequestStepChanged;
import eu.wohlben.qits.agents.service.idp.IdpTokensApi;
import eu.wohlben.qits.agents.service.projects.ProjectsApi;
import eu.wohlben.qits.eventstream.control.EventEnvelope;
import eu.wohlben.qits.eventstream.control.EventFrame;
import io.quarkus.runtime.annotations.RegisterForReflection;

/**
 * Native-image reflection registration for every type Jackson touches on this API, for the event
 * the bus serializes, for the consumed events the listeners bind and for the outbound clients' bodies and answers. Several of them ride in
 * {@code Response.entity(...)}, which hides the type from the build-time analysis: in the native
 * binary that is a 500 behind a green JVM suite.
 *
 * <p><b>A new served type joins this list in the commit that adds it</b>; ApiWireReflectionTest
 * fails naming any nested type of {@link AgentsWire} or {@link EvaluationWire} and any record of {@link ProjectsApi},
 * {@link IdpTokensApi} or {@link SystemLeasesApi} left out.
 */
@RegisterForReflection(
    targets = {
      AgentsWire.AgentSummaryDto.class,
      AgentsWire.AgentDto.class,
      AgentsWire.ClaimDto.class,
      AgentsWire.TurnDto.class,
      AgentsWire.LaunchDto.class,
      AgentsWire.LaunchMigration.class,
      AgentsWire.MigrationRequest.class,
      AgentsWire.MigrationReport.class,
      AgentsWire.MigrationDto.class,
      AgentsWire.ReportRequest.class,
      AgentsWire.UsageReport.class,
      AgentsWire.UsageMessage.class,
      AgentsWire.MeDto.class,
      AgentsWire.ErrorBody.class,
      // The evaluation door (qits-2521).
      EvaluationWire.EvaluationDto.class,
      EvaluationWire.ModelDto.class,
      EvaluationWire.PercentilesDto.class,
      EvaluationWire.TokensDto.class,
      EvaluationWire.PerVerifiedDto.class,
      EvaluationWire.ItemDto.class,
      ProjectAgentChanged.class,
      // The qits-projects events the durable listeners bind with CanonicalJson.payloadTo: not
      // QitsEvents, so the library's own registration does not reach them.
      EntityAssigned.class,
      EntityCommented.class,
      ReleaseRequestThreadCommented.class,
      ReleaseRequestThreadCommented.Anchor.class,
      ReleaseRequestThreadCommented.Recipient.class,
      ReleaseRequestThreadCommented.AnchorBranch.class,
      ProjectAgentWaitClosed.class,
      ProjectAgentWaitNotice.class,
      // The evaluation ledger's consumptions (bus/Eval*Listener, qits-2521).
      EntityTransitioned.class,
      EntityTransitioned.Entity.class,
      EntityBlockChanged.class,
      ReleaseRequestStateChanged.class,
      ReleaseRequestStepChanged.class,
      AgentPlaced.class,
      AgentActivityChanged.class,
      AgentHarnessExited.class,
      AgentWaitClosed.class,
      AgentUsageRecorded.class,
      // ProjectAgentChanged, above, is consumed too (bus/EvalProjectAgentsListener).
      // qits-eventstream serializes with its own ObjectMapper, so nothing registers its PUT body or
      // the frames it reads for us: without these the native image publishes nothing, silently.
      EventEnvelope.class,
      EventFrame.class,
      // The outbound clients' bodies and answers.
      ProjectsApi.ProjectList.class,
      ProjectsApi.Entry.class,
      ProjectsApi.Project.class,
      IdpTokensApi.Commission.class,
      IdpTokensApi.Commissioned.class,
      IdpTokensApi.GitRefsReplacement.class,
      SystemLeasesApi.LeaseRequest.class,
      SystemLeasesApi.SpecRequest.class,
      SystemLeasesApi.LeaseSpec.class,
      SystemLeasesApi.Limits.class,
      SystemLeasesApi.Lease.class,
      SystemLeasesApi.LeaseSpecView.class,
      SystemLeasesApi.WorkVolumePurge.class
    },
    classNames = {
      "eu.wohlben.qits.eventstream.control.EventPage",
      "eu.wohlben.qits.eventstream.control.CanonicalJson$QitsEventMixin"
    })
public final class ApiWireReflection {

  private ApiWireReflection() {}
}
