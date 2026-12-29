package dev.dokicraft.fabric;

import org.slf4j.Logger;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

final class FolderPicker {
    enum Status { SELECTED, CANCELLED, FAILED }

    record Result(Status status, String path) {}

    private static final String TITLE = "Select your Doki Doki Literature Club folder";

    private static final String POWERSHELL_SCRIPT = String.join("\n",
            "$ErrorActionPreference = 'Stop'",
            "$ProgressPreference = 'SilentlyContinue'",
            "[Console]::OutputEncoding = New-Object System.Text.UTF8Encoding $false",
            "Add-Type -AssemblyName System.Windows.Forms",
            "$owner = New-Object System.Windows.Forms.Form",
            "$owner.TopMost = $true",
            "$owner.ShowInTaskbar = $false",
            "$owner.Opacity = 0",
            "$owner.StartPosition = 'CenterScreen'",
            "$owner.Show()",
            "$owner.Activate()",
            "$dialog = New-Object System.Windows.Forms.FolderBrowserDialog",
            "$dialog.Description = '" + TITLE + "'",
            "$dialog.ShowNewFolderButton = $false",
            "if ($dialog.ShowDialog($owner) -eq 'OK') { [Console]::Out.Write($dialog.SelectedPath) }",
            "$owner.Dispose()");

    private Process process;
    private volatile boolean stopped;

    CompletableFuture<Result> pick(Logger log) {
        CompletableFuture<Result> future = new CompletableFuture<>();
        Thread thread = new Thread(() -> future.complete(run(log)), "dokicraft-folder-dialog");
        thread.setDaemon(true);
        thread.start();
        return future;
    }

    synchronized void stop() {
        stopped = true;
        if (process != null) process.destroy();
    }

    private Result run(Logger log) {
        String os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        List<List<String>> commands;
        if (os.contains("win")) {
            String encoded = Base64.getEncoder()
                    .encodeToString(POWERSHELL_SCRIPT.getBytes(StandardCharsets.UTF_16LE));
            commands = List.of(List.of(powershell(), "-NoProfile", "-STA", "-EncodedCommand", encoded));
        } else if (os.contains("mac")) {
            commands = List.of(List.of("osascript", "-e",
                    "POSIX path of (choose folder with prompt \"" + TITLE + "\")"));
        } else {
            commands = List.of(
                    List.of("zenity", "--file-selection", "--directory", "--title=" + TITLE),
                    List.of("kdialog", "--getexistingdirectory", System.getProperty("user.home", "/")));
        }
        for (List<String> command : commands) {
            try {
                Process started;
                synchronized (this) {
                    if (stopped) return new Result(Status.CANCELLED, "");
                    started = new ProcessBuilder(command)
                            .redirectError(ProcessBuilder.Redirect.DISCARD)
                            .start();
                    process = started;
                }
                started.getOutputStream().close();
                String output = new String(started.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
                        .replace("\uFEFF", "")
                        .replaceAll("[\\r\\n]+$", "");
                int code = started.waitFor();
                if (code == 0 && !output.isBlank()) return new Result(Status.SELECTED, output);
                if (code == 0 || code == 1 && !os.contains("win")) return new Result(Status.CANCELLED, "");
                log.warn("Folder dialog {} exited with code {}", command.get(0), code);
            } catch (IOException e) {
                log.warn("Folder dialog {} could not start: {}", command.get(0), e.toString());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new Result(Status.FAILED, "");
            }
        }
        return new Result(Status.FAILED, "");
    }

    private static String powershell() {
        String root = System.getenv("SystemRoot");
        if (root != null) {
            File exe = new File(root, "System32\\WindowsPowerShell\\v1.0\\powershell.exe");
            if (exe.isFile()) return exe.getPath();
        }
        return "powershell.exe";
    }
}
