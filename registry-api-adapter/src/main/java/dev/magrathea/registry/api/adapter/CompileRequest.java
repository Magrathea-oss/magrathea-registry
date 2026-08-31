package dev.magrathea.registry.api.adapter;

import java.util.List;

/**
 * JSON request body for {@code POST /profiles/compile}.
 *
 * <p>Each entry of {@code profiles} is either an inline signed profile YAML
 * document (e.g. {@code "id: sample-abstract\nkind: abstract\n..."}) or a profile id
 * that is resolved from the bundled resources ({@code /profiles/<id>.yaml}).</p>
 *
 * <p>This is a wire contract of the inbound HTTP adapter; it contains no domain
 * rules.</p>
 */
public record CompileRequest(List<String> profiles) {

    public CompileRequest {
        if (profiles == null) {
            throw new IllegalArgumentException("profiles must not be null");
        }
        profiles = List.copyOf(profiles);
    }
}
