# Prompt for Hercules: read the scale from a laptop browser (Chrome or Edge)

Paste everything between the lines into Hercules.

---

Add a second way for the dashboard to read the weighing scale: directly from a Windows or Mac laptop in Chrome or Microsoft Edge, using the Web Serial API. The Android app ("Wira Kitar Scale") must keep working exactly as it does now. The laptop path is an addition, not a replacement.

HARDWARE (same as the tablet)
Scale -> 3SM M-15 weighing indicator -> RS232 cable -> USB-to-RS232 adapter (FTDI, Prolific PL2303, CH340 or CP210x) -> laptop USB port.
Indicator settings: 9600 baud, 8 data bits, no parity, 1 stop bit, continuous output.

1. ONE SCALE INTERFACE FOR BOTH PATHS
- Write a small browser module, `webSerialScale`, that emits exactly the same browser events the Android app emits, so the rest of the dashboard doesn't change:
  - `klean-scale` with `{ weight, parsed, unit: "kg", stable, raw, ts, source: "webserial" }`
  - `klean-scale-status` with `{ connected, message, device, baud }`
- Update `useScale()` so `available` is true when EITHER `window.KleanScale` exists (Android app) OR `'serial' in navigator` (Chrome/Edge on a laptop). Add `mode: 'android' | 'webserial' | 'none'`.
- If both exist, use the Android app. In Safari or Firefox (no Web Serial), `available` is false and the page shows: "To use the scale on a laptop, open this page in Chrome or Microsoft Edge."

2. CONNECTING
- A "Connect scale" button calls `navigator.serial.requestPort()`. Browsers only allow this from a button press. Open the port with the baud rate from settings (default 9600, 8N1).
- Remember the choice: on page load, call `navigator.serial.getPorts()` and reopen the previously allowed port automatically, so staff only pick the port once per laptop.
- Auto-reconnect: listen for `navigator.serial` `connect` and `disconnect` events. On disconnect, show red "Scale not connected" and retry when the device comes back. The "Reconnect" button reopens the port.
- Read with a TextDecoderStream and split on line endings (\r or \n). Ignore empty lines.

3. PARSING: SAME RULES AS THE ANDROID APP
- Use the first number that has a unit after it (kg, g, lb, oz); if none, the first number on the line. Allow a sign and a comma or dot as the decimal point.
- With "require unit" on (the default), ignore lines with no unit; these are date and time lines in print mode.
- Convert to kg: g / 1000, lb x 0.45359237, oz x 0.028349523125. Then apply the multiplier setting (default 1). Round to 3 decimals.
- Stable flag from the line: "US", "MO", "MOTION" or "UNSTABLE" means not stable; "ST" or "STABLE" means stable. If the line says neither, it is stable when the last 5 readings are within 0.02 kg of each other.
- Optional custom regex setting for unusual formats (group 1 = the number).
- Always keep `raw` exactly as the indicator sent it. It is stored as proof with each captured weight.

4. SETTINGS (admin page, per laptop, saved in the browser)
Baud rate (2400, 4800, 9600, 19200; default 9600), require unit (on), stable readings (5), stable tolerance (0.02 kg), multiplier (1), custom regex (empty).

5. SCALE TEST PANEL
On the scale settings page, show:
- the connection status;
- the live parsed weight in large digits with the Stable or Settling pill;
- the last 20 raw lines in a monospace box, so we can check the indicator's output against the number on its display.

6. RECORDS
Captured line items keep `weight_source = 'scale'` as now, plus a new field `scale_path = 'android' | 'webserial'`. All the existing rules stay: read-only captured weights, the stable-only Capture button, and manual entry with a reason and an admin flag.

7. HTTPS
Web Serial only works on HTTPS pages, which the dashboard already uses. Make sure it also works on the production domain.

TEST
On a Windows laptop with Chrome and on a MacBook with Chrome:
- Connect the scale and pick the port once.
- Put a known weight on it: the dashboard number matches the indicator display, and Stable shows once it settles.
- Capture a line: it saves `weight_source = 'scale'` and `scale_path = 'webserial'`, with the raw text.
- Unplug the USB cable: the status goes red. Plug it back in: it reconnects on its own.
- Reload the page: it reconnects without asking for the port again.
- In Safari: the message about using Chrome or Edge appears, and manual entry still works.
