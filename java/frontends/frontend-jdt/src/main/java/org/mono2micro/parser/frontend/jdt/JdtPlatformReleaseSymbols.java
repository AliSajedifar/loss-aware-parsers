package org.mono2micro.parser.frontend.jdt;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.ZipFile;
import org.eclipse.jdt.core.dom.IBinding;
import org.eclipse.jdt.core.dom.IMethodBinding;
import org.eclipse.jdt.core.dom.IModuleBinding;
import org.eclipse.jdt.core.dom.ITypeBinding;
import org.eclipse.jdt.core.dom.IVariableBinding;
import org.mono2micro.parser.contract.Hashing;

/** Exact public platform symbol inventory for one {@code --release} view of the running JDK's ct.sym. */
final class JdtPlatformReleaseSymbols {
    private static final int RUNTIME_RELEASE = Runtime.version().feature();
    private static final Map<PlatformKey, JdtPlatformReleaseSymbols> CACHE = new ConcurrentHashMap<>();
    private static final JdtPlatformReleaseSymbols CURRENT =
            new JdtPlatformReleaseSymbols(RUNTIME_RELEASE, true, Set.of(), Map.of(), Map.of(), Map.of(), null, Map.of());

    private record PlatformKey(int release, Path archive, String sha256) { }

    private final PlatformKey platformKey;
    private final Map<String, String> coreHashes;
    private final int release;
    private final boolean current;
    private final Set<String> types;
    private final Map<String, Set<String>> methods;
    private final Map<String, Set<String>> fields;
    private final Map<String, Set<String>> parents;

    private JdtPlatformReleaseSymbols(int release, boolean current, Set<String> types,
                                      Map<String, Set<String>> methods,
                                      Map<String, Set<String>> fields, Map<String, Set<String>> parents,
                                      PlatformKey platformKey, Map<String, String> coreHashes) {
        this.platformKey = platformKey;
        this.coreHashes = coreHashes;
        this.release = release;
        this.current = current;
        this.types = types;
        this.methods = methods;
        this.fields = fields;
        this.parents = parents;
    }

    static JdtPlatformReleaseSymbols forRelease(int release) {
        if (release == RUNTIME_RELEASE) return CURRENT;
        if (release < 8 || release > RUNTIME_RELEASE)
            throw new IllegalArgumentException("Unsupported platform release for this runtime: " + release);
        try {
            Path archive = Path.of(System.getProperty("java.home"), "lib", "ct.sym").toRealPath();
            var key = new PlatformKey(release, archive, Hashing.sha256Hex(Files.readAllBytes(archive)));
            return CACHE.computeIfAbsent(key, JdtPlatformReleaseSymbols::load);
        } catch (IOException failure) {
            throw new IllegalStateException("JDK ct.sym is required for release isolation", failure);
        }
    }

    static JdtPlatformReleaseSymbols current() {
        return CURRENT;
    }

    int release() {
        return release;
    }

    boolean usesRunningPlatform() { return current; }

    /** JDT's standalone AST parser does not apply --release to its host boot image.
     * Supply the selected public signature bytes themselves, without mixing host classes.
     * Only the archive member suffix changes from .sig to the classpath's .class spelling.
     */
    Path materializeClasspath(Path sessionRoot) {
        if (current) throw new IllegalStateException("The current platform uses the running VM");
        Path root = sessionRoot.resolve("platform-release-" + release + "-" + platformKey.sha256())
                .toAbsolutePath().normalize();
        String marker = "release=" + release + "\narchive=" + platformKey.archive()
                + "\nsha256=" + platformKey.sha256() + "\n";
        try {
            if (Files.isRegularFile(root.resolve(".complete"))) {
                if (!Files.readString(root.resolve(".complete")).equals(marker))
                    throw new IOException("Selected platform cache identity mismatch");
                verifyCoreSignatures(root);
                return root;
            }
            if (!Hashing.sha256Hex(Files.readAllBytes(platformKey.archive())).equals(platformKey.sha256()))
                throw new IOException("Selected platform archive changed after inventory loading");
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot reuse the selected public platform signatures", failure);
        }
        try (ZipFile archive = new ZipFile(platformKey.archive().toFile())) {
            Files.createDirectories(root);
            for (var entry : archive.stream().filter(value -> !value.isDirectory()
                    && value.getName().endsWith(".sig")).toList()) {
                String[] parts = entry.getName().split("/", 3);
                if (parts.length != 3 || parts[0].indexOf(releaseCode(release)) < 0
                        || parts[2].equals("module-info.sig")) continue;
                Path target = root.resolve(parts[2].substring(0, parts[2].length() - 4) + ".class").normalize();
                if (!target.startsWith(root)) throw new IOException("Platform signature path escapes its view");
                byte[] bytes;
                try (var input = archive.getInputStream(entry)) { bytes = input.readAllBytes(); }
                if (Files.exists(target)) {
                    if (!java.util.Arrays.equals(bytes, Files.readAllBytes(target)))
                        throw new IOException("Conflicting platform signatures: " + entry.getName());
                } else {
                    Files.createDirectories(target.getParent());
                    Files.write(target, bytes, java.nio.file.StandardOpenOption.CREATE_NEW);
                }
            }
            verifyCoreSignatures(root);
            Files.writeString(root.resolve(".complete"), marker,
                    java.nio.file.StandardOpenOption.CREATE_NEW);
            return root;
        } catch (IOException failure) {
            throw new IllegalStateException("Cannot materialize the selected public platform signatures", failure);
        }
    }

    private void verifyCoreSignatures(Path root) throws IOException {
        for (var entry : coreHashes.entrySet()) {
            Path file = root.resolve(entry.getKey());
            if (!Files.isRegularFile(file)
                    || !Hashing.sha256Hex(Files.readAllBytes(file)).equals(entry.getValue()))
                throw new IOException("Selected platform signature is missing or changed: " + entry.getKey());
        }
    }

    String canonicalOrigin() {
        return "java-se-api:" + release + "@sha256:"
                + Hashing.sha256Hex("java-se-api-release-v1\n" + release);
    }

    boolean available(IBinding binding) {
        if (binding == null || current) return true;
        ITypeBinding type = declaringType(binding);
        if (!platformType(type)) return true;
        if (type.isPrimitive() || (type.isArray() && type.getElementType().isPrimitive())) return true;
        binding = releaseBinding(binding);
        type = declaringType(binding);
        String owner = binaryName(type);
        if (owner == null || !types.contains(owner)) return false;
        return switch (binding) {
            case IMethodBinding method -> methods.getOrDefault(owner, Set.of()).contains(methodKey(method));
            case IVariableBinding variable when variable.isField() ->
                    fields.getOrDefault(owner, Set.of()).contains(variable.getVariableDeclaration().getName());
            default -> true;
        };
    }

    /**
     * A host JDK may redeclare an older inherited method. Project that exact erased JVM
     * signature through ct.sym's hierarchy, retaining the selected release's declaration.
     * Constructors, recovered bindings and unrelated same-name types cannot take this route.
     */
    IBinding releaseBinding(IBinding binding) {
        if (current || !(binding instanceof IMethodBinding method) || binding.isRecovered()
                || method.isConstructor() || !platformType(method.getDeclaringClass())) return binding;
        ITypeBinding owner = method.getMethodDeclaration().getDeclaringClass();
        String key = methodKey(method);
        if (methods.getOrDefault(binaryName(owner), Set.of()).contains(key)) return binding;
        IMethodBinding inherited = inheritedMethod(owner, key, new HashSet<>());
        return inherited == null ? binding : inherited;
    }

    private IMethodBinding inheritedMethod(ITypeBinding owner, String key, Set<String> visited) {
        String name = binaryName(owner);
        if (name == null || !visited.add(name)) return null;
        Set<String> releaseParents = parents.getOrDefault(name, Set.of());
        ITypeBinding superclass = owner.getSuperclass();
        if (superclass != null && releaseParents.contains(binaryName(superclass))) {
            IMethodBinding found = declaredOrInherited(superclass, key, visited);
            if (found != null) return found;
        }
        IMethodBinding unique = null;
        for (ITypeBinding parent : owner.getInterfaces()) {
            if (!releaseParents.contains(binaryName(parent))) continue;
            IMethodBinding found = declaredOrInherited(parent, key, new HashSet<>(visited));
            if (found == null || org.eclipse.jdt.core.dom.Modifier.isStatic(found.getModifiers())) continue;
            if (unique != null && !unique.isEqualTo(found)) return null;
            unique = found;
        }
        return unique;
    }

    private IMethodBinding declaredOrInherited(ITypeBinding owner, String key, Set<String> visited) {
        if (methods.getOrDefault(binaryName(owner), Set.of()).contains(key)) {
            for (IMethodBinding method : owner.getDeclaredMethods()) {
                int modifiers = method.getModifiers();
                if (!method.isRecovered() && key.equals(methodKey(method))
                        && (org.eclipse.jdt.core.dom.Modifier.isPublic(modifiers)
                        || org.eclipse.jdt.core.dom.Modifier.isProtected(modifiers)))
                    return method.getMethodDeclaration();
            }
        }
        return inheritedMethod(owner, key, visited);
    }

    private static JdtPlatformReleaseSymbols load(PlatformKey key) {
        int release = key.release();
        Path ctSym = key.archive();
        if (!Files.isRegularFile(ctSym))
            throw new IllegalStateException("JDK ct.sym is required for release isolation: " + ctSym);
        char releaseCode = releaseCode(release);
        Set<String> types = new HashSet<>();
        Map<String, String> coreHashes = new HashMap<>();
        Map<String, Set<String>> methods = new HashMap<>();
        Map<String, Set<String>> fields = new HashMap<>();
        Map<String, Set<String>> parents = new HashMap<>();
        try (ZipFile archive = new ZipFile(ctSym.toFile())) {
            for (var entry : archive.stream().filter(value -> !value.isDirectory()
                    && value.getName().endsWith(".sig")).toList()) {
                String name = entry.getName();
                int slash = name.indexOf('/');
                if (slash < 0 || name.substring(0, slash).indexOf(releaseCode) < 0) continue;
                byte[] bytes;
                try (var input = archive.getInputStream(entry)) {
                    bytes = input.readAllBytes();
                }
                ClassSymbols symbols = readClassSymbols(bytes, name);
                String type = symbols.binaryName().replace('/', '.').replace('$', '.');
                if (type.equals("module-info")) continue;
                if (type.equals("java.lang.Object") || type.equals("java.lang.String"))
                    coreHashes.put(symbols.binaryName() + ".class", Hashing.sha256Hex(bytes));
                types.add(type);
                methods.computeIfAbsent(type, ignored -> new HashSet<>()).addAll(symbols.methods());
                fields.computeIfAbsent(type, ignored -> new HashSet<>()).addAll(symbols.fields());
                parents.computeIfAbsent(type, ignored -> new HashSet<>()).addAll(symbols.parents());
            }
        } catch (IOException | RuntimeException failure) {
            throw new IllegalStateException("Cannot load JDK platform symbols for release " + release, failure);
        }
        if (coreHashes.size() != 2)
            throw new IllegalStateException("ct.sym is missing java.lang.Object or java.lang.String for release " + release);
        return new JdtPlatformReleaseSymbols(release, false, Set.copyOf(types), immutableSets(methods),
                immutableSets(fields), immutableSets(parents), key, Map.copyOf(coreHashes));
    }

    /** Reads only the public class-file structure needed by the release inventory. */
    private static ClassSymbols readClassSymbols(byte[] bytes, String source) throws IOException {
        try (var input = new DataInputStream(new ByteArrayInputStream(bytes))) {
            if (input.readInt() != 0xCAFEBABE)
                throw new IOException("Invalid class-file signature in " + source);
            input.readUnsignedShort();
            input.readUnsignedShort();
            int poolCount = input.readUnsignedShort();
            Object[] pool = new Object[poolCount];
            for (int index = 1; index < poolCount; index++) {
                int tag = input.readUnsignedByte();
                switch (tag) {
                    case 1 -> pool[index] = input.readUTF();
                    case 3, 4 -> input.skipNBytes(4);
                    case 5, 6 -> {
                        input.skipNBytes(8);
                        index++;
                    }
                    case 7 -> pool[index] = input.readUnsignedShort();
                    case 8, 16, 19, 20 -> input.skipNBytes(2);
                    case 9, 10, 11, 12, 17, 18 -> input.skipNBytes(4);
                    case 15 -> input.skipNBytes(3);
                    default -> throw new IOException("Unsupported class-file constant tag " + tag
                            + " in " + source);
                }
            }
            input.readUnsignedShort();
            int thisClass = input.readUnsignedShort();
            int superclass = input.readUnsignedShort();
            int interfaces = input.readUnsignedShort();
            Set<String> parents = new HashSet<>();
            if (superclass != 0) parents.add(className(pool, superclass, source).replace('/', '.').replace('$', '.'));
            for (int index = 0; index < interfaces; index++)
                parents.add(className(pool, input.readUnsignedShort(), source).replace('/', '.').replace('$', '.'));
            Set<String> fields = readMembers(input, pool, false, source);
            Set<String> methods = readMembers(input, pool, true, source);
            return new ClassSymbols(className(pool, thisClass, source), methods, fields, Set.copyOf(parents));
        }
    }

    private static Set<String> readMembers(DataInputStream input, Object[] pool,
                                           boolean includeDescriptor, String source) throws IOException {
        int count = input.readUnsignedShort();
        Set<String> members = new HashSet<>();
        for (int index = 0; index < count; index++) {
            int access = input.readUnsignedShort();
            String name = utf8(pool, input.readUnsignedShort(), source);
            String descriptor = utf8(pool, input.readUnsignedShort(), source);
            if ((access & (0x0001 | 0x0004)) != 0)
                members.add(includeDescriptor ? name + descriptor : name);
            int attributes = input.readUnsignedShort();
            for (int attribute = 0; attribute < attributes; attribute++) {
                input.readUnsignedShort();
                input.skipNBytes(Integer.toUnsignedLong(input.readInt()));
            }
        }
        return Set.copyOf(members);
    }

    private static String className(Object[] pool, int classIndex, String source) throws IOException {
        if (classIndex <= 0 || classIndex >= pool.length || !(pool[classIndex] instanceof Integer nameIndex))
            throw new IOException("Invalid class name constant in " + source);
        return utf8(pool, nameIndex, source);
    }

    private static String utf8(Object[] pool, int index, String source) throws IOException {
        if (index <= 0 || index >= pool.length || !(pool[index] instanceof String value))
            throw new IOException("Invalid UTF-8 constant in " + source);
        return value;
    }

    private static Map<String, Set<String>> immutableSets(Map<String, Set<String>> values) {
        Map<String, Set<String>> result = new HashMap<>();
        values.forEach((key, value) -> result.put(key, Set.copyOf(value)));
        return Map.copyOf(result);
    }

    boolean platformType(ITypeBinding type) {
        if (type == null) return false;
        ITypeBinding leaf = type;
        while (leaf.isArray()) leaf = leaf.getElementType();
        if (leaf.isRecovered() || leaf.getTypeDeclaration() == null
                || leaf.getTypeDeclaration().isFromSource()) return false;
        if (leaf.isPrimitive()) return true;
        IModuleBinding module = leaf.getModule();
        String moduleName = module == null ? null : module.getName();
        if (moduleName != null && (moduleName.startsWith("java.") || moduleName.startsWith("jdk."))) return true;
        if (moduleName != null && !moduleName.isBlank()) return false;
        String name = binaryName(leaf);
        return name != null && (types.contains(name) || CurrentPlatformTypes.VALUE.contains(name));
    }

    private ITypeBinding declaringType(IBinding binding) {
        return switch (binding) {
            case ITypeBinding type -> type;
            case IMethodBinding method -> method.getMethodDeclaration().getDeclaringClass();
            case IVariableBinding variable -> variable.getVariableDeclaration().getDeclaringClass();
            default -> null;
        };
    }

    private String methodKey(IMethodBinding binding) {
        IMethodBinding method = binding.getMethodDeclaration();
        StringBuilder descriptor = new StringBuilder(method.isConstructor() ? "<init>" : method.getName());
        descriptor.append('(');
        for (ITypeBinding parameter : method.getParameterTypes()) descriptor.append(jvmType(parameter));
        descriptor.append(')').append(method.isConstructor() ? "V" : jvmType(method.getReturnType()));
        return descriptor.toString();
    }

    private String jvmType(ITypeBinding type) {
        if (type.isArray()) return "[".repeat(type.getDimensions()) + jvmType(type.getElementType());
        if (type.isPrimitive()) {
            return switch (type.getName()) {
                case "boolean" -> "Z";
                case "byte" -> "B";
                case "char" -> "C";
                case "short" -> "S";
                case "int" -> "I";
                case "long" -> "J";
                case "float" -> "F";
                case "double" -> "D";
                case "void" -> "V";
                default -> throw new IllegalArgumentException("Unknown primitive binding: " + type.getName());
            };
        }
        ITypeBinding erasure = type.getErasure();
        String binary = erasure.getBinaryName();
        if (binary == null || binary.isBlank()) {
            ITypeBinding bound = erasure.getBound();
            return bound == null ? "Ljava/lang/Object;" : jvmType(bound);
        }
        return "L" + binary.replace('.', '/') + ";";
    }

    private String binaryName(ITypeBinding type) {
        if (type == null) return null;
        ITypeBinding leaf = type;
        while (leaf.isArray()) leaf = leaf.getElementType();
        String name = leaf.getErasure().getBinaryName();
        return name == null ? null : name.replace('$', '.');
    }

    private static char releaseCode(int release) {
        return release < 10 ? (char) ('0' + release) : (char) ('A' + release - 10);
    }

    private record ClassSymbols(String binaryName, Set<String> methods, Set<String> fields,
                                Set<String> parents) { }

    private static final class CurrentPlatformTypes {
        private static final Set<String> VALUE = load();

        private static Set<String> load() {
            try {
                FileSystem jrt = FileSystems.getFileSystem(URI.create("jrt:/"));
                Path modules = jrt.getPath("/modules");
                Set<String> result = new HashSet<>();
                try (var paths = Files.walk(modules)) {
                    paths.filter(Files::isRegularFile).map(Path::toString)
                            .filter(value -> value.endsWith(".class"))
                            .forEach(value -> {
                                String normalized = value.replace('\\', '/');
                                int moduleEnd = normalized.indexOf('/', "/modules/".length());
                                if (moduleEnd < 0) return;
                                String type = normalized.substring(moduleEnd + 1,
                                                normalized.length() - ".class".length())
                                        .replace('/', '.').replace('$', '.');
                                if (!type.equals("module-info")) result.add(type);
                            });
                }
                if (!result.contains("java.lang.Object"))
                    throw new IllegalStateException("Running JDK image contains no java.lang.Object");
                return Set.copyOf(result);
            } catch (IOException | RuntimeException failure) {
                throw new IllegalStateException("Cannot index the running JDK platform image", failure);
            }
        }
    }
}
