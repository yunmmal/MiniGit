package com.yunmmal.minigit;

import com.yunmmal.minigit.core.*;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public final class Main {
    public static void main(String[] args) {
        try {
            if (args.length == 0 || "help".equalsIgnoreCase(args[0]) || "--help".equalsIgnoreCase(args[0])) {
                printUsage();
                return;
            }
            if ("shell".equalsIgnoreCase(args[0])) {
                runShell();
                return;
            }
            if ("benchmark".equalsIgnoreCase(args[0])) {
                int count = args.length > 1 ? Integer.parseInt(args[1]) : 1000;
                runBenchmark(count);
                return;
            }
            dispatch(Path.of("").toAbsolutePath().normalize(), args);
        } catch (Exception e) {
            System.err.println("minigit error: " + e.getMessage());
            System.exit(1);
        }
    }

    public static void dispatch(Path cwd, String[] args) throws Exception {
        String cmd = args[0];
        switch (cmd) {
            case "init" -> {
                Path target = args.length > 1 ? cwd.resolve(args[1]) : cwd;
                MiniGitRepo repo = MiniGitRepo.init(target);
                System.out.println("Initialized empty MiniGit repository in " + repo.gitDir());
            }
            case "hash-object" -> {
                boolean write = false;
                String fileArg = null;
                for (int i = 1; i < args.length; i++) {
                    if ("-w".equals(args[i])) write = true;
                    else fileArg = args[i];
                }
                if (fileArg == null) throw new IllegalArgumentException("Usage: minigit hash-object [-w] <file>");
                MiniGitRepo repo = MiniGitRepo.open(cwd);
                System.out.println(repo.hashObject(cwd.resolve(fileArg), write));
            }
            case "cat-file" -> {
                if (args.length < 3) throw new IllegalArgumentException("Usage: minigit cat-file (-p|-t|-s) <sha|HEAD>");
                MiniGitRepo repo = MiniGitRepo.open(cwd);
                System.out.println(repo.catFile(args[1], args[2]));
            }
            case "add" -> {
                if (args.length < 2) throw new IllegalArgumentException("Usage: minigit add <path|.>");
                MiniGitRepo repo = MiniGitRepo.open(cwd);
                List<String> specs = Arrays.asList(Arrays.copyOfRange(args, 1, args.length));
                int n = repo.add(specs);
                System.out.println("Staged " + n + " path(s).");
            }
            case "status" -> {
                MiniGitRepo repo = MiniGitRepo.open(cwd);
                MiniGitRepo.StatusReport st = repo.status();
                System.out.println("On branch " + st.branch());
                if (!st.staged().isEmpty()) {
                    System.out.println("Changes to be committed:");
                    st.staged().forEach((k, v) -> System.out.printf("  %-10s %s%n", v + ":", k));
                }
                if (!st.unstaged().isEmpty()) {
                    System.out.println("Changes not staged for commit:");
                    st.unstaged().forEach((k, v) -> System.out.printf("  %-10s %s%n", v + ":", k));
                }
                if (!st.untracked().isEmpty()) {
                    System.out.println("Untracked files:");
                    st.untracked().forEach(f -> System.out.println("  " + f));
                }
                if (st.staged().isEmpty() && st.unstaged().isEmpty() && st.untracked().isEmpty()) {
                    System.out.println("nothing to commit, working tree clean");
                }
            }
            case "commit" -> {
                String msg = null;
                for (int i = 1; i < args.length; i++) {
                    if ("-m".equals(args[i]) && i + 1 < args.length) {
                        msg = args[++i];
                    }
                }
                if (msg == null) throw new IllegalArgumentException("Usage: minigit commit -m \"message\"");
                MiniGitRepo repo = MiniGitRepo.open(cwd);
                String sha = repo.commit(msg, System.getenv("GIT_AUTHOR_NAME"), System.getenv("GIT_AUTHOR_EMAIL"));
                String branch = repo.currentBranchName();
                System.out.printf("[%s %s] %s%n", branch != null ? branch : "detached", sha.substring(0, 7), msg);
            }
            case "log" -> {
                int limit = 20;
                for (int i = 1; i < args.length; i++) {
                    if ("-n".equals(args[i]) && i + 1 < args.length) limit = Integer.parseInt(args[++i]);
                }
                MiniGitRepo repo = MiniGitRepo.open(cwd);
                List<MiniGitRepo.CommitInfo> list = repo.log(limit);
                if (list.isEmpty()) {
                    System.out.println("No commits yet.");
                    return;
                }
                for (MiniGitRepo.CommitInfo c : list) {
                    System.out.println("commit " + c.sha1());
                    System.out.println("Author: " + c.author());
                    System.out.println("\n    " + c.message() + "\n");
                }
            }
            case "diff" -> {
                boolean cached = args.length > 1 && ("--cached".equals(args[1]) || "--staged".equals(args[1]));
                MiniGitRepo repo = MiniGitRepo.open(cwd);
                String out = repo.diff(cached);
                if (!out.isEmpty()) System.out.print(out);
            }
            case "branch" -> {
                MiniGitRepo repo = MiniGitRepo.open(cwd);
                if (args.length == 1) {
                    String cur = repo.currentBranchName();
                    for (String b : repo.listBranches()) {
                        System.out.println((b.equals(cur) ? "* " : "  ") + b);
                    }
                } else {
                    repo.createBranch(args[1]);
                    System.out.println("Created branch '" + args[1] + "'");
                }
            }
            case "checkout" -> {
                if (args.length < 2) throw new IllegalArgumentException("Usage: minigit checkout <branch|sha>");
                MiniGitRepo repo = MiniGitRepo.open(cwd);
                System.out.println(repo.checkout(args[1]));
            }
            case "rev-parse" -> {
                if (args.length < 2) throw new IllegalArgumentException("Usage: minigit rev-parse <HEAD|branch|sha>");
                MiniGitRepo repo = MiniGitRepo.open(cwd);
                System.out.println(repo.resolveRef(args[1]));
            }
            default -> throw new IllegalArgumentException("Unknown command: " + cmd + " (run 'help' for usage)");
        }
    }

    private static void runBenchmark(int fileCount) throws IOException {
        Path tmp = Files.createTempDirectory("minigit_bench_");
        try {
            MiniGitRepo repo = MiniGitRepo.init(tmp);
            long totalBytes = 0;
            for (int i = 0; i < fileCount; i++) {
                Path sub = tmp.resolve("pkg_" + (i % 16)).resolve("File_" + i + ".java");
                Files.createDirectories(sub.getParent());
                String body = "package pkg_" + (i % 16) + ";\npublic class File_" + i + " {\n" +
                        "    public int compute(int x) { return x * " + (i + 7) + " + 42; }\n" +
                        "    // Content hash payload line for MiniGit zlib+SHA-1 object benchmark " + i + "\n}\n";
                byte[] b = body.getBytes(StandardCharsets.UTF_8);
                totalBytes += b.length;
                Files.write(sub, b);
            }

            long t0 = System.nanoTime();
            repo.add(List.of("."));
            long t1 = System.nanoTime();
            String commitSha = repo.commit("bench: commit " + fileCount + " files", "MiniGitBench", "bench@local");
            long t2 = System.nanoTime();
            MiniGitRepo.StatusReport st = repo.status();
            long t3 = System.nanoTime();

            // Myers O(ND) diff benchmark on two 2,000-line files with 60 scattered edits
            StringBuilder oldDoc = new StringBuilder();
            StringBuilder newDoc = new StringBuilder();
            for (int i = 0; i < 2000; i++) {
                oldDoc.append("line ").append(i).append(": int value = ").append(i * 3).append(";\n");
                if (i % 40 == 0) {
                    newDoc.append("line ").append(i).append(": int UPDATED_value = ").append(i * 5).append(";\n");
                } else {
                    newDoc.append("line ").append(i).append(": int value = ").append(i * 3).append(";\n");
                }
            }
            long t4 = System.nanoTime();
            String diffOut = MyersDiff.formatUnified("BigFile.java", oldDoc.toString(), newDoc.toString(), 3);
            long t5 = System.nanoTime();

            double addMs = (t1 - t0) / 1e6;
            double commitMs = (t2 - t1) / 1e6;
            double statusMs = (t3 - t2) / 1e6;
            double diffMs = (t5 - t4) / 1e6;

            System.out.printf("MiniGit Benchmark (%d files, %.2f KB, commit %s)%n",
                    fileCount, totalBytes / 1024.0, commitSha.substring(0, 7));
            System.out.println("----------------------------------------------------------------------------");
            System.out.printf("add . (SHA-1 + zlib + Index v2) : %7.2f ms (%.0f files/sec)%n", addMs, fileCount / (addMs / 1000.0));
            System.out.printf("commit (nested Git trees)       : %7.2f ms%n", commitMs);
            System.out.printf("status (clean %d tracked files) : %7.2f ms (clean=%b)%n",
                    fileCount, statusMs, st.staged().isEmpty() && st.unstaged().isEmpty());
            System.out.printf("Myers O(ND) diff (2000 lines)   : %7.2f ms (unified output %d bytes)%n", diffMs, diffOut.length());
            System.out.println("----------------------------------------------------------------------------");
        } finally {
            deleteRecursive(tmp);
        }
    }

    private static void runShell() throws IOException {
        Path cwd = Path.of("").toAbsolutePath().normalize();
        System.out.println("MiniGit v1.0.0 Interactive Shell (cwd: " + cwd + ")");
        System.out.println("Commands: init, add, status, commit -m \"...\", log, diff, branch, checkout, cat-file, benchmark, cd <dir>, exit");
        BufferedReader br = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        while (true) {
            System.out.print("minigit> ");
            String line = br.readLine();
            if (line == null) break;
            line = line.trim();
            if (line.isEmpty()) continue;
            if ("exit".equalsIgnoreCase(line) || "quit".equalsIgnoreCase(line)) break;
            try {
                List<String> tokens = splitShellArgs(line);
                if ("cd".equalsIgnoreCase(tokens.get(0)) && tokens.size() > 1) {
                    Path next = cwd.resolve(tokens.get(1)).normalize();
                    if (Files.isDirectory(next)) { cwd = next; System.out.println("cwd: " + cwd); }
                    else System.err.println("No such directory: " + next);
                    continue;
                }
                if ("benchmark".equalsIgnoreCase(tokens.get(0))) {
                    runBenchmark(tokens.size() > 1 ? Integer.parseInt(tokens.get(1)) : 500);
                    continue;
                }
                if ("help".equalsIgnoreCase(tokens.get(0))) {
                    printUsage();
                    continue;
                }
                dispatch(cwd, tokens.toArray(new String[0]));
            } catch (Exception e) {
                System.err.println("error: " + e.getMessage());
            }
        }
    }

    private static List<String> splitShellArgs(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '"') inQuote = !inQuote;
            else if (Character.isWhitespace(c) && !inQuote) {
                if (!cur.isEmpty()) { out.add(cur.toString()); cur.setLength(0); }
            } else {
                cur.append(c);
            }
        }
        if (!cur.isEmpty()) out.add(cur.toString());
        return out;
    }

    private static void deleteRecursive(Path p) {
        try (var s = Files.walk(p)) {
            s.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }

    private static void printUsage() {
        System.out.println("""
                MiniGit v1.0.0 — Zero-dependency Git-compatible Version Control System (Java 21)

                Usage:
                  java -jar minigit.jar init [dir]                  Create an empty Git repository
                  java -jar minigit.jar hash-object [-w] <file>     Compute (and store) Git blob SHA-1
                  java -jar minigit.jar cat-file (-p|-t|-s) <sha>   Inspect Git blob/tree/commit object
                  java -jar minigit.jar add <path|.>                Stage files into binary .git/index v2
                  java -jar minigit.jar status                      Show staged, unstaged, and untracked changes
                  java -jar minigit.jar commit -m "<msg>"           Build nested tree & write commit object
                  java -jar minigit.jar log [-n N]                  Show commit history
                  java -jar minigit.jar diff [--cached]             Compute Myers O(ND) unified diff
                  java -jar minigit.jar branch [name]               List or create branches
                  java -jar minigit.jar checkout <branch|sha>       Switch branch and restore working tree
                  java -jar minigit.jar rev-parse <HEAD|ref>        Resolve reference to 40-char SHA-1
                  java -jar minigit.jar benchmark [N]               Run SHA-1/zlib/Index/Myers benchmark
                  java -jar minigit.jar shell                       Open interactive MiniGit REPL""");
    }
}
