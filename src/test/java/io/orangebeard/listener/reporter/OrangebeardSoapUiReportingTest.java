package io.orangebeard.listener.reporter;

import com.eviware.soapui.model.TestPropertyHolder;
import com.eviware.soapui.model.testsuite.TestCase;
import com.eviware.soapui.model.testsuite.TestCaseRunContext;
import com.eviware.soapui.model.testsuite.TestCaseRunner;
import com.eviware.soapui.model.testsuite.TestRunner;
import com.eviware.soapui.model.testsuite.TestStep;
import com.eviware.soapui.model.testsuite.TestStepResult;
import com.eviware.soapui.model.testsuite.TestSuite;
import com.eviware.soapui.model.testsuite.TestSuiteRunContext;
import com.eviware.soapui.model.testsuite.TestSuiteRunner;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@HideOrangebeardVariables
class OrangebeardSoapUiReportingTest {

    private static final String TOKEN = "obp_soapui_Token-1";
    private static final UUID RUN = UUID.randomUUID();
    private static final UUID SUITE = UUID.randomUUID();
    private static final UUID TEST = UUID.randomUUID();
    private static final UUID STEP = UUID.randomUUID();

    private record Request(String method, String path, String authorization, String body) {
    }

    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private HttpServer server;
    private Map<String, String> projectProperties;

    @BeforeEach
    void startFakeListenerApi() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            requests.add(new Request(exchange.getRequestMethod(), path,
                    exchange.getRequestHeaders().getFirst("Authorization"),
                    new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
            String response;
            if (path.endsWith("/test-run/start")) {
                response = "\"" + RUN + "\"";
            } else if (path.endsWith("/suite/start")) {
                response = "[{\"suiteUUID\":\"" + SUITE + "\",\"localSuiteName\":\"Suite\",\"fullSuitePath\":[\"Suite\"]}]";
            } else if (path.endsWith("/test/start")) {
                response = "\"" + TEST + "\"";
            } else if (path.endsWith("/step/start")) {
                response = "\"" + STEP + "\"";
            } else {
                response = "\"" + UUID.randomUUID() + "\"";
            }
            byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        projectProperties = Map.of(
                "orangebeard.endpoint", "http://127.0.0.1:" + server.getAddress().getPort(),
                "orangebeard.accessToken", TOKEN,
                "orangebeard.project", "proj",
                "orangebeard.testset", "soapui set");
    }

    @AfterEach
    void stopFakeListenerApi() {
        server.stop(0);
        projectProperties.keySet().forEach(System::clearProperty);
    }

    @Test
    void a_failing_step_is_reported_with_a_personal_access_token() {
        TestSuite suite = mock(TestSuite.class);
        when(suite.getId()).thenReturn("suite-id");
        when(suite.getName()).thenReturn("Suite");

        TestCase testCase = mock(TestCase.class);
        when(testCase.getId()).thenReturn("case-id");
        when(testCase.getName()).thenReturn("Case");
        when(testCase.getTestSuite()).thenReturn(suite);

        TestStep step = mock(TestStep.class);
        when(step.getId()).thenReturn("step-id");
        when(step.getName()).thenReturn("Step");
        when(step.getTestCase()).thenReturn(testCase);

        TestStepResult result = mock(TestStepResult.class);
        when(result.getTestStep()).thenReturn(step);
        when(result.getStatus()).thenReturn(TestStepResult.TestStepStatus.FAILED);
        when(result.getMessages()).thenReturn(new String[]{"first problem", "second problem"});
        doAnswer(invocation -> {
            invocation.<PrintWriter>getArgument(0).print("request and response");
            return null;
        }).when(result).writeTo(any(PrintWriter.class));

        TestCaseRunner caseRunner = mock(TestCaseRunner.class);
        when(caseRunner.getTestCase()).thenReturn(testCase);
        when(caseRunner.getStatus()).thenReturn(TestRunner.Status.FAILED);

        TestSuiteRunner suiteRunner = mock(TestSuiteRunner.class);

        OrangebeardReporter reporter = new OrangebeardSoapUiRunReporter(projectProperties());
        reporter.start();
        reporter.startSuite(suite);
        reporter.startTestCase(testCase, mock(TestSuiteRunContext.class));
        reporter.startStep(step, mock(TestCaseRunContext.class));
        reporter.finishStep(result, mock(TestCaseRunContext.class));
        reporter.finishTestCase(caseRunner, mock(TestSuiteRunContext.class));
        reporter.finishSuite(suiteRunner);
        reporter.finish(TestRunner.Status.FAILED);

        assertThat(requests).allSatisfy(r -> assertThat(r.authorization()).isEqualTo("Bearer " + TOKEN));
        assertThat(request("/test-run/start").body()).contains("\"soapui set\"");
        assertThat(request("/suite/start").body()).contains("\"Suite\"", RUN.toString());
        assertThat(request("/test/start").body()).contains("\"Case\"", SUITE.toString());
        assertThat(request("/step/start").body()).contains("\"Step\"", TEST.toString());
        assertThat(requests).filteredOn(r -> r.path().endsWith("/log")).extracting(Request::body)
                .hasSize(2)
                .anySatisfy(body -> assertThat(body).contains("request and response", "INFO", STEP.toString(), TEST.toString()))
                .anySatisfy(body -> assertThat(body).contains("ERROR", "first problem" + escapedLineSeparator() + "second problem"));
        assertThat(request("/step/finish/" + STEP).body()).contains("FAILED");
        assertThat(request("/test/finish/" + TEST).body()).contains("FAILED");
        assertThat(requests.get(requests.size() - 1).path()).endsWith("/test-run/finish/" + RUN);
    }

    private TestPropertyHolder projectProperties() {
        TestPropertyHolder holder = mock(TestPropertyHolder.class);
        when(holder.getPropertyNames()).thenReturn(projectProperties.keySet().toArray(new String[0]));
        projectProperties.forEach((name, value) -> when(holder.getPropertyValue(name)).thenReturn(value));
        return holder;
    }

    private static String escapedLineSeparator() {
        return System.lineSeparator().replace("\r", "\\r").replace("\n", "\\n");
    }

    private Request request(String pathSuffix) {
        return requests.stream().filter(r -> r.path().endsWith(pathSuffix)).findFirst()
                .orElseThrow(() -> new AssertionError("no request to " + pathSuffix + " in " + requests));
    }
}
