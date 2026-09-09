package spec.dev.magrathea.registry.domain;

import dev.magrathea.registry.domain.ProxyMountPolicy;
import dev.magrathea.registry.domain.ProxyMountOutcome;
import dev.magrathea.registry.domain.MissingProxyDependencies;
import dev.magrathea.registry.domain.Upstream;
import dev.magrathea.registry.domain.Cache;

public class ProxyMountPolicySpec extends ProxyMountPolicySpecSupport {
    public void it_requires_both_declared_upstream_and_cache_for_a_proxy_mount() {
        ProxyMountPolicy policy = new ProxyMountPolicy();

        ProxyMountOutcome mounted = policy.evaluate(
                new Upstream("https://repo.example.com/artifacts"),
                new Cache("local-cache"));
        shouldBe(mounted instanceof ProxyMountOutcome.Mounted, true);
        ProxyMountOutcome.Mounted accepted = (ProxyMountOutcome.Mounted) mounted;
        shouldBeEqualTo(accepted.upstream().url(), "https://repo.example.com/artifacts");
        shouldBeEqualTo(accepted.cache().name(), "local-cache");

        ProxyMountOutcome rejectedNoUpstream = policy.evaluate(null, new Cache("local-cache"));
        shouldBe(rejectedNoUpstream instanceof ProxyMountOutcome.Rejected, true);
        ProxyMountOutcome.Rejected noUpstream = (ProxyMountOutcome.Rejected) rejectedNoUpstream;
        shouldBe(noUpstream.missing().missingUpstream(), true);
        shouldBe(noUpstream.missing().missingCache(), false);

        ProxyMountOutcome rejectedNoCache = policy.evaluate(
                new Upstream("https://repo.example.com/artifacts"), null);
        ProxyMountOutcome.Rejected noCache = (ProxyMountOutcome.Rejected) rejectedNoCache;
        shouldBe(noCache.missing().missingCache(), true);
        shouldBe(noCache.missing().missingUpstream(), false);

        ProxyMountOutcome rejectedBoth = policy.evaluate(null, null);
        ProxyMountOutcome.Rejected both = (ProxyMountOutcome.Rejected) rejectedBoth;
        shouldBe(both.missing().missingUpstream(), true);
        shouldBe(both.missing().missingCache(), true);
    }
}
