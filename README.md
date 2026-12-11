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
}
```

Run with:

```sh
ja test
```
