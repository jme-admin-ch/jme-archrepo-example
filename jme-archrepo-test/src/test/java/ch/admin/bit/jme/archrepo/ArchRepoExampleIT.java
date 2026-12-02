package ch.admin.bit.jme.archrepo;

import ch.admin.bit.jeap.jme.test.BootServiceSpringIntegrationTestBase;
import io.restassured.http.ContentType;
import io.restassured.path.json.JsonPath;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;

@Slf4j
class ArchRepoExampleIT extends BootServiceSpringIntegrationTestBase {

    private static final String AUTH_BASE_URL = "http://localhost:8081/default-oauth-mock-server";
    private static final String SERVICE_BASE_URL = "http://localhost:8080/jme-archrepo-service";
    // Must match the system declared under archrepo.model.systems (jme-archrepo-service application.yml).
    // Since jeap-archrepo-service 18.0.0, systems/teams are no longer registered via a REST API
    // (the former POST /api/management/system was removed); they are declared through that
    // configuration instead and applied when a model update job runs.
    private static final String TEST_SYSTEM_NAME = "JME-Archrepo-Example";
    // Must match archrepo.api.username (application.yml) / archrepo.api.secret (application-local.yml)
    private static final String API_USER = "jme-archrepo-admin";
    private static final String API_SECRET = "secret";

    @BeforeAll
    static void startServices() throws Exception {
        startService("jme-archrepo-auth-scs", AUTH_BASE_URL);
        startService("jme-archrepo-service", SERVICE_BASE_URL);
    }

    @Test
    void triggerModelUpdateAndVerifyModel() {
        triggerModelUpdate();

        awaitModelContains(TEST_SYSTEM_NAME);
    }

    /**
     * The MCP server of jeap-archrepo-mcp, called the way an AI agent does: JSON-RPC over HTTP, without a token, since
     * its tools are open to every caller by default. The server is stateless, so a single request needs no session.
     */
    @Test
    void mcpServerAnswersAnAgentWithoutAToken() {
        triggerModelUpdate();
        awaitModelContains(TEST_SYSTEM_NAME);

        List<String> tools = mcp("tools/list", "{}").getList("result.tools.name");
        assertThat(tools).contains("find_systems", "get_system", "get_component",
                "get_dependencies", "get_interfaces", "get_data_models");

        JsonPath call = mcp("tools/call", """
                {"name": "find_systems", "arguments": {"query": "%s"}}""".formatted(TEST_SYSTEM_NAME));
        assertThat((Boolean) call.get("result.isError")).isNotEqualTo(Boolean.TRUE);
        assertThat(call.getString("result.content[0].text")).contains(TEST_SYSTEM_NAME);
    }

    private static JsonPath mcp(String method, String params) {
        return given()
                .baseUri(SERVICE_BASE_URL)
                .contentType(ContentType.JSON)
                .accept("application/json, text/event-stream")
                .body("""
                        {"jsonrpc": "2.0", "id": 1, "method": "%s", "params": %s}""".formatted(method, params))
                .when()
                .post("/mcp")
                .then()
                .statusCode(HttpStatus.OK.value())
                .extract().jsonPath();
    }

    private static void triggerModelUpdate() {
        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().preemptive().basic(API_USER, API_SECRET)
                .contentType(ContentType.JSON)
                .body("""
                        {
                          "type": "UPDATE_MODEL"
                        }
                        """)
                .when()
                .post("/api/jobs")
                .then()
                .statusCode(HttpStatus.OK.value());
    }

    // The model update job runs asynchronously (@Async), so the configured system only shows up
    // in the model a short while after the POST /api/jobs call returns.
    private static void awaitModelContains(String expectedContent) {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(30));
        String model;
        do {
            model = given()
                    .baseUri(SERVICE_BASE_URL)
                    .auth().preemptive().basic(API_USER, API_SECRET)
                    .when()
                    .get("/api/model")
                    .then()
                    .statusCode(HttpStatus.OK.value())
                    .extract().body().asString();
            if (model.contains(expectedContent)) {
                return;
            }
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while waiting for model update", e);
            }
        } while (Instant.now().isBefore(deadline));
        assertThat(model).contains(expectedContent);
    }

    @Test
    void modelEndpointsShouldReturnSuccessfully() {
        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().preemptive().basic(API_USER, API_SECRET)
                .when()
                .get("/api/model/rest-api-relation-without-pact")
                .then()
                .statusCode(HttpStatus.OK.value());

        given()
                .baseUri(SERVICE_BASE_URL)
                .auth().preemptive().basic(API_USER, API_SECRET)
                .when()
                .get("/api/model/system-components-without-open-api-spec")
                .then()
                .statusCode(HttpStatus.OK.value());
    }

    @Test
    void shouldObtainAccessTokenFromAuthScs() {
        String accessToken = fetchAccessToken(AUTH_BASE_URL, "jme-archrepo-it-client", "secret");
        assertThat(accessToken).isNotBlank();
    }

}
