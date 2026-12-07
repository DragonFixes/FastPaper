package io.papermc.paper.swift.worldgen;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

/**
 * Swift - surface rules as one flat program: the test entry point for this package.
 * <p>
 * {@code paper-server:test} only discovers {@code **}{@code /**TestSuite.class} and runs suites, so a test class on its
 * own is never started by {@code ./gradlew :paper-server:test}. This suite names the tests explicitly, which is what
 * makes {@code --tests "io.papermc.paper.swift.worldgen.FlatSurfaceRulesTestSuite"} run them.
 */
@Suite(failIfNoTests = true)
@SuiteDisplayName("Swift surface rules as one flat program")
@SelectClasses({FlatSurfaceRulesTest.class})
public class FlatSurfaceRulesTestSuite {
}