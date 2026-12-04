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

import static org.openhab.binding.adguardhome.internal.AdGuardHomeBindingConstants.*;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.core.thing.type.ChannelTypeUID;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

/**
 * The {@link ClientSetting} enumerates the settings of a persistent AdGuard Home client that have a channel.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
enum ClientSetting {
    USE_GLOBAL_SETTINGS(CHANNEL_TYPE_CLIENT_USE_GLOBAL_SETTINGS, "-use-global-settings", "Use Global Settings",
            "the use of the global protection settings", FIELD_USE_GLOBAL_SETTINGS),
    FILTERING(CHANNEL_TYPE_CLIENT_FILTERING, "", "Filtering", "filtering", "filtering_enabled"),
    SAFE_BROWSING(CHANNEL_TYPE_CLIENT_SAFE_BROWSING, "-safe-browsing", "Safe Browsing", "safe browsing",
            "safebrowsing_enabled"),
    PARENTAL_CONTROL(CHANNEL_TYPE_CLIENT_PARENTAL_CONTROL, "-parental-control", "Parental Control", "parental control",
            "parental_enabled"),
    /** Safe search is a settings object of its own, whose {@code enabled} flag is the setting. */
    SAFE_SEARCH(CHANNEL_TYPE_CLIENT_SAFE_SEARCH, "-safe-search", "Safe Search", "safe search", FIELD_SAFE_SEARCH);

    private static final String ENABLED = "enabled";

    final ChannelTypeUID channelTypeUID;
    /** Appended to the client's channel ID base; filtering has none, so its channel keeps the original ID. */
    final String idSuffix;
    final String label;
    final String description;
    private final String field;

    ClientSetting(ChannelTypeUID channelTypeUID, String idSuffix, String label, String description, String field) {
        this.channelTypeUID = channelTypeUID;
        this.idSuffix = idSuffix;
        this.label = label;
        this.description = description;
        this.field = field;
    }

    String channelId(String baseId) {
        return baseId + idSuffix;
    }

    static @Nullable ClientSetting fromChannelType(@Nullable ChannelTypeUID channelTypeUID) {
        for (ClientSetting setting : values()) {
            if (setting.channelTypeUID.equals(channelTypeUID)) {
                return setting;
            }
        }
        return null;
    }

    /**
     * @return the value the client stores for this setting, or {@code null} if it is missing
     */
    @Nullable
    Boolean getStored(JsonObject client) {
        if (this == SAFE_SEARCH) {
            JsonElement safeSearch = client.get(field);
            return safeSearch != null && safeSearch.isJsonObject()
                    ? AdGuardHomeHandler.getBoolean(safeSearch.getAsJsonObject(), ENABLED)
                    : null;
        }
        return AdGuardHomeHandler.getBoolean(client, field);
    }

    /**
     * Changes the value stored for this setting in client data, keeping the other safe search options.
     */
    void setStored(JsonObject data, boolean enabled) {
        if (this == SAFE_SEARCH) {
            JsonElement existing = data.get(field);
            JsonObject safeSearch = existing != null && existing.isJsonObject() ? existing.getAsJsonObject().deepCopy()
                    : new JsonObject();
            safeSearch.addProperty(ENABLED, enabled);
            data.add(field, safeSearch);
        } else {
            data.addProperty(field, enabled);
        }
    }
}
