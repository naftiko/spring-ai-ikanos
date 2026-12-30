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

/**
 * How the bridge treats a tool whose capability declares an {@code authorization} requirement
 * (scopes or claims the caller must hold), on the tool or on its MCP adapter, or whose MCP adapter
 * declares {@code authentication} (any caller, as a remote server refuses a call without a token).
 *
 * <p>
 * On a remote Ikanos MCP server the requirement is checked against the validated access token.
 * In-JVM there is no token: the requirement is checked against the claims an
 * {@link IkanosCallerClaimsResolver} returns.
 */
public enum ToolAuthorizationMode {

	/**
	 * Check each call against the caller's claims; a call that falls short is denied and returned
	 * to the model as {@code "Denied: <reason>"}, as is a call with no claims. Building the provider
	 * fails, naming the tools, when a tool has a requirement and no
	 * {@link IkanosCallerClaimsResolver} is set.
	 */
	ENFORCE,

	/**
	 * No check: the application authorizes tool calls itself. An explicit opt-out, logged at
	 * {@code WARN} with the tools whose requirement is not checked. Claims, when a resolver
	 * returns them, still reach {@code {{auth.claims...}}} templates.
	 */
	NONE

}
