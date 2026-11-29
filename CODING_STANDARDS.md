# Coding standards

Read during review (skill://code-review), not while writing. Judgement calls only; mechanical rules belong in CI (`release-check.yml`).

- **Hostile input:** anything from the file picker, share sheet, clipboard, a downloaded list, or text another app or the network controls (app labels, host names) is untrusted. Check it has a size cap, a type or content check, and a clear failure message; strip control and bidi characters and cap the length before showing or exporting it.
- **Partial failure:** when a download or import fails, the app keeps working with what it already has (own nodes, own lists) and says what failed.
- **Same shape as the neighbours:** new UI and strings follow the closest existing screen (`NodesPanel`, `strings_*.xml`); one helper for one job (see `LinkImport`).
- **Texts in resources:** user-visible text lives in `strings_*.xml`, not in Java string literals.
- **One key per thing:** a row and the filter, count or action opened from it use the same key (package, user-ID group), never a display text or a substring.
- **Order by position, not text:** log timestamps carry no year ("MM-dd HH:mm"), so order and compare by place in the log or a full time value.
- **Controls look and act like controls:** an action is a button style, a setting is a switch or checkbox that shows its state; never plain text or a list item whose tap changes nothing visible.
- **State that outlives a reconnect:** every new in-memory flag, list or counter names where it is saved and what resets it (reconnect, network change, subscription update). The fixture or phone check must cross a reconnect, and a listener that saves it is set before the first round.
- **Beginner-readable:** plain Java, short methods, no clever generics.
