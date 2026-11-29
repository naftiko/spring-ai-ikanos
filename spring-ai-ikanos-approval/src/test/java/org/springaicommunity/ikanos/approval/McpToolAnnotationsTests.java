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

package org.springaicommunity.ikanos.approval;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Track B — remote MCP tool callbacks that expose {@code getToolAnnotations()} (as
 * proposed for Spring AI's {@code SyncMcpToolCallback}/{@code AsyncMcpToolCallback}) or
 * {@code getTool()} can be gated.
 */
class McpToolAnnotationsTests {

	private static McpSchema.Tool tool(String name, McpSchema.@Nullable ToolAnnotations annotations) {
		return McpSchema.Tool.builder(name, Map.of()).annotations(annotations).build();
	}

	@Test
	void recognizesACallbackExposingItsToolAnnotations() {
		McpSchema.ToolAnnotations annotations = McpSchema.ToolAnnotations.builder().destructiveHint(true).build();
		RemoteMcpTool remote = new RemoteMcpTool(tool("deleteFile", annotations));

		assertThat(McpToolAnnotations.adapt(remote)).get()
			.isInstanceOf(ToolAnnotationsAware.class)
			.satisfies(cb -> assertThat(((ToolAnnotationsAware) cb).getToolAnnotations()).isSameAs(annotations));
	}

	@Test
	void recognizesACallbackExposingItsMcpTool() {
		McpSchema.ToolAnnotations annotations = McpSchema.ToolAnnotations.builder().destructiveHint(true).build();
		ToolExposingMcpTool remote = new ToolExposingMcpTool(tool("deleteFile", annotations));

		assertThat(McpToolAnnotations.adapt(remote)).get()
			.satisfies(cb -> assertThat(((ToolAnnotationsAware) cb).getToolAnnotations()).isSameAs(annotations));
	}

	@Test
	void ignoresCallbacksWithoutAnMcpTool() {
		ToolCallback plain = new LegacyRemoteMcpTool("deleteFile");

		assertThat(McpToolAnnotations.adapt(plain)).isEmpty();
		assertThat(McpToolAnnotations.adaptAll(List.of(plain))).containsExactly(plain);
	}

	@Test
	void ignoresAGetToolMethodOfAnotherType() {
		ToolCallback other = new OtherGetTool();

		assertThat(McpToolAnnotations.adapt(other)).isEmpty();
	}

	@Test
	void adaptedCallbackDelegatesDefinitionAndCalls() {
		RemoteMcpTool remote = new RemoteMcpTool(tool("deleteFile", null));
		ToolCallback adapted = McpToolAnnotations.adapt(remote).orElseThrow();
		ToolContext context = new ToolContext(Map.of("tenant", "acme"));

		assertThat(adapted.getToolDefinition()).isSameAs(remote.getToolDefinition());
		assertThat(adapted.call("{\"path\":\"/tmp\"}", context)).isEqualTo("deleted");
		assertThat(remote.calls).containsExactly("{\"path\":\"/tmp\"}");
		assertThat(remote.contexts).containsExactly(context);
	}

	@Test
	void gateReviewsADestructiveRemoteToolAndLeavesReadOnlyOnesAlone() {
		RemoteMcpTool read = new RemoteMcpTool(
				tool("readFile", McpSchema.ToolAnnotations.builder().readOnlyHint(true).build()));
		RemoteMcpTool delete = new RemoteMcpTool(
				tool("deleteFile", McpSchema.ToolAnnotations.builder().destructiveHint(true).build()));
		RemoteMcpTool unannotated = new RemoteMcpTool(tool("moveFile", null));
		List<String> reviewed = new ArrayList<>();

		List<ToolCallback> gated = ToolApprovalGate.apply(
				McpToolAnnotations.adaptAll(List.of(read, delete, unannotated)), ToolApprovalMode.REQUIRE_HANDLER,
				request -> {
					reviewed.add(request.toolName());
					return ToolApprovalDecision.deny("ask first");
				});

		assertThat(gated.get(0).call("{}")).isEqualTo("deleted");
		assertThat(gated.get(1).call("{}")).isEqualTo("Denied: ask first");
		assertThat(gated.get(2).call("{}")).isEqualTo("Denied: ask first");
		assertThat(reviewed).containsExactly("deleteFile", "moveFile");
		assertThat(delete.calls).isEmpty();
		assertThat(unannotated.calls).isEmpty();
	}

	@Test
	void recognizesACallbackExposingAModernMcpTool() {
		io.modelcontextprotocol.modern.McpSchema.Tool modern = io.modelcontextprotocol.modern.McpSchema.Tool
			.builder("deleteFile", Map.of())
			.annotations(io.modelcontextprotocol.modern.McpSchema.ToolAnnotations.builder()
				.destructiveHint(true)
				.build())
			.build();

		assertThat(McpToolAnnotations.adapt(new ModernToolExposingMcpTool(modern))).get()
			.satisfies(cb -> assertThat(((ToolAnnotationsAware) cb).getToolAnnotations().destructiveHint()).isTrue());
	}

	@Test
	void annotateAllTakesAnnotationsByToolNameAndGatesToolsItDoesNotKnow() {
		ToolCallback read = new LegacyRemoteMcpTool("readFile");
		ToolCallback delete = new LegacyRemoteMcpTool("deleteFile");
		ToolCallback unknown = new LegacyRemoteMcpTool("moveFile");
		Map<String, McpSchema.@Nullable ToolAnnotations> annotations = Map.of("readFile",
				McpSchema.ToolAnnotations.builder().readOnlyHint(true).build(), "deleteFile",
				McpSchema.ToolAnnotations.builder().destructiveHint(true).build());
		List<String> reviewed = new ArrayList<>();

		List<ToolCallback> gated = ToolApprovalGate.apply(
				McpToolAnnotations.annotateAll(List.of(read, delete, unknown), annotations),
				ToolApprovalMode.REQUIRE_HANDLER, request -> {
					reviewed.add(request.toolName());
					return ToolApprovalDecision.deny("ask first");
				});

		assertThat(gated.get(0).call("{}")).isEqualTo("ran");
		assertThat(gated.get(1).call("{}")).isEqualTo("Denied: ask first");
		assertThat(gated.get(2).call("{}")).as("a tool missing from the map is gated").isEqualTo("Denied: ask first");
		assertThat(reviewed).containsExactly("deleteFile", "moveFile");
	}

	@Test
	void annotateAllLooksUpByTheOriginalToolNameWhenTheCallbackHasOne() {
		ToolCallback delete = new PrefixedMcpTool("deleteFile");
		ToolCallback read = new PrefixedMcpTool("readFile");
		Map<String, McpSchema.@Nullable ToolAnnotations> annotations = Map.of("readFile",
				McpSchema.ToolAnnotations.builder().readOnlyHint(true).build(), "deleteFile",
				McpSchema.ToolAnnotations.builder().destructiveHint(true).build());

		List<ToolCallback> annotated = McpToolAnnotations.annotateAll(List.of(delete, read), annotations);

		assertThat(delete.getToolDefinition().name()).isEqualTo("fleet_deleteFile");
		assertThat(ToolApprovalGate.requiresApproval(annotated.get(0))).isTrue();
		assertThat(ToolApprovalGate.requiresApproval(annotated.get(1))).isFalse();
	}

	@Test
	void annotateAllGatesACallbackWhoseOriginalNameIsNotInTheMap() {
		ToolCallback unknown = new PrefixedMcpTool("moveFile");

		List<ToolCallback> annotated = McpToolAnnotations.annotateAll(List.of(unknown),
				Map.of("fleet_moveFile", McpSchema.ToolAnnotations.builder().readOnlyHint(true).build()));

		assertThat(ToolApprovalGate.requiresApproval(annotated.get(0)))
			.as("the prefixed name is not the server's name")
			.isTrue();
	}

	/**
	 * Every way a callback can lack a usable getOriginalToolName(): the lookup then uses the
	 * definition's name. The definition name is prefixed ({@code fleet_x}), so the map entry keyed
	 * by the server name {@code x} would only be found through the accessor.
	 */
	private static Map<String, ToolCallback> callbacksWithoutAUsableOriginalToolName() {
		Map<String, ToolCallback> callbacks = new java.util.LinkedHashMap<>();
		callbacks.put("no accessor", new ToolApprovalGateTests.PlainTool("fleet_x"));
		callbacks.put("null name", new BadNameTool(NameMode.NULL));
		callbacks.put("empty name", new BadNameTool(NameMode.EMPTY));
		callbacks.put("throwing accessor", new BadNameTool(NameMode.THROWING));
		callbacks.put("not a string", new NotAStringNameTool());
		callbacks.put("static accessor", new StaticNameTool());
		return callbacks;
	}

	@Test
	void annotateAllFallsBackToTheDefinitionNameWhenTheOriginalToolNameIsUnusable() {
		McpSchema.ToolAnnotations readOnly = McpSchema.ToolAnnotations.builder().readOnlyHint(true).build();

		callbacksWithoutAUsableOriginalToolName().forEach((label, callback) -> {
			assertThat(ToolApprovalGate.requiresApproval(
					McpToolAnnotations.annotateAll(List.of(callback), Map.of("fleet_x", readOnly)).get(0)))
				.as(label + ": the definition's name is looked up")
				.isFalse();
			assertThat(ToolApprovalGate
				.requiresApproval(McpToolAnnotations.annotateAll(List.of(callback), Map.of("x", readOnly)).get(0)))
				.as(label + ": the server name is not guessed from a prefix")
				.isTrue();
		});
	}

	@Test
	void annotateAllPrefersAnnotationsTheCallbackExposes() {
		McpSchema.ToolAnnotations own = McpSchema.ToolAnnotations.builder().readOnlyHint(true).build();
		RemoteMcpTool remote = new RemoteMcpTool(tool("readFile", own));

		List<ToolCallback> annotated = McpToolAnnotations.annotateAll(List.of(remote), Map.of("readFile",
				McpSchema.ToolAnnotations.builder().destructiveHint(true).build()));

		assertThat(((ToolAnnotationsAware) annotated.get(0)).getToolAnnotations()).isSameAs(own);
	}

	@Test
	void alreadyAwareCallbacksAreReturnedAsIs() {
		ToolApprovalGateTests.AwareTool aware = new ToolApprovalGateTests.AwareTool("x", null);

		assertThat(McpToolAnnotations.adapt(aware)).containsSame(aware);
	}

	/** Stand-in for Spring AI's SyncMcpToolCallback with the proposed getToolAnnotations(). */
	public static final class RemoteMcpTool implements ToolCallback {

		final List<String> calls = new ArrayList<>();

		final List<ToolContext> contexts = new ArrayList<>();

		private final McpSchema.Tool tool;

		private final ToolDefinition definition;

		RemoteMcpTool(McpSchema.Tool tool) {
			this.tool = tool;
			this.definition = ToolDefinition.builder().name(tool.name()).description(tool.name()).inputSchema("{}").build();
		}

		public McpSchema.@Nullable ToolAnnotations getToolAnnotations() {
			return this.tool.annotations();
		}

		@Override
		public ToolDefinition getToolDefinition() {
			return this.definition;
		}

		@Override
		public String call(String toolInput) {
			this.calls.add(toolInput);
			return "deleted";
		}

		@Override
		public String call(String toolInput, @Nullable ToolContext toolContext) {
			if (toolContext != null) {
				this.contexts.add(toolContext);
			}
			return call(toolInput);
		}

	}

	/** A callback that exposes its whole MCP tool rather than only its annotations. */
	public static final class ToolExposingMcpTool implements ToolCallback {

		private final McpSchema.Tool tool;

		ToolExposingMcpTool(McpSchema.Tool tool) {
			this.tool = tool;
		}

		public McpSchema.Tool getTool() {
			return this.tool;
		}

		@Override
		public ToolDefinition getToolDefinition() {
			return ToolDefinition.builder().name(this.tool.name()).description(this.tool.name()).inputSchema("{}").build();
		}

		@Override
		public String call(String toolInput) {
			return "ran";
		}

	}

	/** Stand-in for Spring AI 2.1's SyncMcpToolCallback, which exposes no annotations. */
	public static final class LegacyRemoteMcpTool implements ToolCallback {

		private final ToolDefinition definition;

		LegacyRemoteMcpTool(String name) {
			this.definition = ToolDefinition.builder().name(name).description(name).inputSchema("{}").build();
		}

		public String getOriginalToolName() {
			return this.definition.name();
		}

		@Override
		public ToolDefinition getToolDefinition() {
			return this.definition;
		}

		@Override
		public String call(String toolInput) {
			return "ran";
		}

	}

	public static final class OtherGetTool implements ToolCallback {

		public String getTool() {
			return "not an MCP tool";
		}

		@Override
		public ToolDefinition getToolDefinition() {
			return ToolDefinition.builder().name("other").description("other").inputSchema("{}").build();
		}

		@Override
		public String call(String toolInput) {
			return "";
		}

	}

	/** Stand-in for a modern Spring AI MCP callback exposing its modern tool. */
	public static final class ModernToolExposingMcpTool implements ToolCallback {

		private final io.modelcontextprotocol.modern.McpSchema.Tool tool;

		ModernToolExposingMcpTool(io.modelcontextprotocol.modern.McpSchema.Tool tool) {
			this.tool = tool;
		}

		public io.modelcontextprotocol.modern.McpSchema.Tool getTool() {
			return this.tool;
		}

		@Override
		public ToolDefinition getToolDefinition() {
			return ToolDefinition.builder().name(this.tool.name()).description("").inputSchema("{}").build();
		}

		@Override
		public String call(String toolInput) {
			return "ran";
		}

	}

	/** Stand-in for a Spring AI MCP callback whose tool name carries a connection prefix. */
	public static final class PrefixedMcpTool implements ToolCallback {

		private final String originalName;

		PrefixedMcpTool(String originalName) {
			this.originalName = originalName;
		}

		public String getOriginalToolName() {
			return this.originalName;
		}

		@Override
		public ToolDefinition getToolDefinition() {
			return ToolDefinition.builder()
				.name("fleet_" + this.originalName)
				.description("")
				.inputSchema("{}")
				.build();
		}

		@Override
		public String call(String toolInput) {
			return "ran";
		}

	}

	enum NameMode {

		NULL, EMPTY, THROWING

	}

	/** A callback whose getOriginalToolName() returns null, an empty string, or throws. */
	public static final class BadNameTool extends ToolApprovalGateTests.PlainTool {

		private final NameMode mode;

		BadNameTool(NameMode mode) {
			super("fleet_x");
			this.mode = mode;
		}

		public String getOriginalToolName() {
			return switch (this.mode) {
				case NULL -> null;
				case EMPTY -> "";
				case THROWING -> throw new IllegalStateException("no name");
			};
		}

	}

	/** A callback whose getOriginalToolName() is not a string. */
	public static final class NotAStringNameTool extends ToolApprovalGateTests.PlainTool {

		NotAStringNameTool() {
			super("fleet_x");
		}

		public int getOriginalToolName() {
			return 42;
		}

	}

	/** A callback whose getOriginalToolName() is static. */
	public static final class StaticNameTool extends ToolApprovalGateTests.PlainTool {

		StaticNameTool() {
			super("fleet_x");
		}

		public static String getOriginalToolName() {
			return "x";
		}

	}

}
