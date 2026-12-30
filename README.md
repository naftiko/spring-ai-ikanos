# Spring AI Ikanos

Run the tools of a declarative [Ikanos](https://github.com/naftiko/ikanos) capability **inside** a Spring AI application.

Every tool declared in a capability's `exposes: type: mcp` block becomes a Spring AI `ToolCallback` that executes in the same JVM. No MCP server is started, no port is bound and no second process runs. The same YAML can still be served as a remote MCP server; choosing between the two is a deployment decision, not a rewrite.

> **Status: proof of concept (phase 3).** Core bridge, approval gate, Boot auto-configuration, starter and example. See the [design](#design).

## When to use it

| Agent and tools share... | Use |
|---|---|
| Team, release cadence, deployment unit | **In-JVM** — this project |
| Nothing (tools are shared or owned by another team) | **Remote MCP** — an Ikanos MCP server, called through Spring AI's modern MCP client (see [Remote posture](#remote-posture)) |

## Quick start (Spring Boot)

```xml
<dependency>
    <groupId>org.springaicommunity</groupId>
    <artifactId>spring-ai-starter-ikanos</artifactId>
    <version>0.1.0-SNAPSHOT</version>
</dependency>
```

```yaml
spring:
  ai:
    ikanos:
      capabilities:
        - classpath:capabilities/*.yml
```

```java
@Bean
ChatClient chatClient(ChatClient.Builder builder, IkanosToolCallbackProvider ikanosTools) {
    return builder.defaultTools(ikanosTools).build();
}
```

The tools are deliberately **not** added to every `ChatClient`: attach them where you want them, with `defaultTools(...)` or per request with `.tools(...)`. A complete application is in [`examples/fleet`](examples/fleet).

### Properties

| Property | Default | Meaning |
|---|---|---|
| `spring.ai.ikanos.enabled` | `true` | Master switch |
| `spring.ai.ikanos.capabilities` | — (required) | Capability YAML locations; Spring resource patterns allowed |
| `spring.ai.ikanos.expose` | all `type: mcp` exposes | Restrict to these MCP expose namespaces |
| `spring.ai.ikanos.tool-name-prefix` | none | Prefix for tool names shown to the model (the engine always gets the original name) |
| `spring.ai.ikanos.telemetry` | `false` | Ikanos' own OpenTelemetry tracing and metrics |
| `spring.ai.ikanos.approval.mode` | `require-handler` | How tools that may be destructive are gated: `require-handler`, `deny-destructive` or `none` (see [Approval gate](#approval-gate)) |

Startup fails fast when no capability is configured, a location matches nothing, an `expose` namespace does not exist, two tools end up with the same name, or a tool that may be destructive has no approval handler.

Use `file:` locations when a capability uses relative `import`s: resources inside a jar are parsed from their stream and cannot resolve relative paths.

## Usage without Boot (core module)

```java
Capability capability = Capability.builder()
        .loadFromClasspath("/capabilities/fleet.yml")
        .telemetry(false)          // Spring AI already observes tool calls
        .build();                  // builds, never starts the MCP server

IkanosCapabilityLifecycle lifecycle = new IkanosCapabilityLifecycle(List.of(capability)); // a SmartLifecycle bean in Spring
IkanosToolCallbackProvider tools = IkanosToolCallbackProvider.builder()
        .capabilities(capability)
        .approvalHandler(request -> ToolApprovalDecision.approve()) // see Approval gate
        .build();

String answer = chatClient.prompt()
        .user("Which ships are active?")
        .tools(tools)
        .call()
        .content();
```

`IkanosCapabilityLifecycle` starts the capability's outbound HTTP clients and stops them on shutdown. It never touches server adapters. Its `close()` also releases each capability's durability store (such as the H2 file of the `local` mode): Spring calls it when the context closes, and without Spring you call it yourself.

## Behaviour

- **Tool definitions** come from `McpToolUtils.createToolDefinition`, and successful results are serialized like `SyncMcpToolCallback` does, so a tool looks the same to the model in-JVM or over MCP.
- **`isError` results** become a `ToolExecutionException` with the capability-authored content.
- **Engine exceptions** are logged (through `System.Logger`, logger `io.ikanos.embedded.EmbeddedTool`; Spring Boot forwards it to your logging backend) and replaced by a generic `Tool '<name>' failed` message, so upstream URLs or configuration never reach the model.
- **Duplicate tool names** across capabilities fail fast. Use `exposeNamespaces(...)` or `toolNamePrefix(...)`.
- **App-only tools** (MCP Apps, `ui.visibility` without `model`) are not offered to the model: MCP Apps forbids it, and no app runs in the JVM.
- MCP `ToolAnnotations` (`readOnlyHint`, `destructiveHint`, ...) are available via `IkanosToolCallback.getToolAnnotations()`.
- **Shared with the other Ikanos bridges.** Loading, the client lifecycle, the tool catalog, tool invocation and the error handling above are `io.ikanos:ikanos-embedded`'s, so any bridge built on it (a LangChain4j one is planned) behaves the same; this module adapts them to Spring AI. Bridges run the conformance cases of `ikanos-embedded-tck` (`SpringAiBridgeConformanceTests` here).

## Approval gate

Tools that may be destructive are reviewed by a `ToolApprovalHandler` before they run. Which tools are gated follows the MCP `ToolAnnotations` defaults (`readOnlyHint` false, `destructiveHint` true): every tool is gated **unless** its capability declares `hints: readOnly: true` or `hints: destructive: false`. A tool with no `hints` at all is gated.

```java
@Bean
ToolApprovalHandler toolApprovalHandler() {
    return request -> isAllowed(request.toolName(), request.input(), request.toolContext())
            ? ToolApprovalDecision.approve()
            : ToolApprovalDecision.deny("needs a change ticket");
}
```

| `spring.ai.ikanos.approval.mode` | Without a handler bean | With a handler bean |
|---|---|---|
| `require-handler` (default) | **Startup fails**, naming the tools | Handler reviews each call |
| `deny-destructive` | Every call denied | Handler ignored; every call denied |
| `none` | No gate (logged at `WARN`) | No gate |

- A denial is **returned to the model** as the tool result (`Denied: <reason>`), so it can explain or try another path. A handler that throws becomes a `ToolExecutionException`; the tool does not run.
- The gate is a `ToolCallback` decorator, not a `ToolAdvisor`, so it composes with `ToolSearchToolCallingAdvisor` (`DefaultChatClient` allows only one `ToolAdvisor`).
- It runs synchronously on the tool-calling thread. A handler that waits for a human blocks that thread.
- Hints are authored by the capability. The gate enforces the declared classification; it does not infer one. Tools derived from flows via `ref` are gated unless they declare `readOnly` or `destructive: false`.
- The `spring-ai-ikanos-approval` module does not depend on the engine: its only Ikanos dependency is `io.ikanos:ikanos-tool-approval`, which has no dependencies and holds the gating rule and the denial text shared with the other bridges. Any `ToolCallback` implementing `ToolAnnotationsAware` can be gated with `ToolApprovalGate` or `ApprovalGatedToolCallbackProvider`.
- **Remote MCP tools.** `McpToolAnnotations.adaptAll(...)` makes any callback that exposes its MCP tool annotations through `getToolAnnotations()` (or its whole `McpSchema.Tool` through `getTool()`) gateable. Spring AI's classic `SyncMcpToolCallback`/`AsyncMcpToolCallback` do not expose them yet; we propose adding `getToolAnnotations()` upstream. `adaptAll(...)` leaves callbacks without them as they are, so they are not gated. Spring AI's modern callbacks (`SyncModernMcpToolCallback`/`AsyncModernMcpToolCallback`) expose neither, so read their server's annotations from its `tools/list` with `ModernMcpToolAnnotations` and apply them with `McpToolAnnotations.annotateAll(...)` (`client` and `remote` are from [Remote posture](#remote-posture)):

  ```java
  List<ToolCallback> gated = ToolApprovalGate.apply(
          McpToolAnnotations.annotateAll(List.of(remote.getToolCallbacks()), ModernMcpToolAnnotations.byToolName(client)),
          ToolApprovalMode.REQUIRE_HANDLER, handler);
  ```

  `annotateAll` makes every callback gateable. Pass only the callbacks of the server the annotations were read from: a callback from another server whose name is in the map would take that server's hints and could run ungated. A callback whose name is not in the map is treated as declaring none, so it is gated. `byToolName(client)` keys the annotations by the server's tool names, as `noPrefix()` exposes them; with another prefix generator, pass the same naming: `byToolName(client, tool -> prefixGenerator.prefixedToolName(connectionInfo, tool))`, where `prefixGenerator` is the generator given to `toolNamePrefixGenerator(...)` and `connectionInfo` the `McpModernConnectionInfo` given to the connection. The gate trusts what the server declares. The annotations are read when you call `byToolName`: re-read them whenever you re-read the callbacks, since a map read once only covers the tools as they were then. Two tools whose names map to the same callback name get no annotations, so that callback is gated.

## Remote posture

From `ikanos-engine` `1.0.0-beta11`, an Ikanos MCP server speaks MCP `2026-07-28` (stateless, no `initialize`) and also accepts the `initialize` handshake of earlier clients at `2025-11-25`, so both of Spring AI's MCP clients connect. The recommended one is the client for `2026-07-28` that Spring AI `2.1.0` ships with MCP Java SDK `2.2.0` (`io.modelcontextprotocol.modern`), wrapped by Spring AI's `SyncModernMcpToolCallbackProvider`:

```java
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import org.springframework.ai.mcp.modern.client.McpModernConnectionInfo;
import org.springframework.ai.mcp.modern.client.McpModernToolNamePrefixGenerator;
import org.springframework.ai.mcp.modern.client.SyncModernMcpConnection;
import org.springframework.ai.mcp.modern.client.SyncModernMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallbackProvider;

McpSchema.Implementation clientInfo = McpSchema.Implementation.builder("my-app", "1.0.0").build();
McpSyncClient client = McpClient.sync(HttpClientMcpTransport.builder("http://localhost:3001/mcp").build())
        .clientInfo(clientInfo)
        .build();
ToolCallbackProvider remote = SyncModernMcpToolCallbackProvider.builder()
        .connection(SyncModernMcpConnection.shared(new McpModernConnectionInfo("fleet", clientInfo), client))
        .toolNamePrefixGenerator(McpModernToolNamePrefixGenerator.noPrefix())
        .build();
```

The imports matter: `McpSchema`, `McpClient` and `McpSyncClient` also exist in the classic SDK packages, which speak `2025-11-25`. Port `3001` is the MCP expose declared in [`examples/fleet`](examples/fleet)'s capability: serve that file with Ikanos to try it (the example itself only bridges it in-JVM).

- `ModernMcpClientIntegrationTests` checks that the tool definitions and outputs are identical to the in-JVM bridge's.
- **Classic client.** Spring AI's classic MCP client (`SyncMcpToolCallback`, `AsyncMcpToolCallback`) connects too, through the `2025-11-25` handshake; `PostureParityIntegrationTests` checks its tool definitions and outputs the same way.
- **Tool names.** By default, Spring AI prefixes each tool name with the connection name and normalizes it: `list-ships` becomes `fleet_list_ships`. `noPrefix()` keeps the server's names, as the in-JVM bridge exposes them; tool names must then be unique across connections.
- **Approval.** These callbacks expose no annotations, so `adaptAll(...)` leaves them ungated, including tools the server marks destructive. Gate them with `ModernMcpToolAnnotations` and `annotateAll(...)`, see [Approval gate](#approval-gate). Alternatively, a tool filter keeps only the tools the server marks read-only:

  ```java
  .toolFilter((info, tool) -> tool.annotations() != null && Boolean.TRUE.equals(tool.annotations().readOnlyHint()))
  ```
- Connecting through `spring-ai-starter-mcp-client`'s auto-configuration (`McpClientModernAutoConfiguration`) is not tested here.

## Known limits

- **Flat input schemas.** Ikanos input parameters carry a type and description only (no nested objects, `enum` or `format`).
- **`ToolContext` is not propagated** to the engine yet.
- **Bindings resolve from environment variables** at capability construction, not from the Spring `Environment`.
- **Classpath weight.** `ikanos-engine` `1.0.0-beta11` brings Restlet `3.0.0-m4` (a milestone, Jetty 12) and uses Jackson 3 like Spring Boot 4. A residual Jackson 2 remains for the engine's swagger-parser, Avro and json-structure dependencies; it lives in a different package and does not conflict. No server starts, and `opentelemetry-sdk` is not needed.
- **Remote posture.** Spring AI's modern MCP client is the recommended way to connect, see [Remote posture](#remote-posture). Gate its tools with `ModernMcpToolAnnotations` (see [Approval gate](#approval-gate)).

## Requirements

Java 25+, Spring AI `2.1.x`, Spring Boot `4.2`, `io.ikanos:ikanos-engine`, `ikanos-embedded` and `ikanos-tool-approval` `1.0.0-beta11` or later (the first release with the last two), MCP Java SDK (`io.modelcontextprotocol.sdk:mcp-core`) `2.2.0` or a later `2.x`. The build enforces a single `mcp-core` on the classpath, in that range.

`mvn verify` builds against the Ikanos `1.0.0-beta11` artifacts from Maven Central.

To build against the engine's `main` branch, install it under any snapshot version and pass that version:

```shell
git clone https://github.com/naftiko/ikanos && cd ikanos
mvn install -pl modules/ikanos-engine,modules/ikanos-embedded,modules/ikanos-embedded-tck -am -DskipTests -Djacoco.skip=true -Drevision=0.0.0-engine-next-SNAPSHOT
```

Then `mvn verify -Dikanos.version=0.0.0-engine-next-SNAPSHOT` here.

## Design

The design, roadmap and the planned Spring AI Community proposal live in the Naftiko design document *Spring AI Ikanos* (phases 1–6).

## Commercial relationship

Naftiko develops the Ikanos engine (Apache 2.0) and offers commercial products and services around it. This project is Apache 2.0 and does not require any commercial component.

## License

[Apache License 2.0](LICENSE)
