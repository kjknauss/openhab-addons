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
 * The {@link Statistics} is the response of {@code GET /control/stats}. The counters cover the statistics retention
 * interval configured in AdGuard Home.
 *
 * @author Keith Knauss - Initial contribution
 */
public class Statistics {
    @SerializedName("num_dns_queries")
    public @Nullable Double numDnsQueries;
    @SerializedName("num_blocked_filtering")
    public @Nullable Double numBlockedFiltering;
    @SerializedName("num_replaced_safebrowsing")
    public @Nullable Double numReplacedSafebrowsing;
    @SerializedName("num_replaced_safesearch")
    public @Nullable Double numReplacedSafesearch;
    @SerializedName("num_replaced_parental")
    public @Nullable Double numReplacedParental;
    /** Average processing time of a DNS query in seconds. */
    @SerializedName("avg_processing_time")
    public @Nullable Double avgProcessingTime;
}
