package dev.magrathea.registry.domain;

import java.util.List;

public record NativePath(List<String> segments) {
    public NativePath {
        if (segments.isEmpty()) {
            throw new IllegalArgumentException("native path must not be empty");
        }
        for (String segment : segments) {
            if (segment == null || segment.isBlank()) {
                throw new IllegalArgumentException("native path segments must be non-empty");
            }
        }
        segments = List.copyOf(segments);
    }

    @Override
    public String toString() {
        return String.join("/", segments);
    }
}
