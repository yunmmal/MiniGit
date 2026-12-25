package com.yunmmal.minigit.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Full Git-compatible repository engine:
 * init, hash-object, cat-file, add, status, commit, log, diff, branch, checkout, rev-parse.
 */
public final class MiniGitRepo {
    public record CommitInfo(String sha1, String treeSha, String parentSha, String author, String committer, String message) {}
    public record StatusReport(
            String branch,
            Map<String, String> staged,     // path -> new file | modified | deleted
            Map<String, String> unstaged,   // path -> modified | deleted
            List<String> untracked
    ) {}

    private final Path workTree;
    private final Path gitDir;
    private final ObjectStore objects;

    public MiniGitRepo(Path workTree) {
        this.workTree = workTree.toAbsolutePath().normalize();
        this.gitDir = this.workTree.resolve(".git");
        this.objects = new ObjectStore(this.gitDir);
    }

    public Path workTree() { return workTree; }
    public Path gitDir() { return gitDir; }
    public ObjectStore objects() { return objects; }

    public static MiniGitRepo init(Path dir) throws IOException {
        Path abs = dir.toAbsolutePath().normalize();
        Path gd = abs.resolve(".git");
        Files.createDirectories(gd.resolve("objects").resolve("info"));
        Files.createDirectories(gd.resolve("objects").resolve("pack"));
        Files.createDirectories(gd.resolve("refs").resolve("heads"));
        Files.createDirectories(gd.resolve("refs").resolve("tags"));

        Path head = gd.resolve("HEAD");
        if (!Files.exists(head)) {
            Files.writeString(head, "ref: refs/heads/main\n", StandardCharsets.UTF_8);
        }
        Path cfg = gd.resolve("config");
        if (!Files.exists(cfg)) {
            Files.writeString(cfg,
                    "[core]\n" +
                    "\trepositoryformatversion = 0\n" +
                    "\tfilemode = false\n" +
                    "\tbare = false\n" +
                    "\tlogallrefupdates = true\n",
                    StandardCharsets.UTF_8);
        }
        return new MiniGitRepo(abs);
    }

    public static MiniGitRepo open(Path startDir) throws IOException {
        Path cur = startDir.toAbsolutePath().normalize();
        while (cur != null) {
            if (Files.isDirectory(cur.resolve(".git"))) {
                return new MiniGitRepo(cur);
            }
            cur = cur.getParent();
        }
        throw new IOException("Not a git repository (or any parent up to root): " + startDir);
    }

    public String hashObject(Path file, boolean write) throws IOException {
        byte[] content = Files.readAllBytes(file);
        return write ? objects.writeObject("blob", content) : ObjectStore.computeObjectHash("blob", content);
    }

    public String catFile(String flag, String refOrSha) throws IOException {
        String sha = resolveRef(refOrSha);
        ObjectStore.GitObject obj = objects.readObject(sha);
        return switch (flag) {
            case "-t" -> obj.type();
            case "-s" -> String.valueOf(obj.content().length);
            case "-p" -> {
                if ("tree".equals(obj.type())) {
                    StringBuilder sb = new StringBuilder();
                    for (ObjectStore.TreeEntry te : ObjectStore.parseTree(obj.content())) {
                        String paddedMode = "40000".equals(te.mode()) ? "040000" : te.mode();
                        String type = "40000".equals(te.mode()) ? "tree" : "blob";
                        sb.append(String.format("%s %s %s\t%s%n", paddedMode, type, te.sha1(), te.name()));
                    }
                    yield sb.toString().stripTrailing();
                }
                yield new String(obj.content(), StandardCharsets.UTF_8);
            }
            default -> throw new IllegalArgumentException("Unsupported cat-file flag: " + flag + " (use -p, -t, or -s)");
        };
    }

    public int add(List<String> pathSpecs) throws IOException {
        GitIndex index = GitIndex.load(gitDir.resolve("index"));
        int addedCount = 0;

        for (String spec : pathSpecs) {
            Path target = ".".equals(spec) ? workTree : workTree.resolve(spec).normalize();
            if (!target.startsWith(workTree)) {
                throw new IOException("Path outside repository: " + spec);
            }
            if (!Files.exists(target)) {
                // Stage deletion if tracked
                String rel = toGitPath(workTree.relativize(target));
                if (index.entries().containsKey(rel)) {
                    index.remove(rel);
                    addedCount++;
                    continue;
                }
                throw new IOException("pathspec '" + spec + "' did not match any files");
            }
            if (Files.isDirectory(target)) {
                List<Path> files = collectWorkTreeFiles(target);
                for (Path f : files) {
                    stageSingleFile(index, f);
                    addedCount++;
                }
                // Also remove deleted tracked files under this directory when adding '.'
                if (".".equals(spec)) {
                    List<String> missing = new ArrayList<>();
                    for (String tracked : index.entries().keySet()) {
                        if (!Files.exists(workTree.resolve(tracked))) missing.add(tracked);
                    }
                    for (String m : missing) { index.remove(m); addedCount++; }
                }
            } else {
                stageSingleFile(index, target);
                addedCount++;
            }
        }
        index.save(gitDir.resolve("index"));
        return addedCount;
    }

    private void stageSingleFile(GitIndex index, Path file) throws IOException {
        String rel = toGitPath(workTree.relativize(file));
        byte[] bytes = Files.readAllBytes(file);
        String sha = objects.writeObject("blob", bytes);
        BasicFileAttributes attr = Files.readAttributes(file, BasicFileAttributes.class);
        Instant mt = attr.lastModifiedTime().toInstant();
        Instant ct = attr.creationTime().toInstant();
        int mode = 0100644; // 33188 (regular non-executable file)
        index.put(new GitIndex.Entry(
                (int) ct.getEpochSecond(), ct.getNano(),
                (int) mt.getEpochSecond(), mt.getNano(),
                0, 0, mode, 0, 0,
                bytes.length, sha, rel));
    }

    public String currentHeadRaw() throws IOException {
        return Files.readString(gitDir.resolve("HEAD"), StandardCharsets.UTF_8).trim();
    }

    public String currentBranchName() throws IOException {
        String raw = currentHeadRaw();
        if (raw.startsWith("ref: refs/heads/")) {
            return raw.substring("ref: refs/heads/".length());
        }
        return null; // detached HEAD
    }

    public String resolveHeadCommit() throws IOException {
        String raw = currentHeadRaw();
        if (raw.startsWith("ref: ")) {
            Path refFile = gitDir.resolve(raw.substring(5).trim());
            if (!Files.exists(refFile)) return null; // unborn branch
            return Files.readString(refFile, StandardCharsets.UTF_8).trim();
        }
        return raw.isEmpty() ? null : raw;
    }

    public String resolveRef(String refOrSha) throws IOException {
        if ("HEAD".equals(refOrSha)) {
            String h = resolveHeadCommit();
            if (h == null) throw new IOException("HEAD points to unborn branch");
            return h;
        }
        Path branchRef = gitDir.resolve("refs").resolve("heads").resolve(refOrSha);
        if (Files.exists(branchRef)) {
            return Files.readString(branchRef, StandardCharsets.UTF_8).trim();
        }
        return objects.resolvePrefix(refOrSha);
    }

    public CommitInfo readCommit(String commitSha) throws IOException {
        ObjectStore.GitObject obj = objects.readObject(commitSha);
        if (!"commit".equals(obj.type())) {
            throw new IOException("Expected commit object, got " + obj.type());
        }
        String text = new String(obj.content(), StandardCharsets.UTF_8);
        int sep = text.indexOf("\n\n");
        String headerPart = sep >= 0 ? text.substring(0, sep) : text;
        String message = sep >= 0 ? text.substring(sep + 2).stripTrailing() : "";

        String tree = null, parent = null, author = "", committer = "";
        for (String line : headerPart.split("\n")) {
            if (line.startsWith("tree ")) tree = line.substring(5).trim();
            else if (line.startsWith("parent ") && parent == null) parent = line.substring(7).trim();
            else if (line.startsWith("author ")) author = line.substring(7).trim();
            else if (line.startsWith("committer ")) committer = line.substring(10).trim();
        }
        return new CommitInfo(obj.sha1(), tree, parent, author, committer, message);
    }

    public String commit(String message, String authorName, String authorEmail) throws IOException {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Commit message cannot be empty");
        }
        GitIndex index = GitIndex.load(gitDir.resolve("index"));
        if (index.entries().isEmpty()) {
            throw new IllegalStateException("Nothing to commit (staging area is empty)");
        }
        String treeSha = objects.writeTreeFromIndex(index.entries().values());
        String parentSha = resolveHeadCommit();

        if (parentSha != null) {
            CommitInfo prev = readCommit(parentSha);
            if (treeSha.equals(prev.treeSha())) {
                throw new IllegalStateException("Nothing to commit, working tree clean");
            }
        }

        ZonedDateTime now = ZonedDateTime.now(ZoneId.systemDefault());
        long epochSec = now.toEpochSecond();
        String tz = formatGitTimezone(now);
        String name = (authorName == null || authorName.isBlank()) ? "yunmmal" : authorName.trim();
        String email = (authorEmail == null || authorEmail.isBlank()) ? "yunmmal@users.noreply.github.com" : authorEmail.trim();
        String ident = String.format("%s <%s> %d %s", name, email, epochSec, tz);

        StringBuilder sb = new StringBuilder();
        sb.append("tree ").append(treeSha).append('\n');
        if (parentSha != null) {
            sb.append("parent ").append(parentSha).append('\n');
        }
        sb.append("author ").append(ident).append('\n');
        sb.append("committer ").append(ident).append('\n');
        sb.append('\n');
        sb.append(message.endsWith("\n") ? message : message + "\n");

        String commitSha = objects.writeObject("commit", sb.toString().getBytes(StandardCharsets.UTF_8));

        String headRaw = currentHeadRaw();
        if (headRaw.startsWith("ref: ")) {
            Path refPath = gitDir.resolve(headRaw.substring(5).trim());
            Files.createDirectories(refPath.getParent());
            Files.writeString(refPath, commitSha + "\n", StandardCharsets.UTF_8);
        } else {
            Files.writeString(gitDir.resolve("HEAD"), commitSha + "\n", StandardCharsets.UTF_8);
        }
        return commitSha;
    }

    public StatusReport status() throws IOException {
        GitIndex index = GitIndex.load(gitDir.resolve("index"));
        Map<String, String> headTree = new TreeMap<>();
        String headCommit = resolveHeadCommit();
        if (headCommit != null) {
            headTree = objects.flattenTree(readCommit(headCommit).treeSha());
        }

        Map<String, String> staged = new TreeMap<>();
        for (GitIndex.Entry e : index.entries().values()) {
            String headSha = headTree.get(e.path());
            if (headSha == null) staged.put(e.path(), "new file");
            else if (!headSha.equals(e.sha1())) staged.put(e.path(), "modified");
        }
        for (String headPath : headTree.keySet()) {
            if (!index.entries().containsKey(headPath)) {
                staged.put(headPath, "deleted");
            }
        }

        Map<String, String> unstaged = new TreeMap<>();
        for (GitIndex.Entry e : index.entries().values()) {
            Path p = workTree.resolve(e.path());
            if (!Files.exists(p)) {
                unstaged.put(e.path(), "deleted");
            } else {
                String workSha = ObjectStore.computeObjectHash("blob", Files.readAllBytes(p));
                if (!workSha.equals(e.sha1())) {
                    unstaged.put(e.path(), "modified");
                }
            }
        }

        List<String> untracked = new ArrayList<>();
        for (Path f : collectWorkTreeFiles(workTree)) {
            String rel = toGitPath(workTree.relativize(f));
            if (!index.entries().containsKey(rel)) {
                untracked.add(rel);
            }
        }
        Collections.sort(untracked);

        String branch = currentBranchName();
        return new StatusReport(branch != null ? branch : "(HEAD detached)", staged, unstaged, untracked);
    }

    public List<CommitInfo> log(int maxCount) throws IOException {
        List<CommitInfo> history = new ArrayList<>();
        String cur = resolveHeadCommit();
        while (cur != null && history.size() < maxCount) {
            CommitInfo info = readCommit(cur);
            history.add(info);
            cur = info.parentSha();
        }
        return history;
    }

    public String diff(boolean cached) throws IOException {
        GitIndex index = GitIndex.load(gitDir.resolve("index"));
        StringBuilder out = new StringBuilder();

        if (cached) {
            Map<String, String> headTree = new TreeMap<>();
            String headCommit = resolveHeadCommit();
            if (headCommit != null) headTree = objects.flattenTree(readCommit(headCommit).treeSha());

            Set<String> allPaths = new TreeSet<>(headTree.keySet());
            allPaths.addAll(index.entries().keySet());
            for (String p : allPaths) {
                String oldSha = headTree.get(p);
                GitIndex.Entry idxEntry = index.entries().get(p);
                String newSha = idxEntry != null ? idxEntry.sha1() : null;
                if (Objects.equals(oldSha, newSha)) continue;
                String oldText = oldSha != null ? new String(objects.readObject(oldSha).content(), StandardCharsets.UTF_8) : "";
                String newText = newSha != null ? new String(objects.readObject(newSha).content(), StandardCharsets.UTF_8) : "";
                out.append(MyersDiff.formatUnified(p, oldText, newText, 3));
            }
        } else {
            for (GitIndex.Entry e : index.entries().values()) {
                Path p = workTree.resolve(e.path());
                String oldText = new String(objects.readObject(e.sha1()).content(), StandardCharsets.UTF_8);
                String newText = Files.exists(p) ? Files.readString(p, StandardCharsets.UTF_8) : "";
                if (!oldText.equals(newText)) {
                    out.append(MyersDiff.formatUnified(e.path(), oldText, newText, 3));
                }
            }
        }
        return out.toString();
    }

    public List<String> listBranches() throws IOException {
        Path heads = gitDir.resolve("refs").resolve("heads");
        List<String> branches = new ArrayList<>();
        if (Files.isDirectory(heads)) {
            try (var s = Files.list(heads)) {
                s.filter(Files::isRegularFile).forEach(p -> branches.add(p.getFileName().toString()));
            }
        }
        Collections.sort(branches);
        return branches;
    }

    public void createBranch(String name) throws IOException {
        if (name == null || name.isBlank() || name.contains("..") || name.contains(" ")) {
            throw new IllegalArgumentException("Invalid branch name: " + name);
        }
        String headCommit = resolveHeadCommit();
        if (headCommit == null) throw new IllegalStateException("Cannot create branch before first commit");
        Path ref = gitDir.resolve("refs").resolve("heads").resolve(name);
        if (Files.exists(ref)) throw new IllegalStateException("Branch already exists: " + name);
        Files.createDirectories(ref.getParent());
        Files.writeString(ref, headCommit + "\n", StandardCharsets.UTF_8);
    }

    public String checkout(String target) throws IOException {
        Path branchRef = gitDir.resolve("refs").resolve("heads").resolve(target);
        boolean isBranch = Files.exists(branchRef);
        String targetCommitSha = isBranch
                ? Files.readString(branchRef, StandardCharsets.UTF_8).trim()
                : resolveRef(target);

        CommitInfo targetCommit = readCommit(targetCommitSha);
        Map<String, String> targetFiles = objects.flattenTree(targetCommit.treeSha());

        // Remove currently tracked files not in target tree
        GitIndex oldIndex = GitIndex.load(gitDir.resolve("index"));
        for (String oldPath : oldIndex.entries().keySet()) {
            if (!targetFiles.containsKey(oldPath)) {
                Path p = workTree.resolve(oldPath);
                Files.deleteIfExists(p);
                pruneEmptyParents(p.getParent());
            }
        }

        // Write target tree files & rebuild .git/index
        GitIndex newIndex = new GitIndex();
        for (Map.Entry<String, String> entry : targetFiles.entrySet()) {
            Path dest = workTree.resolve(entry.getKey());
            if (dest.getParent() != null) Files.createDirectories(dest.getParent());
            byte[] blobBytes = objects.readObject(entry.getValue()).content();
            Files.write(dest, blobBytes);

            BasicFileAttributes attr = Files.readAttributes(dest, BasicFileAttributes.class);
            Instant mt = attr.lastModifiedTime().toInstant();
            Instant ct = attr.creationTime().toInstant();
            newIndex.put(new GitIndex.Entry(
                    (int) ct.getEpochSecond(), ct.getNano(),
                    (int) mt.getEpochSecond(), mt.getNano(),
                    0, 0, 0100644, 0, 0,
                    blobBytes.length, entry.getValue(), entry.getKey()));
        }
        newIndex.save(gitDir.resolve("index"));

        if (isBranch) {
            Files.writeString(gitDir.resolve("HEAD"), "ref: refs/heads/" + target + "\n", StandardCharsets.UTF_8);
            return "Switched to branch '" + target + "'";
        } else {
            Files.writeString(gitDir.resolve("HEAD"), targetCommitSha + "\n", StandardCharsets.UTF_8);
            return "HEAD is now at " + targetCommitSha.substring(0, 7);
        }
    }

    private void pruneEmptyParents(Path dir) {
        Path cur = dir;
        while (cur != null && !cur.equals(workTree) && cur.startsWith(workTree)) {
            try (var s = Files.list(cur)) {
                if (s.findAny().isEmpty()) {
                    Files.deleteIfExists(cur);
                    cur = cur.getParent();
                } else {
                    break;
                }
            } catch (IOException ignored) {
                break;
            }
        }
    }

    private List<Path> collectWorkTreeFiles(Path start) throws IOException {
        List<Path> result = new ArrayList<>();
        Files.walkFileTree(start, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (dir.equals(gitDir) || ".git".equals(dir.getFileName().toString())) {
                    return FileVisitResult.SKIP_SUBTREE;
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile()) result.add(file);
                return FileVisitResult.CONTINUE;
            }
        });
        return result;
    }

    public static String formatGitTimezone(ZonedDateTime dt) {
        // Lowercase 'xx' always emits +0000 for UTC instead of 'Z' (required by git fsck --strict)
        return DateTimeFormatter.ofPattern("xx").format(dt);
    }

    private static String toGitPath(Path rel) {
        return rel.toString().replace('\\', '/');
    }
}
