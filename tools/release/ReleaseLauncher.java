package cloudstream.release;

import java.awt.GraphicsEnvironment;
import java.nio.file.Files;
import java.nio.file.Path;
import javax.swing.JOptionPane;

public final class ReleaseLauncher {
    public static void main(String[] args) throws ReflectiveOperationException {
        if (System.getProperty("os.name").startsWith("Windows")) {
            String resources = System.getProperty("compose.application.resources.dir");
            try {
                if (resources == null) throw new IllegalStateException("Missing application resource path");
                Path checker = Path.of(resources, "Prerequisites.exe");
                if (!Files.isRegularFile(checker)) throw new IllegalStateException("Missing prerequisite checker");
                int status = new ProcessBuilder(checker.toString(), "--first-launch").start().waitFor();
                if (status == 2) return;
                if (status != 0) dependencyMessage();
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return;
            } catch (Exception error) {
                dependencyMessage();
            }
        }
        Class.forName("com.lagradost.cloudstream4.MainKt").getMethod("main").invoke(null);
    }

    private static void dependencyMessage() {
        String message = "Windows prerequisite checks could not run. CloudStream Desktop can still start. " +
            "Run Prerequisites.exe from the application resources to check WebView2 and media players.";
        if (GraphicsEnvironment.isHeadless()) System.err.println(message);
        else JOptionPane.showMessageDialog(null, message, "CloudStream Desktop", JOptionPane.WARNING_MESSAGE);
    }

    private ReleaseLauncher() {}
}
