package spec.dev.magrathea.registry.domain;

import dev.magrathea.registry.domain.Cache;

public class CacheSpec extends CacheSpecSupport {
    public void it_identifies_a_non_blank_cache_name_and_has_deterministic_equality() {
        shouldBeARecord();

        Cache cache = new Cache("local-cache");
        Cache same = new Cache("local-cache");
        Cache different = new Cache("remote-cache");

        shouldBeEqualTo(cache.name(), "local-cache"); // cache name accessible and immutable
        shouldBe(cache.equals(same), true);           // same name is equal
        shouldBeEqualTo(cache.hashCode(), same.hashCode()); // deterministic hashCode
        shouldBe(cache.equals(different), false);     // differing name is not equal
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new Cache(null));
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new Cache(""));
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new Cache("   ")); // blank
    }
}
