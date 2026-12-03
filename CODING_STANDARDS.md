# Coding standards

Read during review (skill://code-review), not while writing. Judgement calls only; mechanical rules belong in CI (`release-check.yml`).

- **Hostile input:** anything from the file picker, share sheet, clipboard, a downloaded list, or text another app or the network controls (app labels, host names) is untrusted. Check it has a size cap, a type or content check, and a clear failure message; strip control and bidi characters and cap the length before showing or exporting it.
- **Partial failure:** when a download or import fails, the app keeps working with what it already has (own nodes, own lists) and says what failed.
- **Same shape as the neighbours:** new UI and strings follow the closest existing screen (`NodesPanel`, `strings_*.xml`); one helper for one job (see `LinkImport`).
- **Texts in resources:** user-visible text lives in `strings_*.xml`. Code in `:core` throws or returns a reason code (enum or key), never user-facing English; the UI maps the code to a string. Exception messages in `:core` are for logs and tests only.
- **One key per thing:** a row and the filter, count or action opened from it use the same key (package, user-ID group), never a display text or a substring.
- **Order by position, not text:** log timestamps carry no year ("MM-dd HH:mm"), so order and compare by place in the log or a full time value.
- **Controls look and act like controls:** an action is a button style, a setting is a switch or checkbox that shows its state; never plain text or a list item whose tap changes nothing visible.
- **State that outlives a reconnect:** every new in-memory flag, list or counter names where it is saved and what resets it (reconnect, network change, subscription update). The fixture or phone check must cross a reconnect, and a listener that saves it is set before the first round.
- **Beginner-readable:** plain Java, short methods, no clever generics.
- **Third copy:** before writing the third copy of a block (dialer TLS handshake, certificate exception, close-quietly helper), extract it to the shared helper (`LinkSocket`) and migrate the first two.
- **Saved formats keep reading:** a changed saved format (cache line, backup, settings) still decodes the old one; the fixture includes an old sample.
- **One limit, one constant:** a size or length cap shared by a writer and a reader (node link length, backup entry cap) is one named constant used by both.
- **Main thread:** Service and Activity callbacks (`onStartCommand`, `onDestroy`, click handlers) run on the main thread. Never close or write a socket there (closing a TLS link writes close_notify: `NetworkOnMainThreadException`); hand it to a daemon thread and return. Check every cancel, stop and close called from such a callback. Template: `Socks5BridgeStopTest` (a link whose close records its thread).
- **Dependency checksums:** after any dependency or plugin change, run the `verification-metadata` workflow on the branch and commit the file it produces (`gradle/verification-metadata.xml`); a build with a missing or changed checksum fails.
