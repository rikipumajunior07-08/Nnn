# MediaGrab

Browser dengan pemblokir iklan, penangkap media, dan download manager (Kotlin + Jetpack Compose).

## Build
1. Buka folder ini di Android Studio (Koala atau lebih baru), tunggu Gradle sync.
2. Run di perangkat/emulator, atau Build > Build APK(s).
3. GitHub Actions membangun varian Release; push tag `latest` untuk menerbitkan APK langsung di GitHub Releases.

## Fitur
- Browser: blokir iklan (blocklist.txt), blokir pop-up/redirect skema aneh, mode desktop, markah, muat ulang, hapus cache/cookie.
- Penangkap media: deteksi lewat request jaringan (mp4, webm, mkv, mp3, m4a, aac, ogg, m3u8, mpd) dan lewat tag <video>/<audio>/og:video.
- Download manager: antrean (3 bersamaan), jeda/lanjut, daftar tersimpan antar sesi, notifikasi progres + Foreground Service, suara notifikasi saat selesai, opsi Wi-Fi saja.
- HLS (.m3u8) tanpa enkripsi: pilih kualitas tertinggi, gabung jadi .ts atau .mp4 (fMP4); playlist video dan audio terpisah mengikuti init segment `EXT-X-MAP` masing-masing, lalu setiap init + fragmen dirakit berurutan dan di-remux memakai timestamp asli. Fragmen yang tersimpan dapat dipakai ulang saat retry tanpa mengunduh ulang.
- Dialog "Berkas terdeteksi!" gaya 1DM: tiap kualitas HLS (resolusi, perkiraan ukuran, jumlah bagian, durasi) tampil sebagai pilihan sendiri, "Video + audio" atau "Tidak ada suara".
- Audio terpisah (EXT-X-MEDIA) diunduh lalu digabung dengan video menjadi MP4 (MediaMuxer, eksperimental).
- Dialog "Unduh berkas!": ubah tautan dan nama file, judul halaman sebagai nama, estimasi ukuran, pilihan 1/4/8/16 koneksi, Wi-Fi saja, coba lagi, konversi .ts ke .mp4, tombol Tambah (antre, dijeda) / Mulai. Tautan manual juga meminta konfirmasi sebelum dimulai.
- Daftar Unduhan punya filter: Semuanya, Mengunduh, Selesai, Galat, Dijeda.
- Multi-koneksi (1-16, default 4): file HTTP dibagi per rentang byte (Range) dan bisa dilanjutkan per bagian; segmen HLS diunduh paralel tapi ditulis berurutan. Kecepatan unduh total dan per item dihitung dari byte yang diterima serta diperbarui secara live.
- Tampilan gaya 1DM: bilah alamat (kotak jumlah tab, ikon kunci, muat ulang/berhenti, ikon unduhan dengan lencana jumlah berkas terdeteksi, menu), panel Tab dari kiri (cari, tutup, tutup semua, kembali/beranda/maju, tab baru).
- Daftar Unduhan gaya 1DM: ikon per jenis file, tab status, urutkan, cari, waktu berjalan, tombol Tambah (+), menu per item (putar, lokasi folder, salin tautan).
- Folder unduhan pilihan sendiri (Storage Access Framework): dari dialog "Unduh berkas!" atau Pengaturan. Bila dipilih, menggantikan "Simpan ke galeri".
- Simpan ke galeri: video -> Movies/MediaGrab, audio -> Music/MediaGrab (Android 10+).
- Ambil audio: ekstrak jalur audio video menjadi .m4a (tanpa library tambahan, untuk audio AAC).
- Pemutar bawaan sederhana.
- Terima tautan lewat menu Bagikan dari aplikasi lain.

- Lanjutkan unduhan: jeda atau gagal tidak menghapus bagian yang sudah terunduh. File HTTP dilanjutkan lewat Range (per bagian untuk multi-koneksi), HLS dilanjutkan dari segmen tersimpan (posisi .seg atau fragmen fMP4 individual), termasuk bila aplikasi tertutup.
- Perbarui link (gaya 1DM): untuk unduhan Galat atau Dijeda, menu item > "Perbarui link". Tempel link baru, atau "Cari link baru di peramban": buka halaman asal, ketuk ikon Unduh, lalu pilih berkas pengganti. Unduhan lanjut dari bagian yang ada tanpa mengulang. HTTP: bila ukuran berkas di link baru berbeda, unduhan ditolak agar file tidak rusak.

- Ketuk unduhan yang gagal atau kedaluwarsa: dialog "Konfirmasi!" (gaya 1DM) menawarkan "Buka di peramban" (segarkan link lewat halaman asal) atau "Lanjutkan" (coba lagi dari bagian yang sudah ada). Galat HTTP 401/403 dan 404/410 diberi pesan yang menyarankan Perbarui link.

## Batasan
- DASH (.mpd), HLS terenkripsi, blob:/MSE, dan DRM tidak didukung.
- Android 9 ke bawah: file tetap di folder aplikasi (tidak disalin ke galeri).
- Tambahkan domain di app/src/main/assets/blocklist.txt (format hosts juga bisa) untuk cakupan blokir lebih luas.

- Tab dipulihkan: daftar tab (alamat, judul, tab aktif) disimpan otomatis; saat aplikasi dibuka lagi semua tab kembali. Hanya tab aktif yang langsung dimuat, sisanya dimuat saat dipilih (hemat memori).
- Tampilan sesuai mockup: kotak jumlah tab di toolbar (buka daftar tab), tombol folder dihapus (unduhan lewat ikon ekstensi atau menu).
- WebView dibungkus FrameLayout dan berlatar gelap agar tidak menimpa toolbar atau tampil putih polos.
- Halaman galat jaringan sendiri: menjelaskan status jaringan (mode pesawat, Wi-Fi tanpa internet, dll.) dan tombol Coba lagi. Tab yang gagal dimuat otomatis dicoba lagi saat jaringan kembali.
- Layar awal adalah Unduhan. Browser dibuka lewat ikon globe di bilah judul Unduhan; tombol kembali di browser (tanpa riwayat) kembali ke Unduhan, dan dari Unduhan keluar aplikasi. Halaman browser baru dimuat saat browser dibuka.
- Ikon berkas gaya PC di daftar Unduhan: thumbnail video dengan tombol putar, arsip, APK, audio, gambar, dan berkas lain (res/drawable/ic_file_*.xml).

## Pembaruan fix14
- Deteksi media hanya saat video diputar: permintaan jaringan yang mirip media (m3u8/mp4/dll.) disimpan diam-diam, lalu baru ditampilkan saat (a) elemen video/audio benar-benar berjalan (bukan loop, bukan pratinjau mungil/senyap, bukan klip < 10 dtk) atau (b) layar diketuk sebelum permintaan itu (menjangkau pemutar di dalam iframe). Bila belum ada, dialog memberi petunjuk dan tombol "Tampilkan semua yang ditemukan (N)". Bisa dimatikan di Pengaturan > Deteksi media saat video diputar. Klip HLS < 10 dtk disembunyikan (juga bisa dimatikan).
- AdBlock dapat diaktif/nonaktifkan di Pengaturan: blocklist bawaan mencakup domain iklan/tracker umum; daftar filter (EasyList, ABPindo, Peter Lowe, uBlock) diperbarui otomatis tiap 7 hari; pop-up diblokir dan redirect lintas domain tanpa klik pengguna dicegah saat aktif; CSS penyembunyi iklan umum dan pembersih overlay penangkap klik disuntikkan ke halaman.

## Pembaruan fix15
- Dialog "Berkas terdeteksi!" dan "Unduh berkas!" diberi tampilan datar gaya 1DM (saring, sortir, menu per berkas; salin, putar, bagikan, ubah tautan, jumlah koneksi).
- Tekan lama tautan di peramban: "Buka di tab latar belakang".

## Pembaruan fix16
- Bilah alamat: saat ditekan seluruh URL terblok (langsung terganti saat mengetik), ada tombol X untuk mengosongkan.

## Pembaruan fix17
- Panel Tab: tingginya mengikuti jumlah tab.

## Pembaruan fix18
- Perbaikan: pemutar YouTube hitam karena CSS penyembunyi iklan terlalu luas.
- Bilah status AdBlock/media di bawah peramban dihapus.

## Pembaruan fix19
- Pemblokir iklan YouTube (buang data iklan, lewati iklan yang lolos) dan daftar anti-pelacak EasyPrivacy.

## Pembaruan fix20
- Video web bisa layar penuh; keluar ke beranda saat layar penuh = jendela kecil (PiP).
- Unduhan menahan CPU dan Wi-Fi, serta meminta pengecualian penghemat baterai.
- Peringatan bila ruang kosong tidak cukup.
- Pemutar: kecepatan, ketuk dua kali 10 detik, lanjut dari posisi terakhir, PiP.
- Riwayat peramban dan saran alamat.

## Pembaruan fix21
- Ikon aplikasi baru: monitor PC dengan panah unduh.

- Mode desktop ala PC: menu berisi pilihan lebar halaman (Otomatis, 1024, 1280, 1920 px), "Putar otomatis ke landscape", dan Zoom (Atur ulang). Kontrol zoom melayang (-, persen, +, pas layar) dan bilah "PC Mode • lebar • zoom" muncul saat mode desktop aktif.
- Di landscape (lebar >= 600dp) mode desktop menampilkan panel Unduhan di sisi kanan browser.
