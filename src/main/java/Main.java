import java.io.*;
import java.util.*;

public class Main {
    static String currentDir = System.getProperty("user.dir");
    static final List<String> BUILTINS = List.of("echo", "exit", "type", "pwd", "cd", "jobs");

    static List<Process> jobProcesses = new ArrayList<>();
    static List<String> jobCommands = new ArrayList<>();
    static List<Integer> jobNumbers = new ArrayList<>();

    public static void main(String[] args) throws Exception {

        Set<String> builtins = Set.of("echo", "exit", "type", "pwd", "cd", "jobs");
        BufferedReader stdinReader = new BufferedReader(new InputStreamReader(System.in));

        while (true) {
            // Automatic reap before prompt: only show Done lines, don't list Running jobs
            processJobs(false);

            System.out.print("$ ");
            System.out.flush();

            String input = stdinReader.readLine();

            if (input == null) break;
            if (input.trim().isEmpty()) continue;

            List<String> parts = parseInput(input);
            if (parts.isEmpty()) continue;

            // ── PIPELINE DETECTION ────────────────────────────────────
            // If a bare "|" token is present, split into command segments
            // and run as a pipeline (builtins and external commands, any position).
            if (parts.contains("|")) {
                runPipeline(parts);
                continue;
            }

            boolean isBackground = false;
            if (!parts.isEmpty() && parts.get(parts.size() - 1).equals("&")) {
                isBackground = true;
                parts = new ArrayList<>(parts.subList(0, parts.size() - 1));
            }

            String stdoutFile = null;
            String stderrFile = null;
            boolean appendStdout = false;
            boolean appendStderr = false;
            List<String> cmdParts = new ArrayList<>();

            for (int i = 0; i < parts.size(); i++) {
                String p = parts.get(i);
                if ((p.equals(">") || p.equals("1>")) && i + 1 < parts.size()) {
                    stdoutFile = parts.get(i + 1);
                    appendStdout = false;
                    i++;
                } else if ((p.equals(">>") || p.equals("1>>")) && i + 1 < parts.size()) {
                    stdoutFile = parts.get(i + 1);
                    appendStdout = true;
                    i++;
                } else if (p.equals("2>") && i + 1 < parts.size()) {
                    stderrFile = parts.get(i + 1);
                    appendStderr = false;
                    i++;
                } else if (p.equals("2>>") && i + 1 < parts.size()) {
                    stderrFile = parts.get(i + 1);
                    appendStderr = true;
                    i++;
                } else {
                    cmdParts.add(p);
                }
            }

            if (cmdParts.isEmpty()) continue;
            String cmd = cmdParts.get(0);

            PrintStream originalOut = System.out;
            PrintStream originalErr = System.err;

            try {
                if (stdoutFile != null) {
                    File f = resolveAndPrepare(stdoutFile);
                    System.setOut(new PrintStream(new FileOutputStream(f, appendStdout)));
                }
                if (stderrFile != null) {
                    File f = resolveAndPrepare(stderrFile);
                    System.setErr(new PrintStream(new FileOutputStream(f, appendStderr)));
                }
            } catch (IOException e) {
                System.out.flush();
                System.err.flush();
                System.setOut(originalOut);
                System.setErr(originalErr);
                System.err.println(cmd + ": " + e.getMessage());
                continue;
            }

            try {
                if (cmd.equals("exit")) {
                    break;

                } else if (cmd.equals("echo")) {
                    List<String> echoArgs = cmdParts.subList(1, cmdParts.size());
                    System.out.println(String.join(" ", echoArgs));

                } else if (cmd.equals("type")) {
                    if (cmdParts.size() < 2) {
                        System.err.println("type: missing argument");
                    } else {
                        String typeCmd = cmdParts.get(1);
                        if (builtins.contains(typeCmd)) {
                            System.out.println(typeCmd + " is a shell builtin");
                        } else {
                            String foundPath = findInPath(typeCmd);
                            if (foundPath != null) {
                                System.out.println(typeCmd + " is " + foundPath);
                            } else {
                                System.err.println(typeCmd + ": not found");
                            }
                        }
                    }

                } else if (cmd.equals("pwd")) {
                    System.out.println(currentDir);

                } else if (cmd.equals("cd")) {
                    if (cmdParts.size() >= 2) {
                        String path = cmdParts.get(1);
                        if (path.equals("~")) {
                            path = System.getenv("HOME");
                            if (path == null) path = System.getProperty("user.home");
                        }
                        File dir = new File(path);
                        if (!dir.isAbsolute()) dir = new File(currentDir, path);
                        dir = dir.getCanonicalFile();
                        if (dir.exists() && dir.isDirectory()) {
                            currentDir = dir.getCanonicalPath();
                        } else {
                            System.err.println("cd: " + cmdParts.get(1) + ": No such file or directory");
                        }
                    }

                } else if (cmd.equals("jobs")) {
                    // Single ordered pass: print every job (Done or Running) in list order,
                    // remove the Done ones afterward.
                    processJobs(true);

                } else {
                    String foundPath = findInPath(cmd);
                    if (foundPath != null) {
                        try {
                            List<String> command = new ArrayList<>();
                            command.add(cmd);
                            for (int i = 1; i < cmdParts.size(); i++) {
                                command.add(cmdParts.get(i));
                            }
                            ProcessBuilder pb = new ProcessBuilder(command);
                            pb.directory(new File(currentDir));
                            String exeDir = new File(foundPath).getParent();
                            pb.environment().put("PATH", exeDir + File.pathSeparator + System.getenv("PATH"));

                            if (stdoutFile != null) {
                                File f = resolveAndPrepare(stdoutFile);
                                pb.redirectOutput(appendStdout
                                        ? ProcessBuilder.Redirect.appendTo(f)
                                        : ProcessBuilder.Redirect.to(f));
                            } else {
                                pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                            }

                            if (stderrFile != null) {
                                File f = resolveAndPrepare(stderrFile);
                                pb.redirectError(appendStderr
                                        ? ProcessBuilder.Redirect.appendTo(f)
                                        : ProcessBuilder.Redirect.to(f));
                            } else {
                                pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                            }

                            if (isBackground) {
                                Process process = pb.start();
                                int jobNum = getNextJobNumber();
                                jobProcesses.add(process);
                                jobCommands.add(String.join(" ", cmdParts));
                                jobNumbers.add(jobNum);
                                System.out.println("[" + jobNum + "] " + process.pid());
                            } else {
                                Process process = pb.start();
                                process.waitFor();
                            }
                        } catch (IOException e) {
                            System.err.println(cmd + ": " + e.getMessage());
                        }

                    } else {
                        System.err.println(cmd + ": command not found");
                    }
                }

            } finally {
                System.out.flush();
                System.err.flush();
                System.setOut(originalOut);
                System.setErr(originalErr);
            }
        }
    }

    // ── PIPELINES ──────────────────────────────────────────────────────
    // Splits tokens on bare "|" into per-command segments. Each segment is
    // either an external command (run via ProcessBuilder, same as before)
    // or a shell builtin (echo/type/pwd/cd/jobs/exit), which Java cannot
    // fork/exec — there's no child process to redirect, so builtins run
    // in-process on their own thread with their stdin/stdout wired directly
    // to the piped stream endpoints that connect them to their neighbors.
    //
    // Adjacent segments are connected as follows:
    //   external -> external : OS pipe, via ProcessBuilder.startPipeline
    //   external -> builtin  : builtin's input reads from the external
    //                          process's stdout (process.getInputStream())
    //   builtin  -> external : external process's stdin is fed from a
    //                          PipedOutputStream the builtin writes to
    //   builtin  -> builtin  : connected via a PipedInputStream/PipedOutputStream pair
    //
    // The very first segment's stdin and the very last segment's stdout
    // are inherited from the shell's terminal (for external commands) or
    // left as the shell's real System.in/System.out (for builtins).
    // Foreground only — waits for every stage to finish before returning.
    static void runPipeline(List<String> tokens) {
        List<List<String>> segments = new ArrayList<>();
        List<String> current = new ArrayList<>();
        for (String tok : tokens) {
            if (tok.equals("|")) {
                segments.add(current);
                current = new ArrayList<>();
            } else {
                current.add(tok);
            }
        }
        segments.add(current);

        for (List<String> seg : segments) {
            if (seg.isEmpty()) {
                System.err.println("syntax error: empty command in pipeline");
                return;
            }
        }

        int n = segments.size();
        boolean[] isBuiltinSeg = new boolean[n];
        for (int i = 0; i < n; i++) {
            isBuiltinSeg[i] = BUILTINS.contains(segments.get(i).get(0));
        }

        // Validate external commands resolve via PATH up front.
        for (int i = 0; i < n; i++) {
            if (!isBuiltinSeg[i]) {
                String cmd = segments.get(i).get(0);
                if (findInPath(cmd) == null) {
                    System.err.println(cmd + ": command not found");
                    return;
                }
            }
        }

        // in[i]/out[i] are the streams stage i should read stdin from / write stdout to.
        InputStream[] in = new InputStream[n];
        OutputStream[] out = new OutputStream[n];
        List<Process> externalProcesses = new ArrayList<>();
        // Streams we own and must close ourselves once each stage finishes
        // (process-owned streams are closed by Process.destroy/waitFor machinery instead).
        List<Closeable> ownedToClose = new ArrayList<>();

        try {
            // Build connections between consecutive stages first.
            for (int i = 0; i < n - 1; i++) {
                boolean leftBuiltin = isBuiltinSeg[i];
                boolean rightBuiltin = isBuiltinSeg[i + 1];

                if (!leftBuiltin && !rightBuiltin) {
                    // external -> external: handled later via startPipeline-style chaining.
                } else {
                    PipedOutputStream pos = new PipedOutputStream();
                    PipedInputStream pis = new PipedInputStream(pos);
                    out[i] = pos;
                    in[i + 1] = pis;
                    ownedToClose.add(pos);
                    ownedToClose.add(pis);
                }
            }

            // First and last stage's external terminal connections.
            if (isBuiltinSeg[0]) {
                in[0] = System.in;
            }
            if (isBuiltinSeg[n - 1]) {
                out[n - 1] = System.out;
            }

            // Now start every stage. For runs of consecutive external commands we
            // still want true OS-level piping (for streaming correctness, e.g. tail -f),
            // so group consecutive external segments and start them together.
            List<Thread> builtinThreads = new ArrayList<>();
            int i = 0;
            while (i < n) {
                if (isBuiltinSeg[i]) {
                    final int idx = i;
                    final InputStream stdinForBuiltin = in[idx];
                    final OutputStream stdoutForBuiltin = out[idx];
                    Thread t = new Thread(() -> runBuiltinSegment(segments.get(idx), stdinForBuiltin, stdoutForBuiltin));
                    builtinThreads.add(t);
                    t.start();
                    i++;
                } else {
                    // Collect the run of consecutive external segments starting at i.
                    int start = i;
                    int end = i;
                    while (end + 1 < n && !isBuiltinSeg[end + 1]) end++;

                    List<ProcessBuilder> builders = new ArrayList<>();
                    for (int k = start; k <= end; k++) {
                        List<String> seg = segments.get(k);
                        String foundPath = findInPath(seg.get(0));
                        ProcessBuilder pb = new ProcessBuilder(seg);
                        pb.directory(new File(currentDir));
                        String exeDir = new File(foundPath).getParent();
                        pb.environment().put("PATH", exeDir + File.pathSeparator + System.getenv("PATH"));
                        pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                        builders.add(pb);
                    }

                    // Wire the run's external boundary input/output.
                    if (in[start] == System.in) {
                        builders.get(0).redirectInput(ProcessBuilder.Redirect.INHERIT);
                    }
                    if (out[end] == System.out) {
                        builders.get(builders.size() - 1).redirectOutput(ProcessBuilder.Redirect.INHERIT);
                    }

                    List<Process> started;
                    if (builders.size() == 1) {
                        Process p = builders.get(0).start();
                        started = List.of(p);
                    } else {
                        started = ProcessBuilder.startPipeline(builders);
                    }
                    externalProcesses.addAll(started);

                    // If the run's input side connects to a builtin on the left,
                    // pump bytes from in[start] (a PipedInputStream) into the first
                    // process's stdin on a background thread.
                    if (in[start] != null && in[start] != System.in) {
                        Process first = started.get(0);
                        InputStream src = in[start];
                        OutputStream dst = first.getOutputStream();
                        Thread pump = new Thread(() -> pumpAndClose(src, dst));
                        builtinThreads.add(pump);
                        pump.start();
                    }
                    // If the run's output side connects to a builtin on the right,
                    // pump bytes from the last process's stdout into out[end]
                    // (a PipedOutputStream) on a background thread.
                    if (out[end] != null && out[end] != System.out) {
                        Process lastP = started.get(started.size() - 1);
                        InputStream src = lastP.getInputStream();
                        OutputStream dst = out[end];
                        Thread pump = new Thread(() -> pumpAndClose(src, dst));
                        builtinThreads.add(pump);
                        pump.start();
                    }

                    i = end + 1;
                }
            }

            // Wait for everything to finish.
            for (Process p : externalProcesses) {
                p.waitFor();
            }
            for (Thread t : builtinThreads) {
                t.join();
            }

        } catch (IOException e) {
            System.err.println("pipeline: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            for (Closeable c : ownedToClose) {
                try { c.close(); } catch (IOException ignored) {}
            }
        }
    }

    // Copies all bytes from src to dst, then closes dst (so the downstream
    // reader sees EOF) — used to bridge a builtin's piped stream to/from an
    // external process's stdin/stdout, since Process streams and Piped*
    // streams can't be wired together directly.
    static void pumpAndClose(InputStream src, OutputStream dst) {
        try {
            byte[] buf = new byte[8192];
            int r;
            while ((r = src.read(buf)) != -1) {
                dst.write(buf, 0, r);
                dst.flush();
            }
        } catch (IOException ignored) {
        } finally {
            try { dst.close(); } catch (IOException ignored) {}
            try { src.close(); } catch (IOException ignored) {}
        }
    }

    // Runs a single builtin command as one stage of a pipeline. Writes
    // directly to the given `stdout` stream (wrapped in a PrintStream) and
    // reads from `stdin` where relevant, WITHOUT touching the JVM-global
    // System.out/System.in. Swapping those globals is not safe here: builtin
    // stages run concurrently on their own threads, and one thread's swap
    // can clobber another's mid-flight, causing a pipe to never get closed
    // (an earlier version of this method hung on `echo x | wc` for exactly
    // this reason — System.out got reassigned out from under the echo
    // thread before its finally-block close ran). Errors still go to the
    // shell's real System.err — builtins don't redirect stderr through a
    // pipeline in this stage's spec, only stdout does.
    //
    // Builtins that don't read stdin (echo, pwd, cd, type) just ignore it.
    // `exit` inside a pipeline only ends that thread/stage, not the whole
    // shell (matching the stage's scope — exit-in-pipeline edge cases
    // aren't part of this stage's spec).
    static void runBuiltinSegment(List<String> cmdParts, InputStream stdin, OutputStream stdout) {
        PrintStream out = new PrintStream(stdout, true);
        try {
            String cmd = cmdParts.get(0);
            if (cmd.equals("echo")) {
                List<String> echoArgs = cmdParts.subList(1, cmdParts.size());
                out.println(String.join(" ", echoArgs));

            } else if (cmd.equals("type")) {
                if (cmdParts.size() < 2) {
                    System.err.println("type: missing argument");
                } else {
                    String typeCmd = cmdParts.get(1);
                    if (BUILTINS.contains(typeCmd)) {
                        out.println(typeCmd + " is a shell builtin");
                    } else {
                        String foundPath = findInPath(typeCmd);
                        if (foundPath != null) {
                            out.println(typeCmd + " is " + foundPath);
                        } else {
                            System.err.println(typeCmd + ": not found");
                        }
                    }
                }

            } else if (cmd.equals("pwd")) {
                out.println(currentDir);

            } else if (cmd.equals("cd")) {
                if (cmdParts.size() >= 2) {
                    String path = cmdParts.get(1);
                    if (path.equals("~")) {
                        path = System.getenv("HOME");
                        if (path == null) path = System.getProperty("user.home");
                    }
                    File dir = new File(path);
                    if (!dir.isAbsolute()) dir = new File(currentDir, path);
                    try {
                        dir = dir.getCanonicalFile();
                        if (dir.exists() && dir.isDirectory()) {
                            currentDir = dir.getCanonicalPath();
                        } else {
                            System.err.println("cd: " + cmdParts.get(1) + ": No such file or directory");
                        }
                    } catch (IOException e) {
                        System.err.println("cd: " + cmdParts.get(1) + ": No such file or directory");
                    }
                }

            } else if (cmd.equals("jobs")) {
                processJobs(true);

            } else if (cmd.equals("exit")) {
                // Scope: only ends this pipeline stage, not the shell process.
                return;
            }
        } finally {
            out.flush();
            // Close stdout side if it's a piped stream feeding the next stage,
            // so that stage sees EOF. Don't close the real terminal System.out.
            if (stdout != null && stdout != System.out) {
                try { stdout.close(); } catch (IOException ignored) {}
            }
        }
    }

    // ── JOB NUMBER RECYCLING ──────────────────────────────────────────
    // Next job number = (highest number currently in the table) + 1,
    // or 1 if the table is empty. Numbers are never tracked by a separate
    // ever-incrementing counter, so they get reused once jobs are reaped.
    static int getNextJobNumber() {
        if (jobNumbers.isEmpty()) return 1;
        int max = jobNumbers.get(0);
        for (int jn : jobNumbers) {
            if (jn > max) max = jn;
        }
        return max + 1;
    }

    // ── UNIFIED JOB LISTING / REAPING ─────────────────────────────────
    // Walks the job table in list order. For each job:
    //   - if it has exited: print it as "Done" (no trailing &), queue for removal
    //   - if it's still running: print it as "Running" ONLY when printRunning is true
    // Markers (+/-) are computed fresh from the full job table before printing.
    // After the loop, all Done jobs are removed from the table.
    //
    // printRunning = true  -> used by the `jobs` builtin (full listing)
    // printRunning = false -> used by the automatic pre-prompt reap (Done-only)
    static void processJobs(boolean printRunning) {
        if (jobProcesses.isEmpty()) return;

        int maxJobNum = -1, secondMaxJobNum = -1;
        for (int jn : jobNumbers) {
            if (jn > maxJobNum) {
                secondMaxJobNum = maxJobNum;
                maxJobNum = jn;
            } else if (jn > secondMaxJobNum) {
                secondMaxJobNum = jn;
            }
        }

        List<Integer> indicesToRemove = new ArrayList<>();

        for (int i = 0; i < jobProcesses.size(); i++) {
            Process p = jobProcesses.get(i);
            int jobNum = jobNumbers.get(i);
            String jobCmd = jobCommands.get(i);

            String marker;
            if (jobNum == maxJobNum) marker = "+";
            else if (jobNum == secondMaxJobNum) marker = "-";
            else marker = " ";

            if (!p.isAlive()) {
                String paddedStatus = String.format("%-21s", "Done");
                System.out.println("[" + jobNum + "]" + marker + "  " + paddedStatus + jobCmd);
                indicesToRemove.add(i);
            } else if (printRunning) {
                String paddedStatus = String.format("%-24s", "Running");
                System.out.println("[" + jobNum + "]" + marker + "  " + paddedStatus + jobCmd + " &");
            }
        }

        for (int i = indicesToRemove.size() - 1; i >= 0; i--) {
            int idx = indicesToRemove.get(i);
            jobProcesses.remove(idx);
            jobCommands.remove(idx);
            jobNumbers.remove(idx);
        }
    }

    static File resolveAndPrepare(String path) {
        File f = new File(path);
        if (!f.isAbsolute()) f = new File(currentDir, path);
        File parent = f.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        return f;
    }

    static List<String> parseInput(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int i = 0;
        while (i < input.length()) {
            char c = input.charAt(i);
            if (c == '\\') {
                i++;
                if (i < input.length()) { current.append(input.charAt(i)); i++; }
            } else if (c == '\'') {
                i++;
                while (i < input.length() && input.charAt(i) != '\'') { current.append(input.charAt(i)); i++; }
                i++;
            } else if (c == '"') {
                i++;
                while (i < input.length() && input.charAt(i) != '"') {
                    char dc = input.charAt(i);
                    if (dc == '\\' && i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        if (next == '\\' || next == '"') { current.append(next); i += 2; }
                        else { current.append(dc); i++; }
                    } else { current.append(dc); i++; }
                }
                i++;
            } else if (c == ' ' || c == '\t') {
                if (current.length() > 0) { tokens.add(current.toString()); current = new StringBuilder(); }
                i++;
            } else if (c == '|') {
                if (current.length() > 0) { tokens.add(current.toString()); current = new StringBuilder(); }
                tokens.add("|");
                i++;
            } else { current.append(c); i++; }
        }
        if (current.length() > 0) tokens.add(current.toString());
        return tokens;
    }

    static String findInPath(String cmd) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return null;
        String[] dirs = pathEnv.split(File.pathSeparator);
        for (String dir : dirs) {
            File file = new File(dir, cmd);
            if (file.exists() && file.canExecute()) return file.getAbsolutePath();
        }
        return null;
    }
}