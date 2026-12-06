# redu sandbox SDK for Java

Start isolated sandboxes on [redu.cloud](https://redu.cloud) and run commands in them: files, background commands,
pause and resume, snapshots and forks. Java 17 or later. It uses `java.net.http.HttpClient` and Jackson
(`jackson-databind`), nothing else.

From Maven Central: `cloud.redu:redu-sandbox-sdk:0.1.1`, package `cloud.redu.sandbox`. With Maven:

```xml
<dependency>
  <groupId>cloud.redu</groupId>
  <artifactId>redu-sandbox-sdk</artifactId>
  <version>0.1.1</version>
</dependency>
```

With Gradle:

```kotlin
implementation("cloud.redu:redu-sandbox-sdk:0.1.1")
```

## Quick start

```java
ReduClient client = ReduClient.builder().build(); // reads REDU_API_KEY
Sandboxes sandboxes = client.sandboxes();

Sandbox sb = sandboxes.create(CreateSandboxInput.of("ubuntu-node"));
try {
    ExecOutcome out = sandboxes.exec(sb.id(), ExecInput.command("echo hello"));
    System.out.println(out.exitCode() + " " + out.stdout());

    sandboxes.writeFile(sb.id(), "/tmp/note.txt", "hi".getBytes(StandardCharsets.UTF_8));
    System.out.println(new String(sandboxes.readFile(sb.id(), "/tmp/note.txt"), StandardCharsets.UTF_8));
} finally {
    sandboxes.delete(sb.id());
}
```

## API key

Create a key in the redu console with the scope `sandbox:*` (or just the `sandbox:<action>` scopes you need) and set
`REDU_API_KEY`, or pass `ReduClient.builder().apiKey(key)`. A full-access `*` key does not include sandboxes. An
account that sandboxes are not open to gets `403 sandboxes_not_available`.

## What it covers

| Area | Methods |
|---|---|
| Sandboxes | `create`, `get`, `list`, `delete`, `templates`, `limits`, `extend`, `resize` |
| Commands | `exec` (waits for the result), `startCommand`, `followCommand`, `waitForCommand`, `stopCommand` |
| Files | `writeFile`, `readFile`, `readFileRange`, `readLargeFile` |
| Pause and resume | `pause`, `resume`, `suspend`, `setLifecycle` (pause by itself when idle) |
| Snapshots and forks | `takeSnapshot`, `listSnapshots`, `deleteSnapshot`, `fork` |
| Network | `changeEgress`, `addPublicName`, `removePublicName`, `egressLog` |
| Access | `setSecrets`, `openTerminal`, `openSsh`, `addSshKey` |
| Audit and templates | `auditLog`, `readAuditLog`, `buildTemplate`, `deleteTemplate` |

These are methods of `client.sandboxes()`. `CreateSandboxInput` also takes a size (`vcpus`, `memoryMb`, `diskGb`), one
of your private networks (`networkId`), egress rules, secrets bound to hosts, a spend cap (`maxSpend`) and a lifetime
(`timeoutS`).

## Errors

Every refusal is a `ReduException` with `status()`, `code()` (redu's stable code, such as `sandbox_not_found`),
`reduMessage()` and `hint()`. A command's error also says whether it `ran()`: `Ran.NO` is safe to send again; after
`Ran.YES` or `Ran.UNKNOWN`, check its effects first. A `429` is sent again by itself after its Retry-After.

## Options

```java
ReduClient client = ReduClient.builder()
        .apiKey(key)                              // default: REDU_API_KEY
        .baseUrl("https://console.redu.cloud")    // default: REDU_API_BASE, else this
        .requestTimeout(Duration.ofSeconds(120))
        .maxRateLimitRetries(2)
        .build();
```

The default `HttpClient` keeps its connections to the API between calls; pass your own with `httpClient(...)`.

## More

- [Reference](https://github.com/redu-cloud/redu-sandbox-sdk-java/blob/main/docs/reference.md): every method, option and error code, with examples
- [Sandboxes on redu](https://docs.redu.cloud/Services/sandboxes)

License: Apache-2.0. Copyright 2026 REDU CLOUD LTD.
