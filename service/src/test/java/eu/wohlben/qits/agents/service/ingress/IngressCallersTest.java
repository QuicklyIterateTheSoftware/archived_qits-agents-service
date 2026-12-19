package eu.wohlben.qits.agents.service.ingress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.junit.TestProfile;
import io.vertx.core.http.HttpMethod;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * qits-agents' callers through the gate (qits-3260), on 8080 (where the edge proxies) and on 443
 * (where they land after the cutover), each in the credential form its code sends:
 *
 * <ul>
 *   <li>qits-agents-daemon ({@code HttpAgentsDoors}): the agent's commissioned {@code qits_tok_} as
 *       a bearer, on the agent doors (launch, turns, report, usage, the agent row).
 *   <li>The {@code qits} CLI and its MCP service ({@code AgentsApi}, {@code GET /me}): a person's
 *       JWT on a workstation, a {@code qits_tok_} in a container.
 *   <li>A signed-in browser on swagger-ui and the API document ({@code api-docs}), with the {@code
 *       qits-session} cookie alone.
 *   <li>The deployer's probe: health, with no credential.
 * </ul>
 *
 * <p>An answer from the route itself (its own 404 for an agent that is not there) proves the gate
 * and the role check let the request through.
 */
@QuarkusTest
@TestProfile(DirectIngressProfile.class)
class IngressCallersTest extends IngressCallers {

  private static final String AGENTS = "/agents/api/projects/callers-project/agents";

  @Test
  void theDaemonsCommissionedTokenReachesTheAgentDoors() throws Exception {
    stubIntrospection("qits:agent");
    for (boolean ssl : PORTS) {
      Map<String, String> daemon = bearer("qits_tok_agent-0001");
      Answer launch = send(ssl, HttpMethod.GET, AGENTS + "/no-such-agent/launch", daemon);
      assertEquals(404, launch.status(), port(ssl) + ": " + launch.text());
      Answer row = send(ssl, HttpMethod.GET, AGENTS + "/no-such-agent", daemon);
      assertEquals(404, row.status(), port(ssl) + ": " + row.text());
    }
  }

  @Test
  void theCliAsksWhoItIs() throws Exception {
    stubIntrospection("qits:agent");
    for (boolean ssl : PORTS) {
      // In a container: the qits_tok_. No agent has that subject here, so the route says 404.
      Answer token = send(ssl, HttpMethod.GET, "/agents/api/me", bearer("qits_tok_agent-0001"));
      assertEquals(404, token.status(), port(ssl) + ": " + token.text());
      assertTrue(token.text().contains("no agent's credential"), token.text());
      // On a workstation: a person's JWT.
      Answer person = send(ssl, HttpMethod.GET, "/agents/api/me", bearer(jwt("qits:admin")));
      assertEquals(404, person.status(), port(ssl) + ": " + person.text());
      Answer list = send(ssl, HttpMethod.GET, AGENTS, bearer(jwt("qits:admin")));
      assertEquals(200, list.status(), port(ssl) + ": " + list.text());
    }
  }

  @Test
  void aLargeMigrationBundlePassesTheGate() throws Exception {
    byte[] bundle = new byte[16 * 1024 * 1024];
    for (boolean ssl : PORTS) {
      Answer answer =
          send(
              ssl,
              HttpMethod.PUT,
              AGENTS + "/no-such-agent/migration/bundle",
              with(bearer(jwt("qits:system")), "Content-Type", "application/octet-stream"),
              bundle);
      assertTrue(
          answer.status() == 404 || answer.status() == 409,
          port(ssl) + ": " + answer.status() + " " + answer.text());
    }
  }

  @Test
  void aSignedInBrowserReadsSwaggerWithItsCookie() throws Exception {
    stubSession();
    for (boolean ssl : PORTS) {
      Map<String, String> cookie = headers("Cookie", SESSION);
      assertEquals(200, send(ssl, HttpMethod.GET, "/agents/q/openapi", cookie).status());
      assertEquals(200, send(ssl, HttpMethod.GET, "/agents/q/swagger-ui/", cookie).status());
      assertEquals(401, send(ssl, HttpMethod.GET, AGENTS, cookie).status(), port(ssl));
    }
  }

  @Test
  void onlyHealthIsAnonymous() throws Exception {
    for (boolean ssl : PORTS) {
      assertEquals(
          200, send(ssl, HttpMethod.GET, "/agents/q/health/ready", Map.of()).status(), port(ssl));
      assertEquals(401, send(ssl, HttpMethod.GET, AGENTS, Map.of()).status(), port(ssl));
      assertEquals(401, send(ssl, HttpMethod.GET, "/agents/api/me", Map.of()).status(), port(ssl));
      assertEquals(401, send(ssl, HttpMethod.GET, "/agents/q/openapi", Map.of()).status());
    }
  }

  @Test
  void aTlsRequestForAnotherNameIs421() throws Exception {
    assertEquals(
        421,
        send(
                true,
                HttpMethod.GET,
                "/agents/q/health/ready",
                Map.of(),
                null,
                "other.qits.example.test")
            .status());
  }
}
