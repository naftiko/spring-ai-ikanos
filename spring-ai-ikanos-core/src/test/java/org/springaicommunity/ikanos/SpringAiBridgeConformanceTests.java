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

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import io.ikanos.Capability;
import io.ikanos.approval.ToolHints;
import io.ikanos.embedded.tck.EmbeddedBridge;
import io.ikanos.embedded.tck.EmbeddedBridgeConformanceTest;
import io.modelcontextprotocol.spec.McpSchema;
import org.springaicommunity.ikanos.approval.ToolAnnotationsAware;
import org.springaicommunity.ikanos.approval.ToolApprovalDecision;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.execution.ToolExecutionException;

/**
 * The cases every Ikanos bridge must pass ({@code ikanos-embedded-tck}), run against the Spring AI
 * bridge: an {@link IkanosToolCallbackProvider} with an approving handler, called the way
 * Spring AI's tool-calling loop calls a {@link ToolCallback}.
 */
class SpringAiBridgeConformanceTests extends EmbeddedBridgeConformanceTest {

	/** Starts the message Spring AI's {@code ToolExecutionException} carries for a capability error. */
	private static final String ERROR_PREFIX = "Error calling tool: ";

	@Override
	protected EmbeddedBridge bridge(List<Capability> capabilities, Set<String> exposeNamespaces,
			String toolNamePrefix) {
		IkanosToolCallbackProvider provider = IkanosToolCallbackProvider.builder()
			.capabilities(capabilities)
			.exposeNamespaces(exposeNamespaces)
			.toolNamePrefix(toolNamePrefix)
			.approvalHandler((request) -> ToolApprovalDecision.approve())
			.build();
		Map<String, ToolCallback> byName = new LinkedHashMap<>();
		for (ToolCallback callback : provider.getToolCallbacks()) {
			byName.put(callback.getToolDefinition().name(), callback);
		}
		return new EmbeddedBridge() {

			@Override
			public List<String> toolNames() {
				return List.copyOf(byName.keySet());
			}

			@Override
			public String description(String exposedName) {
				return byName.get(exposedName).getToolDefinition().description();
			}

			@Override
			public ToolHints hints(String exposedName) {
				McpSchema.ToolAnnotations annotations = ((ToolAnnotationsAware) byName.get(exposedName))
					.getToolAnnotations();
				return (annotations != null) ? new ToolHints(annotations.readOnlyHint(), annotations.destructiveHint())
						: ToolHints.NONE;
			}

			@Override
			public BridgeResult call(String exposedName, String jsonArguments) {
				try {
					return new BridgeResult.Text(byName.get(exposedName).call(jsonArguments));
				}
				catch (ToolExecutionException ex) {
					String message = ex.getCause().getMessage();
					return message.startsWith(ERROR_PREFIX) ? new BridgeResult.VisibleError(message)
							: new BridgeResult.Failure(message);
				}
			}

		};
	}

}
