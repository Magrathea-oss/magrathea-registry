package spec.dev.magrathea.registry.domain;

import dev.magrathea.registry.domain.RepositoryRef;
import dev.magrathea.registry.domain.NativePath;
import dev.magrathea.registry.domain.Digest;
import java.util.List;

public class RepositoryRefSpec extends RepositoryRefSpecSupport {
    public void it_deterministically_binds_a_native_path_to_a_digest_with_equality() {
        NativePath path = new NativePath(List.of("org", "example", "demo-app", "1.0.0", "demo-app-1.0.0.pom"));
        Digest digest = new Digest("dd4cfe795e28c7873b2c451aede63c9c896c357fa9a3fc0eb238b88941f3c28d");
        RepositoryRef ref = new RepositoryRef(path, digest);
        RepositoryRef same = new RepositoryRef(path, digest);
        RepositoryRef differentPath = new RepositoryRef(new NativePath(List.of("org", "example", "demo-app", "1.0.0", "demo-app-1.0.0.jar")), digest);
        RepositoryRef differentDigest = new RepositoryRef(path, new Digest("bf0b46a021c53b9f0d9d593129c2823f70a2c9f3b22f3b9ce44d5a5ed04f850c"));

        shouldBeEqualTo(ref.path(), path);          // path component is accessible and immutable
        shouldBeEqualTo(ref.digest(), digest);      // digest component is accessible and immutable
        shouldBe(ref.equals(same), true);           // same path and digest are equal
        shouldBeEqualTo(ref.hashCode(), same.hashCode()); // deterministic hashCode
        shouldBe(ref.equals(differentPath), false); // differing path is not equal
        shouldBe(ref.equals(differentDigest), false); // differing digest is not equal
    }
}
