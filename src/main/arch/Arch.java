package arch;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.Attribute;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.lang.constant.ClassDesc;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

public final class Arch {

    public record ClassNode(String name, Set<String> dependencies) {
    }

    private final List<ClassNode> classes;

    private Arch(List<ClassNode> classes) {
        this.classes = classes;
    }

    public static Arch of(Class<?> anchor) {
        CodeSource source = anchor.getProtectionDomain().getCodeSource();
        if (source == null || source.getLocation() == null) {
            throw new IllegalStateException("Cannot resolve classes location for " + anchor.getName());
        }
        URL location = source.getLocation();
        try {
            return ofDirectory(Path.of(location.toURI()));
        } catch (URISyntaxException e) {
            throw new IllegalStateException("Invalid classes URI for " + anchor.getName() + ": " + location, e);
        }
    }

    public static Arch ofDirectory(Path classesDir) {
        if (!Files.isDirectory(classesDir)) {
            throw new IllegalArgumentException("Classes directory does not exist: " + classesDir);
        }
        ClassFile cf = ClassFile.of();
        List<ClassNode> nodes = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(classesDir)) {
            List<Path> classFiles = walk
                    .filter(Files::isRegularFile)
                    .filter(p -> p.getFileName().toString().endsWith(".class"))
                    .filter(p -> !p.getFileName().toString().equals("module-info.class"))
                    .filter(p -> !p.getFileName().toString().equals("package-info.class"))
                    .sorted()
                    .toList();
            for (Path file : classFiles) {
                nodes.add(parseClass(cf, file));
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Failed to scan classes in " + classesDir, e);
        }
        nodes.sort(Comparator.comparing(ClassNode::name));
        return new Arch(List.copyOf(nodes));
    }

    public List<ClassNode> nodes() {
        return classes;
    }

    public Rule allClasses() {
        return new Rule(classes);
    }

    public Rule classesIn(String... packagePatterns) {
        List<ClassNode> matched = new ArrayList<>();
        for (ClassNode node : classes) {
            if (matchesAny(node.name(), packagePatterns)) {
                matched.add(node);
            }
        }
        return new Rule(matched);
    }

    public static final class Rule {
        private final List<ClassNode> selected;
        private final List<String> violations = new ArrayList<>();

        private Rule(List<ClassNode> selected) {
            this.selected = selected;
        }

        public Rule mustNotDependOn(String... forbiddenPatterns) {
            for (ClassNode node : selected) {
                for (String dep : node.dependencies()) {
                    if (matchesAny(dep, forbiddenPatterns)) {
                        violations.add(node.name() + " -> " + dep);
                    }
                }
            }
            return this;
        }

        public Rule mayOnlyDependOn(String... allowedPatterns) {
            for (ClassNode node : selected) {
                String ownPkg = packageOf(node.name());
                for (String dep : node.dependencies()) {
                    if (dep.startsWith("java.lang.") || (!ownPkg.isEmpty() && packageOf(dep).equals(ownPkg))) {
                        continue;
                    }
                    if (!matchesAny(dep, allowedPatterns)) {
                        violations.add(node.name() + " -> " + dep);
                    }
                }
            }
            return this;
        }

        public List<String> violations() {
            return List.copyOf(violations);
        }

        public void check() {
            if (violations.isEmpty()) {
                return;
            }
            StringBuilder sb = new StringBuilder();
            sb.append("Architecture violation (").append(violations.size()).append("):");
            for (String v : violations) {
                sb.append("\n  ").append(v);
            }
            throw new AssertionError(sb.toString());
        }
    }

    static boolean matchesAny(String className, String... patterns) {
        for (String pattern : patterns) {
            if (matches(className, pattern)) {
                return true;
            }
        }
        return false;
    }

    static boolean matches(String className, String pattern) {
        if (pattern == null || pattern.isEmpty()) {
            return false;
        }
        if (pattern.startsWith("..") && pattern.endsWith("..")) {
            String segment = pattern.substring(2, pattern.length() - 2);
            if (segment.isEmpty()) {
                return true;
            }
            return className.contains("." + segment + ".") || className.startsWith(segment + ".");
        }
        if (pattern.endsWith("..")) {
            String prefix = pattern.substring(0, pattern.length() - 2);
            return className.startsWith(prefix + ".");
        }
        if (pattern.startsWith("..")) {
            String suffix = pattern.substring(2);
            String pkg = packageOf(className);
            return pkg.equals(suffix) || pkg.endsWith("." + suffix);
        }
        return className.equals(pattern);
    }

    private static String packageOf(String className) {
        int dot = className.lastIndexOf('.');
        return dot >= 0 ? className.substring(0, dot) : "";
    }

    private static ClassNode parseClass(ClassFile cf, Path path) throws IOException {
        ClassModel model = cf.parse(path);
        String self = internalToBinary(model.thisClass().asInternalName());
        Set<String> deps = new LinkedHashSet<>();

        for (PoolEntry entry : model.constantPool()) {
            if (entry instanceof ClassEntry ce) {
                addInternalType(deps, ce.asInternalName(), self);
            }
        }

        for (FieldModel field : model.fields()) {
            addClassDesc(deps, field.fieldTypeSymbol(), self);
            addAnnotationDeps(deps, field.attributes(), self);
        }

        for (MethodModel method : model.methods()) {
            addClassDesc(deps, method.methodTypeSymbol().returnType(), self);
            for (ClassDesc param : method.methodTypeSymbol().parameterList()) {
                addClassDesc(deps, param, self);
            }
            addAnnotationDeps(deps, method.attributes(), self);
        }

        addAnnotationDeps(deps, model.attributes(), self);

        List<String> sortedDeps = new ArrayList<>(deps);
        sortedDeps.sort(String::compareTo);
        return new ClassNode(self, new LinkedHashSet<>(sortedDeps));
    }

    private static void addAnnotationDeps(Set<String> deps, List<Attribute<?>> attributes, String self) {
        for (Attribute<?> attr : attributes) {
            if (attr instanceof RuntimeVisibleAnnotationsAttribute visible) {
                for (Annotation ann : visible.annotations()) {
                    addClassDesc(deps, ann.classSymbol(), self);
                }
            } else if (attr instanceof RuntimeInvisibleAnnotationsAttribute invisible) {
                for (Annotation ann : invisible.annotations()) {
                    addClassDesc(deps, ann.classSymbol(), self);
                }
            }
        }
    }

    private static void addClassDesc(Set<String> deps, ClassDesc desc, String self) {
        if (desc == null) {
            return;
        }
        ClassDesc current = desc;
        while (current.isArray()) {
            current = current.componentType();
        }
        if (current.isPrimitive()) {
            return;
        }
        String pkg = current.packageName();
        String name = pkg.isEmpty() ? current.displayName() : pkg + "." + current.displayName();
        String binary = descriptorToBinary(current.descriptorString());
        if (binary != null && !binary.equals(self)) {
            deps.add(binary);
        } else if (!name.equals(self)) {
            deps.add(name);
        }
    }

    private static void addInternalType(Set<String> deps, String internal, String self) {
        if (internal == null || internal.isEmpty()) {
            return;
        }
        if (internal.startsWith("[")) {
            String binary = descriptorToBinary(internal);
            if (binary != null && !binary.equals(self)) {
                deps.add(binary);
            }
            return;
        }
        String binary = internalToBinary(internal);
        if (!binary.equals(self)) {
            deps.add(binary);
        }
    }

    private static String descriptorToBinary(String desc) {
        int i = 0;
        while (i < desc.length() && desc.charAt(i) == '[') {
            i++;
        }
        if (i < desc.length() && desc.charAt(i) == 'L' && desc.endsWith(";")) {
            return internalToBinary(desc.substring(i + 1, desc.length() - 1));
        }
        return null;
    }

    private static String internalToBinary(String internal) {
        return internal.replace('/', '.');
    }
}
