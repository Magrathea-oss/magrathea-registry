package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.domain.Digest;
import dev.magrathea.registry.repositoryapplication.PacmanPackageInvalidException;

/** Public error for malformed Pacman package content, including its computed digest. */
public record PacmanPackageInvalidError(String error, String message, String packageDigest) {

    static PacmanPackageInvalidError from(PacmanPackageInvalidException failure) {
        Digest digest = failure.packageDigest();
        return new PacmanPackageInvalidError(
            "PACKAGE_INVALID",
            failure.getMessage(),
            digest == null ? null : "sha256:" + digest.hex());
    }
}
