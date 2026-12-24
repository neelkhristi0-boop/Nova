P=com.laughterlabs.nova
A=com.laughterlabs.nova/.MainActivity
adb install -g app/build/outputs/apk/debug/app-debug.apk || exit 1
adb shell cmd package query-services -a android.speech.RecognitionService --brief
adb shell settings put secure enabled_accessibility_services $P/$P.NovaAccessibilityService
adb shell settings put secure accessibility_enabled 1
sleep 5
ui() { adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb shell cat /sdcard/u.xml | grep -oE 'text="[^"]+"' | head -25; echo "TOP: $(adb shell dumpsys activity activities | grep -m1 topResumedActivity)"; }
adb logcat -c
adb shell am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -n $A
for i in 1 4 6; do sleep $i; echo "== after +$i s"; ui; done
adb shell input keyevent BACK; sleep 1
adb shell am start -W -n $A; sleep 2
say() {
  adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1
  xy=$(adb shell cat /sdcard/u.xml | grep -oE 'class="android.widget.EditText"[^>]*bounds="\[[0-9]+,[0-9]+\]\[[0-9]+,[0-9]+\]"' | grep -oE '[0-9]+,[0-9]+' | tail -2 | tr ',\n' '  ')
  set -- $xy "$1"; echo "box $1 $2 $3 $4 cmd: $5"
  adb shell input tap $((($1+$3)/2)) $((($2+$4)/2)); sleep 1
  adb shell input text "$(echo "$5" | sed 's/ /%s/g')"; adb shell input keyevent ENTER; sleep 4; ui
}
say "open settings"
adb shell am start -W -n $A; sleep 2
say "open settings and type wifi"
echo "== CRASHES"; adb logcat -d -b crash | tail -40
echo "== SPEECH"; adb logcat -d | grep -iE "SpeechRecog|RecognitionS|laughterlabs" | tail -40
