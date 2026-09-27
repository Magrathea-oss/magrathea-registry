package dev.magrathea.registry.acceptance;

import io.cucumber.junit.platform.engine.Constants;
import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.SelectClasspathResource;
import org.junit.platform.suite.api.Suite;

/** Shared execution infrastructure for the runner-neutral Registry V2 feature. */
@Suite
@SelectClasspathResource("docker-registry-v2.feature")
@ConfigurationParameter(key = Constants.GLUE_PROPERTY_NAME, value = "dev.magrathea.registry.acceptance")
@ConfigurationParameter(key = Constants.FILTER_TAGS_PROPERTY_NAME,
    value = "not @not-implemented and not @large-qualification")
@ConfigurationParameter(key = "cucumber.junit-platform.naming-strategy", value = "long")
public class RegistryV2CucumberIT {
}
