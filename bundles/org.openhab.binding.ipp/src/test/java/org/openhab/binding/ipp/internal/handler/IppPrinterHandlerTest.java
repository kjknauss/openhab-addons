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
package org.openhab.binding.ipp.internal.handler;

import static org.junit.jupiter.api.Assertions.*;

import java.net.MalformedURLException;

import org.eclipse.jdt.annotation.NonNullByDefault;
import org.junit.jupiter.api.Test;

/**
 * Tests for the printer URL handling of {@link IppPrinterHandler}.
 *
 * @author Keith Knauss - Initial contribution
 */
@NonNullByDefault
class IppPrinterHandlerTest {

    @Test
    void acceptsCompleteUrls() throws MalformedURLException {
        assertEquals("http://192.168.1.50:631/printers/office",
                IppPrinterHandler.parsePrinterUrl("http://192.168.1.50:631/printers/office").toString());
        assertEquals("http://192.168.20.110:631/ipp/print",
                IppPrinterHandler.parsePrinterUrl("http://192.168.20.110:631/ipp/print").toString());
        assertEquals("https://printer.local:443/ipp/print",
                IppPrinterHandler.parsePrinterUrl("https://printer.local:443/ipp/print").toString());
    }

    @Test
    void rejectsIncompleteUrls() {
        assertThrows(MalformedURLException.class, () -> IppPrinterHandler.parsePrinterUrl(""));
        assertThrows(MalformedURLException.class, () -> IppPrinterHandler.parsePrinterUrl("192.168.20.110"));
        assertThrows(MalformedURLException.class, () -> IppPrinterHandler.parsePrinterUrl("http://192.168.20.110"));
        assertThrows(MalformedURLException.class,
                () -> IppPrinterHandler.parsePrinterUrl("http://192.168.20.110/ipp/print"));
        assertThrows(MalformedURLException.class,
                () -> IppPrinterHandler.parsePrinterUrl("ipp://192.168.20.110:631/ipp/print"));
        assertThrows(MalformedURLException.class, () -> IppPrinterHandler.parsePrinterUrl("http:///ipp/print"));
        assertThrows(MalformedURLException.class, () -> IppPrinterHandler.parsePrinterUrl("http://printer local/ipp"));
    }
}
