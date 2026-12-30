# Spring AI Ikanos

Run the tools of a declarative [Ikanos](https://github.com/naftiko/ikanos) capability **inside** a Spring AI application.

Every tool declared in a capability's `exposes: type: mcp` block becomes a Spring AI `ToolCallback` that executes in the same JVM. No MCP server is started, no port is bound and no second process runs. The same YAML can still be served as a remote MCP server; choosing between the two is a deployment decision, not a rewrite.

> **Status: proof of concept (phase 3).** Core bridge, approval gate, Boot auto-configuration, starter and example. See the [design](#design).

## When to use it

| Agent and tools share... | Use |
|---|---|
| Team, release cadence, deployment unit | **In-JVM** — this project |
| Nothing (tools are shared or owned by another team) | **Remote MCP** — an Ikanos MCP server, which Spring AI's MCP client reaches (see [Behaviour](#behaviour)) |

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
| `spring.ai.ikanos.authorization.mode` | `enforce` | Whether a tool's `authorization` requirement is checked against the caller's claims: `enforce` or `none` (see [Authorization](#authorization)) |

Startup fails fast when no capability is configured, a location matches nothing, an `expose` namespace does not exist, two tools end up with the same name, a tool that may be destructive has no approval handler, or a tool needs a caller (an `authorization` requirement, or an MCP adapter that declares `authentication`) and nothing can find the caller's claims.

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

`IkanosCapabilityLifecycle` starts the capability's outbound HTTP clients and stops them on shutdown. It never touches server adapters.

## Behaviour

- **Tool definitions** come from `McpToolUtils.createToolDefinition`, and successful results are serialized like `SyncMcpToolCallback` does, so a tool looks the same to the model in-JVM or over MCP.
- **`isError` results** become a `ToolExecutionException` with the capability-authored content.
- **Engine exceptions** are logged and replaced by a generic `Tool '<name>' failed` message, so upstream URLs or configuration never reach the model.
- **Duplicate tool names** across capabilities fail fast. Use `exposeNamespaces(...)` or `toolNamePrefix(...)`.
- MCP `ToolAnnotations` (`readOnlyHint`, `destructiveHint`, ...) are available via `IkanosToolCallback.getToolAnnotations()`.
- **Remote posture and `spring-ai-starter-mcp-client`.** From `ikanos-engine` `1.0.0-beta11`, an Ikanos MCP server speaks MCP `2026-07-28` (stateless, no `initialize`) and also accepts the `initialize` handshake of earlier clients at `2025-11-25`. Spring AI's MCP client (`SyncMcpToolCallback`, `AsyncMcpToolCallback`, MCP Java SDK `2.x`) therefore connects to an Ikanos server. Tool definitions and outputs are identical in both postures (verified through `SyncMcpToolCallback` in `PostureParityIntegrationTests`).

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
- The `spring-ai-ikanos-approval` module has no Ikanos dependency. Any `ToolCallback` implementing `ToolAnnotationsAware` can be gated with `ToolApprovalGate` or `ApprovalGatedToolCallbackProvider`.
- **Remote MCP tools.** `McpToolAnnotations.adaptAll(...)` makes any callback that exposes its MCP tool annotations through `getToolAnnotations()` (or its whole `McpSchema.Tool` through `getTool()`) gateable. Spring AI's `SyncMcpToolCallback`/`AsyncMcpToolCallback` do not expose them yet; we propose adding `getToolAnnotations()` upstream. Until then, Spring AI MCP tools are passed through ungated:

  ```java
  List<ToolCallback> gated = ToolApprovalGate.apply(
          McpToolAnnotations.adaptAll(List.of(syncMcpToolCallbackProvider.getToolCallbacks())),
          ToolApprovalMode.REQUIRE_HANDLER, handler);
  ```

## Authorization

A capability can declare what the caller must hold to call a tool, with an `authorization` block (scopes, claims) on the tool or its MCP adapter. On a remote Ikanos MCP server, the engine checks it against the validated access token. In-JVM there is no token: the agent and the tools share the process, and the caller that matters is the application's own user, whom the application has already authenticated. The bridge checks the requirement against that user's claims, with the engine's own rules, and passes the claims on, so `{{auth.claims.sub}}` templates work in-JVM too.

```yaml
tools:
  decommission-ship:
    authorization:
      scopes: [fleet.admin]
    call: registry.decommission
consumes:
- namespace: registry
  inputParameters:
    X-User-Id: { in: header, value: "{{auth.claims.sub}}" }
```

An `IkanosCallerClaimsResolver` finds the claims of each call:

- **Spring Security.** With `spring-security-oauth2-resource-server` on the classpath, the auto-configuration provides a `SecurityContextCallerClaimsResolver`: the attributes of the access token the resource server authenticated (a JWT's claims, an opaque token's introspected attributes). The security context is bound to the request thread, which is where a synchronous `ChatClient` call runs its tools.
- **Tool context.** `IkanosCallerClaimsResolver.fromToolContext()` reads a claims map the application passes per request, whatever thread runs the tool: `.toolContext(Map.of(IkanosCallerClaimsResolver.TOOL_CONTEXT_KEY, claims))`. The Spring Security resolver reads it first.
- **Your own.** Define an `IkanosCallerClaimsResolver` bean, or call `callerClaimsResolver(...)` on the builder.

The resolver must return claims the application validated, never anything the model produced: Ikanos does not validate them.

| `spring.ai.ikanos.authorization.mode` | Without a resolver | With a resolver |
|---|---|---|
| `enforce` (default) | **Startup fails**, naming the tools that need a caller | Each call checked; no claims, or claims that fall short, are denied |
| `none` | No check (logged at `WARN`); `{{auth.claims...}}` templates fail closed | No check (logged at `WARN`); claims still reach templates |

- A denial is **returned to the model** as the tool result (`Denied: <reason>`), as the approval gate does, and the tool does not run.
- The requirement is the tool's, else its adapter's, as on a remote server.
- A tool with no requirement needs a caller, with any claims, when its adapter declares `authentication`, since a remote server refuses a call without a validated token; on an adapter without `authentication`, it runs for any caller, even none. `access: anonymous` lets a tool run with no caller.
- A capability with no `authorization` and no exposes `authentication` needs no resolver.
- Requires `ikanos-engine` `1.0.0-beta11` or later, the first release with naftiko/ikanos#1127 (issue naftiko/ikanos#1126).

## Known limits

- **Flat input schemas.** Ikanos input parameters carry a type and description only (no nested objects, `enum` or `format`).
- **`ToolContext` reaches the engine only as caller claims** (see [Authorization](#authorization)); other entries are not passed to the capability.
- **Bindings resolve from environment variables** at capability construction, not from the Spring `Environment`.
- **Classpath weight.** `ikanos-engine` `1.0.0-beta11` brings Restlet `3.0.0-m4` (a milestone, Jetty 12) and uses Jackson 3 like Spring Boot 4. A residual Jackson 2 remains for the engine's swagger-parser, Avro and json-structure dependencies; it lives in a different package and does not conflict. No server starts, and `opentelemetry-sdk` is not needed.

- **Spring Boot 4.1: pin `json-path` `3.0.0`.** From `ikanos-engine` `1.0.0-beta8` (Jackson 3), output mappings need `Jackson3JsonNodeJsonProvider`, which only exists in `json-path` `3.0.0` and later. Spring Boot 4.1 manages `2.10.0`, so every tool with a `mapping:` fails on first call with `NoClassDefFoundError`. Your application must pin it: the `<json-path.version>3.0.0</json-path.version>` property with `spring-boot-starter-parent`, or a direct `com.jayway.jsonpath:json-path:3.0.0` entry in `<dependencyManagement>` when you import the `spring-boot-dependencies` BOM. The starter cannot do it for you: the application's Boot dependency management wins over the starter's.

## Requirements

Java 25+, Spring AI `2.0.x`, Spring Boot `4.0`/`4.1`, `io.ikanos:ikanos-engine` `1.0.0-beta11` or later (embedded caller claims, naftiko/ikanos#1127), MCP Java SDK (`io.modelcontextprotocol.sdk:mcp-core`) `2.2.0` or a later `2.x`. The build enforces a single `mcp-core` on the classpath, in that range.

Spring AI `2.0.x`'s `spring-ai-mcp` brings `mcp-core` `2.1.0`, which lacks the `io.modelcontextprotocol.modern` classes the engine needs. If your application also uses it (for example through `spring-ai-starter-mcp-client`), pin `mcp-core` `2.2.0` in its `<dependencyManagement>`.

`mvn verify` builds against `ikanos-engine` `1.0.0-beta11` from Maven Central.

To build against the engine's `main` branch, install it under any snapshot version and pass that version:

```shell
git clone https://github.com/naftiko/ikanos && cd ikanos
mvn install -pl modules/ikanos-engine -am -DskipTests -Djacoco.skip=true -Drevision=0.0.0-engine-next-SNAPSHOT
```

Then `mvn verify -Dikanos.version=0.0.0-engine-next-SNAPSHOT` here.

## Design

The design, roadmap and the planned Spring AI Community proposal live in the Naftiko design document *Spring AI Ikanos* (phases 1–6).

## Commercial relationship

Naftiko develops the Ikanos engine (Apache 2.0) and offers commercial products and services around it. This project is Apache 2.0 and does not require any commercial component.

## License

[Apache License 2.0](LICENSE)
