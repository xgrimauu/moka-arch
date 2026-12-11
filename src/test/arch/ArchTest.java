package arch;

import java.util.List;

class ArchTest {

    void testPatternMatching() {
        assert Arch.matches("com.example.app.domain.service.OrderService", "..domain..");
        assert Arch.matches("domain.Order", "..domain..");
        assert !Arch.matches("com.example.app.infra.Controller", "..domain..");

        assert Arch.matches("com.example.app.infra.adapters.in.OrderController", "..adapters.in..");
        assert !Arch.matches("com.example.app.infra.adapters.out.Repo", "..adapters.in..");

        assert Arch.matches("com.mongodb.client.MongoClient", "com.mongodb..");
        assert !Arch.matches("org.bson.Document", "com.mongodb..");

        assert Arch.matches("com.example.foo.Bar", "..foo");
        assert !Arch.matches("com.example.foo.sub.Bar", "..foo");

        assert Arch.matches("java.lang.String", "java.lang.String");
    }

    void testJaArchItselfUsesNoReflection() {
        Arch arch = Arch.of(Arch.class);
        assert !arch.nodes().isEmpty() : "expected compiled Arch classes";

        arch.allClasses()
                .mustNotDependOn("java.lang.reflect..")
                .check();
    }

    void testDetectsViolationsAndReportsThem() {
        Arch arch = Arch.of(Arch.class);
        List<String> violations = arch.classesIn("arch..")
                .mustNotDependOn("java.lang.classfile..")
                .violations();

        assert !violations.isEmpty() : "expected violation against java.lang.classfile";
        assert violations.stream().anyMatch(v -> v.contains("arch.Arch -> java.lang.classfile.")) : violations;

        boolean threw = false;
        try {
            arch.classesIn("arch..")
                    .mustNotDependOn("java.lang.classfile..")
                    .check();
        } catch (AssertionError e) {
            threw = true;
            assert e.getMessage().contains("Architecture violation") : e.getMessage();
        }
        assert threw : "expected check() to throw AssertionError";
    }
}
