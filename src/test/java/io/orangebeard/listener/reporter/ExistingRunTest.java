package io.orangebeard.listener.reporter;

import com.eviware.soapui.model.TestPropertyHolder;
import com.eviware.soapui.model.testsuite.TestRunner;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** A run that was given to the listener is only used when it can still be reported to. */
@HideOrangebeardVariables
class ExistingRunTest {
    private static final UUID ANNOUNCED = UUID.randomUUID();
    private static final UUID NEW_RUN = UUID.randomUUID();

    private final List<String> requests = new CopyOnWriteArrayList<>();
    private final List<String> startBodies = new CopyOnWriteArrayList<>();
    /** The answers to the state calls, in order; the last one is repeated. Null: an older server, that has no such call. */
    private List<String> states;
    private HttpServer server;
    private Map<String, String> properties;

    @BeforeEach
    void startFakeListenerApi() throws IOException {
        ExistingRun.secondLookDelay = Duration.ofMillis(1);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/listener/v3/proj/test-run/", exchange -> {
            String call = exchange.getRequestURI().getPath().substring("/listener/v3/proj/test-run/".length());
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            long lookups = requests.stream().filter(r -> r.startsWith("state/")).count();
            requests.add(call);
            String response = "";
            int status = 200;
            if (call.equals("start")) {
                startBodies.add(body);
                response = "\"" + NEW_RUN + "\"";
            } else if (call.startsWith("state/")) {
                status = states == null ? 404 : 200;
                response = states == null ? "" : "{\"state\":\"" + states.get((int) Math.min(lookups, states.size() - 1)) + "\"}";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length == 0 ? -1 : bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        properties = Map.of(
                "orangebeard.endpoint", "http://127.0.0.1:" + server.getAddress().getPort(),
                "orangebeard.accessToken", "obp_token",
                "orangebeard.project", "proj",
                "orangebeard.testset", "soapui set",
                "orangebeard.attributes", "key:value",
                "orangebeard.testRunUUID", ANNOUNCED.toString());
    }

    @AfterEach
    void stopFakeListenerApi() {
        server.stop(0);
        properties.keySet().forEach(System::clearProperty);
    }

    private void runProject() {
        TestPropertyHolder project = mock(TestPropertyHolder.class);
        when(project.getPropertyNames()).thenReturn(properties.keySet().toArray(new String[0]));
        properties.forEach((name, value) -> when(project.getPropertyValue(name)).thenReturn(value));
        OrangebeardReporter reporter = new OrangebeardSoapUiRunReporter(project);
        reporter.start();
        reporter.finish(TestRunner.Status.FINISHED);
    }

    @Test
    void an_open_run_is_used() {
        states = List.of("RUNNING");

        runProject();

        assertThat(requests).containsExactly("state/" + ANNOUNCED, "start/" + ANNOUNCED, "finish/" + ANNOUNCED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"FINISHED", "PROCESSED"})
    void a_closed_run_is_replaced_by_a_new_one(String state) {
        states = List.of(state);

        runProject();

        assertThat(requests).containsExactly("state/" + ANNOUNCED, "start", "finish/" + NEW_RUN);
        assertThat(startBodies.get(0)).contains("soapui set", "\"key\"", "\"value\"", "replaces_run", ANNOUNCED.toString());
    }

    @Test
    void a_run_that_stays_unknown_is_replaced_by_a_new_one() {
        states = List.of("UNKNOWN");

        runProject();

        assertThat(requests).containsExactly("state/" + ANNOUNCED, "state/" + ANNOUNCED, "start", "finish/" + NEW_RUN);
    }

    @Test
    void a_run_that_is_known_at_the_second_look_is_used() {
        states = List.of("UNKNOWN", "RUNNING");

        runProject();

        assertThat(requests).containsExactly("state/" + ANNOUNCED, "state/" + ANNOUNCED, "start/" + ANNOUNCED, "finish/" + ANNOUNCED);
    }

    @Test
    void without_an_answer_the_run_is_used() {
        states = null;

        runProject();

        assertThat(requests).containsExactly("state/" + ANNOUNCED, "start/" + ANNOUNCED, "finish/" + ANNOUNCED);
    }
}
