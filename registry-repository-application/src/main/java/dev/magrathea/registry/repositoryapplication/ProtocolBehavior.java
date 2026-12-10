package dev.magrathea.registry.repositoryapplication;

import java.util.HashSet;
import java.util.List;

/**
 * Profile-carried behavior selected by a Concrete Repository: generic document
 * suffixes, hosted publication mode, and the executable protocol API capabilities
 * the mounted Repository exposes.
 */
public record ProtocolBehavior(String checksumSidecarSuffix, String metadataSuffix,
        HostedPublicationMode publicationMode, List<String> apiCapabilities) {

    public ProtocolBehavior(String checksumSidecarSuffix, String metadataSuffix) {
        this(checksumSidecarSuffix, metadataSuffix, HostedPublicationMode.DIRECT, List.of());
    }

    public ProtocolBehavior(String checksumSidecarSuffix, String metadataSuffix,
            HostedPublicationMode publicationMode) {
        this(checksumSidecarSuffix, metadataSuffix, publicationMode, List.of());
    }

    public ProtocolBehavior {
        if (checksumSidecarSuffix == null || checksumSidecarSuffix.isBlank()) {
            throw new IllegalArgumentException("checksum sidecar suffix must not be blank");
        }
        if (metadataSuffix == null || metadataSuffix.isBlank()) {
            throw new IllegalArgumentException("metadata suffix must not be blank");
        }
        if (publicationMode == null) {
            throw new IllegalArgumentException("publication mode must not be null");
        }
        apiCapabilities = apiCapabilities == null ? List.of() : List.copyOf(apiCapabilities);
        if (apiCapabilities.stream().anyMatch(capability -> capability == null || capability.isBlank())) {
            throw new IllegalArgumentException("API capabilities must not contain a blank name");
        }
        if (new HashSet<>(apiCapabilities).size() != apiCapabilities.size()) {
            throw new IllegalArgumentException("API capabilities must not contain duplicates");
        }
    }
}
