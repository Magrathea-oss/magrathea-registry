package dev.magrathea.registry.domain;

public record Digest(String hex) {
    public Digest {
        if (hex == null) {
            throw new IllegalArgumentException("digest hex must not be null");
        }
        if (hex.length() != 64) {
            throw new IllegalArgumentException("digest hex must be exactly 64 characters");
        }
        for (int i = 0; i < hex.length(); i++) {
            char c = hex.charAt(i);
            boolean isLowerHex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!isLowerHex) {
                throw new IllegalArgumentException("digest hex must be lowercase hexadecimal");
            }
        }
    }

    @Override
    public String toString() {
        return hex;
    }
}
