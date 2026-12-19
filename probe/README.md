# Wingsuit probe

A throwaway diagnostic app for Quest bring-up. It is not part of the Wingsuit APK.

It has an accessibility service, a touch-logging grid activity and a MediaProjection capture service, all driven over adb:

```sh
./gradlew :probe:assembleDebug
adb install -r probe/build/outputs/apk/debug/probe-debug.apk
# Append (don't replace) the probe to the enabled services list:
adb shell settings get secure enabled_accessibility_services
adb shell settings put secure enabled_accessibility_services "<existing>:dev.wingsuit.probe/.ProbeA11y"

P="adb shell am broadcast -n dev.wingsuit.probe/.Command"
$P --es op metrics                              # displays and window metrics
$P --es op windows [--ez tree true]             # a11y windows on all displays
$P --es op tap --ef x 100 --ef y 100 [--ei display 0]
$P --es op swipe --ef x 1 --ef y 2 --ef x2 3 --ef y2 4
$P --es op click --es text "Share"              # ACTION_CLICK by text
$P --es op shot --ei window <id> --es tag name  # takeScreenshotOfWindow
$P --es op shot --ei display 0 --es tag name    # takeScreenshot
$P --es op burst --ei window <id> --ei n 30 --el gap 0
$P --es op capture --es mode default|display|choice --ei w 1280 --ei h 800 --ei n 4 --es tag full
adb logcat -s WSProbe:I
```

Files land in `/sdcard/Android/data/dev.wingsuit.probe/files/`.
