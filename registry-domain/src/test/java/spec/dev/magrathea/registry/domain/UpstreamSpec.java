package spec.dev.magrathea.registry.domain;

import dev.magrathea.registry.domain.Upstream;

public class UpstreamSpec extends UpstreamSpecSupport {
    public void it_requires_a_non_blank_url_and_has_deterministic_equality() {
        shouldBeARecord();

        Upstream upstream = new Upstream("https://repo.example.com/artifacts");
        Upstream same = new Upstream("https://repo.example.com/artifacts");
        Upstream different = new Upstream("https://other.example.com/artifacts");

        shouldBeEqualTo(upstream.url(), "https://repo.example.com/artifacts"); // URL accessible and immutable
        shouldBe(upstream.equals(same), true);          // same URL is equal
        shouldBeEqualTo(upstream.hashCode(), same.hashCode()); // deterministic hashCode
        shouldBe(upstream.equals(different), false);    // differing URL is not equal
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new Upstream(null));
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new Upstream(""));
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new Upstream("   ")); // blank
    }
}
