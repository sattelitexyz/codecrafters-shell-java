import java.util.Scanner;
import java.util.Set;
import java.util.List;
import java.util.ArrayList;
import java.io.File;

public class Main {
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
            String[] parts = input.split("\\s+"); // split by spaces
            String cmd = parts[0];

            if (input.equals("exit") || input.equals("exit 0")) {
                break;

            } else if (cmd.equals("echo")) {
                System.out.println(input.substring(5));

            } else if (cmd.equals("type")) {
                String typeCmd = parts.length > 1 ? parts[1] : "";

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

            } else {
                // Try to run as external program
                String foundPath = findInPath(cmd);
                if (foundPath != null) {
                    List<String> command = new ArrayList<>();
                    command.add(foundPath);
                    for (int i = 1; i < parts.length; i++) {
                        command.add(parts[i]);
                    }
                    ProcessBuilder pb = new ProcessBuilder(command);
                    pb.inheritIO(); // shows output directly in shell
                    Process process = pb.start();
                    process.waitFor();
                } else {
                    System.out.println(cmd + ": command not found");
                }
            }
        }
    }

    // Helper method to find command in PATH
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