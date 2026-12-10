set -x
mkdir -p smoke
P=com.yusufalper.airtouch
adb install -r android/app/build/outputs/apk/release/app-release.apk
adb shell pm grant $P android.permission.CAMERA || true
adb logcat -c
fail=0
tapText() { # uiautomator ile metni bul, ortasina dokun
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null 2>&1
  b=$(python3 -c "
import re,sys
s=open('smoke/ui.xml',encoding='utf-8').read()
for m in re.finditer(r'text=\"([^\"]*)\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"',s):
  if '$1' in m.group(1): x1,y1,x2,y2=map(int,m.groups()[1:]); print((x1+x2)//2,(y1+y2)//2); break")
  [ -n "$b" ] && adb shell input tap $b
}
alive() { adb shell pidof $P >/dev/null || adb shell pidof $P:radar >/dev/null; }
# ===== TEST 1: radar iki kez ac/kapa, kamera degistir =====
for round in 1 2; do
  adb shell am start -n $P/.MainActivity --ez radar true
  sleep 25
  adb shell screencap -p /sdcard/a.png; adb pull /sdcard/a.png smoke/t1_round${round}_a.png
  adb shell dumpsys activity activities | grep -q "topResumedActivity.*RadarActivity" && echo "R$round radar acik: OK" >> smoke/summary.txt || { echo "R$round radar acik: HATA" >> smoke/summary.txt; fail=1; }
  tapText "Ön" || true
  grep -q 'text="🔄 Ön"' smoke/ui.xml && echo "R$round kamera butonu bulundu (Ön -> Arka)" >> smoke/summary.txt
  sleep 15
  adb shell screencap -p /sdcard/b.png; adb pull /sdcard/b.png smoke/t1_round${round}_b.png
  adb shell dumpsys activity activities | grep -q "topResumedActivity.*RadarActivity" && echo "R$round kamera degisti, radar acik: OK" >> smoke/summary.txt || { echo "R$round kamera degistirince: HATA" >> smoke/summary.txt; fail=1; }
  adb shell input keyevent BACK
  sleep 4
  adb shell dumpsys activity activities | grep -q "topResumedActivity.*MainActivity" && echo "R$round geri -> ana ekran: OK" >> smoke/summary.txt || { echo "R$round geri: HATA" >> smoke/summary.txt; fail=1; }
done
# ===== TEST 2: gercek fotograflarla yas/cinsiyet (iki tur) =====
D=/sdcard/Android/data/$P/files/selftest
adb shell mkdir -p $D
for f in android/selftest/*.jpg; do adb push "$f" $D/ >/dev/null; done
for round in 1 2; do
  adb shell rm -f $D/results.txt
  adb shell am start -n $P/.MainActivity --ez radar true --ez selftest true
  for i in $(seq 1 60); do sleep 5; adb shell ls $D/results.txt >/dev/null 2>&1 && break; done
  adb pull $D/results.txt smoke/t2_round${round}.txt || { echo "T2 R$round sonuc yok: HATA" >> smoke/summary.txt; fail=1; }
  adb shell input keyevent BACK; sleep 3
done
adb logcat -d > smoke/logcat.txt
adb logcat -d -b crash > smoke/crash.txt
[ -s smoke/crash.txt ] && { echo "COKME KAYDI VAR" >> smoke/summary.txt; fail=1; } || echo "Cokme kaydi yok: OK" >> smoke/summary.txt
echo "fail=$fail" >> smoke/summary.txt
exit 0
