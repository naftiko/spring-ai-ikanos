/*
 * Copyright 2026-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.springaicommunity.ikanos.autoconfigure;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import io.ikanos.Capability;
import io.modelcontextprotocol.modern.McpSchema;
import io.modelcontextprotocol.modern.client.McpClient;
import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.modern.client.transport.HttpClientMcpTransport;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springaicommunity.ikanos.FleetFixture;
import org.springaicommunity.ikanos.IkanosCapabilityLifecycle;
import org.springaicommunity.ikanos.IkanosToolCallbackProvider;
import org.springaicommunity.ikanos.approval.McpToolAnnotations;
import org.springaicommunity.ikanos.approval.ModernMcpToolAnnotations;
import org.springaicommunity.ikanos.approval.ToolApprovalDecision;
import org.springaicommunity.ikanos.approval.ToolApprovalGate;
import org.springaicommunity.ikanos.approval.ToolApprovalMode;
import org.springframework.ai.mcp.modern.client.McpModernConnectionInfo;
import org.springframework.ai.mcp.modern.client.McpModernToolNamePrefixGenerator;
import org.springframework.ai.mcp.modern.client.SyncModernMcpConnection;
import org.springframework.ai.mcp.modern.client.SyncModernMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.util.JsonHelper;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Remote posture with Spring AI's modern MCP client (spring-ai-ikanos#8): a Spring AI application
 * calls the tools of a real Ikanos MCP server through {@link SyncModernMcpToolCallbackProvider},
 * which wraps the MCP Java SDK 2.2 client for {@code 2026-07-28}
 * ({@code io.modelcontextprotocol.modern}). The tools it exposes, and their outputs, are compared
 * with the same capability bridged in-JVM by {@link IkanosToolCallbackProvider}.
 */
class ModernMcpClientIntegrationTests {

	private static final McpSchema.Implementation CLIENT_INFO = McpSchema.Implementation
		.builder("spring-ai-ikanos-test", "1.0.0")
		.build();

	private static final JsonHelper json = new JsonHelper();

	private FleetFixture fixture;

	private Capability served;

	private IkanosCapabilityLifecycle inJvm;

	private McpSyncClient client;

	@BeforeEach
	void setUp() throws Exception {
		this.fixture = new FleetFixture();
		this.served = this.fixture.capability("fleet");
		this.served.start();
		this.inJvm = new IkanosCapabilityLifecycle(List.of(this.fixture.capability("fleet")));
		this.inJvm.start();
		this.client = McpClient
			.sync(HttpClientMcpTransport.builder("http://localhost:" + this.fixture.mcpPort + "/mcp").build())
			.clientInfo(CLIENT_INFO)
			.build();
	}

	@AfterEach
	void tearDown() throws Exception {
		if (this.inJvm != null) {
			this.inJvm.stop();
		}
		if (this.served != null) {
			this.served.stop();
		}
		this.fixture.close();
	}

	/**
	 * The modern callbacks, with the server's tool names kept as they are, as the in-JVM bridge
	 * exposes them. By default, Spring AI prefixes them with the connection name.
	 */
	private Map<String, ToolCallback> remoteCallbacks() {
		return byName(provider(McpModernToolNamePrefixGenerator.noPrefix()).getToolCallbacks());
	}

	private SyncModernMcpToolCallbackProvider provider(McpModernToolNamePrefixGenerator names) {
		return builder().toolNamePrefixGenerator(names).build();
	}

	private SyncModernMcpToolCallbackProvider.Builder builder() {
		return SyncModernMcpToolCallbackProvider.builder()
			.connection(SyncModernMcpConnection.shared(new McpModernConnectionInfo("fleet", CLIENT_INFO), this.client));
	}

	private Map<String, ToolCallback> inJvmCallbacks() {
		return byName(IkanosToolCallbackProvider.builder()
			.approvalMode(ToolApprovalMode.NONE)
			.capabilities(this.inJvm.getCapabilities())
			.build()
			.getToolCallbacks());
	}

	private static Map<String, ToolCallback> byName(ToolCallback[] callbacks) {
		return Arrays.stream(callbacks)
			.collect(Collectors.toMap(tc -> tc.getToolDefinition().name(), Function.identity()));
	}

	@Test
	void modernClientShouldListTheServerTools() {
		List<String> names = this.client.listTools().list().tools().stream().map(McpSchema.Tool::name).toList();

		assertThat(names).contains("list-ships", "decommission-ship");
	}

	@Test
	void modernCallbacksShouldPrefixToolNamesWithTheConnectionNameByDefault() {
		Map<String, ToolCallback> prefixed = byName(builder().build().getToolCallbacks());

		assertThat(prefixed).containsOnlyKeys("fleet_list_ships", "fleet_decommission_ship");
	}

	/** The README's alternative to the approval gate: keep only read-only tools. */
	@Test
	void readOnlyToolFilterShouldLeaveOutDestructiveTools() {
		Map<String, ToolCallback> readOnly = byName(builder()
			.toolNamePrefixGenerator(McpModernToolNamePrefixGenerator.noPrefix())
			.toolFilter((info, tool) -> tool.annotations() != null
					&& Boolean.TRUE.equals(tool.annotations().readOnlyHint()))
			.build()
			.getToolCallbacks());

		assertThat(readOnly).containsOnlyKeys("list-ships");
	}

	@Test
	void modernCallbacksShouldExposeTheSameToolDefinitionsAsTheInJvmBridge() {
		Map<String, ToolCallback> remote = remoteCallbacks();
		Map<String, ToolCallback> local = inJvmCallbacks();

		assertThat(remote.keySet()).containsExactlyInAnyOrderElementsOf(local.keySet());
		for (String name : local.keySet()) {
			ToolDefinition r = remote.get(name).getToolDefinition();
			ToolDefinition l = local.get(name).getToolDefinition();
			assertThat(r.description()).as(name + " description").isEqualTo(l.description());
			// compare as parsed JSON: key order is not part of the contract
			assertThat(json.fromJsonToMap(r.inputSchema())).as(name + " inputSchema")
				.isEqualTo(json.fromJsonToMap(l.inputSchema()));
		}
	}

	@Test
	void modernCallbackShouldReturnTheSameOutputAsTheInJvmBridge() {
		String remote = remoteCallbacks().get("list-ships").call("{\"status\":\"active\"}");
		String local = inJvmCallbacks().get("list-ships").call("{\"status\":\"active\"}");

		assertThat(remote).isEqualTo(local);
		assertThat(remote).contains("Sea Eagle");
		assertThat(this.fixture.requests).containsExactly("GET /ships?status=active", "GET /ships?status=active");
	}

	/** spring-ai-ikanos#9: the approval gate, with the annotations read from tools/list. */
	@Test
	void approvalGateShouldReviewTheDestructiveRemoteToolAndLeaveTheReadOnlyOneAlone() {
		List<String> reviewed = new ArrayList<>();
		List<ToolCallback> gated = ToolApprovalGate.apply(
				McpToolAnnotations.annotateAll(List.copyOf(remoteCallbacks().values()),
						ModernMcpToolAnnotations.byToolName(this.client)),
				ToolApprovalMode.REQUIRE_HANDLER, request -> {
					reviewed.add(request.toolName());
					return ToolApprovalDecision.deny("ask first");
				});
		Map<String, ToolCallback> byName = byName(gated.toArray(ToolCallback[]::new));

		assertThat(byName.get("decommission-ship").call("{}")).isEqualTo("Denied: ask first");
		assertThat(byName.get("list-ships").call("{\"status\":\"active\"}")).contains("Sea Eagle");
		assertThat(reviewed).containsExactly("decommission-ship");
		assertThat(this.fixture.requests).containsExactly("GET /ships?status=active");
	}

	@Test
	void approvalGateShouldMatchPrefixedToolNames() {
		McpModernConnectionInfo info = new McpModernConnectionInfo("fleet", CLIENT_INFO);
		McpModernToolNamePrefixGenerator names = McpModernToolNamePrefixGenerator.connectionPrefix();
		ToolCallback[] prefixed = builder().toolNamePrefixGenerator(names).build().getToolCallbacks();

		List<ToolCallback> gated = ToolApprovalGate.apply(
				McpToolAnnotations.annotateAll(List.of(prefixed),
						ModernMcpToolAnnotations.byToolName(this.client, tool -> names.prefixedToolName(info, tool))),
				ToolApprovalMode.DENY_DESTRUCTIVE, null);

		assertThat(byName(gated.toArray(ToolCallback[]::new)).get("fleet_decommission_ship").call("{}"))
			.isEqualTo("Denied: " + ToolApprovalGate.DENY_DESTRUCTIVE_REASON);
		assertThat(ToolApprovalGate.requiresApproval(byName(gated.toArray(ToolCallback[]::new)).get("fleet_list_ships")))
			.isFalse();
	}

}
