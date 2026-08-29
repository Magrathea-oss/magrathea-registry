package dev.magrathea.registry.domain;

public record RepositoryRef(NativePath path, Digest digest) {
    public RepositoryRef {
        if (path == null) {
            throw new IllegalArgumentException("reference path must not be null");
        }
        if (digest == null) {
            throw new IllegalArgumentException("reference digest must not be null");
        }
    }
}
