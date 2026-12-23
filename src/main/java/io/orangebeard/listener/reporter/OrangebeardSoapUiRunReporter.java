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
import io.orangebeard.client.OrangebeardProperties;
import io.orangebeard.client.entity.FinishV3TestRun;
import io.orangebeard.client.entity.LogFormat;
import io.orangebeard.client.entity.StartV3TestRun;
import io.orangebeard.client.entity.log.Log;
import io.orangebeard.client.entity.log.LogLevel;
import io.orangebeard.client.entity.step.FinishStep;
import io.orangebeard.client.entity.step.StartStep;
import io.orangebeard.client.entity.suite.StartSuite;
import io.orangebeard.client.entity.test.FinishTest;
import io.orangebeard.client.entity.test.StartTest;
import io.orangebeard.client.entity.test.TestStatus;
import io.orangebeard.client.entity.test.TestType;
import io.orangebeard.client.v3.OrangebeardAsyncV3Client;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class OrangebeardSoapUiRunReporter implements OrangebeardReporter {
    private final OrangebeardAsyncV3Client orangebeardClient;
    private final OrangebeardProperties properties;
    private UUID testRunUUID;

    private final Map<String, UUID> suiteMap = new HashMap<>();
    private final Map<String, UUID> testMap = new HashMap<>();
    private final Map<String, UUID> stepMap = new HashMap<>();
    private final Map<String, UUID> testOfStepMap = new HashMap<>();

    public OrangebeardSoapUiRunReporter(TestPropertyHolder soapUiProperties) {
        for (String propertyName : soapUiProperties.getPropertyNames()){
            //set soapui project properties as system properties
            System.setProperty(propertyName, soapUiProperties.getPropertyValue(propertyName));
        }

        this.properties = new OrangebeardProperties();
        this.orangebeardClient = new OrangebeardAsyncV3Client(properties);
    }

    @Override
    public void start() {
        UUID announcedRun = properties.isAnnouncedUUIDPresent() ? properties.getTestRunUUID() : null;
        if (announcedRun != null && ExistingRun.isOpen(orangebeardClient, announcedRun)) {
            testRunUUID = announcedRun;
            orangebeardClient.startAnnouncedTestRun(testRunUUID);
        } else {
            testRunUUID = orangebeardClient.startTestRun(new StartV3TestRun(properties.getTestSetName(),
                    properties.getDescription(), announcedRun == null ? properties.getAttributes()
                            : ExistingRun.replacing(announcedRun, properties.getAttributes())));
        }
    }

    @Override
    public void finish(TestRunner.Status status) {
        // Orangebeard derives the status of a run from the statuses of its tests
        orangebeardClient.finishTestRun(testRunUUID, new FinishV3TestRun());
    }

    @Override
    public void startSuite(TestSuite suite) {
        List<UUID> suiteUUIDs = orangebeardClient.startSuite(new StartSuite(testRunUUID, null, suite.getDescription(),
                Collections.emptySet(), List.of(suite.getName())));
        suiteMap.put(suite.getId(), suiteUUIDs.get(0));
    }

    @Override
    public void finishSuite(TestSuiteRunner suiteInfo) {
        // suites do not need to be finished in Orangebeard
    }

    @Override
    public void startTestCase(TestCase test, TestSuiteRunContext context) {
        UUID testUUID = orangebeardClient.startTest(new StartTest(testRunUUID, suiteMap.get(test.getTestSuite().getId()),
                test.getName(), TestType.TEST, test.getDescription(), Collections.emptySet(), ZonedDateTime.now()));
        testMap.put(test.getId(), testUUID);
    }

    @Override
    public void finishTestCase(TestCaseRunner runner, TestSuiteRunContext context) {
        orangebeardClient.finishTest(testMap.get(runner.getTestCase().getId()),
                new FinishTest(testRunUUID, mapStatus(runner.getStatus()), ZonedDateTime.now()));
    }

    @Override
    public void startStep(TestStep step, TestCaseRunContext context) {
        UUID testUUID = testMap.get(step.getTestCase().getId());
        UUID stepUUID = orangebeardClient.startStep(new StartStep(testRunUUID, testUUID, null, step.getName(), null,
                ZonedDateTime.now()));
        stepMap.put(step.getId(), stepUUID);
        testOfStepMap.put(step.getId(), testUUID);
    }

    @Override
    public void finishStep(TestStepResult stepResult, TestCaseRunContext context) {
        String stepId = stepResult.getTestStep().getId();
        UUID testUUID = testOfStepMap.get(stepId);
        UUID stepUUID = stepMap.get(stepId);
        TestStatus status = mapStepStatus(stepResult.getStatus());

        log(testUUID, stepUUID, LogLevel.INFO, getLogDataFromStepResult(stepResult));
        if (status == TestStatus.FAILED) {
            log(testUUID, stepUUID, LogLevel.ERROR, getErrorsFromStepResult(stepResult));
        }

        orangebeardClient.finishStep(stepUUID, new FinishStep(testRunUUID, status, ZonedDateTime.now()));
    }

    private void log(UUID testUUID, UUID stepUUID, LogLevel level, String message) {
        if (message != null && !message.isBlank()) {
            orangebeardClient.log(new Log(testRunUUID, testUUID, stepUUID, message, level, ZonedDateTime.now(),
                    LogFormat.PLAIN_TEXT));
        }
    }

    protected String getLogDataFromStepResult(TestStepResult result) {
        final StringWriter logData = new StringWriter();
        PrintWriter logWriter = new PrintWriter(logData);
        result.writeTo(logWriter);
        return logData.toString();
    }

    protected String getErrorsFromStepResult(TestStepResult result) {
        if (result.getError() != null) {
            return "Exception: " + result.getError().getMessage() + System.lineSeparator()
                    + formatStacktrace(result.getError());
        }
        return String.join(System.lineSeparator(), result.getMessages());
    }

    protected String formatStacktrace(Throwable e) {
        StringBuilder result = new StringBuilder();
        for (StackTraceElement element : e.getStackTrace()) {
            result.append(element);
            result.append(System.lineSeparator());
        }
        return result.toString();
    }

    private TestStatus mapStatus(TestRunner.Status status) {
        switch (status) {
            case FAILED:
                return TestStatus.FAILED;
            case CANCELED:
                return TestStatus.SKIPPED;
            default:
                return TestStatus.PASSED;
        }
    }

    private TestStatus mapStepStatus(TestStepResult.TestStepStatus status) {
        switch (status) {
            case FAILED:
                return TestStatus.FAILED;
            case CANCELED:
                return TestStatus.SKIPPED;
            default:
                return TestStatus.PASSED;
        }
    }
}
