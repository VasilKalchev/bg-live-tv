# Resources

## Texts

- Add every text to both `values/strings.xml` (English) and `values-bg/strings.xml` (Bulgarian). Keep the same
  placeholders. Only `app_name` is not translated.
- Write for a viewer, not a developer. An error says what happened and what to do next, without codes.
- Use the terms that are already there: "live", "behind live", "guide", "Pause and rewind". Bulgarian texts address the
  viewer formally ("Натиснете").
- Name the remote's keys as they are printed: OK, BACK. Use the arrows ▲ ▼ ◀ ▶ in hints.
- Check that both languages fit without being cut off. Neither is always the shorter one.

## Layouts

- The picture is what people came for. Cover as little of it as possible, and keep it playing behind panels.
- Text has to be readable from across a room, also over a white picture.
- The focused item must be obvious, and everything that takes the focus must be reachable with the arrows.
- Don't show what the channel doesn't have. Only channels with subtitles have a subtitles button, for example.

## Colors and drawings

- Take colors from `values/colors.xml`. Red (`accent`) is for focus and progress. Small white text on red needs
  `accent_text`.
- Icons are vector drawables in one simple style. No emoji.
- Channel logos aren't stored here. They are downloaded, belong to the broadcasters and stay unchanged.
