package spec.dev.magrathea.registry.domain;

import dev.magrathea.registry.domain.RepositoryKind;

public class RepositoryKindSpec extends RepositoryKindSpecSupport {
    public void it_distinguishes_the_three_repository_kinds_and_reports_each_kind_name() {
        RepositoryKind hosted = new RepositoryKind.Hosted();
        RepositoryKind proxy = new RepositoryKind.Proxy();
        RepositoryKind group = new RepositoryKind.Group();

        shouldBeASealedInterface();
        shouldPermit(RepositoryKind.Hosted.class, RepositoryKind.Proxy.class, RepositoryKind.Group.class);

        shouldBe(hosted.kindName(), "hosted");
        shouldBe(proxy.kindName(), "proxy");
        shouldBe(group.kindName(), "group");

        shouldBe(hosted.equals(proxy), false);  // distinct kinds
        shouldBe(hosted.equals(group), false);
        shouldBe(proxy.equals(group), false);
    }
}
