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
package org.openhab.binding.adguardhome.internal.dto;

import java.util.List;

import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.annotations.SerializedName;

/**
 * The {@link FilteringStatus} is the response of {@code GET /control/filtering/status}.
 *
 * @author Keith Knauss - Initial contribution
 */
public class FilteringStatus {
    public @Nullable Boolean enabled;
    public @Nullable List<Filter> filters;

    /**
     * A blocklist configured in AdGuard Home.
     */
    public static class Filter {
        public @Nullable String name;
        public @Nullable String url;
        public @Nullable Boolean enabled;
        @SerializedName("rules_count")
        public @Nullable Double rulesCount;
    }
}
