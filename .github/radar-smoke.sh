set -x
mkdir -p smoke
P=com.yusufalper.airtouch
adb install -r android/app/build/outputs/apk/release/app-release.apk
adb shell pm grant $P android.permission.CAMERA || true
adb logcat -c
adb shell am start -n $P/.MainActivity --ez radar true
sleep 45
adb shell screencap -p /sdcard/s1.png; adb pull /sdcard/s1.png smoke/radar_front.png
adb shell dumpsys activity activities | grep -i "mResumedActivity\|topResumed" > smoke/top.txt
adb logcat -d > smoke/logcat.txt
adb logcat -d -b crash > smoke/crash.txt
exit 0
