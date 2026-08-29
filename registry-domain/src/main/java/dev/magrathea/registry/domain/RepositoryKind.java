package dev.magrathea.registry.domain;

public sealed interface RepositoryKind permits RepositoryKind.Hosted, RepositoryKind.Proxy, RepositoryKind.Group {
    record Hosted() implements RepositoryKind { }
    record Proxy() implements RepositoryKind { }
    record Group() implements RepositoryKind { }

    default String kindName() {
        return switch (this) {
            case Hosted h -> "hosted";
            case Proxy p -> "proxy";
            case Group g -> "group";
        };
    }
}
