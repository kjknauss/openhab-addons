# IPP Binding

This binding integrates printers, which implement the Internet Printing protocol (IPP). This is the successor of the CUPS binding.
The main purpose is to check if there are waiting print jobs on a printer, which can be switched on in this case.

## Supported Things

The binding has been tested against a CUPS Server (which implements the Internet Printing Protocol).
So all printers in a CUPS environment should work fine. Many network printers also use IPP,
but there are many differences on which parts of IPP are supported.
It is not guaranteed that every printer will work.

## Discovery

The printers are discovered through mDNS in the local network. As mentioned before: a printer may be discoverable but not
usable by the binding.

## Thing Configuration

| Parameter | Description                                                     | Default |
| --------- | --------------------------------------------------------------- | ------- |
| name      | The name of the printer                                         |         |
| url       | The complete URL of the printer, including the port (see below) |         |
| refresh   | Refresh interval in seconds                                     | 60      |

The URL must start with `http://` or `https://` and include the port.
Network printers usually use `http://<printer-ip>:631/ipp/print`, and CUPS queues use `http://<cups-server>:631/printers/<queue>`.
Discovered printers already have the complete URL.

## Channels

| Channel Type ID | Item Type            | Description                                                                                     |
| --------------- | -------------------- | ----------------------------------------------------------------------------------------------- |
| jobs            | Number               | Total number of print jobs on the printer                                                       |
| waitingJobs     | Number               | Number of waiting print jobs on the printer                                                     |
| doneJobs        | Number               | Number of completed print jobs on the printer                                                   |
| status          | String               | Current state of the printer: `idle`, `processing` or `stopped`                                 |
| stateMessage    | String               | Human-readable message from the printer describing its current state (advanced)                 |
| stateReasons    | String               | Comma-separated reasons for the current state, such as `toner-low-report`, or `none` (advanced) |
| marker*N*       | Number:Dimensionless | Remaining level in percent of each ink cartridge, toner or other supply (see below)             |

### Ink and Toner Levels

When the printer reports its supplies ("markers") through the standard IPP marker attributes, the binding adds one channel per supply on the first successful refresh.
The channels are named `marker1`, `marker2` and so on, in the order the printer reports them, and are labelled with the name the printer gives the supply, for example "Black Toner" or "Cyan ink".
The supply's color and type, when reported, are available as channel properties.

A level is `UNDEF` when the printer reports it as unavailable or unknown.
Some printers only report supply levels while they are awake, and many printers and CUPS queues do not report them at all.
In that case no marker channels are created.

The printer's make and model is stored in the `modelId` Thing property.

## Full Example

```java
Thing ipp:printer:office "Office Printer" [ name="Office Printer", url="http://192.168.1.50:631/ipp/print", refresh=60 ]
```

```java
String Printer_Status       "Printer status [%s]"     { channel="ipp:printer:office:status" }
Number Printer_WaitingJobs  "Waiting jobs [%d]"       { channel="ipp:printer:office:waitingJobs" }
Number:Dimensionless Printer_Black "Black toner [%d %%]" { channel="ipp:printer:office:marker1" }
```
