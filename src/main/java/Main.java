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
            // and run as a pipeline (any number of stages, builtins or
            // external commands in any position, foreground only).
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
    // either an external command (run via ProcessBuilder) or a shell
    // builtin (echo/type/pwd/cd/jobs/exit), which Java cannot fork/exec —
    // there's no child process to redirect, so builtins run in-process.
    //
    // Design: rather than wiring builtins into the pipeline with live
    // PipedInputStream/PipedOutputStream pairs (which deadlock easily —
    // a PipedOutputStream.write() blocks until something is actively
    // reading the connected PipedInputStream, and getting that ordering
    // right across threads/Process boundaries is fragile), each stage's
    // *complete* output is first materialized as an in-memory byte array,
    // then handed to the next stage as its input. This sacrifices true
    // streaming concurrency between stages but is correct and simple,
    // which matters more here since builtins never produce unbounded output.
    //
    // Consecutive external commands ARE still chained as a true OS-level
    // pipeline via ProcessBuilder.startPipeline, which natively supports
    // any number of stages — so a run of N consecutive external commands
    // (e.g. `cat | head | wc`, or a 4-stage `ls | tail | head | grep`)
    // is started as a single multi-process OS pipe, not stitched together
    // one pair at a time. This is what makes 3+ stage pipelines work
    // without any extra special-casing beyond grouping consecutive
    // external segments into one "run" before starting them.
    //
    // Foreground only — runs every stage to completion before returning.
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

        for (int i = 0; i < n; i++) {
            if (!isBuiltinSeg[i]) {
                String cmd = segments.get(i).get(0);
                if (findInPath(cmd) == null) {
                    System.err.println(cmd + ": command not found");
                    return;
                }
            }
        }

        // carryIn holds the fully-materialized stdout bytes from the previous
        // stage, to be fed as stdin to the next stage. null means "use the
        // real terminal" (only valid at the very first stage).
        byte[] carryIn = null;

        int i = 0;
        while (i < n) {
            boolean isFirst = (i == 0);
            boolean isLast = (i == n - 1);

            if (isBuiltinSeg[i]) {
                // Run the single builtin stage, capturing its stdout into memory.
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                InputStream stdinForBuiltin = isFirst ? null : new ByteArrayInputStream(carryIn);
                runBuiltinSegment(segments.get(i), stdinForBuiltin, buf);
                byte[] produced = buf.toByteArray();

                if (isLast) {
                    // Nothing downstream will consume this — it's the pipeline's
                    // final output, so write it straight to the real terminal.
                    try {
                        System.out.write(produced);
                        System.out.flush();
                    } catch (IOException ignored) {}
                } else {
                    carryIn = produced;
                }
                i++;

            } else {
                // Collect the run of consecutive external segments starting at i,
                // so a chain of any length is started as a single true OS pipe
                // (e.g. cat | head | wc, or a 4-stage ls | tail | head | grep).
                int start = i;
                int end = i;
                while (end + 1 < n && !isBuiltinSeg[end + 1]) end++;
                boolean runIsLastStage = (end == n - 1);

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

                // Input side: real terminal only if this run is the pipeline's
                // first stage AND nothing upstream produced bytes for it.
                boolean inheritStdin = isFirst;
                if (inheritStdin) {
                    builders.get(0).redirectInput(ProcessBuilder.Redirect.INHERIT);
                }
                // Output side: real terminal only if this run is the pipeline's
                // last stage (nothing downstream needs to consume its bytes).
                if (runIsLastStage) {
                    builders.get(builders.size() - 1).redirectOutput(ProcessBuilder.Redirect.INHERIT);
                }

                try {
                    List<Process> started = (builders.size() == 1)
                            ? List.of(builders.get(0).start())
                            : ProcessBuilder.startPipeline(builders);

                    Process firstP = started.get(0);
                    Process lastP = started.get(started.size() - 1);

                    // Feed carryIn (from a prior builtin) into the first process's
                    // stdin, on a separate thread so a full/blocking write can't
                    // deadlock against us also needing to read its stdout below.
                    Thread feeder = null;
                    if (!inheritStdin) {
                        final byte[] toSend = carryIn;
                        feeder = new Thread(() -> {
                            try (OutputStream os = firstP.getOutputStream()) {
                                if (toSend != null) os.write(toSend);
                            } catch (IOException ignored) {}
                        });
                        feeder.start();
                    }

                    if (runIsLastStage) {
                        lastP.waitFor();
                        if (feeder != null) feeder.join();
                        for (Process p : started) p.waitFor();
                        carryIn = null;
                    } else {
                        // Capture this run's combined stdout fully into memory
                        // for the next (builtin) stage to consume.
                        ByteArrayOutputStream captured = new ByteArrayOutputStream();
                        try (InputStream is = lastP.getInputStream()) {
                            is.transferTo(captured);
                        }
                        if (feeder != null) feeder.join();
                        for (Process p : started) p.waitFor();
                        carryIn = captured.toByteArray();
                    }
                } catch (IOException e) {
                    System.err.println("pipeline: " + e.getMessage());
                    return;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                }

                i = end + 1;
            }
        }
    }

    // Runs a single builtin command as one stage of a pipeline. Writes
    // directly to the given `stdout` stream (wrapped in a PrintStream) and
    // reads from `stdin` where relevant, WITHOUT touching the JVM-global
    // System.out/System.in (that caused an earlier hang: globals got
    // clobbered across concurrent threads). Errors still go to the shell's
    // real System.err — builtins don't redirect stderr through a pipeline
    // in this stage's spec, only stdout does.
    //
    // Builtins that don't read stdin (echo, pwd, cd, type) just ignore it.
    // `exit` inside a pipeline only ends that stage, not the whole shell
    // (matching the stage's scope — exit-in-pipeline edge cases aren't
    // part of this stage's spec).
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
            // stdout is normally a ByteArrayOutputStream (captured for the next
            // stage) or the real terminal System.out; closing a ByteArrayOutputStream
            // is a no-op, and we never close the real terminal stream.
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