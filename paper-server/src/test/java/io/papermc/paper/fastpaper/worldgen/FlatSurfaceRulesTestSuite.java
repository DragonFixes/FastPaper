package io.papermc.paper.fastpaper.worldgen;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

/**
 * FastPaper - surface rules as one flat program: the test entry point for this package.
 * <p>
 * {@code paper-server:test} only discovers {@code **}{@code /**TestSuite.class} and runs suites, so a test class on its
 * own is never started by {@code ./gradlew :paper-server:test}. This suite names the tests explicitly, which is what
 * makes {@code --tests "io.papermc.paper.fastpaper.worldgen.FlatSurfaceRulesTestSuite"} run them.
 */
@Suite(failIfNoTests = true)
@SuiteDisplayName("FastPaper surface rules as one flat program")
@SelectClasses({FlatSurfaceRulesTest.class})
public class FlatSurfaceRulesTestSuite {
}