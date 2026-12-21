package su.plo.matter;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

/** Entry point for this package: {@code paper-server:test} only discovers {@code *TestSuite} classes. */
@Suite(failIfNoTests = true)
@SuiteDisplayName("Secure seed and worldgen randoms")
@SelectClasses({SecureSeedTest.class})
public class SecureSeedTestSuite {
}
