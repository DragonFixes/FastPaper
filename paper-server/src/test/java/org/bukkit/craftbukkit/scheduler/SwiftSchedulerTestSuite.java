package org.bukkit.craftbukkit.scheduler;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

/**
 * Swift - async scheduler entries for {@code :paper-server:test}.
 * <p>
 * Only classes matching {@code **}{@code /**TestSuite.class} are discovered, so the test class is named here.
 */
@Suite(failIfNoTests = true)
@SuiteDisplayName("Swift async scheduler heartbeat")
@SelectClasses({CraftAsyncSchedulerBeatTest.class})
public class SwiftSchedulerTestSuite {
}
