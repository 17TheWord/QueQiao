import com.sun.jdi.Bootstrap;
import com.sun.jdi.BooleanValue;
import com.sun.jdi.Method;
import com.sun.jdi.LocalVariable;
import com.sun.jdi.StackFrame;
import com.sun.jdi.ObjectReference;
import com.sun.jdi.ReferenceType;
import com.sun.jdi.StringReference;
import com.sun.jdi.ThreadReference;
import com.sun.jdi.VirtualMachine;
import com.sun.jdi.connect.AttachingConnector;
import com.sun.jdi.connect.Connector;
import com.sun.jdi.event.BreakpointEvent;
import com.sun.jdi.event.EventSet;
import com.sun.jdi.request.BreakpointRequest;
import com.sun.jdi.request.EventRequest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Disposable server only. Stop the actual Runtime on the server thread exactly
 * before an in-flight dynamic command projection attempts to commit.
 */
class StopOnCommit {
    private static ReferenceType uniqueClass(VirtualMachine vm, String name) {
        List<ReferenceType> types = vm.classesByName(name);
        if (types.size() != 1) throw new IllegalStateException("Expected one loaded class: " + name);
        return types.get(0);
    }

    private static Method uniqueMethod(ReferenceType type, String name) {
        List<Method> methods = type.methodsByName(name);
        if (methods.size() != 1) throw new IllegalStateException("Expected one method: " + name);
        return methods.get(0);
    }

    private static ObjectReference invoke(ObjectReference object, ThreadReference thread,
                                          String name) throws Exception {
        Method method = uniqueMethod(object.referenceType(), name);
        return (ObjectReference) object.invokeMethod(thread, method, List.of(),
                ObjectReference.INVOKE_SINGLE_THREADED);
    }

    public static void main(String[] args) throws Exception {
        boolean partialFailure = args.length == 3 && "partial".equals(args[1]);
        if (args.length != 1 && !partialFailure) {
            throw new IllegalArgumentException("Expected JDWP port, optionally partial and old command name");
        }
        AttachingConnector connector = Bootstrap.virtualMachineManager().attachingConnectors().stream()
                .filter(c -> c.name().equals("com.sun.jdi.SocketAttach")).findFirst().orElseThrow();
        Map<String, Connector.Argument> options = connector.defaultArguments();
        options.get("hostname").setValue("127.0.0.1");
        options.get("port").setValue(args[0]);
        VirtualMachine vm = connector.attach(options);
        ScheduledExecutorService watchdog = Executors.newSingleThreadScheduledExecutor();
        try {
            watchdog.schedule(() -> {
                try {
                    vm.suspend();
                    for (ThreadReference thread : vm.allThreads()) {
                        String name = thread.name();
                        if (!name.equals("Server thread") && !name.contains("WebSocket")
                                && !name.contains("QueQiao")) continue;
                        System.err.println("Shutdown timeout thread: " + name + " status=" + thread.status());
                        try {
                            ObjectReference monitor = thread.currentContendedMonitor();
                            if (monitor != null) {
                                ThreadReference owner = monitor.owningThread();
                                System.err.println("  contended " + monitor.referenceType().name()
                                        + " owned by " + (owner == null ? "unknown" : owner.name()));
                            }
                            for (StackFrame frame : thread.frames()) {
                                System.err.println("  at " + frame.location().declaringType().name()
                                        + "." + frame.location().method().name() + ":" + frame.location().lineNumber());
                            }
                        } catch (Exception error) {
                            System.err.println("  thread inspection failed: " + error);
                        }
                    }
                } catch (RuntimeException error) {
                    System.err.println("Shutdown timeout diagnosis failed: " + error);
                } finally {
                    try { vm.resume(); } catch (RuntimeException ignored) { }
                    try { vm.dispose(); } catch (RuntimeException ignored) { }
                }
            }, 30, TimeUnit.SECONDS);
            List<ThreadReference> threads = vm.allThreads().stream()
                    .filter(t -> t.name().equals("Server thread")).toList();
            if (threads.size() != 1) throw new IllegalStateException("Expected one Server thread");
            ThreadReference tick = threads.get(0);
            ReferenceType bridge = uniqueClass(vm, "com.github.theword.queqiao.command.DynamicCommandBridge");
            ReferenceType runtimeClass = uniqueClass(vm, "io.github.theword.queqiao.core.runtime.QueQiaoRuntime");
            List<ObjectReference> runtimes = runtimeClass.instances(2);
            if (runtimes.size() != 1) throw new IllegalStateException("Expected one Runtime");
            ObjectReference runtime = runtimes.get(0);
            ReferenceType commandNode = uniqueClass(vm, "com.mojang.brigadier.tree.CommandNode");
            ObjectReference root = null;
            if (partialFailure) {
                List<ObjectReference> bridges = bridge.instances(2);
                if (bridges.size() != 1) throw new IllegalStateException("Expected one dynamic bridge");
                root = (ObjectReference) bridges.get(0).getValue(bridge.fieldByName("rootNode"));
            }
            Method target = partialFailure ? uniqueMethod(commandNode, "addChild")
                    : uniqueMethod(bridge, "applyIfCurrent");
            BreakpointRequest breakpoint = vm.eventRequestManager().createBreakpointRequest(target.location());
            breakpoint.addThreadFilter(tick);
            breakpoint.setSuspendPolicy(EventRequest.SUSPEND_EVENT_THREAD);
            breakpoint.enable();
            System.out.println("READY");

            boolean firstInsertionObserved = false;
            while (true) {
                EventSet events = vm.eventQueue().remove(20000);
                if (events == null) throw new IllegalStateException("No platform commit reached the breakpoint");
                try {
                    BreakpointEvent event = events.stream()
                            .filter(e -> e instanceof BreakpointEvent && e.request().equals(breakpoint))
                            .map(e -> (BreakpointEvent) e).findFirst().orElseThrow();
                    if (partialFailure) {
                        // Ignore normal Brigadier builder activity. Only the real dynamic
                        // root can demonstrate that the old command was removed.
                        if (!root.equals(event.thread().frame(0).thisObject())) continue;
                        ObjectReference previous = (ObjectReference) root.invokeMethod(
                                event.thread(), uniqueMethod(commandNode, "getChild"),
                                List.of(vm.mirrorOf(args[2])), ObjectReference.INVOKE_SINGLE_THREADED);
                        if (!firstInsertionObserved) {
                            if (previous != null) throw new IllegalStateException("Previous node was not removed");
                            firstInsertionObserved = true;
                            continue;
                        }
                        breakpoint.disable();
                        if (previous == null) throw new IllegalStateException("First replacement was not inserted");
                        StackFrame frame = event.thread().frame(0);
                        LocalVariable node = frame.visibleVariableByName("node");
                        if (node == null || !node.isArgument()) {
                            throw new IllegalStateException("Brigadier addChild argument not available");
                        }
                        // addChild(null) fails at the real insertion boundary, after
                        // removal and one successful insertion, before installation is complete.
                        frame.setValue(node, null);
                        System.out.println("PARTIAL_FAILURE_INJECTED");
                    } else {
                        breakpoint.disable();
                        System.out.println("COMMIT_PENDING");
                        runtime.invokeMethod(event.thread(), uniqueMethod(runtimeClass, "shutdown"),
                                List.of(), ObjectReference.INVOKE_SINGLE_THREADED);
                        ObjectReference state = invoke(runtime, event.thread(), "getState");
                        String stateName = ((StringReference) state.getValue(
                                state.referenceType().fieldByName("name"))).value();
                        if (!"STOPPED".equals(stateName)) throw new IllegalStateException("Runtime state: " + stateName);
                        ObjectReference failures = invoke(runtime, event.thread(), "getShutdownFailures");
                        Method isEmpty = failures.referenceType().allMethods().stream()
                                .filter(m -> m.name().equals("isEmpty") && m.signature().equals("()Z"))
                                .findFirst().orElseThrow();
                        BooleanValue clean = (BooleanValue) failures.invokeMethod(event.thread(), isEmpty, List.of(),
                                ObjectReference.INVOKE_SINGLE_THREADED);
                        if (!clean.value()) throw new IllegalStateException("Runtime reported shutdown failures");
                        System.out.println("STOPPED");
                    }
                    break;
                } finally {
                    events.resume();
                }
            }
        } finally {
            watchdog.shutdownNow();
            try { vm.dispose(); } catch (RuntimeException ignored) { }
        }
    }
}
