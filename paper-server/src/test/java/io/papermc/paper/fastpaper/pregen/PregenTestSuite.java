package io.papermc.paper.fastpaper.pregen;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

/** {@code paper-server:test} only discovers {@code **}{@code /**TestSuite.class}, so this suite runs {@link PregenAreaTest}. */
@Suite(failIfNoTests = true)
@SuiteDisplayName("FastPaper pregeneration area")
@SelectClasses(PregenAreaTest.class)
public class PregenTestSuite {
}
