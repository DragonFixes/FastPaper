package io.papermc.paper.fastpaper.palette;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

/**
 * FastPaper - palette last-hit hint: the test entry point for this package.
 * <p>
 * {@code paper-server:test} only discovers {@code **}{@code /**TestSuite.class} and runs suites, so a test class on its
 * own is never started by {@code ./gradlew :paper-server:test}. This suite names the tests explicitly, which is what
 * makes {@code --tests "io.papermc.paper.fastpaper.palette.LinearPaletteTestSuite"} run them.
 */
@Suite(failIfNoTests = true)
@SuiteDisplayName("FastPaper palette last-hit hint")
@SelectClasses({LinearPaletteLastHitTest.class})
public class LinearPaletteTestSuite {
}