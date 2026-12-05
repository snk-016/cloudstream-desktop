// SPDX-License-Identifier: GPL-3.0-or-later
import com.lagradost.cloudstream3.plugins.BasePlugin;
import java.io.DataInputStream;
import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Modifier;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.spi.ToolProvider;

class ValidateProvider {
    public static void main(String[] args) throws Exception {
        var artifact = new File(args[0]);
        var entryClass = args[1];
        try (var jar = new JarFile(artifact)) {
            if (jar.stream().anyMatch(entry -> entry.getName().endsWith(".dex"))) {
                throw new IllegalArgumentException("Android DEX packaging. Build JVM source before validating.");
            }
            for (var entry : jar.stream().filter(item -> item.getName().endsWith(".class")).toList()) {
                try (var bytes = new DataInputStream(jar.getInputStream(entry))) {
                    if (bytes.readInt() != 0xcafebabe) {
                        throw new IllegalArgumentException("Invalid JVM class: " + entry.getName());
                    }
                    var minor = bytes.readUnsignedShort();
                    var major = bytes.readUnsignedShort();
                    if (minor == 65535 || major > 61) {
                        throw new IllegalArgumentException("Java 17 cannot load class: " + entry.getName());
                    }
                }
            }
        }

        var dependencyOutput = new StringWriter();
        try (var output = new PrintWriter(dependencyOutput)) {
            var code = ToolProvider.findFirst("jdeps").orElseThrow().run(output, output,
                "--multi-release", "17", "-verbose:class", "-filter:none",
                "--class-path", System.getProperty("java.class.path"), artifact.getAbsolutePath());
            var missing = dependencyOutput.toString().lines().filter(line -> line.endsWith("not found")).toList();
            if (code != 0 || !missing.isEmpty()) {
                throw new IllegalArgumentException("Unresolved JVM dependencies in " + artifact.getName() + ":\n"
                    + (code == 0 ? String.join("\n", missing) : dependencyOutput));
            }
        }
        var androidTypes = Pattern.compile("\\s+->\\s+(androidx?\\.[^\\s]+)").matcher(dependencyOutput.toString());
        var shimReferences = new java.util.TreeSet<String>();
        while (androidTypes.find()) shimReferences.add(androidTypes.group(1));

        try (var loader = new URLClassLoader(new URL[] { artifact.toURI().toURL() }, ValidateProvider.class.getClassLoader())) {
            var type = Class.forName(entryClass, false, loader).asSubclass(BasePlugin.class);
            if (type.getClassLoader() != loader || !Modifier.isPublic(type.getModifiers())
                    || Modifier.isAbstract(type.getModifiers())) {
                throw new IllegalArgumentException("Expected a public concrete plugin defined in the JAR: " + entryClass);
            }
            type.getConstructor();
        }
        System.out.println(artifact.getName() + " validated: " + entryClass
            + ", resolved Android namespace references: " + shimReferences);
    }
}
