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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import io.modelcontextprotocol.spec.McpSchema;
import org.jspecify.annotations.Nullable;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.util.Assert;

/**
 * Makes tool callbacks that wrap an MCP tool {@link ToolAnnotationsAware}, so that
 * {@link ToolApprovalGate} can gate them too, for example the {@code SyncMcpToolCallback}
 * and {@code AsyncMcpToolCallback} that Spring AI's MCP client creates for remote tools.
 *
 * <p>
 * A callback is recognized when it has a public no-argument {@code getToolAnnotations()}
 * method returning {@link McpSchema.ToolAnnotations}, or else a {@code getTool()} method
 * returning {@link McpSchema.Tool}, or the same from the modern schema
 * ({@code io.modelcontextprotocol.modern.McpSchema}, MCP Java SDK 2.2+). Spring AI's MCP callbacks gain
 * {@code getToolAnnotations()} in the upstream change proposed by this project (Track B);
 * on Spring AI versions without it, {@link #adapt(ToolCallback)} returns empty and
 * {@link #adaptAll(List)} leaves such callbacks untouched, so they are not gated. The
 * lookup is reflective so this module does not depend on {@code spring-ai-mcp} or on a
 * particular Spring AI version.
 *
 * <p>
 * Spring AI's modern callbacks ({@code SyncModernMcpToolCallback},
 * {@code AsyncModernMcpToolCallback}) expose no such method. Read their server's annotations
 * with {@link ModernMcpToolAnnotations} and pass them to
 * {@link #annotateAll(List, Map)} instead.
 */
public final class McpToolAnnotations {

	private static final String MODERN_TOOL_ANNOTATIONS = "io.modelcontextprotocol.modern.McpSchema$ToolAnnotations";

	private static final String MODERN_TOOL = "io.modelcontextprotocol.modern.McpSchema$Tool";

	private McpToolAnnotations() {
	}

	/**
	 * Wrap a callback so it reports the annotations of its MCP tool.
	 * @param callback the callback
	 * @return the callback itself if it is already {@link ToolAnnotationsAware}, an adapter
	 * if it exposes its MCP tool annotations, otherwise empty
	 */
	public static Optional<ToolCallback> adapt(ToolCallback callback) {
		Assert.notNull(callback, "callback must not be null");
		if (callback instanceof ToolAnnotationsAware) {
			return Optional.of(callback);
		}
		Method accessor = accessor(callback.getClass());
		if (accessor == null) {
			return Optional.empty();
		}
		try {
			return Optional.of(new AnnotatedToolCallback(callback, annotationsOf(accessor.invoke(callback))));
		}
		catch (ReflectiveOperationException | RuntimeException ex) {
			return Optional.empty();
		}
	}

	/**
	 * Adapt every callback that can be adapted, leaving the others as they are. Order is
	 * preserved. Feed the result to {@link ToolApprovalGate#apply}.
	 * @param callbacks the callbacks
	 * @return the callbacks, MCP ones made {@link ToolAnnotationsAware}
	 */
	public static List<ToolCallback> adaptAll(List<? extends ToolCallback> callbacks) {
		Assert.notNull(callbacks, "callbacks must not be null");
		List<ToolCallback> result = new ArrayList<>(callbacks.size());
		for (ToolCallback callback : callbacks) {
			result.add(adapt(callback).orElse(callback));
		}
		return List.copyOf(result);
	}

	/**
	 * Make every callback {@link ToolAnnotationsAware}, taking the annotations of those that do
	 * not expose them from {@code annotationsByToolName}, keyed by the server's tool name. A
	 * callback's server tool name is its public {@code getOriginalToolName()}, which Spring AI's
	 * MCP callbacks expose, so a prefix such as {@code fleet_} does not matter; a callback
	 * without a usable one is looked up by its tool definition's name, so pass the callbacks
	 * before wrapping them in a decorator that does not delegate {@code getOriginalToolName()}:
	 * with a prefix, the decorator's exposed name usually misses the map and the tool is gated.
	 * Pass only the callbacks of the server those annotations were read from: a callback from
	 * another server whose server tool name is in the map would take that server's hints and
	 * could run ungated. A callback whose server tool name is not in the map is treated as
	 * declaring no annotations, so it is gated (MCP defaults: destructive). Order is preserved.
	 * Feed the result to {@link ToolApprovalGate#apply}.
	 * @param callbacks the callbacks of one MCP server
	 * @param annotationsByToolName the server's tool annotations by the server's tool name, for
	 * example from {@link ModernMcpToolAnnotations#byToolName}; values may be {@code null}
	 * @return the callbacks, all {@link ToolAnnotationsAware}
	 */
	public static List<ToolCallback> annotateAll(List<? extends ToolCallback> callbacks,
			Map<String, McpSchema.@Nullable ToolAnnotations> annotationsByToolName) {
		Assert.notNull(callbacks, "callbacks must not be null");
		Assert.notNull(annotationsByToolName, "annotationsByToolName must not be null");
		List<ToolCallback> result = new ArrayList<>(callbacks.size());
		for (ToolCallback callback : callbacks) {
			result.add(adapt(callback).orElseGet(() -> new AnnotatedToolCallback(callback,
					annotationsByToolName.get(serverToolName(callback)))));
		}
		return List.copyOf(result);
	}

	/**
	 * The name the callback's tool has on its MCP server: {@code getOriginalToolName()} when the
	 * callback has that public method returning a string, otherwise the tool definition's name.
	 */
	private static String serverToolName(ToolCallback callback) {
		Method method = publicMethod(callback.getClass(), "getOriginalToolName", String.class);
		if (method != null) {
			try {
				if (method.invoke(callback) instanceof String original && !original.isEmpty()) {
					return original;
				}
			}
			catch (ReflectiveOperationException | RuntimeException ex) {
				// no usable accessor: fall through to the definition's name
			}
		}
		return callback.getToolDefinition().name();
	}

	private static @Nullable Method accessor(Class<?> type) {
		Method method = publicMethod(type, "getToolAnnotations", McpSchema.ToolAnnotations.class);
		if (method == null) {
			method = publicMethod(type, "getTool", McpSchema.Tool.class);
		}
		if (method == null) {
			method = publicMethod(type, "getToolAnnotations", MODERN_TOOL_ANNOTATIONS);
		}
		if (method == null) {
			method = publicMethod(type, "getTool", MODERN_TOOL);
		}
		return method;
	}

	/**
	 * The annotations an accessor returns, converted to the classic type. The modern schema is
	 * matched by class name, so it is only loaded when a callback exposes it.
	 */
	private static McpSchema.@Nullable ToolAnnotations annotationsOf(@Nullable Object value) {
		if (value == null) {
			return null;
		}
		if (value instanceof McpSchema.Tool tool) {
			return tool.annotations();
		}
		if (value instanceof McpSchema.ToolAnnotations annotations) {
			return annotations;
		}
		return ModernMcpToolAnnotations.fromModern(value);
	}

	private static @Nullable Method publicMethod(Class<?> type, String name, String returnTypeName) {
		try {
			Method method = type.getMethod(name);
			if (Modifier.isStatic(method.getModifiers()) || !method.getReturnType().getName().equals(returnTypeName)) {
				return null;
			}
			return method;
		}
		catch (NoSuchMethodException ex) {
			return null;
		}
	}

	private static @Nullable Method publicMethod(Class<?> type, String name, Class<?> returnType) {
		try {
			Method method = type.getMethod(name);
			if (Modifier.isStatic(method.getModifiers()) || !returnType.isAssignableFrom(method.getReturnType())) {
				return null;
			}
			return method;
		}
		catch (NoSuchMethodException ex) {
			return null;
		}
	}

	/**
	 * Delegates everything to the wrapped callback and adds its MCP annotations.
	 */
	static final class AnnotatedToolCallback implements ToolCallback, ToolAnnotationsAware {

		private final ToolCallback delegate;

		private final McpSchema.@Nullable ToolAnnotations annotations;

		AnnotatedToolCallback(ToolCallback delegate, McpSchema.@Nullable ToolAnnotations annotations) {
			this.delegate = delegate;
			this.annotations = annotations;
		}

		ToolCallback getDelegate() {
			return this.delegate;
		}

		@Override
		public ToolDefinition getToolDefinition() {
			return this.delegate.getToolDefinition();
		}

		@Override
		public ToolMetadata getToolMetadata() {
			return this.delegate.getToolMetadata();
		}

		@Override
		public McpSchema.@Nullable ToolAnnotations getToolAnnotations() {
			return this.annotations;
		}

		@Override
		public String call(String toolInput) {
			return this.delegate.call(toolInput);
		}

		@Override
		public String call(String toolInput, @Nullable ToolContext toolContext) {
			return this.delegate.call(toolInput, toolContext);
		}

		@Override
		public String toString() {
			return "McpToolAnnotations[" + this.delegate + "]";
		}

	}

}
