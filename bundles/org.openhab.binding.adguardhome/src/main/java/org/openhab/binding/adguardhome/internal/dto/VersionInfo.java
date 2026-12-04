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
 * The {@link VersionInfo} is the response of {@code POST /control/version.json}.
 *
 * @author Keith Knauss - Initial contribution
 */
public class VersionInfo {
    /** {@code true} if update checks are disabled on the server; the other fields are then absent. */
    public @Nullable Boolean disabled;
    @SerializedName("new_version")
    public @Nullable String newVersion;
}
