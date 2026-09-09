package dev.magrathea.registry.acceptance;

import io.cucumber.junit.platform.engine.Constants;
import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.SelectClasspathResource;
import org.junit.platform.suite.api.Suite;

/**
 * Story BDD (Cucumber on JUnit Platform) runner for the repository mounting
 * requirement (REQ-PRO-002, {@code features/repository-mounting.feature}).
 *
 * <p>Selects the repository-mounting feature classpath resource and configures
 * the glue package {@code dev.magrathea.registry.acceptance}.</p>
 *
 * <p>The tag filter {@code not @not-implemented} excludes scenarios whose
 * requirement status is {@code @not-implemented} (no glue exists for them, so
 * they must not run) and executes only scenarios whose glue is implemented.
 * This runner and its tag filter are execution infrastructure only; they do not
 * authorize hand-written JUnit behavior tests.</p>
 */
@Suite
@SelectClasspathResource("repository-mounting.feature")
@ConfigurationParameter(key = Constants.GLUE_PROPERTY_NAME, value = "dev.magrathea.registry.acceptance")
@ConfigurationParameter(key = Constants.FILTER_TAGS_PROPERTY_NAME, value = "not @not-implemented")
public class RepositoryMountingCucumberIT {
}
