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
import org.openhab.core.thing.ThingStatusDetail;

/**
 * The {@link AdGuardHomeException} is thrown when a request to the AdGuard Home API fails.
 * Its message is a Thing status description, usually an {@code @text/} i18n reference.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
public class AdGuardHomeException extends Exception {

    private static final long serialVersionUID = 1L;

    /** Used as HTTP status when no response was received. */
    public static final int NO_RESPONSE = 0;

    private final ThingStatusDetail statusDetail;
    private final int httpStatus;

    public AdGuardHomeException(ThingStatusDetail statusDetail, String statusDescription, int httpStatus) {
        super(statusDescription);
        this.statusDetail = statusDetail;
        this.httpStatus = httpStatus;
    }

    public AdGuardHomeException(ThingStatusDetail statusDetail, String statusDescription, Throwable cause) {
        super(statusDescription, cause);
        this.statusDetail = statusDetail;
        this.httpStatus = NO_RESPONSE;
    }

    /**
     * @return the Thing status detail to report when this failure takes the Thing offline
     */
    public ThingStatusDetail getStatusDetail() {
        return statusDetail;
    }

    /**
     * @return the HTTP status of the response, or {@link #NO_RESPONSE}
     */
    public int getHttpStatus() {
        return httpStatus;
    }

    /**
     * @return {@code true} if the endpoint does not exist on this server, usually because it is an older version
     */
    public boolean isNotFound() {
        return httpStatus == 404;
    }

    /**
     * A rejected request reached the server and was refused for a reason specific to the request, so the server
     * itself is still usable.
     *
     * @return {@code true} if the server answered with a client error other than an authentication failure
     */
    public boolean isRejected() {
        return statusDetail == ThingStatusDetail.COMMUNICATION_ERROR && httpStatus >= 400 && httpStatus < 500;
    }
}
