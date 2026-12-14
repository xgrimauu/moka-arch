package arch;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.AttributedElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.FieldModel;
import java.lang.classfile.MethodModel;
import java.lang.classfile.attribute.RuntimeInvisibleAnnotationsAttribute;
import java.lang.classfile.attribute.RuntimeVisibleAnnotationsAttribute;
import java.lang.classfile.attribute.SignatureAttribute;
import java.lang.classfile.constantpool.ClassEntry;
import java.lang.classfile.constantpool.PoolEntry;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

public final class Arch {

    public record MethodNode(String name, boolean isPublic, Set<String> returnTypes) {
    }

    public record ClassNode(
            String name,
            Set<String> dependencies,
            Set<String> annotations,
            Set<String> fieldTypes,
            List<MethodNode> methods) {
    }

    private final List<ClassNode> classes;
    private final Map<String, ClassNode> classesByName;

    private Arch(List<ClassNode> classes) {
        this.classes = classes;
        Map<String, ClassNode> byName = HashMap.newHashMap(classes.size());
        for (ClassNode node : classes) {
            byName.put(node.name(), node);
        }
        this.classesByName = Collections.unmodifiableMap(byName);
    }

    public static Arch of(Class<?> anchor) {
        CodeSource source = anchor.getProtectionDomain().getCodeSource();
        URL location = source != null ? source.getLocation() : null;
        if (location == null) {
            throw new IllegalStateException("Cannot resolve classes location for " + anchor.getName());
        }
        try {
            return ofDirectory(Path.of(location.toURI()));
        } catch (URISyntaxException cause) {
            throw new IllegalStateException("Invalid classes URI for " + anchor.getName() + ": " + location, cause);
        }
    }

    public static Arch ofDirectory(Path classesDir) {
        if (!Files.isDirectory(classesDir)) {
            throw new IllegalArgumentException("Classes directory does not exist: " + classesDir);
        }
        try (Stream<Path> walk = Files.walk(classesDir)) {
            return new Arch(walk
                    .filter(Arch::isClassFile)
                    .map(Arch::parseClass)
                    .sorted(Comparator.comparing(ClassNode::name))
                    .toList());
        } catch (IOException cause) {
            throw new UncheckedIOException("Failed to scan classes in " + classesDir, cause);
        }
    }

    public List<ClassNode> nodes() {
        return classes;
    }

    public Rule allClasses() {
        return new Rule(classes, classesByName);
    }

    public Rule classesIn(String... packagePatterns) {
        return new Rule(
                classes.stream()
                        .filter(node -> matchesAny(node.name(), packagePatterns))
                        .toList(),
                classesByName);
    }

    public Rule classesAnnotatedWith(Class<?>... annotationTypes) {
        return classesAnnotatedWith(annotationNames(annotationTypes));
    }

    public Rule classesAnnotatedWith(String... annotationPatterns) {
        return new Rule(
                classes.stream()
                        .filter(node -> hasMatchingAnnotation(node, annotationPatterns))
                        .toList(),
                classesByName);
    }

    public static final class Rule {
        private final List<ClassNode> selected;
        private final Map<String, ClassNode> classesByName;
        private final List<String> violations = new ArrayList<>();

        private Rule(List<ClassNode> selected, Map<String, ClassNode> classesByName) {
            this.selected = selected;
            this.classesByName = classesByName;
        }

        public Rule annotatedWith(Class<?>... annotationTypes) {
            return annotatedWith(annotationNames(annotationTypes));
        }

        public Rule annotatedWith(String... annotationPatterns) {
            return new Rule(
                    selected.stream()
                            .filter(node -> hasMatchingAnnotation(node, annotationPatterns))
                            .toList(),
                    classesByName);
        }

        public MethodRule methods() {
            return new MethodRule(selected, classesByName, false);
        }

        public MethodRule publicMethods() {
            return new MethodRule(selected, classesByName, true);
        }

        public Rule mustNotDependOn(String... forbiddenPatterns) {
            for (ClassNode node : selected) {
                for (String dependency : node.dependencies()) {
                    if (matchesAny(dependency, forbiddenPatterns)) {
                        violations.add(node.name() + " -> " + dependency);
                    }
                }
            }
            return this;
        }

        public Rule mayOnlyDependOn(String... allowedPatterns) {
            for (ClassNode node : selected) {
                String ownPackage = packageOf(node.name());
                for (String dependency : node.dependencies()) {
                    String dependencyPackage = packageOf(dependency);
                    if (dependencyPackage.equals("java.lang")
                            || (!ownPackage.isEmpty() && dependencyPackage.equals(ownPackage))) {
                        continue;
                    }
                    if (!matchesAny(dependency, allowedPatterns)) {
                        violations.add(node.name() + " -> " + dependency);
                    }
                }
            }
            return this;
        }

        public List<String> violations() {
            return List.copyOf(violations);
        }

        public void check() {
            throwIfViolations(violations);
        }
    }

    public static final class MethodRule {
        private final List<ClassNode> selected;
        private final Map<String, ClassNode> classesByName;
        private final boolean publicOnly;
        private boolean includeNested = true;
        private final List<String> violations = new ArrayList<>();

        private MethodRule(List<ClassNode> selected, Map<String, ClassNode> classesByName, boolean publicOnly) {
            this.selected = selected;
            this.classesByName = classesByName;
            this.publicOnly = publicOnly;
        }

        public MethodRule includeNested(boolean include) {
            this.includeNested = include;
            return this;
        }

        public MethodRule mustNotReturn(String... forbiddenPatterns) {
            for (ClassNode node : selected) {
                for (MethodNode method : node.methods()) {
                    if (publicOnly && !method.isPublic()) {
                        continue;
                    }
                    checkMethodReturnTypes(node.name(), method, forbiddenPatterns);
                }
            }
            return this;
        }

        public List<String> violations() {
            return List.copyOf(violations);
        }

        public void check() {
            throwIfViolations(violations);
        }

        private void checkMethodReturnTypes(String ownerClass, MethodNode method, String[] forbiddenPatterns) {
            Set<String> reportedTypes = new HashSet<>();
            Set<String> visited = new HashSet<>();
            Queue<String> queue = new ArrayDeque<>();
            Map<String, String> pathToType = new HashMap<>();

            for (String returnType : method.returnTypes()) {
                if (matchesAny(returnType, forbiddenPatterns)) {
                    if (reportedTypes.add(returnType)) {
                        violations.add(ownerClass + "#" + method.name() + " -> " + returnType);
                    }
                } else if (includeNested && visited.add(returnType)) {
                    queue.add(returnType);
                    pathToType.put(returnType, returnType);
                }
            }

            if (!includeNested) {
                return;
            }

            while (!queue.isEmpty()) {
                String currentType = queue.poll();
                ClassNode currentNode = classesByName.get(currentType);
                if (currentNode == null) {
                    continue;
                }
                String currentPath = pathToType.get(currentType);
                for (String fieldType : currentNode.fieldTypes()) {
                    if (matchesAny(fieldType, forbiddenPatterns)) {
                        if (reportedTypes.add(fieldType)) {
                            violations.add(ownerClass + "#" + method.name() + " -> " + currentPath + " -> " + fieldType);
                        }
                    } else if (visited.add(fieldType)) {
                        queue.add(fieldType);
                        pathToType.put(fieldType, currentPath + " -> " + fieldType);
                    }
                }
            }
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
        if (className == null || pattern == null || pattern.isEmpty()) {
            return false;
        }
        if (pattern.equals("..")) {
            return true;
        }
        boolean startsDots = pattern.startsWith("..");
        boolean endsDots = pattern.endsWith("..");
        if (startsDots && endsDots) {
            int segmentLength = pattern.length() - 4;
            if (segmentLength <= 0) {
                return false;
            }
            int limit = className.length() - segmentLength;
            for (int position = 0; position < limit; ) {
                if (className.charAt(position + segmentLength) == '.'
                        && className.regionMatches(position, pattern, 2, segmentLength)) {
                    return true;
                }
                int dotIndex = className.indexOf('.', position);
                if (dotIndex < 0) {
                    return false;
                }
                position = dotIndex + 1;
            }
            return false;
        }
        if (endsDots) {
            int prefixLength = pattern.length() - 2;
            return className.length() > prefixLength
                    && className.charAt(prefixLength) == '.'
                    && className.regionMatches(0, pattern, 0, prefixLength);
        }
        if (startsDots) {
            int suffixLength = pattern.length() - 2;
            int startIndex = className.lastIndexOf('.') - suffixLength;
            return startIndex >= 0
                    && (startIndex == 0 || className.charAt(startIndex - 1) == '.')
                    && className.regionMatches(startIndex, pattern, 2, suffixLength);
        }
        return className.equals(pattern);
    }

    private static void throwIfViolations(List<String> violations) {
        if (violations.isEmpty()) {
            return;
        }
        throw new AssertionError(
                "Architecture violation (" + violations.size() + "):\n  " + String.join("\n  ", violations));
    }

    private static String[] annotationNames(Class<?>[] annotationTypes) {
        String[] names = new String[annotationTypes.length];
        for (int index = 0; index < annotationTypes.length; index++) {
            names[index] = annotationTypes[index].getName();
        }
        return names;
    }

    private static boolean hasMatchingAnnotation(ClassNode node, String[] annotationPatterns) {
        for (String annotation : node.annotations()) {
            if (matchesAny(annotation, annotationPatterns)) {
                return true;
            }
        }
        return false;
    }

    private static String packageOf(String className) {
        int dotIndex = className.lastIndexOf('.');
        return dotIndex >= 0 ? className.substring(0, dotIndex) : "";
    }

    private static boolean isClassFile(Path path) {
        Path fileName = path.getFileName();
        if (fileName == null) {
            return false;
        }
        String name = fileName.toString();
        return name.endsWith(".class")
                && !name.equals("module-info.class")
                && !name.equals("package-info.class")
                && Files.isRegularFile(path);
    }

    private static ClassNode parseClass(Path path) {
        ClassModel model;
        try {
            model = ClassFile.of().parse(path);
        } catch (IOException cause) {
            throw new UncheckedIOException("Failed to parse class " + path, cause);
        }
        String selfInternal = model.thisClass().asInternalName();
        String selfBinary = selfInternal.replace('/', '.');
        Set<String> dependencies = new TreeSet<>();
        Set<String> classAnnotations = new TreeSet<>();
        Set<String> fieldTypes = new TreeSet<>();
        List<MethodNode> methods = new ArrayList<>();

        for (PoolEntry entry : model.constantPool()) {
            if (entry instanceof ClassEntry classEntry) {
                addInternal(dependencies, classEntry.asInternalName(), selfInternal);
            }
        }

        model.superclass().ifPresent(superClass -> {
            String superInternal = superClass.asInternalName();
            if (!"java/lang/Object".equals(superInternal) && !"java/lang/Record".equals(superInternal)) {
                addInternal(fieldTypes, superInternal, selfInternal);
            }
        });

        for (FieldModel field : model.fields()) {
            String fieldDescriptor = field.fieldType().stringValue();
            addSignatureTypes(dependencies, fieldDescriptor, selfInternal);
            addAnnotationTypes(dependencies, field, selfInternal);
            if ((field.flags().flagsMask() & ClassFile.ACC_STATIC) == 0) {
                addSignatureTypes(fieldTypes, fieldDescriptor, selfInternal);
                String fieldSignature = findSignature(field);
                if (fieldSignature != null) {
                    addSignatureTypes(fieldTypes, fieldSignature, selfInternal);
                }
            }
        }

        for (MethodModel method : model.methods()) {
            String methodDescriptor = method.methodType().stringValue();
            addSignatureTypes(dependencies, methodDescriptor, selfInternal);
            addAnnotationTypes(dependencies, method, selfInternal);

            String methodName = method.methodName().stringValue();
            int flagsMask = method.flags().flagsMask();
            if (methodName.equals("<init>")
                    || methodName.equals("<clinit>")
                    || (flagsMask & (ClassFile.ACC_SYNTHETIC | ClassFile.ACC_BRIDGE)) != 0) {
                continue;
            }
            Set<String> returnTypes = new TreeSet<>();
            addReturnTypes(returnTypes, methodDescriptor, selfInternal);
            String methodSignature = findSignature(method);
            if (methodSignature != null) {
                addReturnTypes(returnTypes, methodSignature, selfInternal);
            }
            methods.add(new MethodNode(
                    methodName,
                    (flagsMask & ClassFile.ACC_PUBLIC) != 0,
                    Collections.unmodifiableSet(returnTypes)));
        }

        addAnnotationTypes(classAnnotations, model, selfInternal);
        dependencies.addAll(classAnnotations);

        return new ClassNode(
                selfBinary,
                Collections.unmodifiableSet(dependencies),
                Collections.unmodifiableSet(classAnnotations),
                Collections.unmodifiableSet(fieldTypes),
                List.copyOf(methods));
    }

    private static void addAnnotationTypes(Set<String> target, AttributedElement element, String selfInternal) {
        for (var attribute : element.attributes()) {
            List<Annotation> annotations = switch (attribute) {
                case RuntimeVisibleAnnotationsAttribute visible -> visible.annotations();
                case RuntimeInvisibleAnnotationsAttribute invisible -> invisible.annotations();
                default -> List.of();
            };
            for (Annotation annotation : annotations) {
                addSignatureTypes(target, annotation.className().stringValue(), selfInternal);
            }
        }
    }

    private static String findSignature(AttributedElement element) {
        for (var attribute : element.attributes()) {
            if (attribute instanceof SignatureAttribute signature) {
                return signature.signature().stringValue();
            }
        }
        return null;
    }

    private static void addReturnTypes(Set<String> target, String descriptorOrSignature, String selfInternal) {
        int closeParen = descriptorOrSignature.indexOf(')');
        if (closeParen < 0 || closeParen + 1 >= descriptorOrSignature.length()) {
            return;
        }
        int throwsStart = descriptorOrSignature.indexOf('^', closeParen + 1);
        String returnPart = throwsStart >= 0
                ? descriptorOrSignature.substring(closeParen + 1, throwsStart)
                : descriptorOrSignature.substring(closeParen + 1);
        addSignatureTypes(target, returnPart, selfInternal);
    }

    private static void addSignatureTypes(Set<String> target, String signature, String selfInternal) {
        int index = 0;
        int length = signature.length();
        while (index < length) {
            char current = signature.charAt(index);
            if (current == 'T') {
                int semi = signature.indexOf(';', index + 1);
                if (semi < 0) {
                    return;
                }
                index = semi + 1;
                continue;
            }
            if (current != 'L') {
                index++;
                continue;
            }
            int end = index + 1;
            while (end < length) {
                char next = signature.charAt(end);
                if (next == ';' || next == '<') {
                    break;
                }
                end++;
            }
            if (end > index + 1 && end < length) {
                addInternal(target, signature.substring(index + 1, end), selfInternal);
            }
            index = end + 1;
        }
    }

    private static void addInternal(Set<String> target, String internal, String selfInternal) {
        if (internal.isEmpty()) {
            return;
        }
        if (internal.charAt(0) == '[') {
            addSignatureTypes(target, internal, selfInternal);
            return;
        }
        if (!internal.equals(selfInternal)) {
            target.add(internal.replace('/', '.'));
        }
    }
}
