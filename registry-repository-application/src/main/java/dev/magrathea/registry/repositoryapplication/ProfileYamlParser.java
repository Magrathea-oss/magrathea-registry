package dev.magrathea.registry.repositoryapplication;

import reactor.core.publisher.Mono;

/**
 * Application port for parsing signed profile YAML into the typed registry-domain
 * {@code Profile} model.
 *
 * <p>The wire format is delegated to a maintained YAML library in the
 * infrastructure adapter; this port only declares the extraction contract.</p>
 */
public interface ProfileYamlParser {

    /**
     * Parses one signed profile document and returns a typed {@link ProfileDocument}.
     *
     * @param yaml the signed profile YAML text
     * @return a {@code Mono} resolving to the typed profile document (0..1)
     */
    Mono<ProfileDocument> parse(String yaml);
}
