import java.io.*;
import java.util.*;

public class Main {
    static String currentDir = System.getProperty("user.dir");
    static final List<String> BUILTINS = List.of("echo", "exit", "type", "pwd", "cd", "jobs");

    static List<Process> jobProcesses = new ArrayList<>();
    static List<String> jobCommands = new ArrayList<>();
    static List<Integer> jobNumbers = new ArrayList<>();
    static int nextJobNumber = 1;

    public static void main(String[] args) throws Exception {

        Set<String> builtins = Set.of("echo", "exit", "type", "pwd", "cd", "jobs");

        while (true) {
            reapJobs();

            System.out.print("$ ");
            System.out.flush();

            String input = readLineWithTab();

            if (input == null) break;
            if (input.trim().isEmpty()) continue;

            List<String> parts = parseInput(input);
            if (parts.isEmpty()) continue;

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
                    reapJobs();

                    int maxJobNum = -1, secondMaxJobNum = -1;
                    for (int jn : jobNumbers) {
                        if (jn > maxJobNum) {
                            secondMaxJobNum = maxJobNum;
                            maxJobNum = jn;
                        } else if (jn > secondMaxJobNum) {
                            secondMaxJobNum = jn;
                        }
                    }

                    for (int i = 0; i < jobProcesses.size(); i++) {
                        int jobNum = jobNumbers.get(i);
                        String jobCmd = jobCommands.get(i);

                        String marker;
                        if (jobNum == maxJobNum) marker = "+";
                        else if (jobNum == secondMaxJobNum) marker = "-";
                        else marker = " ";

                        String paddedStatus = String.format("%-24s", "Running");
                        System.out.println("[" + jobNum + "]" + marker + "  " + paddedStatus + jobCmd + " &");
                    }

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
                                int jobNum = nextJobNumber++;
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

    static void reapJobs() {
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
            if (!p.isAlive()) {
                int jobNum = jobNumbers.get(i);
                String jobCmd = jobCommands.get(i);

                String marker;
                if (jobNum == maxJobNum) marker = "+";
                else if (jobNum == secondMaxJobNum) marker = "-";
                else marker = " ";

                String paddedStatus = String.format("%-24s", "Done");
                System.out.println("[" + jobNum + "]" + marker + "  " + paddedStatus + jobCmd);
                indicesToRemove.add(i);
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

    static String readLineWithTab() throws Exception {
        StringBuilder line = new StringBuilder();
        Runtime.getRuntime().exec(new String[]{"sh", "-c", "stty raw -echo </dev/tty"}).waitFor();

        try {
            FileInputStream fis = new FileInputStream(FileDescriptor.in);
            while (true) {
                int c = fis.read();
                if (c == -1 || c == 4) return null;
                else if (c == '\r' || c == '\n') {
                    System.out.print("\r\n");
                    System.out.flush();
                    return line.toString();
                } else if (c == 9) {
                    String completed = tryComplete(line.toString());
                    if (completed != null) {
                        int len = line.length();
                        for (int i = 0; i < len; i++) System.out.print("\b \b");
                        System.out.print(completed);
                        System.out.flush();
                        line = new StringBuilder(completed);
                    }
                } else if (c == 127 || c == 8) {
                    if (line.length() > 0) {
                        line.deleteCharAt(line.length() - 1);
                        System.out.print("\b \b");
                        System.out.flush();
                    }
                } else {
                    line.append((char) c);
                    System.out.print((char) c);
                    System.out.flush();
                }
            }
        } finally {
            Runtime.getRuntime().exec(new String[]{"sh", "-c", "stty sane </dev/tty"}).waitFor();
        }
    }

    static String tryComplete(String input) {
        if (input.isEmpty()) return null;
        List<String> candidates = new ArrayList<>();
        for (String builtin : BUILTINS) {
            if (builtin.startsWith(input) && !candidates.contains(builtin))
                candidates.add(builtin);
        }
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(File.pathSeparator)) {
                File d = new File(dir);
                if (d.isDirectory()) {
                    File[] files = d.listFiles();
                    if (files != null) {
                        for (File f : files) {
                            if (f.canExecute() && f.getName().startsWith(input)
                                    && !candidates.contains(f.getName()))
                                candidates.add(f.getName());
                        }
                    }
                }
            }
        }
        if (candidates.size() == 1) return candidates.get(0) + " ";
        return null;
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