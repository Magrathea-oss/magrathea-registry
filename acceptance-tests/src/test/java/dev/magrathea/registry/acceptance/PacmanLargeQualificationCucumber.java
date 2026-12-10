package dev.magrathea.registry.acceptance;

import io.cucumber.junit.platform.engine.Constants;
import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.SelectClasspathResource;
import org.junit.platform.suite.api.Suite;

/**
 * Explicit resource-intensive qualification runner for the hosted and generated-release Pacman routes.
 *
 * <p>The class name deliberately does not match the ordinary Surefire includes. Run it
 * explicitly with {@code -Dtest=PacmanLargeQualificationCucumber}; the normal Pacman runner
 * excludes {@code @large-qualification}. Both runners consume the same feature resource, so
 * there is still one living requirement rather than a second test-only feature.</p>
 */
@Suite
@SelectClasspathResource("pacman-hosted.feature")
@ConfigurationParameter(key = Constants.GLUE_PROPERTY_NAME, value = "dev.magrathea.registry.acceptance")
@ConfigurationParameter(key = Constants.FILTER_TAGS_PROPERTY_NAME, value = "@large-qualification")
@ConfigurationParameter(key = "cucumber.junit-platform.naming-strategy", value = "long")
public class PacmanLargeQualificationCucumber {
}
