package spec.dev.magrathea.registry.domain;

import dev.magrathea.registry.domain.Digest;

public class DigestSpec extends DigestSpecSupport {
    public void it_is_a_canonical_64_hex_sha256_digest_with_validation_and_deterministic_equality() {
        Digest digest = new Digest("dd4cfe795e28c7873b2c451aede63c9c896c357fa9a3fc0eb238b88941f3c28d");
        Digest same = new Digest("dd4cfe795e28c7873b2c451aede63c9c896c357fa9a3fc0eb238b88941f3c28d");
        Digest different = new Digest("bf0b46a021c53b9f0d9d593129c2823f70a2c9f3b22f3b9ce44d5a5ed04f850c");

        shouldBeEqualTo(digest.toString(), "dd4cfe795e28c7873b2c451aede63c9c896c357fa9a3fc0eb238b88941f3c28d"); // canonical lowercase hex
        shouldBe(digest.equals(same), true);          // same hex value is equal
        shouldBeEqualTo(digest.hashCode(), same.hashCode()); // deterministic hashCode
        shouldBe(digest.equals(different), false);    // differing hex is not equal
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new Digest(null));
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new Digest("abc")); // not 64 hex chars
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new Digest("DD4CFE795E28C7873B2C451AEDE63C9C896C357FA9A3FC0EB238B88941F3C28D")); // uppercase hex
        shouldThrow(java.lang.IllegalArgumentException.class).during(() -> new Digest("zzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzzz")); // non-hex chars
    }
}
