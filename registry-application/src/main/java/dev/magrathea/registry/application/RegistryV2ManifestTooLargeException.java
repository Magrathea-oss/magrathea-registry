package dev.magrathea.registry.application;

/** A persisted manifest exceeds the bounded Registry V2 representation size. */
public final class RegistryV2ManifestTooLargeException extends RuntimeException {

    private final long size;
    private final long maximum;

    public RegistryV2ManifestTooLargeException(long size, long maximum) {
        super("manifest document of " + size + " bytes exceeds the declared manifest document bound of "
            + maximum + " bytes");
        this.size = size;
        this.maximum = maximum;
    }

    public long size() {
        return size;
    }

    public long maximum() {
        return maximum;
    }
}
