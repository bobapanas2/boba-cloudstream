<p align="center">
  <a href="https://github.com/bobapanas2/nonton-indo">
    <img src=".github/assets/banner.svg" alt="Nonton Indo: ekstensi CloudStream 3 untuk situs streaming Indonesia" width="100%">
  </a>
</p>

<p align="center">
  <a href="https://github.com/bobapanas2/nonton-indo/actions/workflows/build.yml"><img src="https://img.shields.io/github/actions/workflow/status/bobapanas2/nonton-indo/build.yml?branch=main&label=build&style=flat-square" alt="Build"></a>
  <a href="https://github.com/bobapanas2/nonton-indo/stargazers"><img src="https://img.shields.io/github/stars/bobapanas2/nonton-indo?style=flat-square&color=FF4D5E" alt="Stars"></a>
  <a href="https://github.com/bobapanas2/nonton-indo/commits/main"><img src="https://img.shields.io/github/last-commit/bobapanas2/nonton-indo?style=flat-square" alt="Last commit"></a>
  <a href="LICENSE"><img src="https://img.shields.io/github/license/bobapanas2/nonton-indo?style=flat-square" alt="License"></a>
</p>

<p align="center">
  <a href="#instalasi">Instalasi</a>
  ·
  <a href="#daftar-plugin">Daftar Plugin</a>
  ·
  <a href="https://github.com/bobapanas2/nonton-indo/issues">Report Bug</a>
  ·
  <a href="https://github.com/bobapanas2/nonton-indo/issues">Request Situs</a>
</p>

---

## Tentang

<img src=".github/assets/logo.svg" alt="Logo Nonton Indo" width="96" align="right">

**Nonton Indo** adalah kumpulan plugin [CloudStream 3](https://github.com/recloudstream/cloudstream) untuk situs streaming populer di Indonesia. Plugin ini memungkinkan kamu menonton film, series, dan drama langsung dari aplikasi CloudStream di Android.

### Fitur

- Film, series, dan drama Indonesia
- Support multiple server
- Download support
- Metadata dilengkapi TMDB (poster, backdrop, sinopsis Indonesia, rating, pemeran, trailer) dengan pencocokan judul + tahun yang ketat
- Gratis dan open source

---

## Instalasi

### Prasyarat

- [CloudStream 3](https://github.com/recloudstream/cloudstream) terinstall di Android

### Cara Install

1. Buka CloudStream
2. Masuk ke **Settings** > **Extensions** > **Add repository**
3. Tempel URL repository berikut:

```
https://raw.githubusercontent.com/bobapanas2/nonton-indo/builds/repo.json
```

4. Buka repository **Nonton Indo**, lalu install plugin yang diinginkan
5. Plugin akan diperbarui otomatis saat ada versi baru

---

## Daftar Plugin

> ✅ **Stable**: sudah dites dan berjalan normal.
>
> ⚠️ **Development**: masih tahap pengembangan, sebagian server atau fitur mungkin belum jalan.
>
> ❌ **Mati**: situs/backend tidak merespons saat diaudit (19 Des 2026).


### Film & Series

| Plugin | Situs | Status |
|---|---|---|
| <img src="https://www.google.com/s2/favicons?domain=arrowtv.net&sz=16" width="16" height="16"> ArrowTV | arrowtv.net | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=blurayufr.site&sz=16" width="16" height="16"> BlurayUFR | blurayufr.site | ✅ Stable |
| <img src="https://www.google.com/s2/favicons?domain=gfymultimedx.online&sz=16" width="16" height="16"> GfyMultimedx | gfymultimedx.online | ⚠️ Butuh Akun OTP |
| <img src="https://www.google.com/s2/favicons?domain=z4.idlixku.com&sz=16" width="16" height="16"> Idlix | z4.idlixku.com | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=server-2.layar.asia&sz=16" width="16" height="16"> LayarAsia | server-2.layar.asia | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=tv1.nontondrama.vip&sz=16" width="16" height="16"> LK21 | tv1.nontondrama.vip / tv13.lk21official.cc | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=themoviebox.org&sz=16" width="16" height="16"> MovieBox | themoviebox.org | ✅ Stable |
| <img src="https://www.google.com/s2/favicons?domain=new39.ngefilm.site&sz=16" width="16" height="16"> Ngefilm | new39.ngefilm.site | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=oppadrama.io&sz=16" width="16" height="16"> Oppadrama | oppadrama.io | ⚠️ Development |
| <img src="https://www.google.com/s2/favicons?domain=pahe.ink&sz=16" width="16" height="16"> Pahe | pahe.ink | ⚠️ Katalog saja (link putar di balik captcha) |
| <img src="https://www.google.com/s2/favicons?domain=new3.pusatfilm21info.com&sz=16" width="16" height="16"> PusatFilm | new3.pusatfilm21info.com | ✅ Stable |
| <img src="https://www.google.com/s2/favicons?domain=rebahin21.cloud&sz=16" width="16" height="16"> Rebahin | rebahin21.cloud | ⚠️ Development (ditulis ulang ke Rebahin21; kategori anime/dewasa disaring) |



---

## Cara Build

### Prasyarat

- JDK 17+
- Android SDK

### Build

```bash
# Clone repository
git clone https://github.com/bobapanas2/nonton-indo.git
cd nonton-indo

# Build semua plugin
./gradlew make

# Build satu plugin
./gradlew :Idlix:make
```

File `.cs3` akan dihasilkan di folder `build/` masing-masing plugin, misalnya `Idlix/build/Idlix.cs3`.

---

## Kontribusi

Kontribusi sangat diterima. Berikut cara berkontribusi:

1. Fork repository ini
2. Buat branch baru (`git checkout -b feature/situs-baru`)
3. Commit perubahan (`git commit -m 'Tambah plugin SitusBaru'`)
4. Push ke branch (`git push origin feature/situs-baru`)
5. Buat Pull Request

### Menambah Plugin Baru

1. Buat folder baru di root repository
2. Buat `build.gradle.kts` dengan konfigurasi plugin
3. Buat class provider yang extends `MainAPI()`
4. Buat class plugin yang extends `Plugin()`
5. Tambahkan plugin ke `settings.gradle.kts`

Lihat contoh plugin yang sudah ada untuk referensi.

---

## Disclaimer

- Plugin ini hanya menyediakan interface untuk mengakses situs publik
- Konten disediakan oleh situs pihak ketiga, bukan oleh kami
- Gunakan dengan bijak dan sesuai hukum yang berlaku

---

## Lisensi

MIT License - lihat [LICENSE](LICENSE) untuk detail.

---

## Credit

- [CloudStream 3](https://github.com/recloudstream/cloudstream) - Platform
- [hexated](https://github.com/hexated/cloudstream-extensions-hexated) - Referensi extension

---

## Star History

<a href="https://star-history.com/#bobapanas2/nonton-indo&Date">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/svg?repos=bobapanas2/nonton-indo&type=Date&theme=dark" />
    <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/svg?repos=bobapanas2/nonton-indo&type=Date" />
    <img alt="Star History Chart" src="https://api.star-history.com/svg?repos=bobapanas2/nonton-indo&type=Date" />
  </picture>
</a>
