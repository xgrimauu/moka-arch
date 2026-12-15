package arch;

import arch.fixture.api.FakeController;
import arch.fixture.api.SampleApiController;
import java.util.List;

class ArchTest {

    private static final Arch SELF = Arch.of(Arch.class);

    void testPatternMatching() {
        assert Arch.matches("com.example.app.domain.service.OrderService", "..domain..");
        assert Arch.matches("domain.Order", "..domain..");
        assert !Arch.matches("com.example.app.infra.Controller", "..domain..");

        assert Arch.matches("com.example.app.infra.adapters.in.OrderController", "..adapters.in..");
        assert !Arch.matches("com.example.app.infra.adapters.out.Repo", "..adapters.in..");

        assert Arch.matches("com.mongodb.client.MongoClient", "com.mongodb..");
        assert !Arch.matches("org.bson.Document", "com.mongodb..");
        assert !Arch.matches("com.mongodbx.Foo", "com.mongodb..");

        assert Arch.matches("com.example.foo.Bar", "..foo");
        assert Arch.matches("foo.Bar", "..foo");
        assert !Arch.matches("com.example.foo.sub.Bar", "..foo");
        assert !Arch.matches("com.example.barfoo.Bar", "..foo");

        assert Arch.matches("java.lang.String", "java.lang.String");

        assert Arch.matches("com.example.Foo", "..");
        assert !Arch.matches("com.example.Foo", "...");
        assert !Arch.matches("com.example.Foo", "");
        assert !Arch.matches("com.example.Foo", null);
    }

    void testMokaArchItselfUsesNoReflection() {
        assert !SELF.nodes().isEmpty() : "expected compiled Arch classes";

        SELF.allClasses()
                .mustNotDependOn("java.lang.reflect..")
                .check();
    }

    void testDetectsViolationsAndReportsThem() {
        Arch.Rule rule = SELF.classesIn("arch..")
                .mustNotDependOn("java.lang.classfile..");
        List<String> violations = rule.violations();

        assert !violations.isEmpty() : "expected violation against java.lang.classfile";
        assert violations.stream().anyMatch(v -> v.contains("arch.Arch -> java.lang.classfile.")) : violations;

        boolean threw = false;
        try {
            rule.check();
        } catch (AssertionError e) {
            threw = true;
            assert e.getMessage().contains("Architecture violation") : e.getMessage();
        }
        assert threw : "expected check() to throw AssertionError";
    }

    void testMayOnlyDependOnAllowsJavaLangButRejectsSubpackages() {
        List<String> violations = SELF.classesIn("arch..")
                .mayOnlyDependOn()
                .violations();

        assert violations.stream().anyMatch(v -> v.startsWith("arch.Arch -> java.lang.classfile.")) : violations;
        assert violations.stream().noneMatch(v -> {
            String dep = v.substring(v.indexOf(" -> ") + 4);
            return dep.startsWith("java.lang.") && dep.indexOf('.', "java.lang.".length()) < 0;
        }) : violations;
    }

    void testClassNodeDependenciesAreUnmodifiableAndExcludeSelf() {
        Arch.ClassNode archNode = SELF.nodes().stream()
                .filter(n -> n.name().equals("arch.Arch"))
                .findFirst()
                .orElseThrow();

        assert archNode.dependencies().contains("java.lang.String") : archNode.dependencies();
        for (Arch.ClassNode node : SELF.nodes()) {
            assert !node.dependencies().contains(node.name()) : "self dependency in " + node.name();
        }

        boolean threw = false;
        try {
            archNode.dependencies().add("com.example.Fake");
        } catch (UnsupportedOperationException e) {
            threw = true;
        }
        assert threw : "expected dependencies() to be unmodifiable";
    }

    void testMethodReturnRulesDefaultIncludesNestedAndGenericTypes() {
        Arch testArch = Arch.of(SampleApiController.class);

        List<String> violations = testArch.classesAnnotatedWith(FakeController.class)
                .publicMethods()
                .mustNotReturn("..fakedomain..")
                .violations();

        assert violations.size() == 4 : "expected 4 violations, got: " + violations;
        assert violations.contains("arch.fixture.api.SampleApiController#directLeak -> arch.fixture.fakedomain.FakeDomainRole") : violations;
        assert violations.contains("arch.fixture.api.SampleApiController#genericLeak -> arch.fixture.fakedomain.FakeDomainRole") : violations;
        assert violations.stream().anyMatch(v -> v.startsWith("arch.fixture.api.SampleApiController#nestedFieldLeak ->")
                && v.endsWith("-> arch.fixture.fakedomain.FakeDomainRole")) : violations;
        assert violations.stream().anyMatch(v -> v.startsWith("arch.fixture.api.SampleApiController#cyclicNestedLeak ->")
                && v.endsWith("-> arch.fixture.fakedomain.FakeDomainRole")) : violations;
        assert violations.stream().noneMatch(v -> v.contains("cleanWithThrows")) : violations;
        assert violations.stream().noneMatch(v -> v.contains("packagePrivateHelper")) : violations;

        // Explicit includeNested(true) matches default behavior.
        List<String> explicitNested = testArch.classesAnnotatedWith(FakeController.class)
                .publicMethods()
                .includeNested(true)
                .mustNotReturn("..fakedomain..")
                .violations();
        assert explicitNested.equals(violations) : explicitNested;

        // includeNested(false) skips fields inside returned response types while still checking direct and generic return types.
        List<String> shallowOnly = testArch.classesAnnotatedWith(FakeController.class)
                .publicMethods()
                .includeNested(false)
                .mustNotReturn("..fakedomain..")
                .violations();
        assert shallowOnly.size() == 2 : "expected 2 shallow violations, got: " + shallowOnly;
        assert shallowOnly.contains("arch.fixture.api.SampleApiController#directLeak -> arch.fixture.fakedomain.FakeDomainRole") : shallowOnly;
        assert shallowOnly.contains("arch.fixture.api.SampleApiController#genericLeak -> arch.fixture.fakedomain.FakeDomainRole") : shallowOnly;

        // methods() includes package-private helper too.
        List<String> allMethods = testArch.classesIn("..fixture.api..")
                .annotatedWith(FakeController.class)
                .methods()
                .includeNested(false)
                .mustNotReturn("..fakedomain..")
                .violations();
        assert allMethods.size() == 3 : "expected 3 violations including package-private helper, got: " + allMethods;
        assert allMethods.contains("arch.fixture.api.SampleApiController#packagePrivateHelper -> arch.fixture.fakedomain.FakeDomainRole") : allMethods;
    }
}
