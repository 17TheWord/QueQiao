# Dynamic command fault probe

Run only on a disposable Linux CI worker with a local development server.
Fabric 26.1 and 26.3 suspend the Minecraft tick thread via loopback JDWP and
use RCON to execute commands and inspect a temporary scoreboard. Paper 26.3
uses RCON command replies without JDWP. Never expose JDWP or RCON to an
untrusted network. Do not run against a production server.

The script requires a clean target `run` directory, Java 25 with
`jdk.jdi`, Node with the existing `tests/e2e` dependencies, Bash, and `setsid`.
It refuses to overwrite an existing run directory. The directory and log remain
for inspection after the process group is stopped. Select a target with
`bash tests/e2e/run-dynamic-faults.sh fabric/fabric-26.3` or
`bash tests/e2e/run-dynamic-faults.sh paper/paper-26.3`. The default is
`fabric/fabric-26.1`. The legacy integration job uses the same pinned probe
files with `fabric/fabric-1.21.11` and Java 21.

After the candidate artifact has been downloaded and selected exactly as in
`core-081.yml`, and after `bash init.sh`, run the following in a separate CI
job or after the build step for the Fabric 26.1 matrix entry.

```yaml
- uses: actions/setup-node@v4
  with:
    node-version: '22'
- name: Install probe dependencies
  working-directory: tests/e2e
  run: npm ci --no-audit --no-fund
- name: Real server dynamic command fault probe
  timeout-minutes: 20
  run: bash tests/e2e/run-dynamic-faults.sh fabric/fabric-26.1
```

Use the target's Java version, Maven local candidate, Gradle init configuration and
dependency selection as the compatibility job. The launcher passes JDWP only to
the `runServer` JavaExec task. An incompatible task type is a hard failure.
Upload the selected target's `run/fault-server.log` on failure for diagnosis.

The Fabric probe requires a 503 with a timeout diagnostic after at least 4.5 seconds
for both registration and unregistration. After resuming the tick thread it
repeatedly checks actual command execution for seven seconds. It also verifies
successful registration as a positive control. It disconnects the owning
client while the tick thread is suspended, requires a timeout diagnostic in
the server log, and checks execution after resumption before connecting an
independent client for the 404. Any missing prerequisite or
unexpected response fails the run. It also checks WORD, STRING and literal
parsing through real command execution.

Paper synchronizes an in-memory snapshot directly and has no tick-thread
commit timeout to trigger. Its probe checks the actual RCON replies for an
invalid dynamic invocation and root help after unregister or disconnect,
checks a valid invocation produces no error reply, and verifies the disconnected
definition returns 404 through a new WebSocket connection. The reply checks
must succeed on the target server. They do not establish Fabric-style timeout
or delayed-commit behavior.

The post-resume checks observe the command table at RCON sampling times.
They can detect a stale node that remains executable, but cannot prove that
no transient stale commit occurred between samples. Proving that stronger
property requires platform-level instrumentation or a deterministic
integration test at the commit boundary.

## Persistence failure

The launcher exposes only the fresh local server's `custom-commands.json`
path to the probe. A nonempty directory at that path forces an atomic write
failure without changing filesystem permissions. The probe requires 503 with
the persistence diagnostic when registering and unregistering persistent
commands. RCON verifies the effective command state over repeated samples.
The original committed file is moved aside and restored for the failed
unregister case. Successful retries verify the JSON on disk. The server
must be disposable because the probe intentionally creates a filesystem fault.

Core-level reconciliation tests cover additional failure and retry cases.
The real Fabric tests below inject partial insertion failure and shutdown at
specific platform commit boundaries. Other platforms currently rely on the
Core-level tests and their own available real-server probes for these two cases.

## Runtime shutdown at a pending commit

The compatibility jobs set `QQ_FAULT_FULL_LIFECYCLE=1` on Fabric 26.1 and
1.21.11 to append partial-apply and shutdown tests to the existing lifecycle
probe. A dedicated run can also use the same loopback JDWP launcher with
`QQ_FAULT_SHUTDOWN_ONLY=1` and `QQ_FAULT_PARTIAL_APPLY=1`. It registers one control command, sets a
server-thread breakpoint at the dynamic bridge's actual `applyIfCurrent`
entry, then registers a second command via WebSocket. At the breakpoint the
probe invokes Runtime shutdown on the suspended server thread, checks the
STOPPED state and the recorded shutdown failures, and releases the original
in-flight commit. Native Minecraft RCON must remain available, with both
commands failing to execute over repeated samples. This keeps the game
server alive for inspection and exercises the same Runtime shutdown method as
the Fabric server stopping callback. Run only in an isolated disposable server.

### Partial platform application

The disposable Fabric server first injects a failure at Brigadier's real `addChild` entry.
The helper registers two prior commands, verifies removal of the first old
node, lets the first replacement be inserted, and then replaces the second
insertion argument with null. It confirms the first replacement exists
before injecting the fault. The bridge must report 503, and real RCON
execution must recover both previous commands while the failed command remains absent.
The first post-failure observations happen before any further WebSocket
request, so they demonstrate automatic reconciliation. The helper fails if
the loaded Brigadier class does not expose the method argument through JDI.
