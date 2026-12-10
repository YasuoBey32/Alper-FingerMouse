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
# ===== TEST 3: goz modu (anahtarlar birbirini kapatir, goz modu servisi acilir, cokme yok) =====
adb shell settings put secure enabled_accessibility_services $P/$P.GestureAccessibilityService
adb shell settings put secure accessibility_enabled 1
adb shell am force-stop $P; sleep 1
adb shell am start -n $P/.MainActivity; sleep 4
findSw() { # $1 metin: once en uste cik, sonra bulana kadar asagi kaydir, "x y checked" yazar
  WH=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${WH%x*}; H=${WH#*x}
  for k in 1 2 3 4 5 6 7 8; do adb shell input swipe $((W/2)) $((H/4)) $((W/2)) $((H*3/4)) 150; done; sleep 1
  for k in $(seq 1 14); do
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null 2>&1
    r=$(python3 -c "
import re
s=open('smoke/ui.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>',s):
  n=m.group(0)
  if '$1' in n:
    b=re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',n); c=re.search(r'checked=\"(\w+)',n)
    x1,y1,x2,y2=map(int,b.groups()); print((x1+x2)//2,(y1+y2)//2,c.group(1)); break")
    [ -n "$r" ] && { echo $r; return; }
    WH=$(adb shell wm size | grep -o '[0-9]*x[0-9]*' | tail -1); W=${WH%x*}; H=${WH#*x}
    adb shell input swipe $((W/2)) $((H*3/4)) $((W/2)) $((H/4)) 400; sleep 1
  done
}
r=$(findSw "Göz modunu aç"); echo "goz anahtari: $r" >> smoke/summary.txt
set -- $r; [ "$3" = false ] && adb shell input tap $1 $2; sleep 2
r=$(findSw "Göz modunu aç"); set -- $r; [ "$3" = true ] && echo "T3 goz modu acildi: OK" >> smoke/summary.txt || { echo "T3 goz modu acilmadi: HATA" >> smoke/summary.txt; fail=1; }
r=$(findSw "Radar modunu aç"); set -- $r; [ "$3" = false ] && echo "T3 goz acinca radar kapali: OK" >> smoke/summary.txt || { echo "T3 radar hala acik: HATA" >> smoke/summary.txt; fail=1; }
adb shell input tap $1 $2; sleep 6   # radari ac -> radar ekrani acilir, goz kapanmali
adb shell input keyevent BACK; sleep 3
r=$(findSw "Göz modunu aç"); set -- $r; [ "$3" = false ] && echo "T3 radar acinca goz kapandi: OK" >> smoke/summary.txt || { echo "T3 goz hala acik: HATA" >> smoke/summary.txt; fail=1; }
adb shell input tap $1 $2; sleep 2      # goz modunu tekrar ac
r=$(findSw "Radar modunu aç"); set -- $r; [ "$3" = false ] && echo "T3 tekrar goz acinca radar kapandi: OK" >> smoke/summary.txt || { echo "T3 radar kapanmadi: HATA" >> smoke/summary.txt; fail=1; }
adb shell am force-stop $P; sleep 1; adb shell am start -n $P/.MainActivity; sleep 4
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml smoke/ui3.xml >/dev/null 2>&1
grep -q "Göz modunu başlat" smoke/ui3.xml && echo "T3 Baslat dugmesi goz modunu gosteriyor: OK" >> smoke/summary.txt || { echo "T3 Baslat dugmesi yanlis: HATA" >> smoke/summary.txt; fail=1; }
SB=$(python3 -c "
import re
s=open('smoke/ui3.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>',s):
  n=m.group(0)
  if 'Göz modunu başlat' in n:
    x1,y1,x2,y2=map(int,re.search(r'bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]',n).groups()); print((x1+x2)//2,(y1+y2)//2); break")
# uiautomator erisilebilirlik servislerini kapatir: yeniden ac, artik uiautomator kullanma
adb shell settings put secure enabled_accessibility_services $P/$P.GestureAccessibilityService
adb shell settings put secure accessibility_enabled 1
sleep 5
adb shell dumpsys accessibility | grep -q "GestureAccessibilityService" && echo "T3 erisilebilirlik servisi bagli: OK" >> smoke/summary.txt || echo "T3 erisilebilirlik servisi bagli degil (bilgi)" >> smoke/summary.txt
adb shell pm grant $P android.permission.CAMERA; adb shell pm grant $P android.permission.POST_NOTIFICATIONS 2>/dev/null
adb logcat -c
adb shell input tap $SB; sleep 15
adb shell screencap -p /sdcard/c.png; adb pull /sdcard/c.png smoke/t3_eye.png
adb shell dumpsys activity services $P | grep -q CameraService && echo "T3 goz modu servisi calisiyor: OK" >> smoke/summary.txt || { echo "T3 goz servisi yok: HATA" >> smoke/summary.txt; fail=1; }
adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml smoke/ui4.xml >/dev/null 2>&1
grep -q "Göz modu aktif\|Göz modunu durdur\|AirTouch'ı durdur" smoke/ui4.xml && echo "T3 ekranda goz modu aktif: OK" >> smoke/summary.txt || echo "T3 ekranda aktif yazisi gorulmedi (bilgi)" >> smoke/summary.txt
grep -o 'text="Hata:[^"]*"' smoke/ui4.xml >> smoke/summary.txt && fail=1
adb logcat -d > smoke/logcat_eye.txt
grep -q "yuklenemedi\|FATAL" smoke/logcat_eye.txt && { echo "T3 goz modeli/cokme hatasi: HATA" >> smoke/summary.txt; fail=1; } || echo "T3 goz modeli yuklendi, cokme yok: OK" >> smoke/summary.txt
alive && echo "T3 uygulama ayakta: OK" >> smoke/summary.txt || { echo "T3 uygulama kapandi: HATA" >> smoke/summary.txt; fail=1; }
adb logcat -d > smoke/logcat.txt
adb logcat -d -b crash > smoke/crash.txt
[ -s smoke/crash.txt ] && { echo "COKME KAYDI VAR" >> smoke/summary.txt; fail=1; } || echo "Cokme kaydi yok: OK" >> smoke/summary.txt
echo "fail=$fail" >> smoke/summary.txt
exit 0
