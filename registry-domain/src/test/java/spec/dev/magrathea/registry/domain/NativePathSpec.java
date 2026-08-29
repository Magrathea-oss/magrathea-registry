package spec.dev.magrathea.registry.domain;

import dev.magrathea.registry.domain.NativePath;
import java.util.List;

public class NativePathSpec extends NativePathSpecSupport {
    public void it_provides_canonical_path_shape_with_deterministic_equality_and_rejects_empty_or_root_paths() {
        NativePath path = new NativePath(List.of("org", "example", "demo-app", "1.0.0", "demo-app-1.0.0.pom"));
        NativePath same = new NativePath(List.of("org", "example", "demo-app", "1.0.0", "demo-app-1.0.0.pom"));
        NativePath differentSegment = new NativePath(List.of("org", "example", "demo-app", "1.0.0", "demo-app-1.0.0.jar"));
        NativePath differentOrder = new NativePath(List.of("example", "org", "demo-app", "1.0.0", "demo-app-1.0.0.pom"));

        shouldBeEqualTo(path.segments(), List.of("org", "example", "demo-app", "1.0.0", "demo-app-1.0.0.pom"));
        shouldBeEqualTo(path.toString(), "org/example/demo-app/1.0.0/demo-app-1.0.0.pom"); // canonical representation
        shouldBe(path.equals(same), true);      // same ordered segments are equal
        shouldBeEqualTo(path.hashCode(), same.hashCode()); // deterministic hashCode
        shouldBe(path.equals(differentSegment), false); // differing segment is not equal
        shouldBe(path.equals(differentOrder), false);   // differing order is not equal
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new NativePath(List.of()));
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new NativePath(List.of("org", "")));
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new NativePath(List.of(""))); // root marker
    }
}
