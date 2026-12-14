package eu.wohlben.qits.agents.runtime;

import eu.wohlben.qits.agents.runtime.SystemLeasesApi.Lease;
import eu.wohlben.qits.agents.runtime.SystemLeasesApi.LeaseSpec;
import eu.wohlben.qits.agents.runtime.SystemLeasesClient.LeaseRefused;
import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import eu.wohlben.qits.agents.service.entity.ReportedState;
import eu.wohlben.qits.agentsdaemon.protocol.AgentImage;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Rolls a live AGENT lease onto the agent's current spec (qits-2519) — qits-projects-service's {@code
 * deskhost/FrontDeskSpecRoll}. When {@link AgentSpecs#hash} of {@link AgentSpecs#compose} differs
 * from the {@code specHash} qits-system answers for the lease — the image tag after a pin bump of
 * {@code qits-agents-daemon-protocol}, a rotated token — the spec is replaced ({@code PUT
 * /system/api/leases/{id}/spec}). The target recreates the container on the same work volume and the
 * daemon resumes the same generation from {@code launch}. An unchanged spec sends nothing.
 *
 * <p>The comparison needs no stored copy of the spec: qits-system hashes the spec it was sent
 * exactly as {@link AgentSpecs#hash} does (its {@code LeaseSpecs.hash}), and its answers redact
 * every env value, so the hash is the one thing a reader can compare a token by.
 *
 * <p><b>The platform CA's anchors never move this hash on their own</b> (qits-2636). {@link
 * AgentSpecs#compose} reads {@code agent.trustAnchors} — the bundle {@link AgentLeases#apply} froze
 * on the row when this lease was asked for — never qits-trust-core's live bundle, which this class
 * does not inject at all. So a CA rotation changes nothing this method composes, and {@link #roll}
 * answers {@code false} for it exactly as it does for an unchanged image or token; the new bundle
 * reaches the agent only at its next lease.
 *
 * <p><b>Never backwards</b> (qits-2667). During a rolling deploy two instances of this service run
 * side by side, and each composes its own pinned image, {@code qits/agent:<AgentImage.VERSION>}. The
 * older instance would roll a lease the newer one just rolled back onto its older image; every roll
 * restarts the container, the restart's {@code ProjectAgentChanged} sweeps again on whichever
 * instance hears it, and the two ping-pong. So a roll never moves a lease to an older {@code
 * qits/agent} tag: when the lease already runs a newer one, {@link #roll} sends nothing and answers
 * {@code false} ({@link #newerAgentTag}). The consequence: after a deliberate rollback of this
 * service, live leases keep the newer image until they are leased again.
 *
 * <p><b>A new image waits for a quiet moment</b> (qits-3932) — qits-projects' desk {@code roll()}:
 * a spec whose <em>only</em> difference is the image (a pin bump of {@code
 * qits-agents-daemon-protocol} after a release) is unrequested, and recreating the container
 * would kill the agent mid-turn along with every subagent it runs. So it rolls only once the agent
 * is {@link #quiet}: its last report is not BUSY (the daemon reports a waiting session as BUSY too)
 * and no report arrived within {@code qits.agents.runtime.roll-quiet-window} (30 min). Every other
 * change — a rotated token, new limits or user from this service's settings, with or without a new
 * image beside it — was asked for, and rolls at once as before. Restarts, new generations and
 * moves never come through here: the daemon and {@link AgentMigrations} carry those.
 *
 * <p>Why 30 minutes, the desk's window, rather than a shorter one: the report is precise about the
 * agent's own turn (UserPromptSubmit is BUSY, Stop is IDLE) but blind to background subagents. A
 * session that dispatched one and ended its turn reports IDLE while the subagent works on, so a
 * short window would still kill it. The window is what covers that; a window of zero or less is
 * never quiet, and the image then waits for the agent's next lease.
 */
@ApplicationScoped
public class AgentSpecRoll {

  private static final Logger LOG = Logger.getLogger(AgentSpecRoll.class);

  @Inject AgentSpecs specs;

  @Inject SystemLeasesClient system;

  @ConfigProperty(name = "qits.agents.runtime.roll-quiet-window", defaultValue = "PT30M")
  Duration quietWindow;

  /** A suite's window, without restarting the application; null reads the config. */
  private volatile Duration quietWindowOverride;

  /** The spec hash each lease was last logged as waiting for, so a wait is logged once, not per pass. */
  private final Map<UUID, String> waitLogged = new ConcurrentHashMap<>();

  public void quietWindowOverride(Duration window) {
    this.quietWindowOverride = window;
  }

  private Duration quietWindow() {
    Duration override = quietWindowOverride;
    return override != null ? override : quietWindow;
  }

  /** Replaces {@code lease}'s spec when it is not the agent's current one; true when it landed. */
  public boolean roll(ProjectAgent agent, Lease lease) {
    if (agent == null
        || lease == null
        || lease.id() == null
        || !lease.id().equals(agent.leaseId)
        || lease.specHash() == null
        || agent.tokenValue == null
        || agent.tokenValue.isBlank()) {
      return false;
    }
    LeaseSpec spec;
    try {
      spec = specs.compose(agent);
    } catch (RuntimeException e) {
      LOG.warnf("Could not compose the container of agent %s/%s: %s", agent.projectSlug, agent.name, e.getMessage());
      return false;
    }
    String hash = AgentSpecs.hash(spec);
    if (hash.equals(lease.specHash())) {
      return false;
    }
    String leaseTag = agentTag(lease.image());
    String ownTag = agentTag(spec.image());
    if (newerAgentTag(leaseTag, ownTag)) {
      LOG.infof(
          "Not rolling AGENT lease %s of agent %s/%s back from image tag %s to this instance's older %s",
          lease.id(), agent.projectSlug, agent.name, leaseTag, ownTag);
      return false;
    }
    if (imageOnly(spec, lease) && !quiet(agent, Instant.now())) {
      if (!hash.equals(waitLogged.put(lease.id(), hash))) {
        LOG.infof(
            "AGENT lease %s of agent %s/%s has a new image %s and the agent is in use; it rolls once it is quiet",
            lease.id(), agent.projectSlug, agent.name, spec.image());
      }
      return false;
    }
    waitLogged.remove(lease.id());
    try {
      system.replaceSpec(lease.id(), spec);
    } catch (LeaseRefused refused) {
      LOG.warnf(
          "Could not roll AGENT lease %s of agent %s/%s; the next sweep asks again: %s",
          lease.id(), agent.projectSlug, agent.name, refused.getMessage());
      return false;
    }
    LOG.infof(
        "Rolled AGENT lease %s of agent %s/%s onto spec %s (was %s, image %s)",
        lease.id(), agent.projectSlug, agent.name, hash, lease.specHash(), spec.image());
    return true;
  }

  /**
   * True when the image is the only thing {@code spec} changes about {@code lease}: the lease names
   * an image, another one, and {@code spec} with the lease's image hashes to the lease's own hash.
   */
  static boolean imageOnly(LeaseSpec spec, Lease lease) {
    if (lease.image() == null || lease.image().equals(spec.image())) {
      return false;
    }
    LeaseSpec onLeaseImage = new LeaseSpec(lease.image(), spec.env(), spec.user(), spec.limits());
    return AgentSpecs.hash(onLeaseImage).equals(lease.specHash());
  }

  /**
   * Nothing is running in the agent: its last report is not BUSY (a turn, or a session waiting on
   * a question — the daemon reports both BUSY) and none arrived within the quiet window. An agent
   * that never reported has nothing to interrupt. A window of zero or less is never quiet.
   */
  boolean quiet(ProjectAgent agent, Instant now) {
    Duration window = quietWindow();
    if (window == null || window.isZero() || window.isNegative()) {
      return false;
    }
    if (agent.reportedState == ReportedState.BUSY) {
      return false;
    }
    return agent.reportedAt == null || !agent.reportedAt.isAfter(now.minus(window));
  }

  /**
   * The tag of a {@code …/qits/agent:<tag>} image reference, or null for any other image (another
   * repository, a digest, no tag, none at all).
   */
  static String agentTag(String image) {
    if (image == null) {
      return null;
    }
    int colon = image.lastIndexOf(':');
    if (colon < 0 || image.indexOf('/', colon) >= 0) {
      return null;
    }
    String repository = image.substring(0, colon);
    if (!repository.equals(AgentImage.REPOSITORY)
        && !repository.endsWith("/" + AgentImage.REPOSITORY)) {
      return null;
    }
    String tag = image.substring(colon + 1);
    return tag.isEmpty() ? null : tag;
  }

  /**
   * True only when both tags are CalVer ({@code 2026.1125.201021}) and {@code tag} is the newer,
   * compared numerically segment by segment (a missing segment is 0: {@code 2026.1} is older than
   * {@code 2026.1125.1}, and {@code 2026.1125.93924} older than {@code 2026.1125.201021}). Equal,
   * older, absent or non-numeric tags answer false — a roll goes ahead as before.
   */
  static boolean newerAgentTag(String tag, String than) {
    long[] a = calVer(tag);
    long[] b = calVer(than);
    if (a == null || b == null) {
      return false;
    }
    for (int i = 0; i < Math.max(a.length, b.length); i++) {
      long x = i < a.length ? a[i] : 0;
      long y = i < b.length ? b[i] : 0;
      if (x != y) {
        return x > y;
      }
    }
    return false;
  }

  private static long[] calVer(String tag) {
    if (tag == null || tag.isEmpty()) {
      return null;
    }
    String[] parts = tag.split("\\.", -1);
    long[] segments = new long[parts.length];
    for (int i = 0; i < parts.length; i++) {
      String part = parts[i];
      if (part.isEmpty()
          || part.length() > 18
          || !part.chars().allMatch(c -> c >= '0' && c <= '9')) {
        return null;
      }
      segments[i] = Long.parseLong(part);
    }
    return segments;
  }
}
