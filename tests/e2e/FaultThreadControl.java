import com.sun.jdi.Bootstrap;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** Local test helper. Suspend only the Minecraft tick thread, with a hard release deadline. */
class FaultThreadControl {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Expected JDWP port");
        AttachingConnector connector = Bootstrap.virtualMachineManager().attachingConnectors().stream()
                .filter(c -> c.name().equals("com.sun.jdi.SocketAttach")).findFirst().orElseThrow();
        Map<String, Connector.Argument> options = connector.defaultArguments();
        options.get("hostname").setValue("127.0.0.1");
        options.get("port").setValue(args[0]);
        VirtualMachine vm = connector.attach(options);
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
        ThreadReference suspended = null;
        try {
            List<ThreadReference> matches = vm.allThreads().stream()
                    .filter(t -> t.name().equals("Server thread")).toList();
            if (matches.size() != 1) throw new IllegalStateException("Expected one Server thread, got " + matches.size());
            ThreadReference target = matches.get(0);
            BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
            System.out.println("READY");
            String command;
            while ((command = input.readLine()) != null) {
                if (command.equals("SUSPEND") && suspended == null) {
                    target.suspend();
                    suspended = target;
                    watchdog.schedule(() -> {
                        // Disposing the debugger resumes every thread it suspended.
                        try { vm.dispose(); } catch (RuntimeException ignored) { }
                    }, 18, TimeUnit.SECONDS);
                    System.out.println("SUSPENDED");
                } else if (command.equals("RESUME") && suspended != null) {
                    suspended.resume();
                    suspended = null;
                    System.out.println("RESUMED");
                    // One suspension per debugger connection avoids stale watchdogs.
                    break;
                } else throw new IllegalStateException("Unexpected command: " + command);
            }
        } finally {
            watchdog.shutdownNow();
            if (suspended != null) {
                try { suspended.resume(); } catch (RuntimeException ignored) { }
            }
            try { vm.dispose(); } catch (RuntimeException ignored) { }
        }
    }
}
