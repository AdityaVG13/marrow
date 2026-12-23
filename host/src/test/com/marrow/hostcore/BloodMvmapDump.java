package com.marrow.hostcore;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Builds the real {@code MVMAP} image of a Minecraft version by running {@code packages/core/mappings} with Blood. */
final class BloodMvmapDump {
    private BloodMvmapDump() {}

    static Path findRepoRoot() {
        Path cur = Paths.get("").toAbsolutePath();
        while (cur != null) {
            if (Files.isRegularFile(cur.resolve("workspace.blood"))
                && Files.isRegularFile(cur.resolve("packages").resolve("core").resolve("mappings").resolve("builtin.blood"))) {
                return cur;
            }
            cur = cur.getParent();
        }
        return null;
    }

    static Path findBloodExecutable(Path repoRoot) throws IOException {
        String env = System.getenv("MARROW_BLOOD");
        if (env != null && !env.trim().isEmpty()) {
            Path p = Paths.get(env.trim());
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        List<Path> roots = new ArrayList<Path>();
        if (repoRoot != null) {
            roots.add(repoRoot);
            Path dotGit = repoRoot.resolve(".git");
            if (Files.isRegularFile(dotGit)) {
                String line = new String(Files.readAllBytes(dotGit), StandardCharsets.UTF_8).trim();
                if (line.startsWith("gitdir:")) {
                    Path gitDir = repoRoot.resolve(line.substring("gitdir:".length()).trim()).normalize();
                    Path commonFile = gitDir.resolve("commondir");
                    if (Files.isRegularFile(commonFile)) {
                        String rel = new String(Files.readAllBytes(commonFile), StandardCharsets.UTF_8).trim();
                        Path commonDir = gitDir.resolve(rel).normalize();
                        if (commonDir.getParent() != null) {
                            roots.add(commonDir.getParent());
                        }
                    }
                }
            }
        }
        for (int i = 0; i < roots.size(); i++) {
            Path r = roots.get(i);
            Path win = r.resolve(".toolchain").resolve("blood-win").resolve("bin").resolve("blood.exe");
            if (Files.isRegularFile(win)) {
                return win;
            }
            Path unix = r.resolve(".toolchain").resolve("blood").resolve("bin").resolve("blood");
            if (Files.isRegularFile(unix)) {
                return unix;
            }
            Path unixFlat = r.resolve(".toolchain").resolve("blood").resolve("blood");
            if (Files.isRegularFile(unixFlat)) {
                return unixFlat;
            }
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            String name = isWin ? "blood.exe" : "blood";
            for (String dir : pathEnv.split(File.pathSeparator)) {
                if (dir.isEmpty()) {
                    continue;
                }
                Path cand = Paths.get(dir).resolve(name);
                if (Files.isRegularFile(cand)) {
                    return cand;
                }
            }
        }
        return null;
    }

    static byte[] dump(String mcVersion, Path repoRoot, Path bloodExe) throws Exception {
        Path tmp = Files.createTempDirectory("marrow-mvmap-dump-");
        try {
            Path dbDir = tmp.resolve("db");
            Path dumperDir = tmp.resolve("dumper");
            Files.createDirectories(dbDir);
            Files.createDirectories(dumperDir);
            String[] pkgs = { "prim", "wire", "text", "mappings" };
            for (int i = 0; i < pkgs.length; i++) {
                copyTree(repoRoot.resolve("packages").resolve("core").resolve(pkgs[i]), tmp.resolve(pkgs[i]));
            }
            Files.write(tmp.resolve("workspace.blood"),
                ("Workspace {\n    members: [\"prim\", \"wire\", \"text\", \"mappings\", \"dumper\"]\n}\n")
                    .getBytes(StandardCharsets.UTF_8));
            Files.write(dumperDir.resolve("package.blood"),
                ("Package {\n    name: \"dumper\"\n    caps: [.Fs, .Stdio]\n"
                    + "    deps: [\n        Dep { name: \"mappings\", caps: [] },\n    ]\n}\n")
                    .getBytes(StandardCharsets.UTF_8));
            Files.write(dumperDir.resolve("main.blood"),
                ("namespace dumper\n\n"
                    + "pub fn main() -> u8 {\n"
                    + "    provide {\n"
                    + "        std.sys.SystemFs,\n"
                    + "        std.sys.SystemStdio,\n"
                    + "    } {\n"
                    + "        let data: Vec<u8> = mappings.builtin_mvmap_" + mcVersion.replace('.', '_') + "()\n"
                    + "        try {\n"
                    + "            std.sys.Fs.write_atomic(\"" + mcVersion + ".mvmap\", data.view_of())?\n"
                    + "            0u8\n"
                    + "        } catch {\n"
                    + "            std.sys.IoError { .. } => 1u8,\n"
                    + "        }\n"
                    + "    }\n"
                    + "}\n").getBytes(StandardCharsets.UTF_8));

            boolean isWin = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
            Path outBin = tmp.resolve(isWin ? "dumper.exe" : "dumper-bin");
            runProcess(tmp, 120, bloodExe.toString(), "--db", dbDir.toString(),
                "build", "dumper.main", "--dev", "-o", outBin.toString());
            runProcess(tmp, 30, outBin.toString());
            Path outMap = tmp.resolve(mcVersion + ".mvmap");
            if (!Files.isRegularFile(outMap)) {
                throw new IOException("Temp Blood dumper did not emit " + mcVersion + ".mvmap");
            }
            return Files.readAllBytes(outMap);
        } finally {
            HostSuite.deleteTree(tmp);
        }
    }

    private static void runProcess(Path workdir, int timeoutSec, String... cmd) throws Exception {
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(workdir.toFile());
        pb.redirectErrorStream(true);
        Process proc = pb.start();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream in = proc.getInputStream()) {
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        }
        boolean finished = proc.waitFor(timeoutSec, TimeUnit.SECONDS);
        if (!finished) {
            proc.destroyForcibly();
            throw new IOException("Process timed out (" + timeoutSec + "s): " + Arrays.toString(cmd)
                + "\n" + new String(out.toByteArray(), StandardCharsets.UTF_8));
        }
        if (proc.exitValue() != 0) {
            throw new IOException("Process exited " + proc.exitValue() + ": " + Arrays.toString(cmd)
                + "\n" + new String(out.toByteArray(), StandardCharsets.UTF_8));
        }
    }

    private static void copyTree(final Path src, final Path dst) throws IOException {
        Files.walkFileTree(src, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) throws IOException {
                Files.createDirectories(dst.resolve(src.relativize(dir)));
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.copy(file, dst.resolve(src.relativize(file)), StandardCopyOption.REPLACE_EXISTING);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
