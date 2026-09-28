package dev.magrathea.registry.api.adapter;

import dev.magrathea.registry.application.PacmanPublicationSigningUnavailableException;
import dev.magrathea.registry.repositoryapplication.PacmanPackageIdentity;

/** Public, non-secret package identity accompanying a fail-closed signing outcome. */
public record PacmanPublicationError(String error, String message, String packageName,
        String packageVersion, String architecture, String nativePath, String packageDigest) {

    static PacmanPublicationError signingUnavailable(
            PacmanPublicationSigningUnavailableException failure) {
        PacmanPackageIdentity identity = failure.packageIdentity();
        return new PacmanPublicationError(
            "SIGNING_UNAVAILABLE",
            failure.getMessage(),
            identity.name(),
            identity.version(),
            identity.architecture(),
            identity.nativePath().toString(),
            "sha256:" + failure.packageDigest().hex());
    }
}
