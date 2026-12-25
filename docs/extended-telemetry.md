# Extended printer telemetry

This analysis used the three Git-ignored local captures recorded on 2026-12-20. The 608 records comprise 603 extended print reports and five other reports. All 603 print reports refer to one observed job. The captures include active printing and post-print completion. They establish report behavior at the configured endpoint, whose identity and firmware have yet to be verified on-device.

| Capture | Records | Print reports | Packed nozzle pair matches | Packed bed pair matches |
| --- | ---: | ---: | ---: | ---: |
| `printing.jsonl` | 50 | 49 | 48 | 49 |
| `idle.jsonl` | 51 | 51 | 51 | 51 |
| `concurrent.jsonl` | 507 | 503 | 496 | 501 |
| Total | 608 | 603 | 595 | 601 |

Matches compare the low word with the rounded legacy actual reading and the high word with the rounded legacy target. Both words must agree in the same report. Both targets agreed in all 603 reports for the bed and the matching extruder. Seven nozzle actuals differed by 1 °C and one by 2 °C. Both bed actual mismatches differed by 1 °C. The synthetic fixture in `app/src/test/resources/telemetry` uses unrelated job metadata and values.

## Fields and confidence

| Report paths | Observed shape and interpretation | Application behavior |
| --- | --- | --- |
| `print.subtask_name` | Nonempty string and stable across all captured reports for the observed job, including `FINISH`. | Display a nonblank name. Blank or null clears it. |
| `print.subtask_id`, `task_id`, `job_id`, `lan_task_id` | Strings. The first three matched each other throughout this job. The LAN task ID was zero. One observed job cannot establish identifier lifetimes. | Changes in a comparable nonzero ID, a changed name, transition from ended to active, or entry to preparing from active clear prior job-scoped values. Literal idle clears job fields. A job change with no distinguishing signal cannot be detected. |
| `print.file`, `gcode_file` | Equal strings ending in `.gcode` in all 603 reports. A toolpath filename does not establish a display title. | Job name remains unavailable without `subtask_name`. |
| `print.gcode_state`, `mc_percent`, `mc_remaining_time`, `3D.layer_num`, `3D.total_layer_num` | State string, numeric progress percent, remaining minutes, and layer counts. Nested layers retain precedence with the existing top-level fallback. | Preserve independent freshness. The estimated finish requires fresh printing state and remaining time. |
| `print.nozzle_temper`, `nozzle_target_temper`, `bed_temper`, `bed_target_temper` | Numeric Celsius readings. The legacy fields can carry fractional actuals. The legacy nozzle pair matches extruder ID 1 in 595 reports and ID 0 in none of this sample. | Keep the generic nozzle pair unassigned. Prefer legacy bed fields when present in the report. |
| `print.device.extruder.info[].id`, `temp` | Numeric IDs 0 and 1, plus a packed integer. Low 16 bits correspond to actual °C and high 16 bits to target °C. Both heads had plausible but distinct actuals and targets. Eight pair mismatches leave report timing and rounding behavior unknown. | Keep readings by numeric ID. Decode and validate the two words independently. Zero target is valid. An out-of-range word, including `0xffff`, is ignored as unsupported. Physical nozzle labels and legacy-to-extruder binding remain unverified. |
| `print.device.nozzle.info[].id`, `diameter` | Numeric IDs match the extruder ID set. Numeric diameter agrees with the legacy diameter throughout the sample and is consistent with millimetres. Additional codes such as `type` were present without a verified mapping. | Join diameter metadata by ID and display in diagnostics. |
| `print.device.bed.info.temp`, `print.device.bed_temp` | The nested packed value matches both rounded legacy fields in 601 reports, and matches the flat device value in 601. | Use the nested packed reading for any corresponding legacy field omitted from the report. |
| `print.device.ctc.info.temp` | Integer 30–32. Its plausible range alone cannot identify the sensor, units, or heated chamber capability. | Omit chamber temperature pending an independent observation. |
| `print.ams.ams[].id`, `temp`, `humidity`, `humidity_raw` | Module ID `"0"`. Numeric strings. Module `temp` was stable at a plausible ambient Celsius value. The two humidity fields remained constant and differed from each other. | Display module temperature in diagnostics as a Celsius interpretation of the reported module value. Humidity level, unit and raw conversion remain unresolved. |
| `print.ams.ams[].tray[].id`, `tray_type`, `tray_color` | Tray IDs are decimal strings, 0–3. Material is a string. All 2,412 populated physical tray color samples were eight hex characters ending in `FF`, consistent with RGBA. | Display material and the first six hex digits as RGB. Reject malformed color strings. Blank or `00000000` is unavailable. Omitted material or color is preserved independently. |
| `print.ams.tray_now`, `tray_exist_bits`, `print.device.extruder.info[].snow` | Selector is a decimal string. In all 332 reports with selector `3`, the extruder's numeric `snow` included 3 and module 0 contained tray 3. Selector `255` occurred in seven running reports and all 264 finished reports, with no corresponding physical tray. Hex bitmap `"f"` accompanied four populated tray records throughout. | Resolve selectors 0–3 only to an identified tray in the single observed module-0 layout. Only selector 3 was exercised in the captures. Use the low four presence bits only in that layout and label a clear bit **Not detected**. A missing material or color never implies absence. A stale selection or unsupported identifier has no active marker. Multi-module selector/bitmap mapping remains unverified. |
| `print.vir_slot[]` | Array of tray-shaped records with IDs `"254"` and `"255"`. One had blank material and zero color. The other retained material and color while the tray selector alternated between 3 and 255. | Show reported external slot metadata in diagnostics. Physical spool presence, position and selection cannot be inferred. |
| `print.ams.ams[].tray[].remain` and `print.vir_slot[].remain` | Physical tray values stayed at `-1` or `100`, and both virtual records stayed at `0`, including the record with material. | No remaining quantity is shown. Neither units nor sentinel meanings are established. |

## Delta and freshness policy

Arrays merge by explicit IDs. Empty arrays and omitted entries leave prior data intact because the captures establish no authoritative replacement marker. An explicit null in a recognized scalar clears it. An explicit null in the AMS module list, module tray list, or external slot list clears that collection. Null extruder/nozzle lists clear their measurements or metadata while retaining known IDs. Malformed scalars and unidentified entries leave the last valid data intact.

The existing ten-second freshness window, MQTT attempt boundary and configuration revision apply to the extended fields. A partial tray, extruder, or module report refreshes only the fields it carries. The active marker requires a current selector and current reported tray identity or presence. No snapshot request is sent. The dashboard limits the number of visible extruders and trays to protect the camera layout. Additional modules, trays, nozzle diameters and reported external slot details are accessible with the D-pad in diagnostics.

## Verification

The Windows ARM64 Gradle wrapper ran `:app:testDebugUnitTest :app:assembleDebug --offline` with 59 passing unit tests and produced a debug APK. The API 34 ARM64 Android TV emulator ran at 1280 × 720. The TV regression exercised the simulator, active tray display, diagnostics paging and focus restoration, full-screen overlay, foreground resume, loopback camera failure isolation, and saved configuration editing and deletion. Screenshot review covered the camera-first layout, a two-line job title, both extruders, four AMS slots and the diagnostics pages.

Live telemetry and video on an independently identified X2D and TCL 55C8L remain hardware verification items. This task used local captures, synthetic fixtures and emulator loopback only.
