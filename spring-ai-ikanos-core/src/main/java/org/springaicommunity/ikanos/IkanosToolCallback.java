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

package org.springaicommunity.ikanos;

import java.util.Map;

import io.ikanos.embedded.EmbeddedTool;
import io.ikanos.embedded.ToolInvoker;
import io.ikanos.embedded.ToolOutcome;
import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.ikanos.approval.ToolAnnotationsAware;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.mcp.McpToolUtils;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.ai.util.JsonHelper;
import org.springframework.util.Assert;
import org.springframework.util.StringUtils;

/**
 * A Spring AI {@link ToolCallback} that executes an Ikanos capability tool in the same JVM, with
 * no MCP server, port or transport involved.
 *
 * <p>
 * The tool is an {@link EmbeddedTool}: running it, and keeping engine failures away from the
 * model, is the shared {@code ikanos-embedded} layer's job. This class adapts it to Spring AI.
 * The tool definition is produced by {@link McpToolUtils#createToolDefinition}, and a successful
 * result is serialized exactly like {@code SyncMcpToolCallback} does ({@code toJson(content)}),
 * so the model sees the same tool whether it is bridged in-JVM or consumed from a remote Ikanos
 * MCP server.
 *
 * <p>
 * Error handling, from the tool's {@link ToolOutcome}:
 * <ul>
 * <li>a result with {@code isError = true} becomes a {@link ToolExecutionException} carrying the
 * capability-authored content, as in {@code SyncMcpToolCallback};</li>
 * <li>an engine failure is logged by the embedded tool and replaced by a generic message, so
 * upstream URLs or resolved configuration never reach the model.</li>
 * </ul>
 *
 * <p>
 * The {@link ToolContext} is currently ignored: the Ikanos engine has no per-call context
 * channel yet.
 */
public final class IkanosToolCallback implements ToolCallback, ToolAnnotationsAware {

	private static final JsonHelper json = new JsonHelper();

	private final EmbeddedTool tool;

	private final ToolDefinition definition;

	private final ToolMetadata metadata = ToolMetadata.builder().build();

	/**
	 * Create a callback for a tool of the embedded catalog.
	 * @param tool the embedded tool; its exposed name is the name shown to the model, and the
	 * engine is always called with the name the capability declares
	 */
	public IkanosToolCallback(EmbeddedTool tool) {
		Assert.notNull(tool, "tool must not be null");
		this.tool = tool;
		this.definition = McpToolUtils.createToolDefinition(tool.exposedName(), tool.mcpTool());
	}

	/**
	 * Create a callback from a tool and the invoker that runs it, outside a catalog (for
	 * example with a stub invoker). The tool belongs to no MCP namespace.
	 * @param invoker executes the tool in-heap
	 * @param tool the Ikanos tool as advertised by the capability
	 * @param exposedName the name shown to the model (possibly prefixed); the engine is always
	 * called with {@code tool.name()}
	 */
	public IkanosToolCallback(ToolInvoker invoker, McpSchema.Tool tool, String exposedName) {
		this(embeddedTool(invoker, tool, exposedName));
	}

	private static EmbeddedTool embeddedTool(ToolInvoker invoker, McpSchema.Tool tool, String exposedName) {
		Assert.notNull(invoker, "invoker must not be null");
		Assert.notNull(tool, "tool must not be null");
		Assert.hasText(exposedName, "exposedName must not be empty");
		return new EmbeddedTool("", tool, exposedName, invoker);
	}

	@Override
	public ToolDefinition getToolDefinition() {
		return this.definition;
	}

	@Override
	public ToolMetadata getToolMetadata() {
		return this.metadata;
	}

	/**
	 * The original Ikanos tool, including its MCP {@code ToolAnnotations}.
	 * @return the wrapped tool
	 */
	public McpSchema.Tool getTool() {
		return this.tool.mcpTool();
	}

	/**
	 * The MCP annotations authored in the capability {@code hints} block, if any.
	 * @return the annotations or {@code null}
	 */
	@Override
	public McpSchema.@Nullable ToolAnnotations getToolAnnotations() {
		return this.tool.mcpTool().annotations();
	}

	@Override
	public String call(String toolInput) {
		return call(toolInput, null);
	}

	@Override
	public String call(String toolInput, @Nullable ToolContext toolContext) {
		Map<String, Object> arguments = StringUtils.hasText(toolInput) ? json.fromJsonToMap(toolInput) : Map.of();

		return switch (this.tool.call(arguments)) {
			case ToolOutcome.Success success -> json.toJson(success.result().content());
			case ToolOutcome.VisibleError error -> throw new ToolExecutionException(this.definition,
					new IllegalStateException("Error calling tool: " + error.result().content()));
			case ToolOutcome.Failure failure ->
				throw new ToolExecutionException(this.definition, new IllegalStateException(failure.message()));
		};
	}

	@Override
	public String toString() {
		return "IkanosToolCallback[" + this.definition.name() + " -> " + this.tool.name() + "]";
	}

}
