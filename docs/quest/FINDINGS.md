# Quest 3 bring-up findings

Measured on a Quest 3, Horizon OS build 210 (Android 14, API 34), on 2026-12-19, using the diagnostic app in [`probe/`](../../probe). Nobody was wearing the headset, which limits some tests (see "Still open").

## Displays and windows

- Display 0 is 4128x2208 at 200 dpi. `maximumWindowMetrics` and `currentWindowMetrics` for a service both report 4128x2208.
- Every 2D app window lives on display 0 **at the origin**: Browser and Files were both `(0,0)-(1280,800)`, the probe and Meta's dialogs `(0,0)-(500,800)`. Windows overlap one another. The shell places each one as a separate panel in 3D. Display 0 is not a desktop the user ever sees.
- System panels (status bar, wayfinder, toasts, control bars) are on virtual displays 2-9 and 176+, reported as `type=-1` windows.
- When nobody is wearing the headset (the boundary prompt is showing), newly launched panels resume but stay `inputConfig=NOT_VISIBLE, alpha=0` and are left out of the accessibility window list.

## Input (accessibility `dispatchGesture`)

- Works. A gesture at display-0 `(100,100)` reached the probe window as `raw=(100,100)`, `x,y=(100,30)` inside a view that starts 70 px down (the panel's title area). **Gesture coordinates are display-0 coordinates, and since windows sit at the origin, those equal window-local coordinates.**
- Hit testing follows display-0 z-order across the stacked windows. A tap at `(600,400)`, outside the 500 px probe window, landed in the Browser window underneath, raised it, and clicked it (`TYPE_VIEW_CLICKED` from `com.oculus.browser`). An immersive game started moments later, but another agent was testing that game on the same headset at the time, so the launch was probably a coincidence. **A tap outside the target window's bounds still reaches whatever window is underneath, so it must be refused.**
- Meta's screen-share picker (`com.meta.systemui/.media.VrMediaProjectionAppSelectorActivity`) is hidden from accessibility services and ignores injected gestures, `input tap` and `input mouse tap`. Consent can't be automated, which is correct.
- Settings can't be started from adb (`com.android.settings` homepage isn't exported to shell).

## Screen capture

### MediaProjection

- `createScreenCaptureIntent()` opens Meta's own picker, not AOSP's dialog. It offers:
  - **Entire view**: "Including physical surroundings". This is the compositor's 3D view, so its pixels don't map to gesture coordinates.
  - **Just this window**: the requesting app's window, plus recent tasks (scrolling list).
- The picker only becomes visible to someone wearing the headset, so frame contents are **not yet verified**.

### Accessibility screenshots (no consent prompt)

- `takeScreenshot(0)` returns display 0 at 4128x2208 in about 600 ms. It shows the overlapping pile of windows at the origin. Not usable as a "screen".
- `takeScreenshotOfWindow(id)` (API 34) returns one window's own pixels, **unoccluded and exactly window-sized** (450x245 in 19 ms for the camera bar, which other panels covered in the display-0 image). Its pixel coordinates are the window's coordinates, which are the gesture coordinates.
- Both are throttled to one success per ~333 ms (`ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT`, code 3): **about 3 fps**.
- `takeScreenshot` on the virtual panel displays (4, 5, 6) fails with code 4 (invalid display).
- Requires `android:canTakeScreenshot="true"` in the service config.

## Other observations

- `settings put secure enabled_accessibility_services` plus `accessibility_enabled 1` enables a third-party service. Append to the existing list. Once the probe dropped out of the list and had to be re-added. Plain reinstalls kept it. Another agent was using the headset at the same time, so this may have been an outside change rather than an Android behaviour.
- `com.oculus.vrshell.FocusPlaceholderActivity` appeared when the immersive game launched, before any MediaProjection call.
- `adb shell screencap` fails on this build.

## What this means for Wingsuit

The workable model is **one target window, end to end**: capture the focused app's window, let the model see only that panel, and map its coordinates to gestures by adding the window's bounds (normally `(0,0)`). Joyride's mapping from `maximumWindowMetrics` (4128x2208) has to go.

| Capture path | Consent | Frame rate | Coordinates match input |
| --- | --- | --- | --- |
| A11y `takeScreenshotOfWindow` | None (a11y only) | ~3 fps | Yes, verified |
| MediaProjection "Just this window" | Picker in headset each session | Video | Not yet verified |
| MediaProjection "Entire view" | Picker in headset each session | Video | No (3D view) |

## Still open (needs someone wearing the headset)

1. What "Just this window" and "Entire view" frames look like, their size, and whether they follow the window when it's the focused app instead of the requester.
2. Whether MediaProjection triggers `FocusPlaceholderActivity` and breaks hand tracking.
3. Gestures into a visible target panel while other panels are open, and whether `TYPE_TOUCH_INTERACTION_START` fires for the user's real controller or hand input (Joyride uses it to pause the agent).
4. Stock Joyride end to end with a ChatGPT Pro sign-in, including whether Skydive tolerates a ~3 fps stream.
