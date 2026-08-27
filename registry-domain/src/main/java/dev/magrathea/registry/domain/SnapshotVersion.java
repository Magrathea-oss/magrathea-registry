package dev.magrathea.registry.domain;

import java.time.Instant;

public record SnapshotVersion(long buildNumber, Instant deploymentTimestamp)
        implements Comparable<SnapshotVersion> {

    @Override
    public int compareTo(SnapshotVersion other) {
        int byBuildNumber = Long.compare(buildNumber, other.buildNumber);
        return byBuildNumber != 0
                ? byBuildNumber
                : deploymentTimestamp.compareTo(other.deploymentTimestamp);
    }

    public long nextBuildNumber() {
        return buildNumber + 1L;
    }
}
