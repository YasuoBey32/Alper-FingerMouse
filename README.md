# 🖐️ Alper FingerMouse X + Alper AirTouch

Kamerayla el hareketlerinden cihaz kontrolü. Tek proje, üç platform:

| Platform | Ne yapar | Nasıl çalıştırılır |
|---|---|---|
| **Windows 10/11** | Web kamerasıyla fare: imleç, tık, sürükle, sağ tık, kaydır | `run.bat` çift tık (ya da Releases'teki `AlperFingerMouseX-windows-1.5.zip`, içindeki `AlperFingerMouseX.exe`) |
| **Kali / Linux** (X11 + Wayland) | Aynı | `./run.sh` |
| **Android** (Alper AirTouch) | Ön kamerayla telefonun kendisi: dokun, sürükle, kaydır, geri, ana ekran, son uygulamalar, bildirimler, ekran görüntüsü | Releases'teki `AirTouch-1.5.apk` kur |

Görüntüler cihazda işlenir (Google MediaPipe Hand Landmarker); hiçbir yere gönderilmez.

## 📡 Radar modu (Alper AirTouch 1.11)

Ayarlar → **Radar modunu aç** (göz modu gibi aç/kapa). Açıkken **Başlat**, el kontrolü yerine radarı açar. Ön ya da arka kamerada görünen **herkesi** kutular ve numaralar; yüzü görünen kişi için **yaş (aralıkla)** ve **erkek / kadın** (yüzde kaç emin olduğuyla) yazar. Altta radar yelpazesi her kişinin yönünü ve tahmini uzaklığını gösterir; üst panelde anlık kişi sayısı, erkek/kadın sayısı, ortalama yaş ve toplam görülen kişi.

| Özellik | Nasıl |
|---|---|
| İnsan algılama | MediaPipe EfficientDet-Lite2 (hassas) / Lite0 (hızlı), GPU varsa GPU |
| Uzaktakiler | Gövdenin baş bölgesi büyütülüp yüz yeniden aranır · 1x/2x/5x ve iki parmakla zoom |
| Yüz | MediaPipe BlazeFace + 6 nokta; gözler yatay olacak şekilde hizalanır |
| Yaş + cinsiyet | InsightFace genderage + UTKFace modelleri birlikte (ensemble); sadece karşıdan bakan, yeterince büyük yüzden örnek alınır; kişi başına ağırlıklı medyan |
| Takip | Kararlı kimlik (#numara), yumuşatılmış kutular |
| Uzaklık | Göz arası mesafeden (~6.3 cm), yüz yoksa boydan |

Tahmindir: ışık, açı, makyaj ve gözlük etkiler; çocuklarda yaş sapması büyüktür. Her şey cihazda; kare kaydedilmez, gönderilmez.

Modeller: [InsightFace](https://github.com/deepinsight/insightface) genderage (MIT, kod; model ağırlıkları araştırma amaçlı lisanslı), [shubham0204/Age-Gender_Estimation_TF-Android](https://github.com/shubham0204/Age-Gender_Estimation_TF-Android) (MIT), MediaPipe (Apache 2.0).

## Telefon: sadece gözle kontrol (Alper AirTouch 1.7)

Ayarlar → "Sadece gözle kontrol et". İlk açılışta tam ekran 9 noktalı kalibrasyon (kalite puanı gösterir, zayıfsa tekrarlar, kaydedilir); sonraki açılışlarda 1 noktalı hızlı merkezleme.

| Göz | İşlem |
|---|---|
| 👀 Bir yere bak | İmleç oraya gider |
| 😉 Sağ göz kısa kırp | Tıkla |
| 😉 Sağ göz uzun kapalı (0.7 sn) | Sürükle (sol gözle taşı, sağ gözü açınca bırak) |
| 😜 Sol göz kırp | Geri |
| ⬇️ Alt / üst kenara bak | Kaydır |

## Göz kontrolü (Windows / Linux, 1.6)

| Göz | İşlem |
|---|---|
| Sağ gözü kırp | Sonraki sekme (Ctrl+Tab) |
| Sol gözü kırp | Önceki sekme (Ctrl+Shift+Tab) |
| İki gözü ~0.7 sn kapalı tut | Ekran görüntüsü (Win+PrtSc → Resimler\Ekran Görüntüleri) |

Normal göz kırpma sayılmaz. `E` aç/kapa, `X` sağ/sol ters algılanıyorsa çevirir, `--no-eyes` tamamen kapatır.

## Masaüstü hareketleri

| Hareket | İşlem |
|---|---|
| ☝️ Sadece işaret parmağı | İmleç |
| 🤏 Baş+işaret kısa birleştir | Sol tık (iki kez = çift tık) |
| 🤏 Birleştir ve tut | Sürükle-bırak |
| 👌 Baş+orta birleştir | Sağ tık |
| ✌️ V + eli yukarı/aşağı | Kaydır |
| 👍 Başparmak yukarı 1 sn | Duraklat / devam |
| 🖕 Sadece orta parmak 0.9 sn | AirTouch'ı kapat |
| ✊ Yumruk / el yok | Bırak |

Tuşlar (kamera penceresinde): `ESC` çıkış, `SPACE` duraklat, `M` fareyi aç/kapat, `H` yardım. Seçenekler: `--camera 1`, `--backend pynput|ydotool|dry`, `--no-window`.

### Kali Linux notları
```bash
sudo apt install -y python3-venv python3-dev python3-tk build-essential libegl1 libgl1
sudo usermod -aG video $USER     # kamera izni (çıkış-giriş yap)
./run.sh
```
- **X11 oturumu**: doğrudan çalışır (pynput).
- **Wayland oturumu**: tüm masaüstünde imleç için `sudo apt install ydotool && sudo systemctl enable --now ydotoold` (ya da girişte Xorg seç).

## Android (AirTouch) kurulumu
1. `AirTouch.apk`'yı kur (Bilinmeyen kaynaklara izin ver).
2. **Android 13+**: Ayarlar → Uygulamalar → AirTouch → sağ üst ⋮ → **Kısıtlı ayarlara izin ver**.
3. Uygulamayı aç → **Erişilebilirlik iznini aç** → AirTouch'ı etkinleştir.
4. **Başlat** → kamera izni ver. Artık her ekranda imleç var.
5. İstersen bildirim çekmecesine **AirTouch** kutucuğunu ekle.

| Hareket | İşlem |
|---|---|
| ☝️ İşaret parmağı | İmleç |
| 🤏 Kısa birleştir | Dokun |
| 🤏 Birleştir-tut-hareket | Sürükle / uzun bas |
| ✌️ V sabit ~1 sn | Geri |
| ✌️ V + yukarı/aşağı | Kaydır |
| 👋 Açık avucu sağa/sola savur | Sayfa değiştir |
| 🤟 Üç parmak 0.9 sn | Ana ekran |
| 🤙 Serçe parmak 0.9 sn | Son uygulamalar |
| 🤘 İşaret+serçe 0.9 sn | Bildirimler |
| 👈 Yumruk + başparmak yana 0.9 sn | Ekran görüntüsü |
| 👍 Başparmak 1 sn | Duraklat / devam |

## Geliştirme
```bash
python -m unittest discover -s tests -v     # hareket mantığı testleri
cd android && gradle assembleRelease        # APK (JDK 17 + Android SDK)
```
GitHub Actions her push'ta APK'yı ve Windows paketini derler; `v*` etiketi Release oluşturur.

## Lisans
MIT. `fmx/gesture_math.py` [tuncaylore/fingermouse](https://github.com/tuncaylore/fingermouse) projesinden (MIT).
