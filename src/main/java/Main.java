import java.util.Scanner;
import java.util.Set;
import java.util.List;
import java.util.ArrayList;
import java.io.File;

public class Main {
    static String currentDir = System.getProperty("user.dir");

    public static void main(String[] args) throws Exception {
        Scanner scanner = new Scanner(System.in);

        Set<String> builtins = Set.of("echo", "exit", "type", "pwd", "cd");

        while (true) {
            System.out.print("$ ");
            System.out.flush();

            if (!scanner.hasNextLine()) {
                break;
            }

            String input = scanner.nextLine();
            if (input.trim().isEmpty()) continue;

            List<String> parts = parseInput(input);
            if (parts.isEmpty()) continue;

            String cmd = parts.get(0);

            // EXIT
            if (cmd.equals("exit")) {
                break;

                // ECHO
            } else if (cmd.equals("echo")) {
                List<String> echoArgs = parts.subList(1, parts.size());
                System.out.println(String.join(" ", echoArgs));

                // TYPE
            } else if (cmd.equals("type")) {
                if (parts.size() < 2) {
                    System.out.println("type: missing argument");
                    continue;
                }
                String typeCmd = parts.get(1);
                if (builtins.contains(typeCmd)) {
                    System.out.println(typeCmd + " is a shell builtin");
                } else {
                    String foundPath = findInPath(typeCmd);
                    if (foundPath != null) {
                        System.out.println(typeCmd + " is " + foundPath);
                    } else {
                        System.out.println(typeCmd + ": not found");
                    }
                }

                // PWD
            } else if (cmd.equals("pwd")) {
                System.out.println(currentDir);

                // CD
            } else if (cmd.equals("cd")) {
                if (parts.size() < 2) continue;

                String path = parts.get(1);

                if (path.equals("~")) {
                    path = System.getenv("HOME");
                    if (path == null) path = System.getProperty("user.home");
                }

                File dir = new File(path);

                if (!dir.isAbsolute()) {
                    dir = new File(currentDir, path);
                }

                dir = dir.getCanonicalFile();

                if (dir.exists() && dir.isDirectory()) {
                    currentDir = dir.getCanonicalPath();
                } else {
                    System.out.println("cd: " + parts.get(1) + ": No such file or directory");
                }

                // EXTERNAL COMMANDS
            } else {
                String foundPath = findInPath(cmd);
                if (foundPath != null) {
                    List<String> command = new ArrayList<>();
                    command.add(cmd);
                    for (int i = 1; i < parts.size(); i++) {
                        command.add(parts.get(i));
                    }
                    ProcessBuilder pb = new ProcessBuilder(command);
                    pb.inheritIO();
                    pb.directory(new File(currentDir));
                    String exeDir = new File(foundPath).getParent();
                    String currentPath = System.getenv("PATH");
                    pb.environment().put("PATH", exeDir + File.pathSeparator + currentPath);
                    Process process = pb.start();
                    process.waitFor();
                } else {
                    System.out.println(cmd + ": command not found");
                }
            }
        }
    }

    // ── PARSER ──────────────────────────────────────────────────────
    static List<String> parseInput(String input) {
        List<String> tokens = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        int i = 0;

        while (i < input.length()) {
            char c = input.charAt(i);

            if (c == '\\') {
                // Backslash OUTSIDE quotes — escape next character literally
                i++;
                if (i < input.length()) {
                    current.append(input.charAt(i));
                    i++;
                }

            } else if (c == '\'') {
                // Single quote — everything literal until closing '
                i++; // skip opening quote
                while (i < input.length() && input.charAt(i) != '\'') {
                    current.append(input.charAt(i));
                    i++;
                }
                i++; // skip closing quote

            } else if (c == '"') {
                // Double quote — handle \\ and \" specially, rest literal
                i++; // skip opening quote
                while (i < input.length() && input.charAt(i) != '"') {
                    char dc = input.charAt(i);
                    if (dc == '\\' && i + 1 < input.length()) {
                        char next = input.charAt(i + 1);
                        if (next == '\\' || next == '"') {
                            // \\ → \ and \" → "
                            current.append(next);
                            i += 2;
                        } else {
                            // backslash before other chars → keep backslash literally
                            current.append(dc);
                            i++;
                        }
                    } else {
                        current.append(dc);
                        i++;
                    }
                }
                i++; // skip closing quote

            } else if (c == ' ' || c == '\t') {
                // Whitespace outside quotes — token separator
                if (current.length() > 0) {
                    tokens.add(current.toString());
                    current = new StringBuilder();
                }
                i++;

            } else {
                // Normal character
                current.append(c);
                i++;
            }
        }

        // Add last token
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