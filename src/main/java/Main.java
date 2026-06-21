import org.jline.terminal.Terminal;
import org.jline.terminal.TerminalBuilder;
import org.jline.utils.InfoCmp;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

public class Main {
    static String currentDir = System.getProperty("user.dir");
    static final List<String> BUILTINS = List.of("echo", "exit", "type", "pwd", "cd");

    public static void main(String[] args) throws Exception {

        Logger.getLogger("org.jline").setLevel(Level.OFF);

        Terminal terminal = TerminalBuilder.builder()
                .system(true)
                .build();

        terminal.enterRawMode();

        Set<String> builtins = Set.of("echo", "exit", "type", "pwd", "cd");

        while (true) {
            // Print prompt
            terminal.writer().print("$ ");
            terminal.writer().flush();

            // Read input manually char by char
            String input = readLineWithTab(terminal);

            if (input == null) break;
            if (input.trim().isEmpty()) continue;

            List<String> parts = parseInput(input);
            if (parts.isEmpty()) continue;

            // ── Detect redirection ──────────────────────────────────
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

            // ── Setup redirection ───────────────────────────────────
            PrintStream originalOut = System.out;
            PrintStream originalErr = System.err;

            if (stdoutFile != null) {
                File f = new File(stdoutFile);
                if (!f.isAbsolute()) f = new File(currentDir, stdoutFile);
                System.setOut(new PrintStream(new FileOutputStream(f, appendStdout)));
            }
            if (stderrFile != null) {
                File f = new File(stderrFile);
                if (!f.isAbsolute()) f = new File(currentDir, stderrFile);
                System.setErr(new PrintStream(new FileOutputStream(f, appendStderr)));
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

                } else {
                    String foundPath = findInPath(cmd);
                    if (foundPath != null) {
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
                            File f = new File(stdoutFile);
                            if (!f.isAbsolute()) f = new File(currentDir, stdoutFile);
                            pb.redirectOutput(appendStdout
                                    ? ProcessBuilder.Redirect.appendTo(f)
                                    : ProcessBuilder.Redirect.to(f));
                        } else {
                            pb.redirectOutput(ProcessBuilder.Redirect.INHERIT);
                        }

                        if (stderrFile != null) {
                            File f = new File(stderrFile);
                            if (!f.isAbsolute()) f = new File(currentDir, stderrFile);
                            pb.redirectError(appendStderr
                                    ? ProcessBuilder.Redirect.appendTo(f)
                                    : ProcessBuilder.Redirect.to(f));
                        } else {
                            pb.redirectError(ProcessBuilder.Redirect.INHERIT);
                        }

                        Process process = pb.start();
                        process.waitFor();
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

        terminal.close();
    }

    // ── MANUAL LINE READER WITH TAB COMPLETION ───────────────────────
    static String readLineWithTab(Terminal terminal) throws Exception {
        StringBuilder line = new StringBuilder();

        while (true) {
            int c = terminal.reader().read();

            if (c == -1) return null; // EOF

            if (c == '\r' || c == '\n') {
                // Enter pressed
                terminal.writer().print("\r\n");
                terminal.writer().flush();
                return line.toString();

            } else if (c == '\t') {
                // TAB pressed — try to complete
                String current = line.toString();
                String completed = tryComplete(current);
                if (completed != null) {
                    // Clear current line and reprint
                    // Move to start and clear
                    terminal.writer().print("\r$ " + completed);
                    terminal.writer().flush();
                    line = new StringBuilder(completed);
                }

            } else if (c == 127 || c == '\b') {
                // Backspace
                if (line.length() > 0) {
                    line.deleteCharAt(line.length() - 1);
                    terminal.writer().print("\b \b");
                    terminal.writer().flush();
                }

            } else {
                // Normal character
                line.append((char) c);
                terminal.writer().print((char) c);
                terminal.writer().flush();
            }
        }
    }

    // ── TAB COMPLETION LOGIC ─────────────────────────────────────────
    static String tryComplete(String input) {
        // Get all possible completions from builtins + PATH
        List<String> candidates = new ArrayList<>();

        // Check builtins
        for (String builtin : BUILTINS) {
            if (builtin.startsWith(input)) {
                candidates.add(builtin);
            }
        }

        // Check PATH executables
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String dir : pathEnv.split(File.pathSeparator)) {
                File d = new File(dir);
                if (d.isDirectory()) {
                    File[] files = d.listFiles();
                    if (files != null) {
                        for (File f : files) {
                            if (f.canExecute() && f.getName().startsWith(input)) {
                                candidates.add(f.getName());
                            }
                        }
                    }
                }
            }
        }

        if (candidates.size() == 1) {
            return candidates.get(0) + " "; // single match → complete with space
        }

        return null; // no match or multiple matches
    }

    // ── PARSER ──────────────────────────────────────────────────────
    static List<String> parseInput(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int i = 0;

        while (i < input.length()) {
            char c = input.charAt(i);

            if (c == '\\') {
                i++;
                if (i < input.length()) {
                    current.append(input.charAt(i));
                    i++;
                }
            } else if (c == '\'') {
                i++;
                while (i < input.length() && input.charAt(i) != '\'') {
                    current.append(input.charAt(i));
                    i++;
                }
                i++;
            } else if (c == '"') {
                i++;
                while (i < input.length() && input.charAt(i) != '"') {
                    char dc = input.charAt(i);
                    if (dc == '\\' && i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        if (next == '\\' || next == '"') {
                            current.append(next);
                            i += 2;
                        } else {
                            current.append(dc);
                            i++;
                        }
                    } else {
                        current.append(dc);
                        i++;
                    }
                }
                i++;
            } else if (c == ' ' || c == '\t') {
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current = new StringBuilder();
                }
                i++;
            } else {
                current.append(c);
                i++;
            }
        }

        if (current.length() > 0) {
            tokens.add(current.toString());
        }

        return tokens;
    }

    // ── PATH FINDER ─────────────────────────────────────────────────
    static String findInPath(String cmd) {
        String pathEnv = System.getenv("PATH");
        if (pathEnv == null) return null;

        String[] dirs = pathEnv.split(File.pathSeparator);
        for (String dir : dirs) {
            File file = new File(dir, cmd);
            if (file.exists() && file.canExecute()) {
                return file.getAbsolutePath();
            }
        }
        return null;
    }
}