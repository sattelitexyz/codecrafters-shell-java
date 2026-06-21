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
            // and run as a pipeline (two external commands, foreground only).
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
    // Splits tokens on bare "|" into per-command segments, builds one
    // ProcessBuilder per segment (resolved via findInPath, same as single
    // external commands), and links them with ProcessBuilder.startPipeline
    // so stdout of each feeds directly into stdin of the next at the OS
    // level (required for streaming commands like `tail -f` to work).
    // First command's stdin and last command's stdout/stderr are inherited
    // from the shell's terminal. Foreground only — waits on the last
    // process in the pipeline for its exit status.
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

        // Validate segments and resolve each command up front.
        List<ProcessBuilder> builders = new ArrayList<>();
        for (List<String> seg : segments) {
            if (seg.isEmpty()) {
                System.err.println("syntax error: empty command in pipeline");
                return;
            }
            String cmd = seg.get(0);
            String foundPath = findInPath(cmd);
            if (foundPath == null) {
                System.err.println(cmd + ": command not found");
                return;
            }
            ProcessBuilder pb = new ProcessBuilder(seg);
            pb.directory(new File(currentDir));
            String exeDir = new File(foundPath).getParent();
            pb.environment().put("PATH", exeDir + File.pathSeparator + System.getenv("PATH"));
            builders.add(pb);
        }

        builders.get(0).redirectInput(ProcessBuilder.Redirect.INHERIT);
        ProcessBuilder last = builders.get(builders.size() - 1);
        last.redirectOutput(ProcessBuilder.Redirect.INHERIT);
        for (ProcessBuilder pb : builders) {
            pb.redirectError(ProcessBuilder.Redirect.INHERIT);
        }

        try {
            List<Process> processes = ProcessBuilder.startPipeline(builders);
            // Wait on the last process for the pipeline's exit status (shell semantics).
            Process tail = processes.get(processes.size() - 1);
            tail.waitFor();
            // Reap the rest so they don't linger as zombies once their pipe closes.
            for (Process p : processes) {
                if (p != tail) p.waitFor();
            }
        } catch (IOException e) {
            System.err.println("pipeline: " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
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