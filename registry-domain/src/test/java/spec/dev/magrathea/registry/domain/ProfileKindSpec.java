package spec.dev.magrathea.registry.domain;

import dev.magrathea.registry.domain.ProfileKind;

public class ProfileKindSpec extends ProfileKindSpecSupport {
    public void it_distinguishes_abstract_and_concrete_profile_kinds_and_reports_each_kind_name() {
        ProfileKind abstractKind = new ProfileKind.Abstract();
        ProfileKind concreteKind = new ProfileKind.Concrete();

        shouldBeASealedInterface();
        shouldPermit(ProfileKind.Abstract.class, ProfileKind.Concrete.class);

        shouldBeEqualTo(abstractKind.kindName(), "abstract"); // abstract kind reports kind ABSTRACT
        shouldBeEqualTo(concreteKind.kindName(), "concrete"); // concrete kind reports kind CONCRETE

        shouldBe(abstractKind.equals(concreteKind), false); // distinct kinds
    }
}
