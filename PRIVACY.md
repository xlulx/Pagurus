# Privacy Policy — Pagurus

*Türkçesi aşağıda.*

**Effective:** 9 December 2026.

Pagurus is an open-source development kit for Android, with a Linux
environment at its core, developed by xlulx. This policy explains what happens to your data
when you use the app.

## In short

Pagurus itself does not collect, send or share any of your data. It has no
accounts of its own, no ads, no analytics and no tracking. Your Linux
environment and its files stay on your device.

The app needs internet access to download the Linux environment and the
packages you install. If you use the coding agent, your conversations go to
Anthropic, as described below.

## The Linux environment

The Debian image is downloaded from the project's public
[components repository](https://github.com/xlulx/Pagurus-Components) on
GitHub, under [GitHub's privacy statement](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement).
Packages
you install with `apt`, `pip`, `npm` and similar tools are downloaded from
their own servers, under those services' own privacy policies.

## The coding agent

The agent is Anthropic's official Claude Code CLI, installed inside the Linux
environment when you choose to. You sign in with your own Claude account.
When you use it, your messages, attached files and whatever the agent reads
on your device to answer you (files, command output) are sent to Anthropic
and handled under [Anthropic's privacy policy](https://www.anthropic.com/legal/privacy).
Pagurus does not see or store them anywhere else.

## Shared storage

If you turn on **Shared storage** in Settings and allow access, your files in
the device's shared storage are available at /sdcard in the Linux environment.
Programs you run there, and the agent, can read and change them; what the
agent reads is sent to Anthropic as described above. It is off by default.

## Device control over adb

Off by default, and off again whenever the app restarts. When you turn it on
in Settings, the agent can run commands on your device as Android's shell
user, over wireless debugging (for example, list installed apps or take a
screenshot), and what it sees can be sent to Anthropic as part of the
conversation. The pairing key stays in the app's private storage, out of the
Linux environment. Turning it off stops new commands and turns wireless
debugging off when it can; **Forget pairing** deletes the key. Android keeps
its side of the pairing until you remove it in its Wireless debugging
settings.

## Diagnostics

**Save diagnostics** in Settings writes one text file, where you choose, for a
problem report: the app's version, the device model and Android version, the
Linux environment's version and settings, a self-test's output, whether the
agent is installed and signed in, and the app's own recent log lines. It holds
no conversations, file contents, account details or keys. The app never sends
it; you decide whether to share it and with whom.

---

# Gizlilik Politikası — Pagurus

**Yürürlük:** 9 Aralık 2026.

Pagurus, xlulx tarafından açık kaynak olarak geliştirilen, temelinde bir
Linux ortamı bulunan Android geliştirme kitidir. Bu politika, uygulamayı kullanırken
verilerinize ne olduğunu açıklar.

## Kısaca

Pagurus'un kendisi hiçbir verinizi toplamaz, göndermez ve paylaşmaz. Kendi
hesap sistemi, reklamı, analitiği ve takibi yoktur. Linux ortamınız ve
dosyalarınız cihazınızda kalır.

Uygulama, Linux ortamını ve sizin kurduğunuz paketleri indirmek için internet
erişimine ihtiyaç duyar. Kodlama ajanını kullanırsanız konuşmalarınız,
aşağıda anlatıldığı gibi Anthropic'e gider.

## Linux ortamı

Debian imajı projenin GitHub'daki herkese açık
[bileşen deposundan](https://github.com/xlulx/Pagurus-Components),
[GitHub'ın gizlilik bildirimine](https://docs.github.com/site-policy/privacy-policies/github-general-privacy-statement)
göre indirilir. `apt`, `pip`,
`npm` gibi araçlarla kurduğunuz paketler kendi sunucularından, o hizmetlerin
kendi gizlilik politikalarına göre indirilir.

## Kodlama ajanı

Ajan, Anthropic'in resmî Claude Code CLI'ıdır ve siz istediğinizde Linux
ortamına kurulur. Kendi Claude hesabınızla giriş yaparsınız. Ajanı
kullandığınızda mesajlarınız, eklediğiniz dosyalar ve ajanın size cevap
vermek için cihazınızda okuduğu her şey (dosyalar, komut çıktıları)
Anthropic'e gönderilir ve
[Anthropic'in gizlilik politikasına](https://www.anthropic.com/legal/privacy)
göre işlenir. Pagurus bunları görmez ve başka bir yerde saklamaz.

## Paylaşılan depolama

Ayarlar'da **Shared storage** seçeneğini açar ve erişim izni verirseniz,
cihazın paylaşılan depolamasındaki dosyalarınız Linux ortamında /sdcard
altında görünür. Orada çalıştırdığınız programlar ve ajan bu dosyaları
okuyabilir ve değiştirebilir; ajanın okudukları yukarıda anlatıldığı gibi
Anthropic'e gönderilir. Varsayılan olarak kapalıdır.

## adb ile cihaz yönetimi

Varsayılan olarak kapalıdır ve uygulama her yeniden başladığında yine kapanır.
Ayarlar'dan açtığınızda ajan, kablosuz hata ayıklama üzerinden Android'in
kabuk kullanıcısı olarak cihazınızda komut çalıştırabilir (örneğin yüklü
uygulamaları listelemek ya da ekran görüntüsü almak) ve gördükleri konuşmanın
bir parçası olarak Anthropic'e gönderilebilir. Eşleştirme anahtarı Linux
ortamında değil, uygulamanın özel depolamasında durur. Kapattığınızda yeni
komutlar durur ve mümkünse kablosuz hata ayıklama da kapanır; **Forget
pairing** anahtarı siler. Android kendi tarafındaki eşleştirmeyi, siz Kablosuz
hata ayıklama ayarlarından kaldırana kadar tutar.

## Tanı bilgileri

Ayarlar'daki **Save diagnostics**, bir sorun bildirimi için seçtiğiniz yere tek
bir metin dosyası yazar: uygulamanın sürümü, cihaz modeli ve Android sürümü,
Linux ortamının sürümü ve ayarları, bir öz testin çıktısı, ajanın kurulu ve
oturum açık olup olmadığı ve uygulamanın kendi son log satırları. Dosyada
sohbetler, dosya içerikleri, hesap bilgileri ya da anahtarlar yoktur. Uygulama
onu hiçbir yere göndermez; paylaşıp paylaşmayacağınıza ve kiminle
paylaşacağınıza siz karar verirsiniz.
