package com.marrow.hostcore;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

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
            HostSuite.runProcess(120, new ProcessBuilder(bloodExe.toString(), "--db", dbDir.toString(),
                "build", "dumper.main", "--dev", "-o", outBin.toString()).directory(tmp.toFile()));
            HostSuite.runProcess(30, new ProcessBuilder(outBin.toString()).directory(tmp.toFile()));
            Path outMap = tmp.resolve(mcVersion + ".mvmap");
            if (!Files.isRegularFile(outMap)) {
                throw new IOException("Temp Blood dumper did not emit " + mcVersion + ".mvmap");
            }
            return Files.readAllBytes(outMap);
        } finally {
            HostSuite.deleteTree(tmp);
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
