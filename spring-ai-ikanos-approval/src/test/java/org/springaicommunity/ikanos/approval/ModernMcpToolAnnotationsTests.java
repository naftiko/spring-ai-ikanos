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

import java.util.List;
import java.util.Map;

import io.modelcontextprotocol.spec.McpSchema;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Converting the MCP Java SDK's modern tool annotations to the classic type the gate uses.
 * {@link ModernMcpToolAnnotations#byToolName} against a real server is covered by
 * {@code ModernMcpClientIntegrationTests} in the autoconfigure module.
 */
class ModernMcpToolAnnotationsTests {

	@Test
	void toClassicShouldKeepEveryHint() {
		McpSchema.ToolAnnotations classic = ModernMcpToolAnnotations
			.toClassic(io.modelcontextprotocol.modern.McpSchema.ToolAnnotations.builder()
				.title("Decommission")
				.readOnlyHint(false)
				.destructiveHint(true)
				.idempotentHint(true)
				.openWorldHint(false)
				.build());

		assertThat(classic.title()).isEqualTo("Decommission");
		assertThat(classic.readOnlyHint()).isFalse();
		assertThat(classic.destructiveHint()).isTrue();
		assertThat(classic.idempotentHint()).isTrue();
		assertThat(classic.openWorldHint()).isFalse();
		assertThat(classic.returnDirect()).isNull();
	}

	@Test
	void indexShouldKeyAnnotationsByTheGivenName() {
		Map<String, McpSchema.ToolAnnotations> index = ModernMcpToolAnnotations
			.index(List.of(tool("list-ships", true), tool("decommission-ship", false)), t -> "fleet_" + t.name());

		assertThat(index).containsOnlyKeys("fleet_list-ships", "fleet_decommission-ship");
		assertThat(index.get("fleet_list-ships").readOnlyHint()).isTrue();
	}

	@Test
	void indexShouldGiveNoAnnotationsToANameTwoToolsShare() {
		Map<String, McpSchema.ToolAnnotations> index = ModernMcpToolAnnotations
			.index(List.of(tool("delete-x", true), tool("delete_x", false)), t -> t.name().replace('-', '_'));

		assertThat(index).containsKey("delete_x");
		assertThat(index.get("delete_x")).as("neither tool's hints can be trusted for the shared name").isNull();
	}

	private static io.modelcontextprotocol.modern.McpSchema.Tool tool(String name, boolean readOnly) {
		return io.modelcontextprotocol.modern.McpSchema.Tool.builder(name, Map.of())
			.annotations(io.modelcontextprotocol.modern.McpSchema.ToolAnnotations.builder()
				.readOnlyHint(readOnly)
				.destructiveHint(!readOnly)
				.build())
			.build();
	}

	@Test
	void toClassicShouldGiveNullForNoAnnotations() {
		assertThat(ModernMcpToolAnnotations.toClassic(null)).isNull();
	}

	@Test
	void fromModernShouldReadTheAnnotationsOfAModernTool() {
		io.modelcontextprotocol.modern.McpSchema.Tool tool = io.modelcontextprotocol.modern.McpSchema.Tool
			.builder("list-ships", Map.of())
			.annotations(io.modelcontextprotocol.modern.McpSchema.ToolAnnotations.builder().readOnlyHint(true).build())
			.build();

		assertThat(ModernMcpToolAnnotations.fromModern(tool).readOnlyHint()).isTrue();
	}

	@Test
	void fromModernShouldGiveNullForAModernToolWithoutAnnotations() {
		io.modelcontextprotocol.modern.McpSchema.Tool tool = io.modelcontextprotocol.modern.McpSchema.Tool
			.builder("list-ships", Map.of())
			.build();

		assertThat(ModernMcpToolAnnotations.fromModern(tool)).isNull();
	}

}
