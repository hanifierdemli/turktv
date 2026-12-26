# Türk TV (Kanallar · Filmler · Diziler)

## Kurulum (bir kez)

1. github.com'da **herkese açık (public)** yeni bir depo aç.
2. Bu ZIP'teki dosyaları depoya yükle (`.github` klasörü hariç).
3. "Add file > Create new file" ile `.github/workflows/build.yml` oluştur, ZIP'teki aynı dosyanın içeriğini yapıştır.
4. Depoda **Settings > Secrets and variables > Actions > New repository secret**:
   Ad: `KEYSTORE_B64`, değer: sohbette ayrıca verilen `KEYSTORE_B64.txt` dosyasının içeriği (tek satır, aynen). Bu dosyayı depoya YÜKLEME.
5. `app/src/main/assets/config.json` dosyasını düzenle:
   - `listUrl`: Gist'teki list.json dosyasının "Raw" adresi
   - `updateRepo`: `kullanici-adin/depo-adin`
6. Gist: gist.github.com > "Create secret gist" > dosya adı `list.json`, içerik: ZIP'teki `list.json`.
   Raw adresi: dosyadaki "Raw" düğmesi. Adresteki `/raw/<uzun kod>/list.json` kısmından uzun kodu sil: `.../raw/list.json`
7. Actions sekmesi derlemeyi yapar (5 dk). Bitince **Releases** sayfasında `TurkTV.apk` çıkar.
8. İlk kurulum: Downloader'a `github.com/KULLANICI/DEPO/releases/latest/download/TurkTV.apk` yaz.
   Sonraki sürümler uygulamanın içinden "Yüklensin mi?" diye sorulur.

## Telefonda düzenleme

Panel > "✎ Düzenle" > Ayarlar: Gist kimliği (Gist adresinin sonundaki uzun kod) ve GitHub anahtarı
(github.com/settings/tokens > Tokens (classic) > sadece **gist** izni). Sonra Kaydet.

## Kaynak yazımı

- Her kanal/film/bölüm için bir ya da daha fazla adres. Biri açılmazsa sıradaki denenir.
- Adres `.m3u8` içermiyorsa ve HLS ise başına `hls:` yaz. Düz video ise `video:` yazabilirsin.
- Dizi düzenleme metni:

      # 1. Sezon
      1. Bölüm | adres1 | adres2
      2. Bölüm | adres

## Kumanda

- Canlı: ▲▼ kanal, rakamlar numara, OK liste
- Panel: ◄► sekme, ▲▼ gezin, OK seç, Geri kapat/geri
- Film/dizi: OK duraklat, ◄► 10 sn sar (basılı tut: daha hızlı), Geri durdur ve listeyi aç
