// SPDX-License-Identifier: GPL-3.0-only
// Compile with JDK 17 against the portable application JAR and its dependencies.
import com.lagradost.cloudstream4.update.*;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;
import kotlin.Unit;
import static java.nio.file.StandardOpenOption.*;

public class PortableRecoveryTest {
    static final boolean windows = File.separatorChar == '\\';
    static final Target target = windows ? Target.WINDOWS : Target.LINUX;

    static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    static void image(Path root, String version) {
        try {
            Path exe = root.resolve(target.getLauncher());
            Files.createDirectories(exe.getParent());
            Files.writeString(exe, version, CREATE_NEW);
            check(exe.toFile().setExecutable(true));
            Files.writeString(root.resolve("desktop-image.txt"), version + " " + target.name(), CREATE_NEW);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static void child(Path root, String phase) throws Exception {
        PortableImages images = new PortableImages(root.toFile(), target);
        File before = images.selected();
        if (phase.startsWith("read-")) {
            check(Files.readString(before.toPath().resolve(target.getLauncher())).equals(phase.substring(5)));
            return;
        }
        images.install(before, next -> {
            image(next.toPath(), phase.equals("initial") ? "1.1.1" : "1.1.2");
            if (phase.equals("staging")) Runtime.getRuntime().halt(73);
            return Unit.INSTANCE;
        }, next -> {
            if (phase.equals("before-commit")) Runtime.getRuntime().halt(73);
            return true;
        });
        if (phase.equals("committed")) Runtime.getRuntime().halt(73);
    }

    static void run(Path root, String action, int expected) throws Exception {
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", windows ? "java.exe" : "java").toString(),
                "-cp", System.getProperty("java.class.path"), "PortableRecoveryTest", root.toString(), action)
                .inheritIO().start();
        try {
            check(p.waitFor(30, TimeUnit.SECONDS) && p.exitValue() == expected);
            System.out.println(action + " pid=" + p.pid() + " exit=" + expected);
        } finally {
            if (p.isAlive()) p.destroyForcibly().waitFor();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length == 2) {
            child(Path.of(args[0]), args[1]);
            return;
        }
        Path lab = Files.createTempDirectory(Path.of(".").toRealPath(), "recovery-");
        Path root = lab.resolve("CloudStream");
        image(root, "1.1.0");
        Path profile = Files.createDirectory(lab.resolve("profile"));
        String[] entries = {"settings", "providers", "sessions", "library", "history", "downloads", "media"};
        for (String entry : entries) Files.writeString(profile.resolve(entry), "retain-" + entry);
        run(root, "staging", 73);
        run(root, "read-1.1.0", 0);
        run(root, "initial", 0);
        run(root, "before-commit", 73);
        run(root, "read-1.1.1", 0);
        PortableImages images = new PortableImages(root.toFile(), target);
        File before = images.selected();
        Path store = root.resolve(".cloudstream-images");
        try (FileChannel channel = FileChannel.open(store.resolve("lock"), WRITE);
             var lock = channel.lock()) {
            try {
                images.install(before, n -> {throw new AssertionError();}, n -> true);
                throw new AssertionError();
            } catch (java.nio.channels.OverlappingFileLockException expected) {
                check(images.selected().equals(before));
            }
        }
        if (windows) {
            try (var pinned = Files.newByteChannel(store.resolve("active"), READ, com.sun.nio.file.ExtendedOpenOption.NOSHARE_DELETE)) {
                try {
                    child(root, "locked");
                    throw new AssertionError();
                } catch (FileSystemException expected) {
                    check(images.selected().equals(before));
                }
            }
            System.out.println("PASS Windows active file locked");
        }
        try {
            images.install(before, n -> { image(n.toPath(), "1.1.2"); return Unit.INSTANCE; }, n -> false);
            throw new AssertionError();
        } catch (Exception expected) {
            check(expected instanceof UpdateFailure);
        }
        run(root, "read-1.1.1", 0);
        run(root, "committed", 73);
        run(root, "read-1.1.2", 0);
        check(Files.readString(root.resolve(target.getLauncher())).equals("1.1.0"));
        for (String entry : entries) check(Files.readString(profile.resolve(entry)).equals("retain-" + entry));
        System.out.println("PASS selection after abrupt exits, lock, failed restart, original image and profile");
    }
}
