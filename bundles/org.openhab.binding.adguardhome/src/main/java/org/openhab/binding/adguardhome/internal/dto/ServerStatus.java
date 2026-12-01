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

import org.eclipse.jdt.annotation.Nullable;

import com.google.gson.annotations.SerializedName;

/**
 * The {@link ServerStatus} is the response of {@code GET /control/status}.
 *
 * @author Keith Knauss - Initial contribution
 */
public class ServerStatus {
    public @Nullable String version;
    public @Nullable Boolean running;
    @SerializedName("protection_enabled")
    public @Nullable Boolean protectionEnabled;
    /** Remaining time of a protection pause in milliseconds, 0 if protection is not paused. */
    @SerializedName("protection_disabled_duration")
    public @Nullable Double protectionDisabledDuration;
}
