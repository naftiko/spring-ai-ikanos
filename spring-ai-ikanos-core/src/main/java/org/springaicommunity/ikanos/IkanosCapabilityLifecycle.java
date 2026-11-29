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

import java.util.List;

import io.ikanos.Capability;
import io.ikanos.embedded.EmbeddedCapabilities;

import org.springframework.context.SmartLifecycle;
import org.springframework.util.Assert;

/**
 * Owns the outbound lifecycle of embedded Ikanos capabilities: starts every client adapter on
 * {@link #start()} and stops them on {@link #stop()}. The work is {@link EmbeddedCapabilities}';
 * this class adapts it to Spring's {@link SmartLifecycle}.
 *
 * <p>
 * Server adapters are never touched, so no port is bound and no MCP server runs.
 * {@code Capability.start()} is deliberately not used, because it starts server adapters too.
 *
 * <p>
 * {@link #close()} stops the client adapters for good and releases each capability's durability
 * store. Spring calls it when the context closes, for a {@code @Bean} like the auto-configured
 * one; call it yourself when you create the lifecycle without Spring.
 */
public class IkanosCapabilityLifecycle implements SmartLifecycle, AutoCloseable {

	private final EmbeddedCapabilities embedded;

	public IkanosCapabilityLifecycle(List<Capability> capabilities) {
		Assert.notNull(capabilities, "capabilities must not be null");
		this.embedded = EmbeddedCapabilities.of(capabilities);
	}

	public List<Capability> getCapabilities() {
		return this.embedded.capabilities();
	}

	@Override
	public void start() {
		this.embedded.start();
	}

	@Override
	public void stop() {
		this.embedded.stop();
	}

	@Override
	public boolean isRunning() {
		return this.embedded.isRunning();
	}

	/**
	 * Stop the client adapters and release the capabilities' durability stores. The
	 * capabilities cannot be started again.
	 */
	@Override
	public void close() {
		this.embedded.close();
	}

}
