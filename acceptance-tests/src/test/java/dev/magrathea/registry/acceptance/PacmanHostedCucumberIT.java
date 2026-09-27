package dev.magrathea.registry.acceptance;

import io.cucumber.junit.platform.engine.Constants;
import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.SelectClasspathResource;
import org.junit.platform.suite.api.Suite;

/**
 * Story BDD (Cucumber on JUnit Platform) runner for the hosted Pacman repository
 * publication and distribution requirement (REQ-PAC-001, {@code features/pacman-hosted.feature}).
 *
 * <p>Selects the pacman-hosted feature classpath resource and configures the glue
 * package {@code dev.magrathea.registry.acceptance}. This runner is execution
 * infrastructure only; it does not authorize hand-written JUnit behavior tests.</p>
 */
@Suite
@SelectClasspathResource("pacman-hosted.feature")
@ConfigurationParameter(key = Constants.GLUE_PROPERTY_NAME, value = "dev.magrathea.registry.acceptance")
@ConfigurationParameter(
    key = Constants.FILTER_TAGS_PROPERTY_NAME,
    value = "not @large-qualification and not @not-implemented")
public class PacmanHostedCucumberIT {
}
