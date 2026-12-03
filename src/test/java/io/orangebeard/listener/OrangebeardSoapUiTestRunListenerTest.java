package io.orangebeard.listener;

import com.eviware.soapui.model.testsuite.TestCaseRunContext;
import com.eviware.soapui.model.testsuite.TestCaseRunner;
import io.orangebeard.listener.reporter.OrangebeardReporter;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class OrangebeardSoapUiTestRunListenerTest {

    @Test
    void a_disabled_reporter_does_not_break_the_test_run() {
        TestCaseRunContext context = mock(TestCaseRunContext.class);
        when(context.getProperty("orangebeard")).thenReturn(OrangebeardReporter.FAKE_ORANGEBEARD);

        assertThatCode(() -> new OrangebeardSoapUiTestRunListener().beforeRun(mock(TestCaseRunner.class), context))
                .doesNotThrowAnyException();
    }
}
