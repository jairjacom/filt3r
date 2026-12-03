# filt3r

An Android VPN app that filters DNS and sends your traffic through a Shadowsocks, Trojan, VLESS or VMess node.

- **DNS filtering.** 21 block lists (1Hosts, StevenBlack, AdAway, Hagezi, oisd and others, each with its own
  switch), your own allow and block rules, and an optional IP blocklist. Blocked names are answered with a
  local address (127.0.0.1 or ::1).
- **Encrypted DNS.** DNSCrypt or DNS-over-HTTPS, with the queries sent through the tunnel.
- **Shadowsocks, Trojan, VLESS and VMess tunnel.** Add nodes from `ss://`, `trojan://`, `vless://` or `vmess://`
  links or a Clash or plain subscription (SIP008 for Shadowsocks). Trojan, VLESS and VMess nodes need a
  certificate the phone can check; VLESS and VMess work over TLS on TCP or WebSocket. VMess also needs the
  phone's clock to be within 90 seconds of true time. The app tests the nodes, picks the fastest, switches when
  the current one dies and retries blacklisted ones later.
- **Optional TLS hello split.** Settings > Connection has a switch (off by default) that sends the first message of each
  direct TLS connection (to Trojan, VLESS and VMess nodes, and the first subscription download) in two pieces, so a
  network filter that reads only the first packet or record may miss the server name. A filter that puts the
  pieces back together still sees it. It was checked against real servers and published studies, not on a live
  filter.
- **Failure mode.** Block all traffic when no node works, or connect directly. Your choice.
- **Exempt apps.** Pick apps that bypass the VPN.
- **Local only.** No account, no analytics. The log (DNS queries and app connections) is off by default and stays on the phone.

Nothing is preconfigured. You add your own subscription URL and switch on the block lists you want.

## Requirements

Android 16 or newer (API 36), 64-bit ARM. Java, classic Views. The APK is about 3.3 MiB.

## Build

Builds run in GitHub Actions only (`.github/workflows`). CI fetches hev-socks5-tunnel at a pinned tag,
checks every pinned commit (`scripts/fetch-hev.sh`), applies our small patch that lets the bridge learn which
app owns a connection (`scripts/hev-app-owner.patch`) and compiles it with the NDK. Actions and the Gradle
wrapper are pinned by checksum, as are the Gradle dependencies (`gradle/verification-metadata.xml`). The NDK and
build tools versions are pinned too. A release is built only from a commit on main.

## Licence

Our code is GPL-2.0-or-later, inherited from PersonalDNSFilter. The APK includes Apache-2.0 components
(Material Components, AndroidX, the Kotlin libraries), so it is conveyed under GPL-3.0. The full text is in `LICENSE`.

Third-party licences and credits are in `app/src/main/assets/THIRD_PARTY_NOTICES.md`: PersonalDNSFilter
(Ingo Zenz), hev-socks5-tunnel, lwIP, libyaml and Material Components. The app shows both texts under
Settings > About.

Source code: every release attaches `filt3r-<version>-source.tar.gz`, the repository at the release tag plus the
patched hev-socks5-tunnel tree that `scripts/fetch-hev.sh` builds (the repository on its own does not contain hev).

## Privacy

filt3r sends no data to its author. It talks to your Shadowsocks, Trojan, VLESS and VMess nodes, your DNS resolver, and the
subscription and block-list URLs you configure. Block lists are downloaded through your node, so the
servers hosting them see the node's address, not yours. All block lists start switched off. Your own DNS
questions go to the resolver you pick in Settings. filt3r's own lookups (block-list addresses, subscription
updates, node tests) use its built-in resolver instead, through a node. The one exception is the first download
of a brand new subscription, before any node works: it goes out directly from your phone, and Cloudflare
(1.1.1.1) looks up its names.

The log can show which app made each connection. To name an app, and to tell an app that was uninstalled from one
that is installed, filt3r declares the Android permission `QUERY_ALL_PACKAGES`: it lets filt3r see the list of apps
on your phone. The list never leaves the phone, and it is read only while the log screen is open or the log is on.
Android hides some apps from this permission; they show as "App <number>" and are never marked as uninstalled.

The node lookup on the Status screen is the one exception to "only your own URLs". When you tap the Node
card, filt3r asks ipwho.is (or ipapi.co if that one fails) where the node's address is. The request goes
through your node, so those services see the node's address, not yours. Nothing is looked up unless you
tap. The optional node history stays on the phone, is off by default and can be cleared in Settings > Privacy.

The app reads the clipboard only when you tap + on the Nodes screen. A settings backup is a plain file you
save yourself; it holds subscription addresses and added nodes only if you tick the box that says so.

The UDP relay that hev uses to hand DNS questions to filt3r's local bridge is open to any app on the phone that
finds its port, so another app could send DNS questions through it. hev can wrap UDP inside the logged-in TCP
connection instead, but that mode uses a hev-only SOCKS command (FWD UDP) that the bridge does not speak, so
it is not a setting change; this limit is known and accepted for now. The connection log can also name the wrong app for such a DNS question.

## Install and updates

Download the APK from the [Releases](https://github.com/jairjacom/filt3r/releases) page. filt3r has no
in-app update check. To get updates, add the repository to [Obtainium](https://obtainium.imranr.dev/) with
`obtainium://add/https://github.com/jairjacom/filt3r`, or check Releases yourself.

Every release is signed with the same key. Check an APK before installing it:

```
apksigner verify --print-certs filt3r-X.Y.Z.apk
```

The signer certificate SHA-256 must be:

```
ad4d703317c1393eb22edbda657fb26cf52a2dd3bcadf0288dd35fb4a4c5d70b
```

Each release also lists this fingerprint in its notes and ships a `.sha256` file for the APK.
