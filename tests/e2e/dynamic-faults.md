# Dynamic command fault probe

Run only on a disposable Linux CI worker with a local Fabric 26.1 development
server. The probe suspends the Minecraft tick thread via loopback JDWP. It uses
RCON to execute commands and inspect a temporary scoreboard. Never expose JDWP
or RCON to an untrusted network. Do not run against a production server.

The script requires a clean `fabric/fabric-26.1/run` directory, Java 25 with
`jdk.jdi`, Node with the existing `tests/e2e` dependencies, Bash, and `setsid`.
It refuses to overwrite an existing run directory. The directory and log remain
for inspection after the process group is stopped.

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
  run: bash tests/e2e/run-dynamic-faults.sh
```

Use the same Java 25, Maven local candidate, Gradle init configuration and
dependency selection as the compatibility job. The launcher passes JDWP only to
the `runServer` JavaExec task. An incompatible task type is a hard failure.
Upload `fabric/fabric-26.1/run/fault-server.log` on failure for diagnosis.

The probe requires a 503 with a timeout diagnostic after at least 4.5 seconds
for both registration and unregistration. After resuming the tick thread it
repeatedly checks actual command execution for seven seconds. It also verifies
successful registration as a positive control. It disconnects the owning
client while the tick thread is suspended, requires a timeout diagnostic in
the server log, and checks execution after resumption before connecting an
independent client for the 404. Any missing prerequisite or
unexpected response fails the run.

The post-resume checks observe the command table at RCON sampling times.
They can detect a stale node that remains executable, but cannot prove that
no transient stale commit occurred between samples. Proving that stronger
property requires platform-level instrumentation or a deterministic
integration test at the commit boundary.
