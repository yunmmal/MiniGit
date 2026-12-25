package com.yunmmal.minigit;

import com.yunmmal.minigit.core.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

public final class MiniGitTests {
    private static int pass = 0, fail = 0;

    @FunctionalInterface
    interface Check { void run() throws Exception; }

    public static void main(String[] args) {
        System.out.println("=================================================================");
        System.out.println("  MiniGit Automated Verification Suite (Incl. Real Git Interop)");
        System.out.println("=================================================================");

        run("HashUtils: exact Git blob SHA-1 ('hello\\n' == ce013625...)", MiniGitTests::testKnownGitBlobHash);
        run("ObjectStore: zlib compress/decompress + short SHA prefix lookup", MiniGitTests::testObjectStoreAndPrefix);
        run("GitIndex v2: binary round-trip across all 8-byte padding alignments", MiniGitTests::testIndexV2RoundTrip);
        run("ObjectStore: Git tree sort order (file 'a-b' vs dir 'a/')", MiniGitTests::testGitTreeSortOrder);
        run("MyersDiff: shortest edit script exactness & unified diff hunks", MiniGitTests::testMyersDiff);
        run("Workflow: init -> add -> status -> commit -> modify -> diff -> log", MiniGitTests::testFullWorkflow);
        run("Branching: branch & checkout restore/delete tracked files cleanly", MiniGitTests::testBranchAndCheckout);
        run("Timezone: UTC formats as +0000 (not 'Z') for git fsck --strict", MiniGitTests::testGitTimezoneFormat);
        run("Interop: official `git fsck --full --strict`, `git status`, `git log`", MiniGitTests::testOfficialGitInterop);

        System.out.println("-----------------------------------------------------------------");
        System.out.printf("Result: %d passed, %d failed (Total %d)%n", pass, fail, pass + fail);
        if (fail > 0) System.exit(1);
    }

    private static void run(String name, Check c) {
        try { c.run(); pass++; System.out.println("[PASS] " + name); }
        catch (Throwable t) { fail++; System.out.println("[FAIL] " + name + "\n       " + t); }
    }

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) throw new AssertionError(msg);
    }

    private static void assertEq(Object expected, Object actual, String msg) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError(msg + " | expected=" + expected + " actual=" + actual);
        }
    }

    private static void deleteTree(Path p) {
        try (var s = Files.walk(p)) {
            s.sorted(Comparator.reverseOrder()).forEach(path -> {
                try { Files.deleteIfExists(path); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }

    private static void testKnownGitBlobHash() {
        // Verified official Git value: printf 'hello\n' | git hash-object --stdin
        String sha = ObjectStore.computeObjectHash("blob", "hello\n".getBytes(StandardCharsets.UTF_8));
        assertEq("ce013625030ba8dba906f756967f9e9ca394464a", sha, "Git blob SHA-1 mismatch");
    }

    private static void testObjectStoreAndPrefix() throws Exception {
        Path tmp = Files.createTempDirectory("mg_obj_");
        try {
            MiniGitRepo repo = MiniGitRepo.init(tmp);
            String sha = repo.objects().writeObject("blob", "MiniGit binary object\n".getBytes(StandardCharsets.UTF_8));
            ObjectStore.GitObject obj = repo.objects().readObject(sha.substring(0, 7));
            assertEq("blob", obj.type(), "type");
            assertEq(sha, obj.sha1(), "full sha");
            assertEq("MiniGit binary object\n", new String(obj.content(), StandardCharsets.UTF_8), "content");
        } finally { deleteTree(tmp); }
    }

    private static void testIndexV2RoundTrip() throws Exception {
        Path tmp = Files.createTempDirectory("mg_idx_");
        try {
            Path idxFile = tmp.resolve("index");
            GitIndex idx = new GitIndex();
            // Paths of lengths 1..10 exercise every single 8-byte padding remainder (1..8 NUL bytes)
            for (int len = 1; len <= 10; len++) {
                String path = "a".repeat(len);
                String sha = ObjectStore.computeObjectHash("blob", path.getBytes(StandardCharsets.UTF_8));
                idx.put(new GitIndex.Entry(100, 1, 200, 2, 0, 0, 0100644, 0, 0, len, sha, path));
            }
            idx.save(idxFile);
            GitIndex loaded = GitIndex.load(idxFile);
            assertEq(10, loaded.entries().size(), "entry count");
            for (int len = 1; len <= 10; len++) {
                String path = "a".repeat(len);
                assertTrue(loaded.entries().containsKey(path), "missing path " + path);
            }
        } finally { deleteTree(tmp); }
    }

    private static void testGitTreeSortOrder() throws Exception {
        Path tmp = Files.createTempDirectory("mg_sort_");
        try {
            MiniGitRepo repo = MiniGitRepo.init(tmp);
            // In Git tree sorting: '-' (0x2D) < '/' (0x2F), so file "a-b" MUST sort BEFORE directory "a/"!
            Files.writeString(tmp.resolve("a-b"), "dash file\n");
            Files.createDirectories(tmp.resolve("a"));
            Files.writeString(tmp.resolve("a/x.txt"), "inside dir a\n");
            repo.add(List.of("."));
            String commitSha = repo.commit("test tree sort order", "Tester", "t@local");
            String treeSha = repo.readCommit(commitSha).treeSha();
            List<ObjectStore.TreeEntry> entries = ObjectStore.parseTree(repo.objects().readObject(treeSha).content());
            assertEq(2, entries.size(), "tree entries");
            assertEq("a-b", entries.get(0).name(), "'a-b' must sort before dir 'a/'");
            assertEq("a", entries.get(1).name(), "dir 'a' must sort second");
            assertEq("40000", entries.get(1).mode(), "dir mode must be '40000'");
        } finally { deleteTree(tmp); }
    }

    private static void testMyersDiff() {
        String oldDoc = "alpha\nbeta\ngamma\ndelta\nepsilon\n";
        String newDoc = "alpha\nbeta_mod\ngamma\ndelta\nzeta\nepsilon\n";
        String u = MyersDiff.formatUnified("demo.txt", oldDoc, newDoc, 3);
        assertTrue(u.contains("--- a/demo.txt") && u.contains("+++ b/demo.txt"), "unified headers");
        assertTrue(u.contains("-beta\n") && u.contains("+beta_mod\n"), "replacement edit");
        assertTrue(u.contains("+zeta\n"), "insertion edit");
    }

    private static void testFullWorkflow() throws Exception {
        Path tmp = Files.createTempDirectory("mg_wf_");
        try {
            MiniGitRepo repo = MiniGitRepo.init(tmp);
            Files.writeString(tmp.resolve("hello.txt"), "line1\nline2\n");
            assertEq(1, repo.status().untracked().size(), "untracked before add");

            repo.add(List.of("hello.txt"));
            assertEq("new file", repo.status().staged().get("hello.txt"), "staged new file");

            String c1 = repo.commit("initial commit", "Tester", "t@local");
            assertTrue(repo.status().staged().isEmpty() && repo.status().unstaged().isEmpty(), "clean after commit");

            Files.writeString(tmp.resolve("hello.txt"), "line1\nline2_changed\nline3\n");
            assertEq("modified", repo.status().unstaged().get("hello.txt"), "unstaged modification");
            String wtDiff = repo.diff(false);
            assertTrue(wtDiff.contains("-line2") && wtDiff.contains("+line2_changed") && wtDiff.contains("+line3"), "wt diff");

            repo.add(List.of("hello.txt"));
            String stagedDiff = repo.diff(true);
            assertTrue(stagedDiff.contains("+line2_changed"), "cached diff");

            String c2 = repo.commit("second commit", "Tester", "t@local");
            List<MiniGitRepo.CommitInfo> history = repo.log(10);
            assertEq(2, history.size(), "log count");
            assertEq(c2, history.get(0).sha1(), "HEAD commit");
            assertEq(c1, history.get(1).sha1(), "parent commit");
        } finally { deleteTree(tmp); }
    }

    private static void testBranchAndCheckout() throws Exception {
        Path tmp = Files.createTempDirectory("mg_br_");
        try {
            MiniGitRepo repo = MiniGitRepo.init(tmp);
            Files.writeString(tmp.resolve("base.txt"), "v1\n");
            repo.add(List.of("."));
            repo.commit("base commit", "Tester", "t@local");

            repo.createBranch("feature");
            repo.checkout("feature");
            assertEq("feature", repo.currentBranchName(), "on feature branch");

            Files.writeString(tmp.resolve("base.txt"), "v2-feature\n");
            Files.createDirectories(tmp.resolve("sub"));
            Files.writeString(tmp.resolve("sub/only_feature.txt"), "secret\n");
            repo.add(List.of("."));
            repo.commit("feature work", "Tester", "t@local");

            repo.checkout("main");
            assertEq("main", repo.currentBranchName(), "back on main");
            assertEq("v1\n", Files.readString(tmp.resolve("base.txt")), "base.txt restored");
            assertTrue(!Files.exists(tmp.resolve("sub/only_feature.txt")), "feature-only file removed");

            repo.checkout("feature");
            assertEq("v2-feature\n", Files.readString(tmp.resolve("base.txt")), "feature base.txt restored");
            assertTrue(Files.exists(tmp.resolve("sub/only_feature.txt")), "feature file restored");
        } finally { deleteTree(tmp); }
    }

    private static void testGitTimezoneFormat() {
        var utc = java.time.ZonedDateTime.of(2026, 1, 1, 0, 0, 0, 0, java.time.ZoneOffset.UTC);
        var cst = java.time.ZonedDateTime.of(2026, 1, 1, 8, 0, 0, 0, java.time.ZoneOffset.ofHours(8));
        assertEq("+0000", MiniGitRepo.formatGitTimezone(utc), "UTC must emit +0000, never Z");
        assertEq("+0800", MiniGitRepo.formatGitTimezone(cst), "UTC+8 must emit +0800");
    }

    private static void testOfficialGitInterop() throws Exception {
        Path tmp = Files.createTempDirectory("mg_interop_");
        try {
            // Build entire repository ONLY with MiniGit (nested dirs, tree-sort edge case, 2 commits, 2 branches)
            MiniGitRepo repo = MiniGitRepo.init(tmp);
            Files.writeString(tmp.resolve("README.md"), "# Interop Repo\n", StandardCharsets.UTF_8);
            Files.writeString(tmp.resolve("a-file.txt"), "edge sort\n", StandardCharsets.UTF_8);
            Files.createDirectories(tmp.resolve("a/nested"));
            Files.writeString(tmp.resolve("a/nested/code.java"), "class Code {}\n", StandardCharsets.UTF_8);
            repo.add(List.of("."));
            String c1 = repo.commit("feat: created entirely by MiniGit", "yunmmal", "yunmmal@users.noreply.github.com");

            repo.createBranch("dev");
            Files.writeString(tmp.resolve("README.md"), "# Interop Repo\n\nSecond commit!\n", StandardCharsets.UTF_8);
            repo.add(List.of("README.md"));
            String c2 = repo.commit("docs: update readme via MiniGit", "yunmmal", "yunmmal@users.noreply.github.com");

            // Now invoke real official `git` binary to verify 100% binary compatibility!
            String fsckOut = execGit(tmp, "fsck", "--full", "--strict");
            assertTrue(!fsckOut.toLowerCase(Locale.ROOT).contains("error") && !fsckOut.toLowerCase(Locale.ROOT).contains("broken"),
                    "git fsck failed: " + fsckOut);

            String statusOut = execGit(tmp, "-c", "core.autocrlf=false", "status", "--porcelain").trim();
            assertEq("", statusOut, "official `git status --porcelain` must report 100% clean working tree");

            String logOut = execGit(tmp, "log", "--format=%H %s").trim();
            assertTrue(logOut.contains(c2 + " docs: update readme via MiniGit"), "git log missing c2: " + logOut);
            assertTrue(logOut.contains(c1 + " feat: created entirely by MiniGit"), "git log missing c1: " + logOut);

            String branchesOut = execGit(tmp, "branch", "--list").trim();
            assertTrue(branchesOut.contains("* main") && branchesOut.contains("dev"), "git branch mismatch: " + branchesOut);
        } finally { deleteTree(tmp); }
    }

    private static String execGit(Path dir, String... gitArgs) throws Exception {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        cmd.add("-c");
        cmd.add("safe.directory=*");
        cmd.addAll(Arrays.asList(gitArgs));
        ProcessBuilder pb = new ProcessBuilder(cmd);
        pb.directory(dir.toFile());
        pb.redirectErrorStream(true);
        Process p = pb.start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        int code = p.waitFor();
        if (code != 0) {
            throw new AssertionError("git " + Arrays.toString(gitArgs) + " exited " + code + ":\n" + output);
        }
        return output;
    }
}
