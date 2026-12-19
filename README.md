# TrackpadDS
AYN Thor Bottom Screen Power Tool (TrackPadDS) is an Android overlay app that turns the secondary display into configurable trackpads and floating navigation controls. It uses an accessibility service and overlay permissions to drive a cursor, clicks, scrolling, and global actions, with optional screen-mirror mode for touch passthrough. The app includes granular UI controls (visibility, opacity, size, haptics, sensitivity) plus backup/restore of settings and positions.

Discord support server: https://discord.gg/MzwXzC4K6s

[![ko-fi](https://www.ko-fi.com/img/githubbutton_sm.svg)](https://ko-fi.com/minxf1)

<img width="956" height="500" alt="image" src="https://github.com/user-attachments/assets/9fef6515-8840-4385-b210-03f8ec279cd4" />


## Features
- Two main feature sets:
  - Trackpad and action buttons: overlays for left/right trackpads plus floating navigation and control buttons.
  - Screen mirror mode displays the upper screen on the lower screen and forwards touch input.
    - Tap **Crop mirror**, then drag a box around the region you want to enlarge. Drag inside the box to move it or use the corners to resize it. Touch forwarding pauses while you edit.
    - Choose **Fit to screen** to match the lower display's aspect ratio. Freeform selections keep their proportions and may leave black margins.
    - Tap **Place** to preview the region on the lower screen. Drag it to move it or drag a corner to resize. Tap **+ Add** to crop another region from the full mirror and place it on the same screen.
    - Tap a region to bring it forward. **Next** cycles through stacked regions. **Edit** changes the selected source and **Remove** deletes the selection.
    - **Lock** saves the layout for future sessions. The top region under your finger receives the entire gesture. Empty areas ignore taps.
    - Reopen **Crop mirror** to rearrange the layout. **Cancel** discards arrangement changes. When one region remains, choose **Reset → Lock** to return to the full mirror.
- Overlay elements are togglable, rearrangeable, resizable, and support configurable opacity.

## Demo and guide video
[![Watch the video](https://img.youtube.com/vi/uenUs3RbZ7M/0.jpg)](https://www.youtube.com/watch?v=uenUs3RbZ7M)

## How to use
### Trackpad and action buttons

<img width="980" height="1096" alt="image" src="https://github.com/user-attachments/assets/a4cf0e3c-78ef-4567-a84d-0aaf720340f1" />

- Enable the overlay to add:
  - Left/right trackpads for cursor control.
  - Floating navigation buttons: Back, Recent Apps, Home.
  - Show/hide layout button.
  - Screen mirror mode toggle button.
- You can place a floating button over a trackpad. The button takes priority where they overlap. Swipe on the exposed part of the pad to move the cursor.
- Hold the eye button to let touches reach the app underneath. Overlapping controls may look lighter while this is on. Hold the eye again to restore interaction.

### Screen mirror mode

<img width="980" height="1092" alt="image" src="https://github.com/user-attachments/assets/f50b4e28-13bf-4fc9-ad33-5b0bea320f23" />

- Enable the mirror toggle to display the primary screen on the bottom screen.
- Touch input on the bottom screen is replicated to the primary screen.

### Screen swap

- Swap is off by default. Enable it in settings to get a button that exchanges the apps on the two screens.
- The Accessibility service checks the package names of the front window on each screen. It may restart apps when it moves them. A controller focus lock is honored.
- Root swap is a separate opt-in. When enabled, the app contacts the device firmware's helper only when you press SWAP. There is no automatic fallback to root if the Accessibility swap fails.

## Installing the app
There are 2 ways you can get the app:
- You can get the pre-built APK in Release section and side-load it to your devices.
- You can build the app from source code using Android Studio.

### Upgrading from V1.0.9
Version 1.1.0 uses a new application ID, `com.minxf1.trackpadds`, so Android installs it beside V1.0.9 instead of updating it. The app label is unchanged. Migrate in this order:
1. In V1.0.9, export your settings with backup.
2. Disable the V1.0.9 accessibility service and stop its overlay.
3. Install 1.1.0 and grant its permissions again (overlay, accessibility, notifications and, if you use Mirror mode, screen capture). Root swap stays off until you opt in again.
4. Restore the exported backup in 1.1.0.
5. Uninstall V1.0.9 only after the restore works.

## Known issues / to fix
- The code is still mostly just a functional PoC, more refactoring is required.
- Screen mirror mode does not work well with edge swipe-in
- Screen mirror mode does not support multi-touch yet.
- Cursor movable window are shifted to the left.
- Swap button sometimes swaps AYN system UI apps; it should only swap normal apps.
- Currently there are a couple of measure to optimize battery use with the app on while screen is closed, however no extended testing have been done.

