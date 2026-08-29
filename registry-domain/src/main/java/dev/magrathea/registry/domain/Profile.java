package dev.magrathea.registry.domain;

public record Profile(String id, ProfileKind kind, RepositoryKind repositoryKind, NativePath nativePath) {
    public Profile {
        if (id == null) {
            throw new IllegalArgumentException("profile id must not be null");
        }
        if (kind == null) {
            throw new IllegalArgumentException("profile kind must not be null");
        }
        if (repositoryKind == null) {
            throw new IllegalArgumentException("profile repository kind must not be null");
        }
        if (kind instanceof ProfileKind.Abstract && nativePath != null) {
            throw new IllegalArgumentException("abstract profile must not declare a native path");
        }
        if (kind instanceof ProfileKind.Concrete && nativePath == null) {
            throw new IllegalArgumentException("concrete profile must declare a native path");
        }
    }

    public boolean isMountable() {
        return kind instanceof ProfileKind.Concrete && nativePath != null;
    }
}
