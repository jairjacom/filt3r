# Changelog

## v1.0.0-rc.4

### What's new

**Re-start filt3r after a reboot**
A new switch in Settings > Privacy, off by default. When it is on and filt3r was connected when the phone shut down, it connects again after the phone starts. If you disconnected it yourself, it stays off. If filt3r cannot reconnect (you have not allowed the VPN, or no node is available), a notification says so; tap it to open the app. The switch is not part of settings backups.

**Per-app firewall**
Settings > Firewall lists every installed app with three boxes: Wi-Fi, Mobile and Device locked. Tick a box to block that app there; its connections are refused and its DNS questions get a refusal. Changes apply at once, with no restart. An Apps tab and a System tab keep your own apps apart from system ones, and the System tab warns you before you block something that can break calls, push or the network. Apps on the Exempt list can be blocked too: ticking a box brings the app back under filt3r. While any firewall rule is saved, a connection that Android cannot name an app for is refused as well. Rules are part of settings backups.

**Connections log and app names**
The log screen has a new Connections side next to DNS. It lists each connection by app: where it went, how often it repeated, and whether it was allowed or blocked, with the reason. Tap a line for details. When Android cannot name the app, the popup tells you why and, when it can, shows a likely app and the name behind the address. The DNS log also shows which app asked. Both only work while "Keep a log" is on.

**Trojan, VLESS and VMess nodes**
Subscriptions and the + button now accept Trojan, VLESS and VMess nodes next to Shadowsocks. They are tested, ranked and switched over like the rest, and the node list shows their type. filt3r only uses a node whose server it can verify, and Settings > Connection counts the nodes it skipped and why.

**DNS-over-HTTPS resolvers**
Settings > DNS > Resolver now lists DoH resolvers (DNS questions sent inside a secure web connection) next to DNSCrypt ones. DNSCrypt stays the default. DoH lookups can be slower.

**Automation apps**
A new switch in Settings > Connection, off by default, lets an app such as Tasker connect and disconnect filt3r with a key shown in Settings. You can reset the key.

**Split the first message of a secure connection**
A new switch in Settings > Connection, off by default. When it is on, direct secure connections send their first message in two parts, which may get past a network filter that only reads the first packet. Some servers refuse it, so switch it off if a node stops working.

**Pull requests**
- Add opt-in Re-start filt3r switch that reconnects after a reboot (#139)
- Add per-app firewall: app rules and universal rules (#106)
- Firewall: Wi-Fi, Mobile and Device locked boxes per app (ticket 01) (#107)
- Firewall: Apps and System tabs with universal toggles (ticket 02) (#108)
- Firewall: System tab warning, confirm and may-break tag (ticket 03) (#109)
- Block beats Exempt: gated Exempt apps enter the tunnel (#111)
- Add app rules to the backup and refused DNS to the DNS log (#113)
- Refuse a flow with no known owner while a firewall rule exists (#134)
- Show which app asked in the DNS query log (#101)
- Per-app connection log (Connections side of the log screen) (#103)
- Apps screen: installed apps with their connection-log summary (#104)
- Explain unknown-owner connections: reason, app guess and address name in the popup (#140)
- Add Trojan node and dialer (core only) (#116)
- Wire Trojan into imports, storage and failure handling (#117)
- Show the protocol label on Node rows and the details card (#119)
- VLESS nodes over TLS on TCP and WebSocket (#120)
- Add VMess AEAD nodes (TCP+TLS, WebSocket+TLS) (#122)
- Add DNS-over-HTTPS resolvers next to DNSCrypt (#99)
- Add automation switch and key for Tasker and MacroDroid (#98)
- Optional TLS hello split on direct TLS connections (#124)

### Improved

- A node whose server fails the security check is now left out for 6 hours instead of for good, so a captive portal or a wrong phone clock no longer ruins your node list.
- Adding a node link that is broken now says what is wrong in plain words.
- Settings > DNS now says which resolver filt3r's own lookups use, and the one case where the first subscription download goes out directly.
- Restoring a settings backup lists what matters for safety before you confirm.
- The Quick Settings tile asks you to unlock the phone before it stops filt3r, like the notification's Stop. The Automation key is hidden from clipboard previews.
- Restarting while filt3r is still looking for a node now stops that search at once.
- Hardening against broken or hostile subscription servers, node links and other apps on the phone.
- Safer release builds: dependency checksums are verified, builds only come from the main branch, and each release attaches its source code.
- Nodes that answer in under 1400 ms (it was 800 ms) now count as your fast list, and after a full scan filt3r moves away from your current node only when it answers in 1400 ms or more.
- The Firewall list now shows the apps you have ticked a box for at the top, each group in A to Z order.
- A Connections log line from an unknown app now lists up to three apps that looked up the same address in the last ten minutes, newest first, so you have a lead on which app it is. Android itself cannot name the app for these lines.

**Pull requests**
- Node trust and lifecycle: time-limited certificate blacklisting, cancel search, pong, subscription slot (#132)
- Report malformed node links by reason code, share the VLESS/VMess dial steps (#123)
- Settings: say that filt3r's own lookups use the built-in resolver (#136)
- Harden hostile input: fetcher, bridge login flood, node links, list caps (#130)
- Verify Gradle dependency checksums (#129)
- Harden the release path: main-only tags, core tests, no cache, pinned tools, source archive (#135)
- Raise the fast node cap from 800 ms to 1400 ms (#142)
- List Firewall apps with a rule first (#144)
- List the apps that looked up an unowned connection's address (#145)

### Bugs fixed

- Fixed the app closing when you pressed Stop while a connection through a Trojan, VLESS or VMess node was open.
- Fixed restoring a backup that was refused whenever a block list with a space or symbol in its name was on.
- Fixed a custom DNS answer that kept working after you removed it.
- Fixed the "Restart to apply" banner and the dock dot disappearing when you turn the phone or change the theme.
- Fixed saving a log or backup after turning the phone while the file picker was open.
- Fixed an Exempt app that shares its user ID with another app, and a shared link cut in the wrong place with some capital letters.

**Pull requests**
- Fix the app closing itself on Stop with a TLS node connection open (#125)
- Fix backup restore refusing block lists with spaces or symbols in their ids (#100)
- Fix removed DNS answers, IP literal parsing, IPv6 list cap (#131)
- Fix batch 3: what the user is told, tile, key, restart dot, exempt groups (#133)

## v1.0.0-rc.3

### What's new

**Re-start filt3r after a reboot**
A new switch in Settings > Privacy, off by default. When it is on and filt3r was connected when the phone shut down, it connects again after the phone starts. If you disconnected it yourself, it stays off. If filt3r cannot reconnect (you have not allowed the VPN, or no node is available), a notification says so; tap it to open the app. The switch is not part of settings backups.

**Per-app firewall**
Settings > Firewall lists every installed app with three boxes: Wi-Fi, Mobile and Device locked. Tick a box to block that app there; its connections are refused and its DNS questions get a refusal. Changes apply at once, with no restart. An Apps tab and a System tab keep your own apps apart from system ones, and the System tab warns you before you block something that can break calls, push or the network. Apps on the Exempt list can be blocked too: ticking a box brings the app back under filt3r. While any firewall rule is saved, a connection that Android cannot name an app for is refused as well. Rules are part of settings backups.

**Connections log and app names**
The log screen has a new Connections side next to DNS. It lists each connection by app: where it went, how often it repeated, and whether it was allowed or blocked, with the reason. Tap a line for details. When Android cannot name the app, the popup tells you why and, when it can, shows a likely app and the name behind the address. The DNS log also shows which app asked. Both only work while "Keep a log" is on.

**Trojan, VLESS and VMess nodes**
Subscriptions and the + button now accept Trojan, VLESS and VMess nodes next to Shadowsocks. They are tested, ranked and switched over like the rest, and the node list shows their type. filt3r only uses a node whose server it can verify, and Settings > Connection counts the nodes it skipped and why.

**DNS-over-HTTPS resolvers**
Settings > DNS > Resolver now lists DoH resolvers (DNS questions sent inside a secure web connection) next to DNSCrypt ones. DNSCrypt stays the default. DoH lookups can be slower.

**Automation apps**
A new switch in Settings > Connection, off by default, lets an app such as Tasker connect and disconnect filt3r with a key shown in Settings. You can reset the key.

**Split the first message of a secure connection**
A new switch in Settings > Connection, off by default. When it is on, direct secure connections send their first message in two parts, which may get past a network filter that only reads the first packet. Some servers refuse it, so switch it off if a node stops working.

**Pull requests**
- Add opt-in Re-start filt3r switch that reconnects after a reboot (#139)
- Add per-app firewall: app rules and universal rules (#106)
- Firewall: Wi-Fi, Mobile and Device locked boxes per app (ticket 01) (#107)
- Firewall: Apps and System tabs with universal toggles (ticket 02) (#108)
- Firewall: System tab warning, confirm and may-break tag (ticket 03) (#109)
- Block beats Exempt: gated Exempt apps enter the tunnel (#111)
- Add app rules to the backup and refused DNS to the DNS log (#113)
- Refuse a flow with no known owner while a firewall rule exists (#134)
- Show which app asked in the DNS query log (#101)
- Per-app connection log (Connections side of the log screen) (#103)
- Apps screen: installed apps with their connection-log summary (#104)
- Explain unknown-owner connections: reason, app guess and address name in the popup (#140)
- Add Trojan node and dialer (core only) (#116)
- Wire Trojan into imports, storage and failure handling (#117)
- Show the protocol label on Node rows and the details card (#119)
- VLESS nodes over TLS on TCP and WebSocket (#120)
- Add VMess AEAD nodes (TCP+TLS, WebSocket+TLS) (#122)
- Add DNS-over-HTTPS resolvers next to DNSCrypt (#99)
- Add automation switch and key for Tasker and MacroDroid (#98)
- Optional TLS hello split on direct TLS connections (#124)

### Improved

- A node whose server fails the security check is now left out for 6 hours instead of for good, so a captive portal or a wrong phone clock no longer ruins your node list.
- Adding a node link that is broken now says what is wrong in plain words.
- Settings > DNS now says which resolver filt3r's own lookups use, and the one case where the first subscription download goes out directly.
- Restoring a settings backup lists what matters for safety before you confirm.
- The Quick Settings tile asks you to unlock the phone before it stops filt3r, like the notification's Stop. The Automation key is hidden from clipboard previews.
- Restarting while filt3r is still looking for a node now stops that search at once.
- Hardening against broken or hostile subscription servers, node links and other apps on the phone.
- Safer release builds: dependency checksums are verified, builds only come from the main branch, and each release attaches its source code.
- Nodes that answer in under 1400 ms (it was 800 ms) now count as your fast list, and after a full scan filt3r moves away from your current node only when it answers in 1400 ms or more.

**Pull requests**
- Node trust and lifecycle: time-limited certificate blacklisting, cancel search, pong, subscription slot (#132)
- Report malformed node links by reason code, share the VLESS/VMess dial steps (#123)
- Settings: say that filt3r's own lookups use the built-in resolver (#136)
- Harden hostile input: fetcher, bridge login flood, node links, list caps (#130)
- Verify Gradle dependency checksums (#129)
- Harden the release path: main-only tags, core tests, no cache, pinned tools, source archive (#135)
- Raise the fast node cap from 800 ms to 1400 ms (#142)

### Bugs fixed

- Fixed the app closing when you pressed Stop while a connection through a Trojan, VLESS or VMess node was open.
- Fixed restoring a backup that was refused whenever a block list with a space or symbol in its name was on.
- Fixed a custom DNS answer that kept working after you removed it.
- Fixed the "Restart to apply" banner and the dock dot disappearing when you turn the phone or change the theme.
- Fixed saving a log or backup after turning the phone while the file picker was open.
- Fixed an Exempt app that shares its user ID with another app, and a shared link cut in the wrong place with some capital letters.

**Pull requests**
- Fix the app closing itself on Stop with a TLS node connection open (#125)
- Fix backup restore refusing block lists with spaces or symbols in their ids (#100)
- Fix removed DNS answers, IP literal parsing, IPv6 list cap (#131)
- Fix batch 3: what the user is told, tile, key, restart dot, exempt groups (#133)

## v1.0.0-rc.2

### What's new

**Re-start filt3r after a reboot**
A new switch in Settings > Privacy, off by default. When it is on and filt3r was connected when the phone shut down, it connects again after the phone starts. If you disconnected it yourself, it stays off. If filt3r cannot reconnect (you have not allowed the VPN, or no node is available), a notification says so; tap it to open the app. The switch is not part of settings backups.

**Per-app firewall**
Settings > Firewall lists every installed app with three boxes: Wi-Fi, Mobile and Device locked. Tick a box to block that app there; its connections are refused and its DNS questions get a refusal. Changes apply at once, with no restart. An Apps tab and a System tab keep your own apps apart from system ones, and the System tab warns you before you block something that can break calls, push or the network. Apps on the Exempt list can be blocked too: ticking a box brings the app back under filt3r. While any firewall rule is saved, a connection that Android cannot name an app for is refused as well. Rules are part of settings backups.

**Connections log and app names**
The log screen has a new Connections side next to DNS. It lists each connection by app: where it went, how often it repeated, and whether it was allowed or blocked, with the reason. Tap a line for details. When Android cannot name the app, the popup tells you why and, when it can, shows a likely app and the name behind the address. The DNS log also shows which app asked. Both only work while "Keep a log" is on.

**Trojan, VLESS and VMess nodes**
Subscriptions and the + button now accept Trojan, VLESS and VMess nodes next to Shadowsocks. They are tested, ranked and switched over like the rest, and the node list shows their type. filt3r only uses a node whose server it can verify, and Settings > Connection counts the nodes it skipped and why.

**DNS-over-HTTPS resolvers**
Settings > DNS > Resolver now lists DoH resolvers (DNS questions sent inside a secure web connection) next to DNSCrypt ones. DNSCrypt stays the default. DoH lookups can be slower.

**Automation apps**
A new switch in Settings > Connection, off by default, lets an app such as Tasker connect and disconnect filt3r with a key shown in Settings. You can reset the key.

**Split the first message of a secure connection**
A new switch in Settings > Connection, off by default. When it is on, direct secure connections send their first message in two parts, which may get past a network filter that only reads the first packet. Some servers refuse it, so switch it off if a node stops working.

**Pull requests**
- Add opt-in Re-start filt3r switch that reconnects after a reboot (#139)
- Add per-app firewall: app rules and universal rules (#106)
- Firewall: Wi-Fi, Mobile and Device locked boxes per app (ticket 01) (#107)
- Firewall: Apps and System tabs with universal toggles (ticket 02) (#108)
- Firewall: System tab warning, confirm and may-break tag (ticket 03) (#109)
- Block beats Exempt: gated Exempt apps enter the tunnel (#111)
- Add app rules to the backup and refused DNS to the DNS log (#113)
- Refuse a flow with no known owner while a firewall rule exists (#134)
- Show which app asked in the DNS query log (#101)
- Per-app connection log (Connections side of the log screen) (#103)
- Apps screen: installed apps with their connection-log summary (#104)
- Explain unknown-owner connections: reason, app guess and address name in the popup (#140)
- Add Trojan node and dialer (core only) (#116)
- Wire Trojan into imports, storage and failure handling (#117)
- Show the protocol label on Node rows and the details card (#119)
- VLESS nodes over TLS on TCP and WebSocket (#120)
- Add VMess AEAD nodes (TCP+TLS, WebSocket+TLS) (#122)
- Add DNS-over-HTTPS resolvers next to DNSCrypt (#99)
- Add automation switch and key for Tasker and MacroDroid (#98)
- Optional TLS hello split on direct TLS connections (#124)

### Improved

- A node whose server fails the security check is now left out for 6 hours instead of for good, so a captive portal or a wrong phone clock no longer ruins your node list.
- Adding a node link that is broken now says what is wrong in plain words.
- Settings > DNS now says which resolver filt3r's own lookups use, and the one case where the first subscription download goes out directly.
- Restoring a settings backup lists what matters for safety before you confirm.
- The Quick Settings tile asks you to unlock the phone before it stops filt3r, like the notification's Stop. The Automation key is hidden from clipboard previews.
- Restarting while filt3r is still looking for a node now stops that search at once.
- Hardening against broken or hostile subscription servers, node links and other apps on the phone.
- Safer release builds: dependency checksums are verified, builds only come from the main branch, and each release attaches its source code.

**Pull requests**
- Node trust and lifecycle: time-limited certificate blacklisting, cancel search, pong, subscription slot (#132)
- Report malformed node links by reason code, share the VLESS/VMess dial steps (#123)
- Settings: say that filt3r's own lookups use the built-in resolver (#136)
- Harden hostile input: fetcher, bridge login flood, node links, list caps (#130)
- Verify Gradle dependency checksums (#129)
- Harden the release path: main-only tags, core tests, no cache, pinned tools, source archive (#135)

### Bugs fixed

- Fixed the app closing when you pressed Stop while a connection through a Trojan, VLESS or VMess node was open.
- Fixed restoring a backup that was refused whenever a block list with a space or symbol in its name was on.
- Fixed a custom DNS answer that kept working after you removed it.
- Fixed the "Restart to apply" banner and the dock dot disappearing when you turn the phone or change the theme.
- Fixed saving a log or backup after turning the phone while the file picker was open.
- Fixed an Exempt app that shares its user ID with another app, and a shared link cut in the wrong place with some capital letters.

**Pull requests**
- Fix the app closing itself on Stop with a TLS node connection open (#125)
- Fix backup restore refusing block lists with spaces or symbols in their ids (#100)
- Fix removed DNS answers, IP literal parsing, IPv6 list cap (#131)
- Fix batch 3: what the user is told, tile, key, restart dot, exempt groups (#133)

## v1.0.0-rc.1

- Settings > DNS now says that filt3r's own lookups (block list addresses, subscription updates, node tests) use its built-in resolver, through a node, whatever resolver you picked for your own DNS questions. The one exception, now written down: the first download of a brand new subscription, before any node works, goes out directly and Cloudflare (1.1.1.1) looks up its names.
- Release build hardening: a release is built only from a commit on main, after the core tests pass, without a shared build cache, and with pinned build tools and NDK. The signing step now refuses to run unless the expected signing certificate is configured, and checks that native libraries are aligned for 16 KB pages. Each release also attaches its source code (the repository plus the patched hev tunnel tree). Crash reports in About now show real class and method names instead of scrambled ones. THIRD_PARTY_NOTICES now names every lwIP copyright holder and the Kotlin libraries inside the APK.
- The firewall now refuses a connection or DNS question whose app Android cannot name, as soon as at least one firewall rule is saved. Before, an app with a block rule could slip past it by closing its connection right after sending (Android then no longer names the owner). The log shows the reason "Owner unknown". With no rule saved nothing changes. Cost: a flow that Android cannot attribute, for example a lookup the browser already cancelled, is refused too; a refused DNS question of that kind is one nobody was waiting for.
- Fixed a custom DNS answer that kept working after you removed it: a name already looked up kept its old answer until the VPN restarted. Removing or changing an answer now takes effect at once.
- Adding a node link that is broken now says what is wrong in plain words (no password, a bad port, a user id that is not a UUID, a link that cannot be decoded, a Shadowsocks plugin or cipher we do not support) instead of showing a technical message.
- Per-app firewall (Settings > Firewall, formerly Apps). Every app has three boxes: Wi-Fi, Mobile and Device locked. Tick one to block the app there; the boxes combine, so you can block an app on Wi-Fi and also while the phone is locked. "Wi-Fi" means a network that is not metered and "Mobile" means a metered one, as in RethinkDNS. A blocked app's connections are refused and its DNS questions get a refusal, so it does not even look up names. The connection log shows why: "App rule" (Wi-Fi or Mobile), "Device locked" ("Firewall error" if the check itself failed). Changes apply at once, with no restart, and connections that are already open and now refused are closed (also shortly after the screen turns off). An app on the Exempt list skips filt3r until you tick a box for it (see the Exempt apps entry below); ticking the first box on a system app asks first. A flow whose app Android cannot name is refused while any rule is saved ("Owner unknown"). The old "Universal rules" switches are gone; rules saved by the first firewall (block Wi-Fi, mobile or both) carry over, but a "block when locked" or "block on metered" switch you turned on is dropped. Not yet: blocking an app only while it is in the background (that needs an accessibility service), a re-check when you switch between Wi-Fi and mobile data, and rules are not part of settings backups.
- New "Firewall" screen (Settings > Firewall): every installed app A to Z with its three boxes and what the connection log says about it, for example "12 allowed, 3 blocked, last 11-26 14:02". Two tabs: Apps, and System for system apps (an app that is a system app only because the phone maker pre-installed it, and that you can update, counts as a normal app). Above each list, three switches (Wi-Fi, Mobile, Device locked) tick or clear that box for every app in the tab at once; a switch reads on only while every app in the tab has the box, and you can untick single apps afterwards. They change the boxes once; apps you install later get no rule. Search matches the name and the package name. Tap an app to open the log's Connections side showing only that app; tap the line above the list to show everything again; the "Connection log" button opens the log for every app. The counts cover only the connections the log still holds (the last 1,000), and nothing is counted while "Keep a log" is off. A few system components share one user ID; they change together, and each of them names the others that share it.
- System tab safety. The System tab opens with a warning card (blocking a system app can break connectivity, captive portal login, push and calls, and some system apps never show in the connection log, so a rule may not stop them). Switching a System tab switch on asks first; the Apps tab does not. System apps on a short list (Play services and its framework, captive portal login and network stack, telephony and carrier services, and the packages that own the system user IDs) carry a "May break connectivity" tag. An app without the tag is not known to be harmless, and nothing in the app marks one as harmless to block.
- Block beats Exempt. Exempt apps now show in the Firewall list with an "Exempt" tag and the same three boxes, and the switches above the list include them. An Exempt app with no box ticked is untouched: real IP, real DNS, no filtering. Ticking its first box puts it inside the VPN so the rule can stop it (the VPN reconnects once, which takes a few seconds, drops every connection and ends a pause, and a notice comes first); clearing its last box takes it out again with another reconnect. No other rule change restarts the VPN. While a rule lets it through, the app still connects directly, with real DNS and no list filtering, so "block Wi-Fi" on an Exempt app still lets it work on mobile data. Cost: inside the VPN its traffic other than TCP and DNS (calls, video calls, QUIC) does not work, which the notice says. Apps that share a user ID move together.
- Firewall rules are now part of the settings backup, and restoring replaces the rules on the phone, like the Exempt apps list. An older backup file without rules restores as before and leaves your rules alone. A rule in a file that is not for a valid app name, or that is not a whole rule this version knows, is skipped and the restore message says how many. A DNS question that a firewall rule refused now shows in the DNS log as "Blocked · App rule" (or the reason that applied, such as Device locked) with the app's name; tap it for the package name. These lines do not count in the DNS card's top blocked names or the Top view, which stay about filter lists. Saving the DNS log writes the reason as a fourth tab-separated field after the package name, on those lines only.
- Fixed the Firewall screen on a small screen with the keyboard open: the note, the Connection log button, the System warning card and the three switches took all the height, so the app list could not scroll. They now sit below the tabs and search and scroll away with the list; the title, tabs and search stay in place. Switching tab scrolls back to the top.
- Fixed "Show system apps" on the Exempt apps screen, which showed no system apps: it listed only apps with a launcher icon, and most system apps (AI Core, System Intelligence, Play services) have none. It now lists every installed app, like the Apps screen, with system apps hidden until you switch the option on. App names are shortened and cleaned the same way as in the log.
- New "Connections" side in the log screen (next to "DNS"). With "Keep a log" on, it lists each TCP connection by app: where it went (the name that app looked up, or the IP), the port, how often it repeated (repeats within 30 seconds join one line), and whether it was allowed or blocked. A refusal shows its reason: IP list, IPv6 or No node. Tap a line for the app's package name. A connection whose app Android cannot name shows as "Unknown app". Search matches the app, the address and the port. The switch is now called "Keep a log" and keeps up to 1,000 DNS queries and 1,000 connections; Settings > Privacy > Clear logs clears both, the bin on the log screen clears the side you are looking at. Saving the log as a text file works on either side.
- Apps are now remembered by package name. Lines of an app that is no longer installed read "(not installed)", and the bin has "Entries of uninstalled apps" to remove them after a confirmation. This needs the Android permission `QUERY_ALL_PACKAGES` (see Privacy in the README); Android hides some apps even so, and those are never marked.
- The DNS query log now shows which app asked, next to the time ("Blocked · 12:03 · Chrome"), and the search box also matches the app name. System traffic shows as "System (name)"; an app Android does not let filt3r name shows as "App <number>". About 1 query in 8 from a browser shows no app, because the browser had already closed its socket when filt3r looked. The app name is only looked up while the log is on. Saving the log as a text file now also writes the app name and package name after each domain (separated by tabs), so a saved file shows which apps you use. Needs a small patch to the bundled hev-socks5-tunnel (about 18 lines, in scripts/hev-app-owner.patch).
- Fixed restoring a settings backup: it was refused ("a value that is not allowed (enabled_lists)", nothing changed) whenever a block list such as ad&malware, HageziPro++ or Dan Pollock's Hosts was switched on. After a restore the message now also says how many subscriptions and nodes came back, and that a subscription's nodes download the next time you connect.
- DNS-over-HTTPS (DoH) resolvers. Settings > DNS > Resolver now lists DoH resolvers from the public list next to DNSCrypt ones (tagged "DoH"), and a custom sdns:// stamp may be a DoH stamp (sdns://Ag...). DNSCrypt stays the default. Expect DoH lookups to be slower, because each query opens its own secure connection through the node.
- If the first connect fails because the resolver for the first subscription download cannot be reached, a message says so with a Retry button.
- New switch in Settings > Connection, "Allow automation apps" (off by default). When on, a macro app such as Tasker can connect and disconnect filt3r by sending the action com.bridge.filt3r.action.AUTOMATION_CONNECT or AUTOMATION_DISCONNECT with the "Automation key" shown in Settings (tap to copy). The switch and the key are not part of settings backups.
- Trojan nodes. Subscriptions (plain, base64 or Clash) and the + button now accept Trojan nodes next to Shadowsocks ones; they are tested, ranked, pinned and failed over like the rest. filt3r only uses a Trojan node it can check: the address must be an IP address, the link must carry a server name (sni or peer) that the certificate is checked against with Android's normal trust store, and it must be plain TLS over TCP. Nodes that ask to skip the certificate check, have no server name, use a host name, or use WebSocket, gRPC, Reality, flow or a plugin are skipped, and Settings > Connection shows how many of each next to the subscription ("Trojan nodes skipped: 3 with the certificate check turned off, 2 without a server name"). Protocols filt3r cannot use yet are counted by name ("Not supported yet: VLESS 12, VMess 8") and never make the update fail. There is no setting that turns the certificate check off. If a Trojan server's certificate fails the check, the node is dropped at once until the next subscription update; other failures count toward the usual three. Node files and the settings backup keep Trojan nodes; a restore skips and counts Trojan lines that fail these rules. Each node row and its details card in the Nodes list now carry a small "SS" or "Trojan" label (there is no filter by protocol); Copy link and Remove work the same on both kinds.
- VLESS nodes. Subscriptions (plain, base64 or Clash) and the + button now accept `vless://` nodes, over TLS on TCP or on WebSocket; they are tested, ranked, pinned and failed over like the rest, and the node list labels them "VLESS" or "VLESS/WS". Same rules as Trojan: an IP address, a server name the certificate is checked against, no request to skip that check. Nodes with no TLS, Reality, gRPC, HTTP/2, mKCP and other transports, a flow (Vision), an encryption other than none, WebSocket early data, or a host name are skipped, and Settings > Connection counts each reason next to the subscription ("VLESS nodes skipped: 4 without TLS, 2 with a flow (Vision)"). A TLS fingerprint or ALPN setting on a node is not used; such nodes still work and are counted ("VLESS options not used (the nodes still work): 5 with a TLS fingerprint"). UDP is not carried, as with the other node types.
- VMess nodes. Subscriptions (plain, base64 or Clash) and the + button now accept `vmess://` nodes (the newer AEAD kind: alterId 0, cipher aes-128-gcm, chacha20-poly1305 or auto) over TLS on TCP or on WebSocket; they are tested, ranked, pinned and failed over like the rest, and the node list labels them "VMess" or "VMess/WS". Same rules as Trojan and VLESS: an IP address, a server name the certificate is checked against, no request to skip that check. Nodes with no TLS, gRPC, HTTP/2, mKCP and other transports (also Reality), an alterId other than 0, a data cipher filt3r does not speak, WebSocket early data, or a host name are skipped, and Settings > Connection counts each reason next to the subscription ("VMess nodes skipped: 5 without TLS, 2 with an alterId other than 0"). A TLS fingerprint or ALPN setting on a node is not used; such nodes still work and are counted. VMess servers refuse a request when the phone's clock is more than 90 seconds off, so a wrong clock makes every VMess node fail its test. UDP is not carried, as with the other node types.
- An ALPN setting written as the text "null" on a VLESS or VMess link is now read as no ALPN setting, so such a node no longer counts under "options not used".
- New switch in Settings > Connection, "Split the TLS hello on direct connections" (off by default, part of settings backups). When on, the first message of each direct TLS connection (to Trojan, VLESS and VMess nodes, and the first subscription download, including its DoH name lookup) goes out as two TLS records in two TCP packets with a 10 ms pause, so a network filter that reads only the first packet or record may miss the server name. A filter that reassembles packets and records still sees it, and a few servers may refuse a split hello (a refused node shows as a failed test; switch it off). Shadowsocks nodes, apps on the Exempt list and connections through a node are never touched. It applies from the next connection. Checked against 28 real servers (all accepted it) and published studies of the Great Firewall and Russia's TSPU, not on a live filter. The first subscription's DoH lookup now goes over a protected socket like the other direct downloads.
- Fixed the app closing itself when you pressed Stop (or the notification's Disconnect) while a connection through a Trojan, VLESS or VMess node was open. Closing the secure connection to the node was done on the main thread, which Android does not allow; it now happens on a background thread.
- A captive portal, a network that inspects secure connections, or a wrong phone clock no longer throws every Trojan, VLESS and VMess node out for good. A node whose certificate does not match or is not trusted is now left out for 6 hours (the time keeps running while the phone sleeps or the app is stopped), or until the phone changes network, and is then tested again without a new subscription download; on a network Android has not confirmed as online, such a failure only counts as an ordinary strike. A certificate that is expired or not yet valid (the usual sign of a wrong phone clock) is treated as an ordinary failure. A certificate that does not check out is still never accepted.
- Fixed Restart pressed while the VPN is still looking for a node: the old search now stops at once instead of making the new connection wait for it, and a first subscription download that was running is cut off too.
- Fixed a possible stall of a node connection over WebSocket (VLESS and VMess) when the server pinged while the phone was sending a lot of data.
- Changing or clearing a subscription address while its download is running no longer brings the old node list (with its address and the node passwords) back.
- Fixed the app closing (and the VPN stopping with it) when you added a Shadowsocks link that has an empty password, for example one shared from another app. It is now refused with "no password".
- A broken or hostile subscription server, or DoH resolver you test in Settings, can no longer close the app: a download with a bad chunk size or a bad redirect address now just counts as a failed update.
- Other apps on the phone can no longer flood filt3r's local connection port to exhaust it: connections that do not log in at once are closed after 3 seconds, and only 64 may wait at a time.
- Node links are now checked the same way for every node type: names are cleaned and cut to 100 characters, and a link that would be more than 4,096 characters long when saved is refused as too long (Trojan and VLESS links used to stop at 2,048). A list is read up to its first 10,000 entries.
- The + button in the node list now reads only plain text from the clipboard.
- Restoring a settings backup now lists what matters for safety before you confirm: whether it makes filt3r connect directly when no node works (which shows your real IP), the address the DNS resolver in the file really points to and whether it is on the signed resolver list, the custom DNS answers by name (with their count), the exempt apps by name, the addresses filter lists are downloaded from, and any protection the file turns off (IP blocking, TLS hello splitting, all built-in filter lists).
- The Quick Settings tile now asks you to unlock the phone before it stops the VPN while the phone is locked, like the notification's Stop.
- The Automation key is copied to the clipboard marked as sensitive, so keyboards and clipboard previews do not show it. Settings > Connection has a new "Reset key": it makes a new key and the old one stops working at once.
- Fixed a shared link not being found when the text before it changed length in lower case (for example a Turkish capital dotted I): the link was cut in the wrong place.
- The "Restart to apply" banner and the dot on the dock now survive turning the phone, changing the theme or colour and restoring a backup, and clear when the VPN stops or restarts.
- Saving the DNS or connection log (or a settings backup) after turning the phone while the file picker is open now saves what you chose, not the defaults.
- Exempt apps screen: an app that shares its user ID with an Exempt app now shows as Exempt and shows "Changes together with", making one Exempt asks first, and switching it off takes the whole group off the list.

## v0.0.14

- Share a node link (ss://) or a subscription address (https://) to filt3r from a chat or browser. It asks before adding anything, and shows the host (and port). A subscription goes in the first free slot and its nodes load at the next connect or restart.
- You can add block lists and IP lists from files on your phone: Settings > DNS has "Add list from file", and Block lists has "Add IP list from file". The files are copied into filt3r, up to 8 of each, and load after a restart. Tap a list to remove it.
- The IP blocklist now understands ranges such as 203.0.113.0/24 (and IPv6 ranges). Ranges wider than /8 (IPv4) or /16 (IPv6) are ignored, so a typo cannot block everything.
- Connecting no longer fails when you have nodes of your own and have just added a subscription: the new subscription is downloaded at the start.
- The README now explains how to install, update with Obtainium and check the signing certificate.

## v0.0.13

- My rules can now answer a name with a fixed IP address and accepts * wildcards such as *.example.com. Both are included in the settings backup, and answered names show in the query log.
- Subscriptions in the standard Shadowsocks SIP008 format now work.

## v0.0.12

- Other apps can no longer switch filt3r on or off by sending it a Connect or Disconnect request. Only the quick-settings tile, the widget and the launcher shortcuts can. A shortcut you pinned before this update may need a second tap the first time.
- Traffic to your local network (router, printer, other devices at home) now stays out of the tunnel instead of going to a node. A new switch in Settings, "Keep local network out of the tunnel", is on by default; changing it applies after a restart.
- Names that only exist on a local network, such as router.lan, now fail at once and are no longer sent to the public resolver. With the query log on, they appear in it.
- Self-check and Copy diagnostics now count how often apps sent DNS straight to their own servers, around the filter. Nothing is blocked. Self-check also tells you when Private DNS is set to a host name.

## v0.0.11

- Internal cleanup only; nothing changes in how filt3r works.
- The diagnostic log now says why each node failure is counted and what the check on a failing node found, so an unexpected node switch can be traced to its cause.

## v0.0.10

- Every node is now tested after you connect. A full scan runs in the background, 75 nodes every 5 minutes, and finishes in about 15 minutes. It repeats every 24 hours while connected. Before, only a few untested nodes were tried per hour, so fast nodes could stay unknown.
- Nodes that answer in under 800 ms are your fast list. They are ranked first, saved for the next connect and re-tested in every round. Slower nodes remain as backup.
- When a scan ends and your current node answers in 800 ms or more, filt3r moves to a clearly faster node (never from a pinned node).
- The Nodes screen shows the scan progress, tags each node "tested 12 min ago", "not tested" or "no answer", and hides slow and dead nodes behind a button. Your current, pinned and added nodes always show.
- The "Test only on Wi-Fi or while charging" switch now also pauses the full scan. Every node owner sees your IP about once a day because of the scan.

## v0.0.9

- Node blacklisting is now written to the diagnostic log, with the reason and whether it was your current or pinned node, so an unexpected node switch can be traced.

## v0.0.8

- Faster, safer node switching. When your node stops working, filt3r now checks the best other nodes at once and moves to one that answered a moment ago, instead of one that was fast hours ago.
- Nodes are ranked by speed, how recently they were tested and whether they failed lately. The Nodes list uses this order; the number shown is still the median time.
- Connecting is quicker: filt3r starts as soon as the first node answers, and a short check after connecting moves to a clearly faster node.
- The best nodes are saved on your phone and used at the next connect. Clear node history, or turning Node history off, deletes them.
- Nodes are re-tested about 10 seconds after you switch between Wi-Fi and mobile data. The hourly test also tries the nodes tested longest ago.
- No network, for example airplane mode, no longer counts against your nodes: none are blocked and a pinned node stays pinned.
- New setting, off by default: Move to a much faster node. After the hourly test it switches to a node at least twice as fast and 100 ms quicker, and never leaves a pinned node. Open connections restart and your exit IP changes.

## v0.0.7

- Update subscriptions on demand: an Update now button under each subscription in Settings > Connection, and a cloud button on Nodes. You need to be connected, because the download goes through a node.
- The 10 best nodes are now re-tested every hour and speed-tested when you tap re-test (it was 5). A re-test can take a little longer.

## v0.0.6

- Pause filtering for 5, 15 or 60 minutes from Status, the notification or the Quick Settings tile. The tunnel stays up and filtering comes back on its own.
- Status cards are tappable: look up where your node is, see a bigger traffic graph, and open the most blocked names. Optional node history stays on your phone and is off by default.
- Add your own node by copying an ss:// link and tapping + on Nodes. Your nodes show first, under a Mine filter, and you can copy a node's link or remove your own.
- Settings backup and restore through the file picker. Subscription addresses and added nodes are left out unless you tick the box.
- Self-check under Settings > About lists what may stop filt3r from working, and Copy diagnostics gives you a report to share.
- Test nodes only on Wi-Fi or while charging, if you want to save mobile data.
- Nodes: search, hide a node, and a notice when another node takes over.
- Query log: a Top view of the most blocked names, a menu when you hold a line, and clearer buttons.
- Subscriptions are checked when you enter the address and tell you how the update went. Restarting returns you to Status, and a warning appears before you restart.
- Settings has an Always-on VPN row. The toolbar shadow and the pill icons were polished.

## v0.0.5

- Redesigned look: the status circle changes shape as the connection changes, and screens move with springy motion. New visual effects can be switched on or off in Settings.
- Settings has a home page with sub-pages. Choices are confirmed before they apply, URL fields save when you leave them, and the colour picker is easier to use.
- Nodes: tap and hold a node for its details, re-test one node on its own, and see a progress bar while testing. The Nodes icon shows how many nodes work.
- The Settings and Exempt apps icons show a dot while a restart is waiting, and a banner reminds you to restart.
- Query log: the filter buttons use the app colour, and each line reads out clearly with a screen reader.
- The home-screen widget shows an icon for each state and has a preview in the widget picker. The Connect and Disconnect shortcuts follow the connection, and the notification now says what filt3r is doing.
- Dialogs blur the screen behind them.
- Better support for screen readers and the on-screen keyboard.
- All text now lives in language files, which makes translations possible later.

## v0.0.4

- New Visual effects setting (Minimal, Standard, Full or Custom) and a choice of Slide, Fade or Pop for how screens open and close.
- The status circle fades between states and bounces when you connect. Full adds a soft glow and an animated background.
- Quick Settings tile, launcher shortcuts and a home-screen widget to connect and disconnect.
- Traffic graph and a counting Blocked number on Status, and a thin speed bar on each node.
- Block lists have their own page in Settings.
- The back gesture shows a preview, messages appear as a small bar, and Settings > About keeps the last crash report on your device.

## v0.0.3

- Query log can be saved as a text file. You choose whether to save blocked lines, allowed lines or both.
- The node in use is listed first. Each node is tagged in use, dead, no answer or not tested.
- The current node shows its IP address and when the last test round finished.
- Each subscription has a Use switch. Settings shows when each subscription was last updated.

## v0.0.2

- First signed release, built and published by the tag-triggered release workflow.
