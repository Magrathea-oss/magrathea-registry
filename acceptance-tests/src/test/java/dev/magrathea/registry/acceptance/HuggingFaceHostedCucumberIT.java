package dev.magrathea.registry.acceptance;

import io.cucumber.junit.platform.engine.Constants;
import org.junit.platform.suite.api.ConfigurationParameter;
import org.junit.platform.suite.api.SelectClasspathResource;
import org.junit.platform.suite.api.Suite;

/**
 * Story BDD (Cucumber on JUnit Platform) runner for the hosted Hugging Face
 * repository revision resolve requirement (REQ-HF-001,
 * {@code features/huggingface-hosted.feature}).
 *
 * <p>Selects the huggingface-hosted feature classpath resource and configures the
 * glue package {@code dev.magrathea.registry.acceptance}. This runner is execution
 * infrastructure only; it does not authorize hand-written JUnit behavior tests.</p>
 */
@Suite
@SelectClasspathResource("huggingface-hosted.feature")
@ConfigurationParameter(key = Constants.GLUE_PROPERTY_NAME, value = "dev.magrathea.registry.acceptance")
public class HuggingFaceHostedCucumberIT {
}
