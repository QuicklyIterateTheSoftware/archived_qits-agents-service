package eu.wohlben.qits.agents.runtime;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.DELETE;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.eclipse.microprofile.rest.client.inject.RegisterRestClient;

/**
 * qits-system's lease doors, as this service — the {@code AGENT} tenant, by its {@code qits} client
 * id {@code qits-agents} — asks them (qits-2519). Each method is named after the operation it calls
 * and is a row of {@code pacts/qits-agents-service_qits-system-goservice.json} ({@code
 * contracts/consumer/SystemPactTest}). The bearer is this service's own ({@code
 * projects/ServiceBearer}: {@code qits:system}, audience {@code qits-platform}).
 *
 * <p>The address is {@code qits.agents.system.url} (scheme, host and port, no path); qits-system
 * serves its own {@code /system/api} segment. {@link SystemLeasesClient} is the one caller.
 */
@Path("/system/api")
@RegisterRestClient(configKey = "qits-system")
public interface SystemLeasesApi {

  @POST
  @Path("/leases")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  Lease createLease(@HeaderParam(HttpHeaders.AUTHORIZATION) String authorization, LeaseRequest request);

  @GET
  @Path("/leases/{leaseId}")
  @Produces(MediaType.APPLICATION_JSON)
  Lease getLease(
      @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization,
      @PathParam("leaseId") UUID leaseId);

  /** This tenant's own leases: read only to adopt a lease a crash left unrecorded. */
  @GET
  @Path("/leases")
  @Produces(MediaType.APPLICATION_JSON)
  List<Lease> listLeases(@HeaderParam(HttpHeaders.AUTHORIZATION) String authorization);

  @PUT
  @Path("/leases/{leaseId}/spec")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  Lease replaceLeaseSpec(
      @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization,
      @PathParam("leaseId") UUID leaseId,
      SpecRequest request);

  @DELETE
  @Path("/leases/{leaseId}")
  @Produces(MediaType.APPLICATION_JSON)
  Lease endLease(
      @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization,
      @PathParam("leaseId") UUID leaseId);

  /**
   * {@code DELETE /work-volumes/{workKey}}: this tenant's work volume purged (qits-3212), so the
   * agent's next lease is placed afresh rather than pinned to the target that holds it. 202 the
   * purge is asked for; 404 there is none; 409 {@code WORK_VOLUME_IN_USE} a live lease holds it.
   */
  @DELETE
  @Path("/work-volumes/{workKey}")
  @Produces(MediaType.APPLICATION_JSON)
  WorkVolumePurge purgeWorkVolume(
      @HeaderParam(HttpHeaders.AUTHORIZATION) String authorization,
      @PathParam("workKey") String workKey);

  /**
   * {@code POST /leases}'s body. The owner ref names the agent; {@code projectId} names the agent's
   * project, which qits-system records on the lease and its {@code TargetLeaseChanged} names by slug
   * (qits-2907). Null leaves it out of the body, so a request that names no project is the shape it
   * was before the field. {@code pinTargetId} (consider this target only) and {@code avoidTargetId}
   * (any other target first) place a moved agent's lease (qits-3212); null leaves each out, so an
   * ordinary lease's body is what it was before them.
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record LeaseRequest(
      String slotType,
      String ownerRef,
      UUID projectId,
      String workKey,
      int priority,
      LeaseSpec spec,
      UUID pinTargetId,
      UUID avoidTargetId) {}

  /** {@code DELETE /work-volumes/{workKey}}'s answer: the volume whose purge was asked for. */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record WorkVolumePurge(
      String ownerApp, String workKey, UUID targetId, String volumeName, Instant purgeRequestedAt) {}

  /** {@code PUT /leases/{id}/spec}'s body. */
  record SpecRequest(LeaseSpec spec) {}

  /**
   * {@code LeaseSpec{image, env, user, limits}}. The environment carries the agent's token, so the
   * record never prints it.
   */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record LeaseSpec(String image, Map<String, String> env, String user, Limits limits) {
    @Override
    public String toString() {
      return "LeaseSpec[image=" + image + ", env=" + (env == null ? null : env.keySet())
          + ", user=" + user + ", limits=" + limits + "]";
    }
  }

  /** {@code LeaseSpec.limits}; an unset limit is left out. */
  @JsonInclude(JsonInclude.Include.NON_NULL)
  record Limits(String memory, String memorySwap, Long pidsLimit, String cpus, Integer oomScoreAdj) {}

  /**
   * One lease as qits-system answers it, narrowed to what the runtime reads. {@code specHash} is
   * qits-system's sha256 of the canonical spec it holds — the same {@link AgentSpecs#hash} computes,
   * which is how a roll is decided without a stored copy of the spec (env values are redacted on
   * every answer). {@code spec} is read for its image alone — what a roll compares tags by
   * (qits-2667); it is null when qits-system answers none. {@code targetId} is the execution target
   * the lease is placed on, null while it is QUEUED — what a move avoids and starts from (qits-3212).
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record Lease(
      UUID id,
      String slotType,
      String ownerRef,
      String workKey,
      String state,
      String specHash,
      Integer exitCode,
      String detail,
      LeaseSpecView spec,
      UUID targetId) {

    public LeaseState leaseState() {
      return LeaseState.parse(state);
    }

    /** The image the lease runs, or null when the answer carries none. */
    public String image() {
      return spec == null ? null : spec.image();
    }
  }

  /**
   * A lease's {@code spec} as an answer carries it, narrowed to its image: every env value is
   * redacted there, and nothing else of it is read.
   */
  @JsonIgnoreProperties(ignoreUnknown = true)
  record LeaseSpecView(String image) {}

  /** A lease's life, as qits-system spells it; {@link #UNKNOWN} for a word this build does not know. */
  enum LeaseState {
    QUEUED,
    GRANTED,
    RUNNING,
    EXITED,
    FAILED,
    ENDING,
    ENDED,
    UNKNOWN;

    public static LeaseState parse(String value) {
      if (value == null) {
        return UNKNOWN;
      }
      try {
        return valueOf(value.trim().toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException unknown) {
        return UNKNOWN;
      }
    }

    /** Every state but ENDED holds the work key: qits-system refuses a second lease for it. */
    public boolean live() {
      return this != ENDED;
    }
  }
}
