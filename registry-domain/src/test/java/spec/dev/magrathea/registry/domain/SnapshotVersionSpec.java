package spec.dev.magrathea.registry.domain;

import dev.magrathea.registry.domain.SnapshotVersion;
import java.time.Instant;

public class SnapshotVersionSpec extends SnapshotVersionSpecSupport {
    public void it_orders_deterministically_by_build_number_then_deployment_timestamp_and_provides_successor() {
        SnapshotVersion at7 = new SnapshotVersion(7L, Instant.parse("2026-08-21T10:00:00Z"));
        SnapshotVersion at8 = new SnapshotVersion(8L, Instant.parse("2026-08-21T10:00:00Z"));
        SnapshotVersion at7Later = new SnapshotVersion(7L, Instant.parse("2026-08-21T11:00:00Z"));

        shouldImplement(at7, java.lang.Comparable.class);
        shouldBe(at7.compareTo(at8) < 0, true);          // lower buildNumber orders before higher
        shouldBe(at7.compareTo(at7Later) < 0, true);     // same buildNumber: earlier deploymentTimestamp orders before
        shouldBe(at7Later.compareTo(at7) > 0, true);
        shouldBe(at7.compareTo(at7), 0);                 // equal buildNumber and timestamp compare equal
        shouldBe(at7.nextBuildNumber(), 8L);             // successor build number is buildNumber + 1
    }
}
