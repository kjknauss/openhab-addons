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

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.type.ChannelTypeUID;

/**
 * The {@link AdGuardHomeBindingConstants} class defines common constants, which are
 * used across the whole binding.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
public class AdGuardHomeBindingConstants {

    public static final String BINDING_ID = "adguardhome";

    public static final ThingTypeUID THING_TYPE_SERVER = new ThingTypeUID(BINDING_ID, "server");

    // Control channels
    public static final String CHANNEL_PROTECTION = "protection";
    public static final String CHANNEL_PROTECTION_PAUSE = "protection-pause";
    public static final String CHANNEL_FILTERING = "filtering";
    public static final String CHANNEL_SAFE_BROWSING = "safe-browsing";
    public static final String CHANNEL_PARENTAL_CONTROL = "parental-control";
    public static final String CHANNEL_SAFE_SEARCH = "safe-search";
    public static final String CHANNEL_QUERY_LOG = "query-log";
    public static final String CHANNEL_ACTION = "action";

    // Statistics channels
    public static final String CHANNEL_DNS_QUERIES = "dns-queries";
    public static final String CHANNEL_BLOCKED_QUERIES = "blocked-queries";
    public static final String CHANNEL_BLOCKED_RATIO = "blocked-ratio";
    public static final String CHANNEL_SAFE_BROWSING_BLOCKED = "safe-browsing-blocked";
    public static final String CHANNEL_PARENTAL_BLOCKED = "parental-blocked";
    public static final String CHANNEL_SAFE_SEARCH_ENFORCED = "safe-search-enforced";
    public static final String CHANNEL_AVERAGE_PROCESSING_TIME = "average-processing-time";
    public static final String CHANNEL_RULES_COUNT = "rules-count";

    // Status channels
    public static final String CHANNEL_RUNNING = "running";
    public static final String CHANNEL_LATEST_VERSION = "latest-version";
    public static final String CHANNEL_UPDATE_AVAILABLE = "update-available";

    // Client channels, created dynamically for each persistent client configured in AdGuard Home
    public static final ChannelTypeUID CHANNEL_TYPE_CLIENT_FILTERING = new ChannelTypeUID(BINDING_ID,
            "client-filtering");
    public static final ChannelTypeUID CHANNEL_TYPE_CLIENT_SAFE_BROWSING = new ChannelTypeUID(BINDING_ID,
            "client-safe-browsing");
    public static final ChannelTypeUID CHANNEL_TYPE_CLIENT_PARENTAL_CONTROL = new ChannelTypeUID(BINDING_ID,
            "client-parental-control");
    public static final ChannelTypeUID CHANNEL_TYPE_CLIENT_SAFE_SEARCH = new ChannelTypeUID(BINDING_ID,
            "client-safe-search");
    public static final ChannelTypeUID CHANNEL_TYPE_CLIENT_USE_GLOBAL_SETTINGS = new ChannelTypeUID(BINDING_ID,
            "client-use-global-settings");
    public static final String CLIENT_CHANNEL_PREFIX = "client-";
    /** Channel property holding the AdGuard Home name of the client a client channel belongs to. */
    public static final String PROPERTY_CLIENT_NAME = "clientName";
    // Fields of the client objects of the AdGuard Home API
    public static final String FIELD_USE_GLOBAL_SETTINGS = "use_global_settings";
    public static final String FIELD_SAFE_SEARCH = "safe_search";

    // Values of the action channel
    public static final String ACTION_REFRESH_FILTERS = "refreshFilters";
    public static final String ACTION_CLEAR_DNS_CACHE = "clearDnsCache";
    public static final String ACTION_CHECK_FOR_UPDATE = "checkForUpdate";
}
