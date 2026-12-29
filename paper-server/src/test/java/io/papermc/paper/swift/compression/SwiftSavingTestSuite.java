package io.papermc.paper.swift.compression;

import org.junit.platform.suite.api.SelectClasses;
import org.junit.platform.suite.api.Suite;
import org.junit.platform.suite.api.SuiteDisplayName;

/** {@code paper-server:test} only runs suites, so this one names the tests of the package. */
@Suite(failIfNoTests = true)
@SuiteDisplayName("Swift chunk saving")
@SelectClasses({SwiftSectionNbtTest.class})
public class SwiftSavingTestSuite {
}
