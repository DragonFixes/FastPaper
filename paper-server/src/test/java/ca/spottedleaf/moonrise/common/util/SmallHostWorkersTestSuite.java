package ca.spottedleaf.moonrise.common.util;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

/**
 * Swift - small-host chunk workers: {@code paper-server:test} only discovers {@code **}{@code /**TestSuite.class}, so
 * this suite is what runs {@link SmallHostWorkersTest} and {@link AdaptiveChunkWorkersTest}.
 */
@Suite(failIfNoTests = true)
@SuiteDisplayName("Swift chunk worker counts")
@SelectClasses({SmallHostWorkersTest.class, AdaptiveChunkWorkersTest.class})
public class SmallHostWorkersTestSuite {
}
