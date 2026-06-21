import java.util.Scanner;
import java.util.Set;
import java.util.List;
import java.util.ArrayList;
import java.io.File;

public class Main {
    // Track current directory ourselves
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

            String input = scanner.nextLine().trim();
            if (input.isEmpty()) continue;

            String[] parts = input.split("\\s+");
            String cmd = parts[0];

            // EXIT
            if (cmd.equals("exit")) {
                break;

                // ECHO
            } else if (cmd.equals("echo")) {
                if (parts.length > 1) {
                    System.out.println(input.substring(5).trim());
                } else {
                    System.out.println();
                }

                // TYPE
            } else if (cmd.equals("type")) {
                if (parts.length < 2) {
                    System.out.println("type: missing argument");
                    continue;
                }
                String typeCmd = parts[1];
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
                if (parts.length < 2) {
                    continue;
                }

                String path = parts[1];

                // Handle ~ (home directory)
                if (path.equals("~")) {
                    path = System.getenv("HOME");
                }

                File dir = new File(path);

                // If not absolute, resolve relative to currentDir
                if (!dir.isAbsolute()) {
                    dir = new File(currentDir, path);
                }

                if (dir.exists() && dir.isDirectory()) {
                    currentDir = dir.getCanonicalPath();
                } else {
                    System.out.println("cd: " + parts[1] + ": No such file or directory");
                }

                // EXTERNAL COMMANDS
            } else {
                String foundPath = findInPath(cmd);
                if (foundPath != null) {
                    List<String> command = new ArrayList<>();
                    command.add(cmd);
                    for (int i = 1; i < parts.length; i++) {
                        command.add(parts[i]);
                    }
                    ProcessBuilder pb = new ProcessBuilder(command);
                    pb.inheritIO();
                    pb.directory(new File(currentDir)); // run in current dir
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

    // Helper: find command full path in PATH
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