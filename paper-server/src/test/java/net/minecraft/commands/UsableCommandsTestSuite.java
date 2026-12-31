package net.minecraft.commands;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

/** {@code paper-server:test} only discovers {@code **}{@code /**TestSuite.class}, so this suite runs {@link UsableCommandsTest}. */
@Suite(failIfNoTests = true)
@SuiteDisplayName("FastPaper commands sent to players")
@SelectClasses(UsableCommandsTest.class)
public class UsableCommandsTestSuite {
}
