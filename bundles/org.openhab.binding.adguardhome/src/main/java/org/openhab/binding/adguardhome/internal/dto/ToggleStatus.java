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
 * The {@link ToggleStatus} is the response of status endpoints that report whether a feature is enabled, such as
 * {@code GET /control/safebrowsing/status} and {@code GET /control/parental/status}.
 *
 * @author Keith Knauss - Initial contribution
 */
public class ToggleStatus {
    /** Servers before v0.107.79 report parental control as {@code enable}. */
    @SerializedName(value = "enabled", alternate = { "enable" })
    public @Nullable Boolean enabled;
}
