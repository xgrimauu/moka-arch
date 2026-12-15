# moka-arch

Zero-dependency, reflection-free bytecode architecture rules for Java 25, built on `java.lang.classfile` in one source file.

`moka-arch` checks package boundaries, layer isolation, and controller return leaks in tens of milliseconds without pulling megabytes of bytecode frameworks or scanning classpaths with reflection.

## Part of the moka ecosystem

`moka-arch` is built for [moka](https://github.com/xgrimauu/moka), a fast Java toolchain designed around flat project layouts, a static `moka.toml` manifest, SHA-256 lockfiles, a warm 128 MB compiler worker, and zero-reflection test discovery.

The `moka` ecosystem grows as small, focused, reflection-free Java 25 source libraries distributed as pinned Git repositories instead of heavyweight frameworks:

- [moka](https://github.com/xgrimauu/moka) is the main build, test, lint, and packaging toolchain.
- [moka-web](https://github.com/xgrimauu/moka-web) is a zero-dependency JSON web server on `jdk.httpserver` and virtual threads that separates server and middleware configuration from domain route declarations.
- [moka-arch](https://github.com/xgrimauu/moka-arch) is this library, keeping architecture checks fast enough to run on every save.

Because `moka-arch` is one plain Java 25 file with zero dependencies outside `java.base`, you can also copy or compile [Arch.java](src/main/arch/Arch.java) in any Java 25 project without adopting `moka`.

Read [MANIFESTO.md](https://github.com/xgrimauu/moka/blob/main/MANIFESTO.md) for the full design philosophy and [docs/agents.md](https://github.com/xgrimauu/moka/blob/main/docs/agents.md) for idiomatic `moka` patterns when working with coding agents.

## The Moka manifesto

Java is a fast, capable language hidden under twenty years of build-tool and framework cargo cult. Modern OpenJDK starts in under 100 milliseconds and ships records, sealed interfaces, pattern matching, virtual threads, `HttpServer`, `HttpClient`, and `java.lang.classfile` in the standard library.

`moka` and its libraries follow six principles:

1. Flat projects and static manifests replace nested folder trees and imperative build scripts.
2. Explicit code beats hidden runtime magic, classpath scanning, and bytecode proxies.
3. Reflection stays visible rather than silent. Standard Java APIs and compile-time checks are the default.
4. Sub-second feedback changes how humans and coding agents work.
5. Small, focused libraries replace 40-megabyte monolith frameworks.
6. Boring, top-to-bottom Java code is easier for teammates to debug and easier for agents to edit safely.

`moka-arch` applies these rules directly to architecture testing. OpenJDK 25 already includes `java.lang.classfile`, so reading compiled `.class` files takes 510 lines of plain Java and zero external JARs.

## Usage

Install [moka](https://github.com/xgrimauu/moka) on macOS or Linux with JDK 25 if it is not installed yet:

```sh
curl -fsSL https://raw.githubusercontent.com/xgrimauu/moka/main/install.sh | sh
```

Add `moka-arch` as a test-only dependency so it stays out of production runs and fat JARs:

```sh
moka add --test github.com/xgrimauu/moka-arch@v0.1.0
```

For local development against a sibling checkout:

```sh
moka add --test ../moka-arch
```

Write rules in `src/test`:

```java
import arch.Arch;

class ArchitectureTest {

    private static final Arch ARCH = Arch.of(App.class);

    void testDomainIsClean() {
        ARCH.classesIn("..domain..")
                .mustNotDependOn("..infra..", "com.mongodb..", "org.springframework..")
                .check();
    }

    void testInboundDoesNotDependOnOutbound() {
        ARCH.classesIn("..adapters.in..")
                .mustNotDependOn("..adapters.out..")
                .check();
    }

    void testControllersDoNotReturnDomainTypes() {
        // Checks direct returns, generic wrappers like List<UserRole>,
        // and nested fields of returned types by default.
        ARCH.classesAnnotatedWith(RestController.class)
                .publicMethods()
                .mustNotReturn("..domain..")
                .check();

        // Pass includeNested(false) to inspect only direct and generic return types.
        ARCH.classesIn("..controller..")
                .publicMethods()
                .includeNested(false)
                .mustNotReturn("..domain..")
                .check();
    }
}
```

Run tests with:

```sh
moka test
```

## API overview

- `Arch.of(Class<?> anchor)` scans the compiled classes directory that owns `anchor`.
- `Arch.ofDirectory(Path classesDir)` scans an explicit compiled classes directory.
- `allClasses()`, `classesIn(String... packagePatterns)`, and `classesAnnotatedWith(...)` select classes to check.
- `Rule.annotatedWith(...)` narrows an existing selection by class annotation.
- `Rule.mustNotDependOn(String... forbiddenPatterns)` fails when selected classes reference matching types in constant pools, field descriptors, method descriptors, or annotations.
- `Rule.mayOnlyDependOn(String... allowedPatterns)` allows `java.lang` and the class's own package while rejecting all other dependencies outside the allowed patterns.
- `Rule.methods()` and `Rule.publicMethods()` open a `MethodRule` over non-synthetic, non-bridge methods.
- `MethodRule.includeNested(boolean)` defaults to `true` and walks non-static field types and superclasses of returned types inside the scanned classes directory with cycle detection.
- `MethodRule.mustNotReturn(String... forbiddenPatterns)` checks raw return types, generic return signatures, and nested fields when enabled, while ignoring `throws` clauses and type variables.
- `violations()` returns the immutable violation list without throwing, and `check()` throws `AssertionError` when any violation exists.

Package patterns support exact class names like `java.lang.String`, prefix matches like `com.mongodb..`, suffix matches like `..dto`, contains matches like `..domain..`, and `..` for any class.

## Benchmarks

![moka-arch versus ArchUnit 1.5.1 benchmark](docs/benchmark.svg)

All numbers below were measured locally on Apple Silicon with Temurin JDK 25.0.2 on an identical 20-class hexagonal Java 25 service with six architecture rules, two warmup runs, and five measured runs. Times are medians in milliseconds.

| Metric | Gradle 9.7.1 and ArchUnit 1.5.1 | `moka` and ArchUnit 1.5.1 | `moka` and `moka-arch` | `moka-arch` over Gradle | `moka-arch` over `moka` and ArchUnit |
| --- | ---: | ---: | ---: | ---: | ---: |
| Unchanged rerun, warm daemons | 1,066.15 ms | 653.73 ms | 60.48 ms | 17.63x faster | 10.81x faster |
| Edit test, compile, and run 6 rules | 1,004.23 ms | 689.59 ms | 74.01 ms | 13.57x faster | 9.32x faster |
| In-JVM execution of all 6 rules | 408.00 ms | 454.91 ms | 24.45 ms | 16.69x faster | 18.61x faster |
| Test dependency footprint | 14 JARs, 6.36 MiB | 15 JARs, 6.20 MiB | 1 file, 18.98 KiB | 343.4x smaller | 334.4x smaller |

### Nested domain leak check

When a field inside a response DTO leaked a domain enum through `LocationResponse` and `MunicipalityDto` to `GeoStatus`:

- `moka-arch` with default `includeNested(true)` failed in 35.5 milliseconds and reported all three nested controller return paths.
- `moka-arch` with `includeNested(false)` passed in 35.3 milliseconds.
- ArchUnit `haveRawReturnType` passed in 979.0 milliseconds and missed the nested leak.

## Drawbacks and what ArchUnit has that moka-arch does not

`moka-arch` trades breadth for speed, readability, and zero dependencies. ArchUnit is far more complete, and you should use ArchUnit if you need any of the capabilities below:

- No broad rule DSL or custom predicates. ArchUnit checks naming conventions, visibility modifiers, field and method annotations, parameter types, thrown exceptions, constructors, and arbitrary custom `ArchCondition` predicates. `moka-arch` checks only class-level dependencies and method return types.
- No cycle detection or architecture presets. ArchUnit includes slice cycle detection, `layeredArchitecture()`, and `onionArchitecture()`. `moka-arch` requires explicit directional `mustNotDependOn` rules and does not detect arbitrary package cycles.
- No call-site or access-kind distinction. ArchUnit parses method bodies to separate field reads, field writes, constructor calls, method calls, and catch blocks, and can forbid calling one specific method. `moka-arch` reads constant pool class entries, signatures, and annotations, so it knows class A references class B without knowing how class B is used.
- No freezing of legacy violations. ArchUnit provides `FreezingArchRule` to baseline existing violations and fail only on new ones. `moka-arch` fails on every matching violation.
- Single directory scanning only. ArchUnit imports classes across multiple directories, modules, and JAR files on the classpath. `Arch.of(Anchor.class)` scans one compiled classes directory on disk, so nested return traversal stops at types compiled outside that directory.
- Direct class annotations only. ArchUnit resolves meta-annotations, inherited superclass annotations, and method-level annotations. `moka-arch` matches only annotations declared directly on the class bytecode.
- No built-in cross-class JUnit cache. ArchUnit ships `@AnalyzeClasses` and `@ArchTest` with automatic caching across separate JUnit test classes. In `moka-arch`, you cache one `private static final Arch` field inside your test class yourself.
- Java 25 requirement. ArchUnit runs down to Java 8. `moka-arch` relies on `java.lang.classfile` and targets Java 25.

## Verification

Run lint and tests in this repository:

```sh
moka lint --strict
moka test
```
