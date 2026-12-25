# System overlay support on TCL Google TV

**Decision.** A user-granted system overlay is viable as an opt-in monitor over Google TV Home and ordinary app windows on the tested TCL 55C8L firmware. It is a candidate fallback on this TV. Full video coexistence, protected playback, live channels, and active HDMI still need verification before making broader compatibility claims.

## Physical TV results

Tested December 25, 2026 on the TCL 55C8L over wireless ADB. ADB mDNS showed a paired connection and its TCP endpoint, and the device identified itself as TCL Smart TV Pro, product `G17_4K_GB`, Android 14/API 34, build `tcl9655_ww-user 14 UTT2.250416.001 AU08 release-keys`. The package manager advertised Leanback and had no `android.software.picture_in_picture` feature.

| Check | Physical observation |
| --- | --- |
| Overlay permission | The standard TV Settings list exposes overlay access for eligible applications that declare `SYSTEM_ALERT_WINDOW`. D-pad Select successfully granted the permission, as confirmed by `Settings.canDrawOverlays()`. No ADB permission grant was needed on the physical TV. BambuTV does not currently request this permission. |
| Home and another application | ADB screenshots showed the panel composited over the Google TV launcher and TCL Media Center's video-player UI. WindowManager reported one drawn `APPLICATION_OVERLAY` on display 0. |
| Background updates | Home captures showed the displayed timer advance from `00:00:04` to `00:00:11`. ActivityManager showed the host Activity stopped and the service in the foreground. Timer updates continued for over two minutes until explicit Stop. The first build crashed on Android 14 when the service tried to create a window context without a display. The successful build uses a context for the default display before creating the overlay window context. |
| Foreground D-pad and media controls | D-pad moved focus between launcher tiles under the panel. The media player retained window focus, accepted pause/resume media keys and advanced its playback position while the panel timer advanced. The silent 18-second synthetic clip produced a black video area and a playback warning in ADB captures both with and without the overlay. UI, controls and playback position were observable. Successful video rendering, frame quality and audio continuity remain unverified. |
| Live TV and HDMI | Opening TCL's TV Activity brought up its current HDMI 2 no-signal screen. WindowManager reported the panel on-screen and its surface shown while the HDMI passthrough session was active, but ADB returned no usable image of the input screen. The TV reported no connected HDMI cable on any port. The tuner test did not reach a live channel. Visibility over actual HDMI video and a tuned channel remains unverified. |
| Removal and cleanup | Explicit Stop removed the window and stopped the updates. Force-stop also removed the window without rebooting. |

## Verified implementation approach

Hardware testing used synthetic overlay content; live printer connections and video were not exercised. Declare `SYSTEM_ALERT_WINDOW`, launch `Settings.ACTION_MANAGE_OVERLAY_PERMISSION` with a package URI, and check `Settings.canDrawOverlays()` in both the Activity and the service. Refresh the permission state on resume. The TCL opens a list of apps rather than a package-specific screen. [Android overlay permission behavior](https://developer.android.com/about/versions/11/privacy/permissions#manage-overlay-permission)

The test panel was approximately 252 dp wide, anchored at the top end of the display with 22 dp insets. The working service used a display-associated window context on Android 11 and newer:

```kotlin
val display = checkNotNull(getSystemService(DisplayManager::class.java)
    .getDisplay(Display.DEFAULT_DISPLAY))
val overlayContext = createDisplayContext(display).createWindowContext(
    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null,
)
val windows = overlayContext.getSystemService(WindowManager::class.java)
```

The Activity explicitly started and stopped the non-exported foreground service. The service checked permission before creating the window and while active, used `START_NOT_STICKY`, handled rejected starts and window creation failures, removed the view and callbacks during teardown, and provided notification actions for opening the Activity and stopping the overlay. The standard TV Settings grant was sufficient on the TCL; production must not depend on ADB AppOps grants.

## Android behavior and proposed BambuTV integration

- The service owns one `TYPE_APPLICATION_OVERLAY` window with `FLAG_NOT_FOCUSABLE` and `FLAG_NOT_TOUCHABLE`. The window alpha is capped at 0.8 and the system obscuring-opacity threshold on Android 12 and newer. Android can reposition, resize or hide application overlays. Foreground apps can explicitly hide overlays on sensitive screens. [Window flags and overlay type](https://developer.android.com/reference/android/view/WindowManager.LayoutParams) · [Android overlay opt-out](https://developer.android.com/security/fraud-prevention/activities#hide-overlay-windows)
- Start the foreground service from the visible Activity on explicit user action. The service declares `FOREGROUND_SERVICE` and, on Android 14 and newer, uses the `specialUse` type with `FOREGROUND_SERVICE_SPECIAL_USE` and a subtype description. Android still requires the service notification even where notification permission or TV UI makes it unavailable to the user. The Activity provides the primary D-pad stop control. The service stops on permission loss and requests no automatic restart. This test verified short-term background operation with the foreground service. It did not compare survival without one or test standby, reboot, sustained use or distribution approval. [Foreground service types](https://developer.android.com/develop/background-work/services/fgs/service-types) · [Notification runtime permission](https://developer.android.com/develop/ui/views/notifications/notification-permission)
- Prefer native PiP where supported. Offer a separate, explicit **Floating monitor** action on compatible builds after explaining the special permission. Make the dashboard and foreground service share a single printer session owner, with the service holding a foreground monitoring session only while the user has enabled the overlay. Keep MQTT and camera recovery independent, retain stale/unavailable states, and attach the existing Media3 player to one surface at a time when moving between monitoring views.
- Stop the overlay and release its session ownership on explicit Stop, permission loss or service teardown. When the dashboard is also no longer visible, release both channels and the decoder. Keep existing TLS validation and Keystore-backed configuration and avoid waking the screen. Validate camera decoding alongside real foreground playback, including protected playback, long sessions and source transitions, before enabling that integration.

