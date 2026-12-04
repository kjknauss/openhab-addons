/*
 * Copyright (c) 2010-2026 Contributors to the openHAB project
 *
 * See the NOTICE file(s) distributed with this work for additional
 * information.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License 2.0 which is available at
 * http://www.eclipse.org/legal/epl-2.0
 *
 * SPDX-License-Identifier: EPL-2.0
 */
package org.openhab.binding.adguardhome.internal;

import static org.openhab.binding.adguardhome.internal.AdGuardHomeBindingConstants.BINDING_ID;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.automation.annotation.ActionInput;
import org.openhab.core.automation.annotation.ActionOutput;
import org.openhab.core.automation.annotation.RuleAction;
import org.openhab.core.thing.binding.ThingActions;
import org.openhab.core.thing.binding.ThingActionsScope;
import org.openhab.core.thing.binding.ThingHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@link AdGuardHomeActions} provides rule actions for an AdGuard Home server.
 * Every action returns {@code true} if the server accepted the change.
 *
 * @author Keith Knauss - Initial contribution
 */
@ThingActionsScope(name = BINDING_ID)
@NonNullByDefault
public class AdGuardHomeActions implements ThingActions {

    private final Logger logger = LoggerFactory.getLogger(AdGuardHomeActions.class);

    private @Nullable AdGuardHomeHandler handler;

    @Override
    public void setThingHandler(@Nullable ThingHandler handler) {
        this.handler = (AdGuardHomeHandler) handler;
    }

    @Override
    public @Nullable ThingHandler getThingHandler() {
        return handler;
    }

    @FunctionalInterface
    private interface Operation {
        boolean run(AdGuardHomeHandler handler, AdGuardHomeConfiguration config)
                throws AdGuardHomeException, InterruptedException;
    }

    private boolean execute(String name, Operation operation) {
        AdGuardHomeHandler handler = this.handler;
        if (handler == null || !handler.isActive()) {
            logger.debug("Action {} skipped because the handler is not active", name);
            return false;
        }
        try {
            boolean success = operation.run(handler, handler.getConfiguration());
            handler.refreshAfterAction();
            return success;
        } catch (AdGuardHomeException e) {
            logger.warn("AdGuard Home action {} failed: {}", name, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        return false;
    }

    @RuleAction(label = "@text/action.pause-protection.label", description = "@text/action.pause-protection.description")
    public @ActionOutput(type = "java.lang.Boolean", label = "@text/action.output.success.label") boolean pauseProtection(
            @ActionInput(name = "seconds", label = "@text/action.input.seconds.label", description = "@text/action.input.seconds.description") long seconds) {
        if (seconds < 0) {
            return false;
        }
        return execute("pauseProtection", (handler, config) -> {
            handler.pauseProtection(config, seconds * 1000);
            return true;
        });
    }

    public static boolean pauseProtection(ThingActions actions, long seconds) {
        return ((AdGuardHomeActions) actions).pauseProtection(seconds);
    }

    @RuleAction(label = "@text/action.set-client-filtering.label", description = "@text/action.set-client-filtering.description")
    public @ActionOutput(type = "java.lang.Boolean", label = "@text/action.output.success.label") boolean setClientFiltering(
            @ActionInput(name = "client", label = "@text/action.input.client.label", description = "@text/action.input.client.description") String client,
            @ActionInput(name = "enabled", label = "@text/action.input.enabled.label", description = "@text/action.input.enabled.description") boolean enabled) {
        return execute("setClientFiltering", (handler, config) -> handler.setClientFiltering(config, client, enabled));
    }

    public static boolean setClientFiltering(ThingActions actions, String client, boolean enabled) {
        return ((AdGuardHomeActions) actions).setClientFiltering(client, enabled);
    }

    @RuleAction(label = "@text/action.refresh-filters.label", description = "@text/action.refresh-filters.description")
    public @ActionOutput(type = "java.lang.Boolean", label = "@text/action.output.success.label") boolean refreshFilters() {
        return execute("refreshFilters", (handler, config) -> {
            handler.refreshFilters(config);
            return true;
        });
    }

    public static boolean refreshFilters(ThingActions actions) {
        return ((AdGuardHomeActions) actions).refreshFilters();
    }

    @RuleAction(label = "@text/action.add-blocklist.label", description = "@text/action.add-blocklist.description")
    public @ActionOutput(type = "java.lang.Boolean", label = "@text/action.output.success.label") boolean addBlocklist(
            @ActionInput(name = "name", label = "@text/action.input.name.label", description = "@text/action.input.name.description") String name,
            @ActionInput(name = "url", label = "@text/action.input.url.label", description = "@text/action.input.url.description") String url) {
        return execute("addBlocklist", (handler, config) -> {
            handler.addBlocklist(config, name, url);
            return true;
        });
    }

    public static boolean addBlocklist(ThingActions actions, String name, String url) {
        return ((AdGuardHomeActions) actions).addBlocklist(name, url);
    }

    @RuleAction(label = "@text/action.remove-blocklist.label", description = "@text/action.remove-blocklist.description")
    public @ActionOutput(type = "java.lang.Boolean", label = "@text/action.output.success.label") boolean removeBlocklist(
            @ActionInput(name = "url", label = "@text/action.input.url.label", description = "@text/action.input.url.description") String url) {
        return execute("removeBlocklist", (handler, config) -> {
            handler.removeBlocklist(config, url);
            return true;
        });
    }

    public static boolean removeBlocklist(ThingActions actions, String url) {
        return ((AdGuardHomeActions) actions).removeBlocklist(url);
    }

    @RuleAction(label = "@text/action.enable-blocklist.label", description = "@text/action.enable-blocklist.description")
    public @ActionOutput(type = "java.lang.Boolean", label = "@text/action.output.success.label") boolean enableBlocklist(
            @ActionInput(name = "url", label = "@text/action.input.url.label", description = "@text/action.input.url.description") String url) {
        return execute("enableBlocklist", (handler, config) -> handler.setBlocklistEnabled(config, url, true));
    }

    public static boolean enableBlocklist(ThingActions actions, String url) {
        return ((AdGuardHomeActions) actions).enableBlocklist(url);
    }

    @RuleAction(label = "@text/action.disable-blocklist.label", description = "@text/action.disable-blocklist.description")
    public @ActionOutput(type = "java.lang.Boolean", label = "@text/action.output.success.label") boolean disableBlocklist(
            @ActionInput(name = "url", label = "@text/action.input.url.label", description = "@text/action.input.url.description") String url) {
        return execute("disableBlocklist", (handler, config) -> handler.setBlocklistEnabled(config, url, false));
    }

    public static boolean disableBlocklist(ThingActions actions, String url) {
        return ((AdGuardHomeActions) actions).disableBlocklist(url);
    }
}
