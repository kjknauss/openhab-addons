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

import static org.openhab.binding.ipp.internal.IppBindingConstants.*;

import java.math.BigDecimal;
import java.net.MalformedURLException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import org.cups4j.CupsPrinter;
import org.cups4j.WhichJobsEnum;
import org.cups4j.ipp.attributes.Attribute;
import org.cups4j.ipp.attributes.AttributeGroup;
import org.cups4j.ipp.attributes.AttributeValue;
import org.cups4j.operations.ipp.IppGetPrinterAttributesOperation;
import org.eclipse.jdt.annotation.NonNullByDefault;
import org.eclipse.jdt.annotation.Nullable;
import org.openhab.binding.ipp.internal.IppPrinterStatus;
import org.openhab.binding.ipp.internal.IppPrinterStatus.Marker;
import org.openhab.core.config.core.Configuration;
import org.openhab.core.config.discovery.DiscoveryListener;
import org.openhab.core.config.discovery.DiscoveryResult;
import org.openhab.core.config.discovery.DiscoveryService;
import org.openhab.core.config.discovery.DiscoveryServiceRegistry;
import org.openhab.core.library.types.DecimalType;
import org.openhab.core.library.types.QuantityType;
import org.openhab.core.library.types.StringType;
import org.openhab.core.library.unit.Units;
import org.openhab.core.thing.Channel;
import org.openhab.core.thing.ChannelUID;
import org.openhab.core.thing.Thing;
import org.openhab.core.thing.ThingStatus;
import org.openhab.core.thing.ThingStatusDetail;
import org.openhab.core.thing.ThingTypeUID;
import org.openhab.core.thing.ThingUID;
import org.openhab.core.thing.binding.BaseThingHandler;
import org.openhab.core.thing.binding.builder.ChannelBuilder;
import org.openhab.core.types.Command;
import org.openhab.core.types.RefreshType;
import org.openhab.core.types.UnDefType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import ch.ethz.vppserver.ippclient.IppResult;

/**
 * The {@link IppPrinterHandler} is responsible for handling commands, which are sent
 * to one of the channels.
 *
 * @author Tobias Braeutigam - Initial contribution
 * @author Keith Knauss - Add printer status and marker level channels, validate the printer URL
 */
@NonNullByDefault
public class IppPrinterHandler extends BaseThingHandler implements DiscoveryListener {

    /**
     * Refresh interval defaults to every minute (60s)
     */
    private static final int DEFAULT_REFRESH_INTERVAL_IN_SECONDS = 60;

    private static final String REQUESTING_USER_NAME = "openhab";
    private static final String PRINTER_ATTRIBUTES_TAG = "printer-attributes-tag";

    private final Logger logger = LoggerFactory.getLogger(IppPrinterHandler.class);

    private @Nullable URL url;
    private @Nullable CupsPrinter printer;

    private @Nullable ScheduledFuture<?> refreshJob;

    private final DiscoveryServiceRegistry discoveryServiceRegistry;

    public IppPrinterHandler(Thing thing, DiscoveryServiceRegistry discoveryServiceRegistry) {
        super(thing);
        this.discoveryServiceRegistry = discoveryServiceRegistry;
    }

    @Override
    public void initialize() {
        Configuration config = getThing().getConfiguration();
        String name = (String) config.get(PRINTER_PARAMETER_NAME);
        Object urlConfig = config.get(PRINTER_PARAMETER_URL);
        try {
            if (urlConfig instanceof URL newUrl) {
                url = newUrl;
            } else if (urlConfig instanceof String urlString && !urlString.isBlank()) {
                url = parsePrinterUrl(urlString.trim());
            } else {
                updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, "The printer URL is missing");
                return;
            }
            printer = new CupsPrinter(null, url, name);
        } catch (MalformedURLException | IllegalArgumentException e) {
            updateStatus(ThingStatusDetail.CONFIGURATION_ERROR, "Invalid printer URL '" + urlConfig + "': "
                    + e.getMessage() + ". Use the complete URL, for example http://192.168.1.50:631/ipp/print");
            return;
        }

        int refresh = DEFAULT_REFRESH_INTERVAL_IN_SECONDS;
        Object obj = config.get(PRINTER_PARAMETER_REFRESH_INTERVAL);
        if (obj != null) {
            BigDecimal ref = (BigDecimal) obj;
            refresh = ref.intValue();
        }

        updateStatus(ThingStatus.UNKNOWN);
        deviceOnlineWatchdog(refresh);
        discoveryServiceRegistry.addDiscoveryListener(this);
    }

    /**
     * Validates the configured printer URL. It must be a complete http or https URL with an explicit port, such as
     * {@code http://192.168.1.50:631/ipp/print}: cups4j always connects to the URL's port and fails without one.
     */
    static URL parsePrinterUrl(String configuredUrl) throws MalformedURLException {
        URI uri;
        try {
            uri = new URI(configuredUrl);
        } catch (URISyntaxException e) {
            throw new MalformedURLException(e.getMessage());
        }
        String scheme = uri.getScheme();
        if (!"http".equalsIgnoreCase(scheme) && !"https".equalsIgnoreCase(scheme)) {
            throw new MalformedURLException("the URL must start with http:// or https://");
        }
        if (uri.getHost() == null) {
            throw new MalformedURLException("the URL has no host");
        }
        if (uri.getPort() == -1) {
            throw new MalformedURLException("the URL has no port");
        }
        return uri.toURL();
    }

    @Override
    public void dispose() {
        stopRefreshJob();
        logger.debug("IppPrinterHandler {} disposed.", url);
        super.dispose();
    }

    private void deviceOnlineWatchdog(int refresh) {
        stopRefreshJob();
        refreshJob = scheduler.scheduleWithFixedDelay(() -> {
            try {
                onDeviceStateChanged(printer);
            } catch (Exception e) {
                logger.debug("Exception occurred during execution: {}", e.getMessage(), e);
            }
        }, 0, refresh, TimeUnit.SECONDS);
    }

    private void stopRefreshJob() {
        ScheduledFuture<?> localRefreshJob = refreshJob;
        if (localRefreshJob != null && !localRefreshJob.isCancelled()) {
            localRefreshJob.cancel(true);
            refreshJob = null;
        }
    }

    @Override
    public void handleCommand(ChannelUID channelUID, Command command) {
        if (command instanceof RefreshType) {
            onDeviceStateChanged(printer);
            return;
        }
    }

    public void onDeviceStateChanged(@Nullable CupsPrinter device) {
        if (device != null && device.getPrinterURL().equals(url)) {
            boolean online = false;
            @Nullable
            String error = null;
            try {
                updateState(JOBS_CHANNEL, new DecimalType(device.getJobs(WhichJobsEnum.ALL, "", false).size()));
                online = true;
            } catch (Exception e) {
                error = e.getMessage();
                logger.debug("error updating jobs channel, reason: {}", e.getMessage());
            }
            try {
                updateState(WAITING_JOBS_CHANNEL,
                        new DecimalType(device.getJobs(WhichJobsEnum.NOT_COMPLETED, "", false).size()));
                online = true;
            } catch (Exception e) {
                error = e.getMessage();
                logger.debug("error updating waiting-jobs channel, reason: {}", e.getMessage());
            }
            try {
                updateState(DONE_JOBS_CHANNEL,
                        new DecimalType(device.getJobs(WhichJobsEnum.COMPLETED, "", false).size()));
                online = true;
            } catch (Exception e) {
                error = e.getMessage();
                logger.debug("error updating done-jobs channel, reason: {}", e.getMessage());
            }
            try {
                updatePrinterStatus(device);
                online = true;
            } catch (Exception e) {
                error = e.getMessage();
                logger.debug("error updating printer attributes, reason: {}", e.getMessage(), e);
            }
            if (online) {
                updateStatus(ThingStatus.ONLINE);
            } else {
                updateStatus(ThingStatusDetail.COMMUNICATION_ERROR, error);
            }
        }
    }

    private void updatePrinterStatus(CupsPrinter device) throws Exception {
        URL printerUrl = device.getPrinterURL();
        Map<String, String> request = new HashMap<>();
        request.put("requesting-user-name", REQUESTING_USER_NAME);
        request.put("requested-attributes", String.join(" ", IppPrinterStatus.REQUESTED_ATTRIBUTES));
        IppResult result = new IppGetPrinterAttributesOperation(printerUrl.getPort()).request(device, printerUrl,
                request, null);

        IppPrinterStatus status = IppPrinterStatus.fromAttributes(printerAttributes(result));

        String state = status.state();
        updateState(STATUS_CHANNEL, state != null ? new StringType(state) : UnDefType.UNDEF);
        String stateMessage = status.stateMessage();
        updateState(STATE_MESSAGE_CHANNEL, stateMessage != null ? new StringType(stateMessage) : UnDefType.UNDEF);
        updateState(STATE_REASONS_CHANNEL, status.stateReasons().isEmpty() ? new StringType("none")
                : new StringType(String.join(",", status.stateReasons())));

        String makeAndModel = status.makeAndModel();
        if (makeAndModel != null && !makeAndModel.equals(getThing().getProperties().get(Thing.PROPERTY_MODEL_ID))) {
            updateProperty(Thing.PROPERTY_MODEL_ID, makeAndModel);
        }

        updateMarkerChannels(status.markers());
        for (Marker marker : status.markers()) {
            Integer level = marker.level();
            updateState(markerChannelId(marker),
                    level != null ? new QuantityType<>(level, Units.PERCENT) : UnDefType.UNDEF);
        }
    }

    /**
     * Flattens the printer attributes group of a Get-Printer-Attributes response into attribute name to values.
     * cups4j collects the additional values of a 1setOf attribute in the same {@link Attribute}.
     */
    private static Map<String, List<String>> printerAttributes(IppResult result) {
        Map<String, List<String>> attributes = new HashMap<>();
        for (AttributeGroup group : result.getAttributeGroupList()) {
            if (!PRINTER_ATTRIBUTES_TAG.equals(group.getTagName())) {
                continue;
            }
            for (Attribute attribute : group.getAttribute()) {
                String name = attribute.getName();
                if (name == null) {
                    continue;
                }
                attributes.put(name, attribute.getAttributeValue().stream().map(AttributeValue::getValue)
                        .filter(Objects::nonNull).toList());
            }
        }
        return attributes;
    }

    private static String markerChannelId(Marker marker) {
        return MARKER_CHANNEL_PREFIX + marker.index();
    }

    /**
     * Adds a marker level channel for every marker the printer reports and removes channels of markers that are gone.
     * The thing is only edited when the set of markers or their descriptions changed, so repeated polls are no-ops.
     */
    private void updateMarkerChannels(List<Marker> markers) {
        // A printer that is asleep or busy may answer without marker attributes; keep the existing channels then.
        if (markers.isEmpty()) {
            return;
        }

        Map<String, Channel> expected = new LinkedHashMap<>();
        for (Marker marker : markers) {
            ChannelUID channelUID = new ChannelUID(getThing().getUID(), markerChannelId(marker));
            Map<String, String> properties = new HashMap<>();
            properties.put(MARKER_PROPERTY_NAME, marker.name());
            String color = marker.color();
            if (color != null) {
                properties.put(MARKER_PROPERTY_COLOR, color);
            }
            String type = marker.type();
            if (type != null) {
                properties.put(MARKER_PROPERTY_TYPE, type);
            }
            expected.put(channelUID.getId(), ChannelBuilder.create(channelUID, "Number:Dimensionless")
                    .withType(MARKER_LEVEL_CHANNEL_TYPE).withLabel(marker.name()).withProperties(properties).build());
        }

        List<Channel> current = getThing().getChannels();
        List<Channel> currentMarkers = current.stream()
                .filter(c -> MARKER_LEVEL_CHANNEL_TYPE.equals(c.getChannelTypeUID())).toList();
        boolean unchanged = currentMarkers.size() == expected.size() && currentMarkers.stream().allMatch(c -> {
            Channel e = expected.get(c.getUID().getId());
            return e != null && Objects.equals(e.getLabel(), c.getLabel())
                    && e.getProperties().equals(c.getProperties());
        });
        if (unchanged) {
            return;
        }

        List<Channel> channels = new ArrayList<>(
                current.stream().filter(c -> !MARKER_LEVEL_CHANNEL_TYPE.equals(c.getChannelTypeUID())).toList());
        channels.addAll(expected.values());
        updateThing(editThing().withChannels(channels).build());
    }

    @Override
    public void thingDiscovered(DiscoveryService source, DiscoveryResult result) {
        if (result.getThingUID().equals(getThing().getUID())) {
            updateStatus(ThingStatus.ONLINE);
        }
    }

    @Override
    public void thingRemoved(DiscoveryService source, ThingUID thingUID) {
        if (thingUID.equals(getThing().getUID())) {
            updateStatus(ThingStatus.OFFLINE);
        }
    }

    @Override
    public @Nullable Collection<ThingUID> removeOlderResults(DiscoveryService source, Instant timestamp,
            @Nullable Collection<ThingTypeUID> thingTypeUIDs, @Nullable ThingUID bridgeUID) {
        return Set.of();
    }
}
