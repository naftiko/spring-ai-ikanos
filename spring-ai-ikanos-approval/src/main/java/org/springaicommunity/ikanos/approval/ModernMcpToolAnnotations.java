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

import java.util.HashMap;
import java.util.Map;
import java.util.function.Function;

import io.modelcontextprotocol.modern.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;

import org.springframework.util.Assert;

/**
 * Reads the MCP tool annotations of a server reached through the MCP Java SDK's modern client
 * ({@code io.modelcontextprotocol.modern}, MCP {@code 2026-07-28}), so that the tool callbacks
 * Spring AI creates for it can be gated with {@link McpToolAnnotations#annotateAll}.
 *
 * <p>
 * Spring AI's {@code SyncModernMcpToolCallback} and {@code AsyncModernMcpToolCallback} do not
 * expose their tool's annotations, so they are read from the client's {@code tools/list}
 * result instead:
 *
 * <pre class="code">
 * Map&lt;String, McpSchema.ToolAnnotations&gt; annotations = ModernMcpToolAnnotations.byToolName(client);
 * List&lt;ToolCallback&gt; gated = ToolApprovalGate.apply(
 *         McpToolAnnotations.annotateAll(List.of(remote.getToolCallbacks()), annotations),
 *         ToolApprovalMode.REQUIRE_HANDLER, handler);
 * </pre>
 *
 * <p>
 * The annotations are keyed by the name the callbacks expose. That is the server's tool name
 * with {@code McpModernToolNamePrefixGenerator.noPrefix()}; with another prefix generator, pass
 * the same naming to {@link #byToolName(McpSyncClient, Function)}.
 *
 * <p>
 * This class needs MCP Java SDK 2.2 or later, the first with the modern client. It is only
 * loaded when called, so the rest of this module still works with an earlier 2.x.
 */
public final class ModernMcpToolAnnotations {

	/** Bound on {@code tools/list} pages, against a server that never ends its cursor. */
	static final int MAX_PAGES = 100;

	private ModernMcpToolAnnotations() {
	}

	/**
	 * The annotations of every tool the server lists, by the server's tool name.
	 * @param client the modern MCP client connected to the server
	 * @return the annotations by tool name; a {@code null} value for a tool that declares none
	 */
	public static Map<String, McpSchema.@Nullable ToolAnnotations> byToolName(McpSyncClient client) {
		return byToolName(client, io.modelcontextprotocol.modern.McpSchema.Tool::name);
	}

	/**
	 * The annotations of every tool the server lists, by the name the tool callbacks expose.
	 * @param client the modern MCP client connected to the server
	 * @param toolName the name a callback exposes for a server tool, for example
	 * {@code tool -> prefixGenerator.prefixedToolName(connectionInfo, tool)}
	 * @return the annotations by callback tool name; a {@code null} value for a tool that
	 * declares none
	 */
	public static Map<String, McpSchema.@Nullable ToolAnnotations> byToolName(McpSyncClient client,
			Function<io.modelcontextprotocol.modern.McpSchema.Tool, String> toolName) {
		Assert.notNull(client, "client must not be null");
		Assert.notNull(toolName, "toolName must not be null");
		Map<String, McpSchema.@Nullable ToolAnnotations> result = new HashMap<>();
		String cursor = null;
		for (int page = 0; page < MAX_PAGES; page++) {
			McpSyncClient.ListSpec<io.modelcontextprotocol.modern.McpSchema.ListToolsResult> spec = client.tools();
			if (cursor != null) {
				spec = spec.cursor(cursor);
			}
			io.modelcontextprotocol.modern.McpSchema.ListToolsResult tools = spec.list();
			for (io.modelcontextprotocol.modern.McpSchema.Tool tool : tools.tools()) {
				result.put(toolName.apply(tool), toClassic(tool.annotations()));
			}
			cursor = tools.nextCursor();
			if (cursor == null || cursor.isEmpty()) {
				return result;
			}
		}
		throw new IllegalStateException("tools/list returned more than " + MAX_PAGES + " pages");
	}

	/**
	 * The annotations of a modern {@code Tool}, or modern {@code ToolAnnotations} themselves, as
	 * the classic type.
	 * @param value a modern tool or modern tool annotations
	 * @return the classic annotations, or {@code null} when there are none
	 */
	static McpSchema.@Nullable ToolAnnotations fromModern(Object value) {
		if (value instanceof io.modelcontextprotocol.modern.McpSchema.Tool tool) {
			return toClassic(tool.annotations());
		}
		return toClassic((io.modelcontextprotocol.modern.McpSchema.ToolAnnotations) value);
	}

	/**
	 * Converts modern tool annotations to the classic {@code McpSchema} type that
	 * {@link ToolAnnotationsAware} and {@link ToolApprovalGate} use. The hints are the same; the
	 * classic-only {@code returnDirect} is left unset.
	 * @param annotations the modern annotations, possibly {@code null}
	 * @return the classic annotations, or {@code null} when there are none
	 */
	static McpSchema.@Nullable ToolAnnotations toClassic(
			io.modelcontextprotocol.modern.McpSchema.@Nullable ToolAnnotations annotations) {
		if (annotations == null) {
			return null;
		}
		return new McpSchema.ToolAnnotations(annotations.title(), annotations.readOnlyHint(),
				annotations.destructiveHint(), annotations.idempotentHint(), annotations.openWorldHint(), null);
	}

}
