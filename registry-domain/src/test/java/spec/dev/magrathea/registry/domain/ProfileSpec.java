package spec.dev.magrathea.registry.domain;

import dev.magrathea.registry.domain.Profile;
import dev.magrathea.registry.domain.ProfileKind;
import dev.magrathea.registry.domain.RepositoryKind;
import dev.magrathea.registry.domain.NativePath;
import java.util.List;

public class ProfileSpec extends ProfileSpecSupport {
    public void it_models_abstract_vs_concrete_profiles_with_mountability() {
        Profile abstractProfile = new Profile("maven-hosted", new ProfileKind.Abstract(), new RepositoryKind.Hosted(), null);
        Profile concreteProfile = new Profile("team-releases", new ProfileKind.Concrete(), new RepositoryKind.Hosted(), new NativePath(List.of("team", "releases")));

        shouldBeEqualTo(abstractProfile.kind(), new ProfileKind.Abstract()); // abstract profile reports kind ABSTRACT
        shouldBeEqualTo(abstractProfile.kind().kindName(), "abstract");
        shouldBe(abstractProfile.nativePath(), null);                        // abstract profile has no Native Path
        shouldBe(abstractProfile.isMountable(), false);                      // abstract profile is never mounted

        shouldBeEqualTo(concreteProfile.kind(), new ProfileKind.Concrete()); // concrete profile reports kind CONCRETE
        shouldBeEqualTo(concreteProfile.kind().kindName(), "concrete");
        shouldBeEqualTo(concreteProfile.nativePath(), new NativePath(List.of("team", "releases"))); // concrete carries a Native Path
        shouldBe(concreteProfile.isMountable(), true);                       // concrete profile is mountable
    }
}
