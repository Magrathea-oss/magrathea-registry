package dev.magrathea.registry.repositoryapplication;

import dev.magrathea.registry.domain.NativePath;

import java.util.List;

/**
 * Immutable Pacman package identity derived from the archive's {@code .PKGINFO} document.
 *
 * <p>This is an application protocol document, not a domain aggregate. Its canonical
 * filename and Repository Native Path are derived from inspected metadata; no
 * publisher-supplied filename participates.</p>
 */
public record PacmanPackageIdentity(String name, String version, String architecture) {

    private static final int MAX_FIELD_LENGTH = 255;

    public PacmanPackageIdentity {
        name = requirePathValue("package name", name);
        version = requirePathValue("package version", version);
        architecture = requirePathValue("package architecture", architecture);
    }

    public String canonicalFilename() {
        return name + "-" + version + "-" + architecture + ".pkg.tar.zst";
    }

    public NativePath nativePath() {
        return new NativePath(List.of("os", architecture, canonicalFilename()));
    }

    private static String requirePathValue(String label, String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        if (value.length() > MAX_FIELD_LENGTH || !value.equals(value.trim())) {
            throw new IllegalArgumentException(label + " exceeds its canonical bound");
        }
        if (value.equals(".") || value.equals("..") || value.indexOf('/') >= 0
                || value.indexOf('\\') >= 0 || value.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(label + " cannot form a Native Path segment");
        }
        return value;
    }
}
