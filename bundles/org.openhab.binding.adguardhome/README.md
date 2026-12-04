# AdGuard Home Binding

This binding integrates [AdGuard Home](https://adguard.com/adguard-home/overview.html), a network-wide DNS server that blocks ads and trackers.
It communicates with the server through the AdGuard Home REST API.
It can switch protection and the individual protection features, pause protection for a while, trigger maintenance actions and show the server statistics.

## Prerequisites

- AdGuard Home v0.107.27 or newer.
- The openHAB server must be able to reach the AdGuard Home web interface.
- The binding uses the credentials of an AdGuard Home user, which are set during the AdGuard Home setup.

## Supported Things

- `server`: An AdGuard Home server.

## Discovery

Discovery is not supported.
Things must be added manually.

## Thing Configuration

### `server` Thing Configuration

| Name            | Type    | Description                                                                              | Default | Required | Advanced |
|-----------------|---------|------------------------------------------------------------------------------------------|---------|----------|----------|
| hostname        | text    | Hostname or IP address of the AdGuard Home server, without `http://`                     | N/A     | yes      | no       |
| port            | integer | Port of the AdGuard Home web interface                                                   | 80      | no       | no       |
| useHttps        | boolean | Connect using HTTPS; the server needs a certificate trusted by openHAB                   | false   | no       | yes      |
| username        | text    | Username of an AdGuard Home user                                                         | N/A     | no       | no       |
| password        | text    | Password of the AdGuard Home user                                                        | N/A     | no       | no       |
| refreshInterval | integer | Interval in seconds between polls of the server                                          | 30      | no       | yes      |

The port is the one used to open the AdGuard Home web interface in a browser, not the DNS port 53.
Username and password can only be left empty if authentication is turned off in AdGuard Home.

## Thing Properties

When the server is online, the Thing shows the AdGuard Home version as the firmware version property.

## Channels

| Channel                 | Type                 | Read/Write | Advanced | Description                                                                                |
|-------------------------|----------------------|------------|----------|--------------------------------------------------------------------------------------------|
| protection              | Switch               | RW         | no       | Enables or disables all AdGuard Home protection                                            |
| protection-pause        | Number:Time          | RW         | no       | Remaining pause time of protection. Send a duration to pause protection, or 0 to resume it |
| filtering               | Switch               | RW         | no       | Enables or disables blocking by the configured filter lists                                |
| safe-browsing           | Switch               | RW         | no       | Enables or disables blocking of malware and phishing domains                               |
| parental-control        | Switch               | RW         | no       | Enables or disables blocking of adult content domains                                      |
| safe-search             | Switch               | RW         | no       | Enables or disables enforcing safe search on supported search engines                      |
| query-log               | Switch               | RW         | yes      | Enables or disables logging of DNS queries                                                 |
| action                  | String               | W          | no       | Triggers a one-time action, see below                                                      |
| dns-queries             | Number               | R          | no       | Number of DNS queries                                                                      |
| blocked-queries         | Number               | R          | no       | Number of DNS queries blocked by filter lists                                              |
| blocked-ratio           | Number:Dimensionless | R          | no       | Share of DNS queries blocked by filter lists                                               |
| safe-browsing-blocked   | Number               | R          | no       | Number of requests blocked by safe browsing                                                |
| parental-blocked        | Number               | R          | no       | Number of requests blocked by parental control                                             |
| safe-search-enforced    | Number               | R          | no       | Number of searches where safe search was enforced                                          |
| average-processing-time | Number:Time          | R          | no       | Average time the server took to answer a DNS query                                         |
| rules-count             | Number               | R          | yes      | Number of rules in all enabled blocklists                                                  |
| running                 | Switch               | R          | yes      | Whether the DNS server is running                                                          |
| latest-version          | String               | R          | yes      | Latest AdGuard Home version reported by the update check                                   |
| update-available        | Switch               | R          | yes      | Whether a newer AdGuard Home version is available                                          |

The statistics channels cover the statistics retention period set in AdGuard Home (24 hours by default), so they are not reset at midnight.

The `protection-pause` channel accepts durations with a unit, for example `15 min`.
A plain number is taken as seconds.
While protection is not paused the channel shows 0.

The `action` channel accepts these commands:

| Command          | Description                                  |
|------------------|----------------------------------------------|
| `refreshFilters` | Downloads updates of all filter lists        |
| `clearDnsCache`  | Clears the DNS cache of the server           |
| `checkForUpdate` | Asks the server to check for a newer version |

To reduce the load on the server, the binding only reads the data needed by linked channels.
The update check is repeated at most once per hour, unless `checkForUpdate` is sent.

### Client Channels

For each client added under _Settings → Client settings_ in AdGuard Home, the binding adds these `Switch` channels.
All of them are advanced channels.

| Channel suffix         | Label suffix          | Description                                                       |
|------------------------|-----------------------|-------------------------------------------------------------------|
| `-use-global-settings` | `Use Global Settings` | Whether the client uses the global protection settings            |
| _(none)_               | `Filtering`           | Enables or disables blocking by the filter lists for the client   |
| `-safe-browsing`       | `Safe Browsing`       | Enables or disables blocking of malware and phishing domains      |
| `-parental-control`    | `Parental Control`    | Enables or disables blocking of adult content domains             |
| `-safe-search`         | `Safe Search`         | Enables or disables enforcing safe search on search engines       |

The channel IDs are derived from the client name, for example `client-kid-tablet` (filtering) and `client-kid-tablet-safe-search` for a client named "Kid Tablet".
The labels are the client name followed by the label suffix, for example "Kid Tablet Safe Search".
The binding adds and removes these channels when clients are added or removed in AdGuard Home.
Renaming a client in AdGuard Home replaces its channels, so its items must be linked again.
Clients that AdGuard Home only knows from DNS traffic or DHCP have no settings of their own and get no channels.

For example, global protection can stay on for the children's devices while filtering is turned off for a parent's device.

- If the client uses the global settings, its filtering, safe browsing, parental control and safe search channels show the global states.
- Switching one of them to the other state turns off _Use global settings_ for the client and copies the current global filtering, safe browsing, parental control and safe search settings to it, so that only the switched setting changes.
- If the client has its own settings, only the switched setting is changed.
  The search engines selected for safe search are kept.
- Turning `-use-global-settings` on makes the client use the global settings again.
- Turning `-use-global-settings` off copies the current global settings to the client, replacing the settings it had before, so its protection does not change until one of its other channels is switched.

## Rule Actions

The binding provides rule actions for the `server` Thing.
Each action returns `true` if the server accepted the change.

| Action                                | Description                                                   |
|---------------------------------------|---------------------------------------------------------------|
| `pauseProtection(seconds)`            | Pauses protection for the given seconds; 0 resumes it         |
| `setClientFiltering(client, enabled)` | Enables or disables filtering for the client with this name   |
| `refreshFilters()`                    | Downloads updates of all filter lists                         |
| `addBlocklist(name, url)`             | Adds a blocklist                                              |
| `removeBlocklist(url)`                | Removes the blocklist with this URL                           |
| `enableBlocklist(url)`                | Enables the blocklist with this URL                           |
| `disableBlocklist(url)`               | Disables the blocklist with this URL                          |

Example in a JavaScript rule:

```javascript
var adguard = actions.thingActions("adguardhome", "adguardhome:server:home");
adguard.pauseProtection(600);
```

Example in a DSL rule:

```java
val adguard = getActions("adguardhome", "adguardhome:server:home")
adguard.pauseProtection(600)
```

## Full Example

### Thing Configuration

```java
Thing adguardhome:server:home "AdGuard Home" [ hostname="192.168.0.203", port=80, username="admin", password="secret" ]
```

### Item Configuration

```java
Switch               AdGuard_Protection     "Protection"                  { channel="adguardhome:server:home:protection" }
Number:Time          AdGuard_Pause          "Protection pause [%.0f min]" { channel="adguardhome:server:home:protection-pause", unit="min" }
Switch               AdGuard_SafeSearch     "Safe search"                 { channel="adguardhome:server:home:safe-search" }
String               AdGuard_Action         "Action"                      { channel="adguardhome:server:home:action" }
Number               AdGuard_Queries        "DNS queries [%d]"            { channel="adguardhome:server:home:dns-queries" }
Number:Dimensionless AdGuard_BlockedRatio   "Blocked [%.1f %%]"           { channel="adguardhome:server:home:blocked-ratio", unit="%" }
Number:Time          AdGuard_ProcessingTime "Processing time [%.1f ms]"   { channel="adguardhome:server:home:average-processing-time", unit="ms" }
```

### Sitemap Configuration

```perl
sitemap adguard label="AdGuard Home" {
    Frame {
        Switch item=AdGuard_Protection
        Switch item=AdGuard_Pause mappings=[5="5 min", 30="30 min", 60="1 h", 0="Resume"]
        Switch item=AdGuard_SafeSearch
        Switch item=AdGuard_Action mappings=[refreshFilters="Refresh lists", clearDnsCache="Clear cache"]
        Text item=AdGuard_Queries
        Text item=AdGuard_BlockedRatio
        Text item=AdGuard_ProcessingTime
    }
}
```
