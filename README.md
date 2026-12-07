# ♪ LyricsCast

**Aynı Wi-Fi ağındaki Windows bilgisayarınızda çalan şarkıyı ve senkronize şarkı sözlerini Android telefon veya tabletinizde canlı gösteren, uzaktan medya kontrolü sunan retro piksel tasarımlı uygulama.**

[![Release](https://img.shields.io/github/v/release/kimbumuratyavuz/LyricsCast?color=FA3F2E&label=İndir)](https://github.com/kimbumuratyavuz/LyricsCast/releases/latest)
[![Android](https://img.shields.io/badge/Android-4.4%20KitKat%2B%20(API%2019)-FFC82C)](https://github.com/kimbumuratyavuz/LyricsCast/releases/latest)
[![Windows](https://img.shields.io/badge/Windows-10%20%2F%2011%20(Kurulumsuz%20EXE)-14151B)](https://github.com/kimbumuratyavuz/LyricsCast/releases/latest)

---

## ✨ Özellikler

- **Evrensel Windows Medya Desteği:** Spotify, YouTube / YouTube Music (Chrome, Edge, Brave), Apple Music, VLC ve Windows Medya Oynatıcı dahil tüm oynatıcılarla eklenti gerektirmeden çalışır (Windows SMTC API).
- **Canlı Senkronize Şarkı Sözleri:** Şarkı ilerledikçe sözler satır satır otomatik kayar; aktif satır merkezde büyük ve beyaz olarak vurgulanır. Önceki/sonraki satıra dokunarak şarkıyı o ana sarabilirsiniz.
- **Uzaktan Medya Kontrolü:** Alttaki **`|< ÖNCE`**, **`|| DURAK / ▶ OYNAT`** ve **`SONRA >|`** butonlarıyla bilgisayardaki müziği anında kontrol edin.
- **Hem Dikey Hem Yatay + Tablet Desteği:** Telefonu veya tableti çevirdiğinizde bağlantı kopmadan dikey ve yatay düzen arasında anında geçiş yapar.
- **En Eski ve Düşük Donanımlı Cihazlarda Çalışır:** **Android 4.4 KitKat (API 19+)** ve üzeri tüm telefon/tabletlerle uyumludur (~3,5 MB APK, düşük RAM kullanımı, kamerasız tablet desteği).
- **Tek Tıkla Kurulumsuz Windows Masaüstü Arayüzü (`LyricsCast.exe`):**
  - Siyah konsol penceresi açmaz; Node.js veya ek kurulum gerektirmez.
  - Canlı **QR kod**, **IP kopyalama**, **bağlı cihaz sayısı** ve tek tık **Güvenlik Duvarı İzni** içerir.
  - Bağlandıktan sonra **sistem tepsisine (saatin yanına)** küçültülebilir veya telefon bağlanınca otomatik gizlenebilir.
- **Otomatik Ağ Keşfi + QR + Manuel IP:** Aynı Wi-Fi'daki bilgisayarı otomatik bulur; dilerseniz QR kod okutabilir veya IP adresi girebilirsiniz.
- **Söz Senkron Ofseti (`-0.5s / +0.5s`):** YouTube kliplerindeki giriş farkları için söz zamanlamasını telefondan anında ayarlayabilirsiniz.

---

## 📥 Hızlı İndirme ve Kurulum

[**Releases**](https://github.com/kimbumuratyavuz/LyricsCast/releases/latest) sayfasından iki dosyayı indirmeniz yeterlidir:

1. **`LyricsCast.exe`** → Windows 10/11 bilgisayarınız için (tek dosya, kurulumsuz)
2. **`LyricsCast.apk`** → Android 4.4+ telefon veya tabletiniz için

### 1. Bilgisayar Kurulumu (Windows 10 / 11)
1. **`LyricsCast.exe`** dosyasına çift tıklayın.
   - *(İlk çalıştırmada dahili sunucu bileşenleri birkaç saniyede otomatik hazırlanır — Node.js kurmanıza gerek yoktur.)*
2. İlk kullanımda penceredeki **`GÜVENLİK DUVARI İZNİ`** butonuna tıklayıp onay verin (yerel Wi-Fi ağı için `TCP 8765` ve `UDP 41234` portlarını açar).
3. Bilgisayarda Spotify, YouTube veya herhangi bir müzik oynatıcıda şarkı başlatın.
4. Telefon bağlandıktan sonra **`SİSTEM TEPSİSİNE GİZLE`** butonuna basarak (veya pencereyi kapatarak `X`) uygulamayı saatin yanındaki simge durumuna küçültebilirsiniz.
   - *Tepsi simgesine **çift tıklayınca** pencere geri açılır; **sağ tıklayınca** hızlı şarkı kontrolü ve **Çıkış (Sunucuyu Kapat)** menüsü görünür.*

### 2. Android Kurulumu (Telefon & Tablet)
1. **`LyricsCast.apk`** dosyasını telefonunuza veya tabletinize aktarıp kurun *(gerekirse "Bilinmeyen kaynaklardan yükleme" iznini onaylayın)*.
2. Cihazınızın bilgisayarınızla **aynı Wi-Fi ağına** bağlı olduğundan emin olun.
3. **LyricsCast** uygulamasını açın:
   - Aynı ağdaki bilgisayarınızı **otomatik bulup bağlanır**.
   - Otomatik bağlanmazsa veya farklı bir bilgisayar seçmek isterseniz **üstteki şarkı kartına dokunun**; çıkan pencereden:
     - Ağdaki bilgisayar listesinden seçim yapabilir,
     - Bilgisayar ekranındaki **QR kodu okutabilir**,
     - **Manuel IP:Port** (örn. `192.168.1.44:8765`) girebilir,
     - **Söz Senkron Ayarını (`-0.5s` / `+0.5s`)** değiştirebilirsiniz.

---

## 🗂️ Proje Yapısı

```text
LyricsCast/
├── android-app/          # Native Android uygulaması (Kotlin + XML Views, minSdk 19 / Android 4.4+)
├── pc-server/            # Windows medya köprüsü (WinRT SMTC), WebSocket, UDP keşif & LRCLIB söz motoru
├── pc-desktop/           # Windows sistem tepsili masaüstü arayüzü (C# WinForms → LyricsCast.exe)
├── build-apk.bat         # Android APK derleme yardımcı betiği
└── README.md
```

---

## 🛠️ Kaynak Koddan Derleme (Geliştiriciler İçin)

### PC Sunucusunu Doğrudan Çalıştırma
```bash
cd pc-server
npm install
npm test
npm start
```

### Android APK Derleme
`android-app/` klasörünü Android Studio ile açabilir veya Gradle ile derleyebilirsiniz:
```bash
cd android-app
gradle testDebugUnitTest assembleDebug
```
Üretilen APK: `android-app/app/build/outputs/apk/debug/app-debug.apk`

---

## ❓ Sorun Giderme

- **Telefon bilgisayarı bulamıyor:**
  - İki cihazın da **aynı Wi-Fi ağına** bağlı olduğunu kontrol edin (misafir ağı / AP izolasyonu kapalı olmalı).
  - Windows uygulamasındaki **`GÜVENLİK DUVARI İZNİ`** butonuna basın.
  - Bilgisayar ağ profilinin Windows Ayarları'nda **Özel Ağ (Private)** olduğundan emin olun.
  - Üstteki şarkı kartına dokunup PC ekranındaki QR kodu okutun veya IP adresini elle girin.
- **Şarkı sözleri 1-2 saniye erken/geç geliyor:**
  - Üstteki şarkı kartına dokunup **`-0.5s` / `+0.5s`** butonlarıyla senkronizasyonu ayarlayın (ortadaki süre değerine dokununca `0.0s` sıfırlanır).
- **Bazı YouTube videolarında söz bulunamıyor:**
  - Uygulama sözleri ücretsiz **LRCLIB** veritabanından çeker; şarkı başlığında sanatçı + şarkı adı net olduğunda en yüksek eşleşmeyi verir.
