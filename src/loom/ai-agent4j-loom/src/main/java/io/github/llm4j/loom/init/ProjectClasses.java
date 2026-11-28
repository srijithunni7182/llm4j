package io.github.llm4j.loom.init;

import java.io.File;
import java.net.MalformedURLException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Lets {@code weave} see the classes of the project it is working on: a task or a tool written in
 * Java is not in the weave jar, so without this {@code weave check} would say the task is unknown.
 * The classes come from {@code --classes} (folders or jars), or, when none is given, from {@code
 * target/classes} of the project that holds the script (what {@code mvn compile} writes).
 */
public final class ProjectClasses {

    private ProjectClasses() {}

    /**
     * The folders and jars that are now on the class path, empty when there were none. Throws
     * {@link IllegalArgumentException} for a given path that is not there.
     */
    public static List<Path> use(Path script, List<File> given) {
        return use(script, given, true);
    }

    /** As {@link #use(Path, List)}; with {@code auto} false the project's {@code target/classes} is not looked for. */
    public static List<Path> use(Path script, List<File> given, boolean auto) {
        List<Path> entries = new ArrayList<>();
        if (given != null) {
            for (File f : given) {
                if (!f.exists())
                    throw new IllegalArgumentException(
                            "--classes "
                                    + f
                                    + " does not exist (build your project first: mvn compile)");
                entries.add(f.toPath().toAbsolutePath().normalize());
            }
        }
        if (entries.isEmpty() && auto) {
            Path built = ProjectLayout.root(script).resolve("target").resolve("classes");
            if (Files.isDirectory(built)) {
                entries.add(built);
                entries.addAll(dependencies(ProjectLayout.root(script)));
            }
        }
        if (entries.isEmpty()) return List.of();
        List<URL> urls = new ArrayList<>();
        for (Path p : entries) {
            try {
                urls.add(p.toUri().toURL());
            } catch (MalformedURLException e) {
                throw new IllegalArgumentException(p + " is not a usable class path entry");
            }
        }
        ClassLoader parent = Thread.currentThread().getContextClassLoader();
        if (parent == null) parent = ProjectClasses.class.getClassLoader();
        Thread.currentThread()
                .setContextClassLoader(new URLClassLoader(urls.toArray(URL[]::new), parent));
        return entries;
    }

    /** Where a project lists its dependencies for weave: what {@link #CLASSPATH_COMMAND} writes. */
    public static final String CLASSPATH_FILE = "target/classpath.txt";

    /** The command that writes {@link #CLASSPATH_FILE}. */
    public static final String CLASSPATH_COMMAND = "mvn dependency:build-classpath -Dmdep.outputFile=" + CLASSPATH_FILE;

    /**
     * The jars and folders {@code target/classpath.txt} lists (as {@code mvn dependency:build-classpath}
     * writes it), those that exist; empty when there is no such file. weave's own classes come
     * first, so a jar here only adds what weave does not carry (PDFBox for a task that reads PDFs).
     */
    static List<Path> dependencies(Path projectRoot) {
        Path file = projectRoot.resolve(CLASSPATH_FILE);
        if (!Files.isRegularFile(file)) return List.of();
        List<Path> out = new ArrayList<>();
        try {
            for (String entry : Files.readString(file).strip().split(java.io.File.pathSeparator)) {
                if (entry.isBlank()) continue;
                Path p = Path.of(entry.strip());
                if (Files.exists(p)) out.add(p.toAbsolutePath().normalize());
            }
        } catch (java.io.IOException e) {
            return List.of();
        }
        return out;
    }

    /**
     * Whether the project names dependencies beyond llm4j in its {@code pom.xml} that weave will
     * not see: there is no {@link #CLASSPATH_FILE}, or it is older than the pom. A task that needs
     * one would then fail only when it runs.
     */
    public static boolean dependenciesUnseen(Path script) {
        Path root = ProjectLayout.root(script);
        Path pom = root.resolve("pom.xml");
        if (!Files.isRegularFile(pom) || !Files.isDirectory(root.resolve("target").resolve("classes"))) return false;
        try {
            String text = Files.readString(pom);
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("<dependency>\\s*<groupId>([^<]+)</groupId>\\s*<artifactId>[^<]+</artifactId>(?:(?!</dependency>).)*?</dependency>", java.util.regex.Pattern.DOTALL).matcher(text);
            boolean others = false;
            while (m.find()) {
                String block = m.group();
                String group = m.group(1).strip();
                boolean testOnly = block.contains("<scope>test</scope>") || block.contains("<scope>provided</scope>");
                if (!testOnly && !group.equals("io.github.srijithunni7182") && !group.startsWith("org.slf4j")) others = true;
            }
            if (!others) return false;
            Path listed = root.resolve(CLASSPATH_FILE);
            return !Files.isRegularFile(listed) || Files.getLastModifiedTime(listed).compareTo(Files.getLastModifiedTime(pom)) < 0;
        } catch (java.io.IOException e) {
            return false;
        }
    }

    /**
     * The loader that sees the project's classes (the context loader, else this library's), for
     * code that loads a class by name.
     */
    public static ClassLoader loader() {
        ClassLoader l = Thread.currentThread().getContextClassLoader();
        return l != null ? l : ProjectClasses.class.getClassLoader();
    }
}
