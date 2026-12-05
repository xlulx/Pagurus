# Privacy Policy — Pagurus

*Türkçesi aşağıda.*

**Effective:** 1 December 2026.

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

Not in the app yet. When it comes, it will be off by default. When you turn it on, the agent can run adb commands on your
device (for example, list installed apps or take a screenshot), and what it
sees can be sent to Anthropic as part of the conversation. Turning it off
removes the agent's adb key from the Linux environment.

## Diagnostics

Not in the app yet. When it comes: if you choose to share a diagnostics bundle (logs, device model, Android
version), you decide where it goes. It is not sent automatically.

---

# Gizlilik Politikası — Pagurus

**Yürürlük:** 1 Aralık 2026.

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

Henüz uygulamada yok. Geldiğinde varsayılan olarak kapalı olacak. Açtığınızda ajan cihazınızda adb komutları
çalıştırabilir (örneğin yüklü uygulamaları listelemek ya da ekran görüntüsü
almak) ve gördükleri konuşmanın bir parçası olarak Anthropic'e gönderilebilir.
Kapattığınızda ajanın adb anahtarı Linux ortamından silinir.

## Tanı bilgileri

Henüz uygulamada yok. Geldiğinde: bir tanı paketi (loglar, cihaz modeli, Android sürümü) paylaşmayı
seçerseniz nereye gideceğine siz karar verirsiniz. Otomatik olarak
gönderilmez.
