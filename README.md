# ja-arch

Zero-dependency, reflection-free bytecode architecture rules for `ja` projects on Java 25, built on `java.lang.classfile`.

## Usage

Add as a test-only dependency so `ja-arch` stays out of production runs and fat JARs:

```sh
ja add --test ../ja-arch
```

Or pin a Git tag once published:

```sh
ja add --test github.com/xgrimauu/ja-arch@v0.1.0
```

Write rules in `src/test`:

```java
import arch.Arch;

class ArchitectureTest {
    void testDomainIsClean() {
        Arch.of(App.class)
                .classesIn("..domain..")
                .mustNotDependOn("..infra..", "com.mongodb..", "org.springframework..")
                .check();
    }

    void testControllersDoNotReturnDomainTypes() {
        // Checks direct returns, generic wrappers like List<UserRole>, and nested fields of returned types by default.
        Arch.of(App.class)
                .classesAnnotatedWith(RestController.class)
                .publicMethods()
                .mustNotReturn("..domain..")
                .check();

        // Pass includeNested(false) to inspect only the method's direct and generic return types.
        Arch.of(App.class)
                .classesIn("..controller..")
                .publicMethods()
                .includeNested(false)
                .mustNotReturn("..domain..")
                .check();
    }
}
```

Run with:

```sh
ja test
```
