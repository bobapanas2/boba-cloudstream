<p align="center">
  <img src=".github/assets/banner.svg" alt="Boba CloudStream — film, series, dan drama subtitle Indonesia untuk CloudStream" width="100%">
</p>

<p align="center">
  <a href="https://github.com/bobapanas2/boba-cloudstream/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/bobapanas2/boba-cloudstream/build.yml?branch=main&label=build&style=flat&color=f5c518" alt="Build"></a>
  <a href="https://github.com/bobapanas2/boba-cloudstream/commits/main"><img src="https://img.shields.io/github/last-commit/bobapanas2/boba-cloudstream?style=flat&color=f5c518" alt="Commit terakhir"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/bobapanas2/boba-cloudstream?style=flat&color=f5c518" alt="Lisensi MIT"></a>
</p>

<p align="center">
  <a href="#instalasi"><b>Instalasi</b></a>
  ·
  <a href="#daftar-sumber">Daftar Sumber</a>
  ·
  <a href="#kenapa-fork-ini-beda">Kenapa Beda</a>
  ·
  <a href="https://github.com/bobapanas2/boba-cloudstream/issues">Lapor Sumber Mati</a>
  ·
  <a href="https://github.com/bobapanas2/boba-cloudstream/issues">Request Situs</a>
</p>

---

## Tentang

<img src=".github/assets/logo.svg" alt="Logo Boba CloudStream" width="96" align="right">

**Boba CloudStream** adalah kumpulan plugin [CloudStream 3](https://github.com/recloudstream/cloudstream) untuk menonton **film, series, dan drama subtitle Indonesia** langsung dari Android. Fork ini dirawat dengan fokus yang jelas: plugin khusus anime/dewasa tidak disediakan, tapi katalog tiap sumber ditampilkan apa adanya seperti situs asalnya — tanpa penyaringan kategori. Metadata dirapikan dan domain diikuti kalau situsnya pindah.

## Kenapa fork ini beda

| | Fork ini |
|---|---|
| Isi | Fokus film, series, dan drama subtitle Indonesia; tidak ada plugin khusus anime/dewasa, dan katalog tiap sumber ditampilkan **apa adanya tanpa penyaringan** |
| Metadata | Dilengkapi TMDB: poster, backdrop, sinopsis Bahasa Indonesia, rating, tahun, genre, pemeran, sutradara, dan trailer, dengan pencocokan judul + tahun yang ketat supaya film tidak tertukar |
| Perawatan | Domain situs dipantau; kalau situs pindah domain, plugin dipindah mengikuti. Status tiap sumber ditulis apa adanya di tabel di bawah |
| Update | Plugin diperbarui otomatis dari repository ini setiap ada versi baru |

## Instalasi

Butuh [CloudStream 3](https://github.com/recloudstream/cloudstream) terpasang di Android.

1. Buka CloudStream, masuk **Settings** → **Extensions** → **Add repository**
2. Tempel alamat repository ini:

```
https://raw.githubusercontent.com/bobapanas2/boba-cloudstream/builds/repo.json
```

3. Buka repository **Boba CloudStream**, lalu pasang plugin yang diinginkan
4. Selesai — versi baru akan datang sebagai update otomatis

## Daftar Sumber

Status ditulis apa adanya dari hasil pemeriksaan terakhir:

- ✅ **Stable** — sudah dites dan berjalan normal
- ⚠️ **Development** — jalan, tapi sebagian server/fitur mungkin belum sempurna, atau butuh akun
- ❌ **Mati** — situs/backend tidak merespons saat diperiksa

| Plugin | Situs | Status |
|---|---|---|
| <img src="https://www.google.com/s2/favicons?domain=arrowtv.net&sz=16" width="16" height="16"> ArrowTV | arrowtv.net | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=blurayufr.site&sz=16" width="16" height="16"> BlurayUFR | blurayufr.site | ✅ Stable |
| <img src="https://www.google.com/s2/favicons?domain=gfymultimedx.online&sz=16" width="16" height="16"> GfyMultimedx | gfymultimedx.online | ⚠️ Login OTP email dari pengaturan plugin (⚙) |
| <img src="https://www.google.com/s2/favicons?domain=z4.idlixku.com&sz=16" width="16" height="16"> Idlix | z4.idlixku.com | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=server-2.layar.asia&sz=16" width="16" height="16"> LayarAsia | server-2.layar.asia | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=tv1.nontondrama.vip&sz=16" width="16" height="16"> LK21 | tv1.nontondrama.vip / tv13.lk21official.cc | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=themoviebox.org&sz=16" width="16" height="16"> MovieBox | themoviebox.org | ✅ Stable |
| <img src="https://www.google.com/s2/favicons?domain=new39.ngefilm.site&sz=16" width="16" height="16"> Ngefilm | new39.ngefilm.site | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=oppadrama.io&sz=16" width="16" height="16"> Oppadrama | oppadrama.io | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=pahe.ink&sz=16" width="16" height="16"> Pahe | pahe.ink | ⚠️ Katalog saja (link putar di balik captcha) |
| <img src="https://www.google.com/s2/favicons?domain=new3.pusatfilm21info.com&sz=16" width="16" height="16"> PusatFilm | new3.pusatfilm21info.com | ✅ Stable |
| <img src="https://www.google.com/s2/favicons?domain=rebahin21.cloud&sz=16" width="16" height="16"> Rebahin | rebahin21.cloud | ⚠️ Development (ditulis ulang ke Rebahin21; katalog apa adanya) |

Menemukan sumber yang mati atau pindah domain? [Laporkan di Issues](https://github.com/bobapanas2/boba-cloudstream/issues) — sebutkan nama plugin dan judul yang gagal diputar.

> **GfyMultimedx:** katalog terbuka tanpa akun, detail/putar wajib login kode OTP email. Login dari CloudStream: Extensions > GfyMultimedx > tombol pengaturan (⚙) > masukkan email > Kirim kode OTP > masukkan 6 angka dari email > Verifikasi & masuk. Sesi tersimpan di perangkat; keluar/ganti akun dari dialog yang sama.

## Cara Build

Butuh JDK 17+ dan Android SDK.

```bash
git clone https://github.com/bobapanas2/boba-cloudstream.git
cd boba-cloudstream

# Build semua plugin
./gradlew make

# Build satu plugin
./gradlew :Idlix:make
```

Hasilnya berkas `.cs3` di folder `build/` tiap plugin, misalnya `Idlix/build/Idlix.cs3`. Folder plugin baru di root repository otomatis ikut terdaftar.

## Kontribusi

Kontribusi diterima, terutama laporan domain pindah dan perbaikan sumber mati:

1. Fork repository ini dan buat branch baru
2. Commit perubahanmu dengan pesan yang jelas
3. Push, lalu buat Pull Request

Plugin baru: buat folder di root, isi `build.gradle.kts`, class provider turunan `MainAPI()`, dan class plugin turunan `Plugin()` — contohnya lihat plugin yang sudah ada. Katalog sumber ditampilkan apa adanya seperti situs asalnya.

## Disclaimer

Plugin ini hanya antarmuka untuk mengakses situs publik; konten disediakan situs pihak ketiga, bukan oleh repository ini. Gunakan dengan bijak dan sesuai hukum yang berlaku.

## Lisensi & Kredit

Lisensi [MIT](LICENSE).

Fork ini berangkat dari [ExtremeBoyGG/nonton-indo](https://github.com/ExtremeBoyGG/nonton-indo) — terima kasih kepada pembuat asalnya atas fondasi plugin-pluginnya. Terima kasih juga kepada [CloudStream 3](https://github.com/recloudstream/cloudstream) sebagai platformnya dan [hexated](https://github.com/hexated/cloudstream-extensions-hexated) sebagai referensi extension. Metadata dilengkapi data dari TMDB.
