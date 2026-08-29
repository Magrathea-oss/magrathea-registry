package dev.magrathea.registry.domain;

public sealed interface ProfileKind permits ProfileKind.Abstract, ProfileKind.Concrete {
    record Abstract() implements ProfileKind { }
    record Concrete() implements ProfileKind { }

    default String kindName() {
        return switch (this) {
            case Abstract a -> "abstract";
            case Concrete c -> "concrete";
        };
    }
}
