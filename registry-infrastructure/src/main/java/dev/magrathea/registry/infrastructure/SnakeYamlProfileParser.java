package dev.magrathea.registry.infrastructure;

import dev.magrathea.registry.domain.Cache;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.Profile;
import dev.magrathea.registry.domain.ProfileKind;
import dev.magrathea.registry.domain.RepositoryKind;
import dev.magrathea.registry.domain.Upstream;
import dev.magrathea.registry.repositoryapplication.HostedPublicationMode;
import dev.magrathea.registry.repositoryapplication.ProfileDocument;
import dev.magrathea.registry.repositoryapplication.ProfileYamlParser;
import dev.magrathea.registry.repositoryapplication.ProtocolBehavior;
import dev.magrathea.registry.repositoryapplication.RepositorySigningPolicy;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.error.YAMLException;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Infrastructure adapter that parses signed profile YAML into the typed
 * registry-domain {@code Profile} model.
 *
 * <p>Thin adapter following {@code extract -> delegate -> response}: the YAML wire
 * parsing is delegated to the maintained SnakeYaml library, and the adapter only maps
 * the parsed generic structure onto the typed registry-domain model. No hand-written
 * YAML parsing occurs in the domain.</p>
 */
public final class SnakeYamlProfileParser implements ProfileYamlParser {

    @Override
    public Mono<ProfileDocument> parse(String yamlText) {
        // SnakeYaml exposes a blocking API; isolate the call on a dedicated scheduler.
        return Mono.fromCallable(() -> parseBlocking(yamlText))
            .subscribeOn(Schedulers.boundedElastic());
    }

    private ProfileDocument parseBlocking(String yamlText) {
        // SnakeYaml Yaml is not thread-safe for concurrent load; use a fresh
        // instance per call so concurrent parses never share scanner state.
        Yaml yaml = new Yaml();
        Object loaded;
        try {
            loaded = yaml.load(yamlText);
        } catch (YAMLException parseFailure) {
            // SnakeYaml syntax/parse failures (ScannerException/ParserException) are
            // expected input errors for a user-supplied profile document. Translate the
            // infrastructure exception type into the port's typed
            // IllegalArgumentException so the inbound adapter maps it to
            // 400 INVALID_REQUEST instead of escaping as HTTP 500.
            throw new IllegalArgumentException(
                "invalid profile YAML: " + parseFailure.getMessage());
        }
        if (!(loaded instanceof Map<?, ?> fields)) {
            throw new IllegalArgumentException("profile YAML must be a mapping");
        }
        String id = requiredString(fields, "id");
        ProfileKind kind = parseKind(requiredString(fields, "kind"));
        RepositoryKind repositoryKind = parseRepositoryKind(requiredString(fields, "repository-kind"));
        String nativePath = optionalString(fields, "native-path");
        List<String> inherits = parseInherits(fields.get("inherits"));
        ProtocolBehavior protocol = parseProtocol(fields.get("protocol"));
        RepositorySigningPolicy signingPolicy = parseSigningPolicy(fields.get("signing"));

        NativePath path = nativePath == null ? null : new NativePath(splitPath(nativePath));
        Upstream upstream = parseUpstream(fields.get("upstream"));
        Cache cache = parseCache(fields.get("cache"));
        Profile profile = new Profile(id, kind, repositoryKind, path);
        return new ProfileDocument(profile, inherits, protocol, signingPolicy, upstream, cache);
    }

    private String requiredString(Map<?, ?> fields, String key) {
        Object value = fields.get(key);
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("profile YAML field '" + key + "' must be a non-blank string");
        }
        return s;
    }

    private String optionalString(Map<?, ?> fields, String key) {
        Object value = fields.get(key);
        if (value == null) {
            return null;
        }
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("profile YAML field '" + key + "' must be a string");
        }
        return s;
    }

    private ProfileKind parseKind(String kind) {
        return switch (kind) {
            case "abstract" -> new ProfileKind.Abstract();
            case "concrete" -> new ProfileKind.Concrete();
            default -> throw new IllegalArgumentException("unknown profile kind '" + kind + "'");
        };
    }

    private RepositoryKind parseRepositoryKind(String kind) {
        return switch (kind) {
            case "hosted" -> new RepositoryKind.Hosted();
            case "proxy" -> new RepositoryKind.Proxy();
            case "group" -> new RepositoryKind.Group();
            default -> throw new IllegalArgumentException("unknown repository kind '" + kind + "'");
        };
    }

    private Upstream parseUpstream(Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("profile YAML field 'upstream' must be a non-blank string");
        }
        return new Upstream(s);
    }

    private Cache parseCache(Object value) {
        if (value == null) {
            return null;
        }
        // A cache must be a declared non-blank name; a boolean or other non-string
        // value is rejected (a proxy cache is never invented by the parser).
        if (!(value instanceof String s) || s.isBlank()) {
            throw new IllegalArgumentException("profile YAML field 'cache' must be a non-blank string");
        }
        return new Cache(s);
    }

    private ProtocolBehavior parseProtocol(Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Map<?, ?> protocol)) {
            throw new IllegalArgumentException("profile YAML field 'protocol' must be a mapping");
        }
        String sidecarSuffix = requiredString(protocol, "checksum-sidecar-suffix");
        String metadataSuffix = requiredString(protocol, "metadata-suffix");
        String configuredMode = optionalString(protocol, "publication-mode");
        HostedPublicationMode mode = configuredMode == null ? HostedPublicationMode.DIRECT
            : switch (configuredMode) {
                case "direct" -> HostedPublicationMode.DIRECT;
                case "package-only" -> HostedPublicationMode.PACKAGE_ONLY;
                default -> throw new IllegalArgumentException(
                    "unknown hosted publication mode '" + configuredMode + "'");
            };
        List<String> apiCapabilities = parseApiCapabilities(protocol.get("api-capabilities"));
        return new ProtocolBehavior(sidecarSuffix, metadataSuffix, mode, apiCapabilities);
    }

    private List<String> parseApiCapabilities(Object value) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("profile protocol field 'api-capabilities' must be a list");
        }
        List<String> capabilities = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof String capability) || capability.isBlank()) {
                throw new IllegalArgumentException(
                    "profile protocol 'api-capabilities' entries must be non-blank strings");
            }
            capabilities.add(capability);
        }
        return List.copyOf(capabilities);
    }

    private RepositorySigningPolicy parseSigningPolicy(Object value) {
        if (value == null) {
            return null;
        }
        if (!(value instanceof Map<?, ?> signing)) {
            throw new IllegalArgumentException("profile YAML field 'signing' must be a mapping");
        }
        String mode = requiredString(signing, "mode");
        return switch (mode) {
            case "server" -> RepositorySigningPolicy.SERVER;
            case "disabled" -> RepositorySigningPolicy.DISABLED;
            default -> throw new IllegalArgumentException(
                "unknown Repository signing mode '" + mode + "'");
        };
    }

    private List<String> parseInherits(Object value) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new IllegalArgumentException("profile YAML field 'inherits' must be a list");
        }
        List<String> inherits = new ArrayList<>();
        for (Object item : list) {
            if (!(item instanceof String s) || s.isBlank()) {
                throw new IllegalArgumentException("profile YAML 'inherits' entries must be non-blank strings");
            }
            inherits.add(s);
        }
        return List.copyOf(inherits);
    }

    private List<String> splitPath(String nativePath) {
        return List.of(nativePath.split("/"));
    }
}
