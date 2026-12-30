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

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import io.ikanos.Capability;
import io.ikanos.engine.exposes.mcp.McpServerAdapter;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springaicommunity.ikanos.FleetFixture;
import org.springaicommunity.ikanos.IkanosCapabilityLifecycle;
import org.springaicommunity.ikanos.IkanosToolCallbackProvider;
import org.springaicommunity.ikanos.approval.ToolApprovalMode;

import org.springframework.ai.mcp.McpToolNamePrefixGenerator;
import org.springframework.ai.mcp.SyncMcpToolCallback;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.util.JsonHelper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * E3 — "same YAML, two postures". The same capability is (a) served as a real Ikanos MCP server
 * over Streamable HTTP and reached with Spring AI's classic {@link SyncMcpToolCallback}, and (b)
 * bridged in-JVM with {@link IkanosToolCallbackProvider}. The model-facing
 * {@link ToolDefinition}s and tool outputs must be identical.
 *
 * <p>
 * The classic MCP Java SDK 2.x client starts with an {@code initialize} handshake and speaks at
 * most {@code 2025-11-25}. From {@code 1.0.0-beta11} the Ikanos server accepts it next to
 * {@code 2026-07-28}, so the remote side goes through Spring AI's own callbacks instead of raw
 * HTTP. Spring AI's modern client for {@code 2026-07-28} ({@code SyncModernMcpToolCallback}) is
 * not verified against an Ikanos server yet (spring-ai-ikanos#8).
 */
class PostureParityIntegrationTests {

	private static final String CLASSIC_PROTOCOL_VERSION = "2025-11-25";

	private static final JsonHelper json = new JsonHelper();

	private FleetFixture fixture;

	private Capability served;

	private McpSyncClient client;

	private McpSchema.InitializeResult handshake;

	private IkanosCapabilityLifecycle inJvm;

	@BeforeEach
	void setUp() throws Exception {
		this.fixture = new FleetFixture();

		// (a) remote posture: the capability started as a real MCP server, reached with the
		// classic MCP client
		this.served = this.fixture.capability("fleet");
		this.served.start();
		this.client = McpClient
			.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + this.fixture.mcpPort)
				.endpoint("/mcp")
				.build())
			.clientInfo(new McpSchema.Implementation("posture-parity", "1.0.0"))
			.build();
		this.handshake = this.client.initialize();

		// (b) in-JVM posture: a second, never-served instance of the same YAML
		this.inJvm = new IkanosCapabilityLifecycle(List.of(this.fixture.capability("fleet")));
		this.inJvm.start();
	}

	@AfterEach
	void tearDown() throws Exception {
		if (this.client != null) {
			this.client.closeGracefully();
		}
		if (this.inJvm != null) {
			this.inJvm.stop();
		}
		if (this.served != null) {
			this.served.stop();
		}
		this.fixture.close();
	}

	private Map<String, ToolCallback> remoteCallbacks() {
		return byName(SyncMcpToolCallbackProvider.builder()
			.mcpClients(this.client)
			.toolNamePrefixGenerator(McpToolNamePrefixGenerator.noPrefix())
			.build()
			.getToolCallbacks());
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
	void classicClientHandshakeIsAcceptedByIkanosServer() {
		assertThat(this.handshake.protocolVersion()).isEqualTo(CLASSIC_PROTOCOL_VERSION);
	}

	@Test
	void toolDefinitionsAreIdentical() {
		Map<String, ToolCallback> remote = remoteCallbacks();
		Map<String, ToolCallback> local = inJvmCallbacks();

		assertThat(local.keySet()).containsExactlyInAnyOrderElementsOf(remote.keySet());
		for (String name : remote.keySet()) {
			ToolDefinition r = remote.get(name).getToolDefinition();
			ToolDefinition l = local.get(name).getToolDefinition();
			assertThat(l.name()).as(name + " name").isEqualTo(r.name());
			assertThat(l.description()).as(name + " description").isEqualTo(r.description());
			// compare as parsed JSON: key order is not part of the contract
			assertThat(json.fromJsonToMap(l.inputSchema())).as(name + " inputSchema")
				.isEqualTo(json.fromJsonToMap(r.inputSchema()));
		}
	}

	@Test
	void callOutputsAreIdentical() {
		String remote = remoteCallbacks().get("list-ships").call("{\"status\":\"active\"}");

		String local = inJvmCallbacks().get("list-ships").call("{\"status\":\"active\"}");

		assertThat(local).isEqualTo(remote);
		assertThat(local).contains("Sea Eagle");
		assertThat(this.fixture.requests).containsExactly("GET /ships?status=active", "GET /ships?status=active");
	}

	@Test
	void annotationsAreIdenticalOnBothSides() {
		Map<String, McpSchema.ToolAnnotations> remote = this.client.listTools()
			.tools()
			.stream()
			.collect(Collectors.toMap(t -> t.name(), t -> t.annotations()));
		McpServerAdapter adapter = (McpServerAdapter) this.inJvm.getCapabilities().get(0).getServerAdapters().get(0);
		Map<String, McpSchema.ToolAnnotations> local = adapter.getTools()
			.stream()
			.collect(Collectors.toMap(t -> t.name(), t -> t.annotations()));

		assertThat(local).isEqualTo(remote);
		assertThat(local.get("decommission-ship").destructiveHint()).isTrue();
	}

}
