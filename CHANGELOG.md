# Changelog

All notable changes to `com.pay-cross:paycross-android` are documented here.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

Releases before 0.3.2 predate this file; they are recorded as `v*` git tags.

## [Unreleased]

## [0.10.0] - 2026-12-23

**Upgrading:** some cases that used to return `Cancelled` or `Failure` now return `Pending`. On `Pending`, ask your server whether the customer paid.

### Added

- `PayCross.addFailedAttemptListener` reports each failed payment attempt while the sheet stays open.

### Changed

- Closing the sheet after a Pay that got no answer returns `Pending` instead of `Cancelled`.
- A session token that expires after a Pay that got no answer, or while a payment is not finished, returns `Pending` instead of `Failure`.
- Cancelling 3-D Secure now checks the payment first: a finished one returns `Success` or `Failure` instead of `Cancelled`.
- Cancelling 3-D Secure returns `Pending` instead of `Cancelled` when the status cannot be read or the payment is still processing.
- A session token that is already expired when the sheet opens returns `Pending` instead of `Failure`.
- A final decline returns `Pending` instead of `Failure` while an earlier, different Pay is still unanswered.
- Cancelling 3-D Secure while the bank is still waiting returns `Pending` instead of `Cancelled` while an earlier Pay is unanswered.
- A sheet reopened for a session with a waiting 3-D Secure challenge shows the form instead of that challenge.
- A sheet reopened in the same app run checks the earlier payment, and returns `Pending` if its status cannot be read.
- Opening a second sheet for a session whose sheet is still open returns `Failure` with recovery `CONTACT_SUPPORT`; the first sheet carries on.
- A Pay accepted without a transaction id returns `Pending` if the session does not name one.
- Card number, expiry and cardholder name are no longer kept in saved instance state, so these fields are empty after Android kills the app.
- A Pay that was unanswered when Android killed the app is sent again with the same Idempotency-Key, so the server answers with its first answer.

### Fixed

- Links from the 3-D Secure challenge to a bank app open that app and do not end the step.
- After a Pay answered with HTTP 502, 504 or "still processing", the next identical Pay reuses the Idempotency-Key.
- A crash of the WebView renderer during 3-D Secure no longer crashes the app.

## [0.9.2] - 2026-12-16

### Fixed

- After a Pay that got no server response, the next Pay resends the same request with the same Idempotency-Key.
- Back, Cancel and swipe-dismiss do nothing while a payment is in flight. The 3-D Secure page's own cancel still works.
- While a payment is in flight, every field, saved-card row, remove button and wallet button is disabled.
- If the 3-D Secure device check or challenge page fails to load, the payment status is checked at once and then on the normal schedule, instead of waiting for the 8-minute deadline.
- Expired saved cards are no longer listed or preselected.
- Read-only fields are no longer validated.
- Card-field errors appear after the first Pay attempt and clear as soon as the field becomes valid. Switching card clears them, and field-group errors clear on edit.
- The first status checks after submit run about once a second, so a ready 3-D Secure page appears within about one second.
- Returning from 3-D Secure to the form keeps the card number, expiry and name. The CVV is still cleared.
- A failed session load shows an error with a Retry button instead of a form without saved cards.
- Rotating the device during the 3-D Secure challenge keeps the bank page.
- A second Google Pay tap while its sheet is opening is ignored. In PRODUCTION with no Google Pay merchant ID, the Google Pay button is hidden.

## [0.9.1] - 2026-12-16

### Fixed

- After tapping Pay, the CVV field no longer shows "Enter a valid CVV" while the payment is processing.

## [0.9.0] - 2026-12-15

### Added

- **Every API call names this SDK and its version.** Requests carry `User-Agent: PayCross-Android/0.9.0`, so PayCross can tell the SDK from other HTTP clients.
- **Wrapper SDKs can register themselves.** `PayCross.registerWrapper(name, version)` is for SDKs that wrap this one, such as the PayCross Flutter plugin. It is marked `@PayCrossWrapperApi`, an opt-in at error level, and merchant apps must not call it. `sdk/api/sdk.api` gains `PayCrossKt` and `PayCrossWrapperApi`.
- **The card submission says what kind of device it comes from.** `browser_info` gains `device_type` (`phone` or `tablet`; a tablet has a smallest width of 600 dp), `device_os` (for example `Android 14`) and `device_model` (for example `Google Pixel 8`). Each is at most 64 characters and is left out when unknown. Control characters in a value become spaces. No device identifier is sent, and the IP address is still read by the server.
- **The payment sheet works better with TalkBack.** The four card fields say `Required`, the merchant's group titles are headings, the Google Pay area is named `Google Pay`, the 3-D Secure step is titled `Card verification` and announced, the session spinner is named `Loading payment...`, the hidden fingerprint page is hidden from accessibility services, and saved-card rows are at least 48 dp high. The new strings are in English and French. No default colour changed: the default colours already meet 4.5:1 for text and 3:1 for borders and marks, and a test now holds them there.
- **The build fails on a native library nobody verified.** The AAR and its runtime dependencies are scanned for `.so` files. Only `libandroidx.graphics.path.so` from `androidx.graphics:graphics-path` is listed in `sdk/native-libs-allowlist.txt`, for four ABIs, each 16 KB page aligned.

### Changed — source-compatible, but UI tests that name elements will break

- **The expiry field's spoken name is `Expiry date MM/YY input`** (French `Saisie de la date d'expiration MM/AA`), where it was `Expiry date input`. A UI test that finds the field by that name must change.

## [0.8.7] - 2026-12-15

### Fixed

- **The payment sheet keeps its Pay button and fields clear of the system bars, the display cutout and the keyboard.** On Android 15 the sheet is drawn edge to edge, so the Pay button could sit under the navigation bar and the keyboard could cover the focused field. The content is now padded for the safe drawing area, including the loading state.
- **A 3-D Secure page that fails to load ends the payment instead of leaving a spinner.** The SDK checks the payment status once more; a result from the server is used, and otherwise the payment ends with `PayCrossResult.Pending` and its transaction id, rather than waiting until the status deadline.
- **A second tap on Pay is ignored while a payment is submitting.** A tap while a resumed status check is still running is ignored too.
- **The Pay button is enabled again after any submit error.** A payment that failed to submit can be submitted again.
- **An unexpected error while checking the payment status no longer crashes the app.** The check keeps going until its deadline.

## [0.8.5] - 2026-09-10

### Added

- **A group the shopper may skip is offered rather than enforced.** A merchant
  can open a field group up so a payment goes through without it — a shipping
  address a shopper does not want to give — and the sheet had no way of knowing,
  so it demanded every required field in the group and left the shopper inventing
  an address to get past it. Such a group now draws a switch captioned by the
  merchant's own label for it, off to begin with. While it is off the group's
  fields are not drawn, not checked, and left out of the submission entirely,
  prefilled values included. Turned on, it behaves exactly like any other group.
  A group the merchant has not opened up is unaffected.
- **Card fields say what is wrong with them.** An invalid card number, expiry,
  CVV or cardholder name now draws a sentence under the field and carries the
  same sentence as the input's error, in the sheet's language — until now the
  only sign was a red outline, which tells a screen reader nothing and does not
  distinguish an empty expiry from an impossible month. The merchant's own field
  groups have named their errors since 0.8.4; the card fields now match them.

### Fixed

- **A select's prompt is drawn before the shopper touches it.** The prompt
  reached the field through Material's placeholder, which paints only over a
  field that is both empty and focused — and a select can never be both, because
  tapping one opens the picker. So the prompt only ever appeared after the
  shopper had already seen the options. It is now the field's own text until an
  option replaces it, drawn from the first render, in the sheet's language and
  in the placeholder's colour — Material floats its label off an occupied box,
  so a prompt at full contrast would have left an untouched select looking
  answered. Nothing is submitted for a select showing its prompt, and the name a
  screen reader reads is still the field's label.
- **A read-only field looks and announces itself as one.** It refused input
  correctly and said so nowhere: same border, same background and a node a screen
  reader announced as an ordinary editable field, plus — when the merchant left
  it empty — a placeholder inviting exactly the text it was about to discard. It
  now takes the theme's muted container, border and label, drops the caret and
  the placeholder, and announces itself as unwritable, while its value stays at
  full contrast. A read-only select drops its dropdown arrow and its prompt too:
  a prompt to choose is an invitation, and that one has nothing to open. One
  consequence worth knowing: the value can no longer be selected and copied.

## [0.8.4] - 2026-09-09

### Added

- **Required merchant fields are marked.** A field the merchant configured as
  required now draws ` *` after its label, the same marker the hosted checkout
  page and the iOS SDK draw — until now a required `Email address` looked
  exactly like an optional `Phone number` and the shopper found out which was
  which by tapping Pay. A field made required by another field's value gains the
  marker when that condition is met. The marker is drawn, not spoken: a screen
  reader announces the field by its label and then says that it is required.
- **`max_length` is checked before the sheet submits.** A value over a field's
  configured limit is now reported under the field, with the merchant's own
  message for that rule in the sheet's language, or a translated SDK sentence
  when the merchant wrote none. The value is not truncated as it is typed — a
  long paste is refused with a message rather than silently cut short.

### Fixed

- **A select draws its placeholder.** The prompt configured for a select — the
  one string in a field-group configuration that is usually real copy rather
  than a format example — never reached the field, so an unchosen country sat
  in an empty box. It is now drawn in the sheet's language while nothing is
  chosen, and gives way to the chosen option's label.
- **Merchant field inputs are named for a screen reader.** They carried no
  accessible name, so a screen reader reaching one announced its value with no
  indication of what the value was for, and its validation message was not tied
  to it. Each input is now named by its own label and carries its validation
  message as the input's error, which is what the SDK's card fields already did.

## [0.8.3] - 2026-09-08

### Changed

- **Merchant field groups now follow the sheet's language.** Their labels,
  placeholders, select options and validation messages come from the payment
  session, and the sheet drew them in whatever language the session had been
  minted for — so a French shopper on an English-minted session read a French
  sheet with an English "Email address" in the middle of it. The session now
  carries each of those strings in every language the backend has a translation
  of, and the sheet reads the one matching the language it already resolved for
  its own copy. Nothing is translated on the device: one of the strings the
  session already carries is chosen, or the singular one it came with is kept. A
  language the backend has no translation for, and a session minted before the
  translations existed, both draw exactly what they drew before.

## [0.8.2] - 2026-09-08

### Added

- **The API reference is published as a release asset.** Every `v*` tag now
  builds the Dokka HTML for the public `com.paycross.sdk` surface and attaches
  `paycross-android-reference.zip` to the GitHub release, which is where the
  developer portal reads it from to serve
  <https://developers.pay-cross.com/reference/android/>.

### Changed

- **The licence is MIT**, matching the iOS SDK and the Flutter plugin. It was a
  proprietary, all-rights-reserved licence, which said the sources were
  confidential while they shipped to Maven Central. The POM's licence block
  changes with it, so artifacts published from here on carry MIT; 0.8.1 and
  every release before it keep the old block, because a coordinate on Central
  is permanent.

### Fixed

- **A Google Pay tap no longer marks the card fields invalid.** One flag
  revealed validation for both of the sheet's validated surfaces, so tapping the
  wallet button drew the card number, expiry, CVV and cardholder name in error —
  a form the shopper had not typed in, and one the wallet branch never submits.
  Each surface has its own flag now: the wallet tap reveals the merchant's field
  groups, which it does submit and which the backend validates before the wallet
  branch either way, and Pay reveals both.

## [0.8.1] - 2026-09-07

### Fixed

- **`paycross.walletButton` and `paycross.threeDS` now reach a UiAutomator
  dump.** Both identifiers sat on the Compose node that hosts an Android view —
  Google's `PayButton` and the 3-D Secure `WebView`. Such a node hands its
  accessibility node to the view it hosts, and the view publishes no resource id,
  so the two ids were visible to a Compose test and absent from every dump. Each
  is now on a box the SDK draws around the hosted view, laid out to the same
  bounds. Nothing renames and nothing moves on screen; a Compose test that
  already found them still does, and a UiAutomator test that could not now can.

## [0.8.0] - 2026-09-06

### Changed — binary-incompatible, and the next release is a MINOR bump

- `PayCross.init` gains a sixth parameter, `locale: String?`, appended with a
  default. Kotlin source is unaffected: every existing call still compiles. What
  changes is the ABI and the Java surface. The five-argument descriptor and the
  old `init$default` are gone, so merchant code compiled against 0.7.0 must be
  **recompiled** rather than swapped in, and Java callers — which have no default
  arguments — must pass the extra argument.

### Changed — source-compatible, but UI tests that name elements will break

- **Every element in the sheet now carries a `paycross.*` test identifier**, the
  same string as iOS. The one Android name that existed before,
  `google_pay_button`, is **gone**; it is `paycross.walletButton`. The saved-card
  identifiers Train 2 shipped are unchanged. The full list is in the README.
  No merchant is onboarded, so nothing keeps the old name.

  Three identifiers in the shared scheme have **no Android element behind them**,
  and a cross-platform test looking for any of them will find nothing here:
  `paycross.brand`, the brand badge iOS draws beside the card number;
  `paycross.threeDSCancel`, the Cancel button iOS puts over the 3-D Secure
  challenge; and `paycross.cancel`, iOS's Cancel button in the sheet chrome. The
  Android sheet has no close control of its own — it is cancelled with the system
  back gesture, which the SDK catches to raise the cancel dialog. Press back and
  use `paycross.cancelConfirm`.

- **The Pay button's height is a minimum rather than a fixed size**, and a height
  set through `PayCrossAppearance.primaryButton` is read the same way. At the
  platform's accessibility text sizes the button grows instead of cropping its
  label. A merchant who pinned a height to keep a long currency string on one
  line will see the button grow instead.

- **The save-card toggle is the whole row**, not just the checkbox: tapping the
  caption toggles it, and the row is at least 48dp tall.

- **The saved-card card-removal button is a 48dp touch target**, up from
  Material's 40dp. The icon it draws is unchanged; only the area that accepts a
  tap grows, which can make a saved-card row slightly taller.

- **The saved-card CVV box is its own natural width**, around 132dp at the
  default text size instead of a fixed 100dp that squeezed its label, and it
  grows with the text size. The 100dp is now a floor rather than a fixed width.

### Added

- **An accessibility floor**, documented in the README and asserted by the
  instrumented suite. Every control is named; a decline and a wait are each
  announced through a polite live region, and the decline carries a warning
  glyph so colour is not its only signal; a card field speaks its label, its
  name and its error state as one node; the Pay button keeps its name while the
  spinner covers its label; the saved-card CVV box grows with the text size;
  the amount is a heading; every control is at least a 48dp touch target.

- **French.** Every string the sheet draws now lives in
  `res/values/strings.xml`, with a `values-fr` translation. Thirty-three keys,
  all named `paycross_*` and all public API: declaring the same key in your own app
  overrides ours through ordinary resource merging. Setting a locale does **not**
  turn those overrides off — the locale picks which of your `values-*` folders is
  read, and your string still wins inside it. Every key, what it paints and how
  to add a language are listed in the new `LOCALIZATION.md`.

- **A locale rule.** The sheet's language is the first of these the SDK ships
  strings for: `PayCross.init(locale = …)`, then the payment session's `locale`,
  then every language the device lists in the shopper's own order of preference,
  then English. Each candidate is matched on its own — the whole tag, then its
  primary subtag, so `fr-CA` reaches French — and one that matches nothing falls
  through to the next rather than ending the ladder. A handset set to German
  first and French second therefore gets French, not English. Nothing throws
  on a malformed tag. Same rule as the hosted checkout page, and iOS resolves
  identically.

  The merchant's override reaches the sheet's window before it is built. The
  session's locale arrives with the payload and is applied without recreating the
  activity, so a half-filled card form survives it, and it reaches both dialogs.
  Neither touches the host app's language.

- **A README**, which this repo did not have.

### Changed

- Three strings change their English. The keys do not: a key is public API
  through the string override, so renaming one would silently drop a merchant's
  copy.

  | Key | Was | Now |
  |---|---|---|
  | `paycross_remove_card_message` | `%1$s will no longer be offered at checkout.` | `%1$s will no longer be offered for future payments.` |
  | `paycross_remove_card` | `Remove %1$s` | `Remove card, %1$s` |
  | `paycross_session_expired` | `Session expired` | `This payment session has expired. Start again.` |

  The last of those is one sentence under one key on both platforms now. The
  short `Session expired` read like a developer message, and iOS already showed
  the sentence. `paycross_error_session_expired` does not exist.

- The amount is formatted with the first locale anyone named that is *shaped*
  like a BCP 47 tag — the override, else the session's `locale`, else the device —
  and that one is **not** narrowed to the shipped languages. A German handset
  draws an English sheet over a `12,34 €` amount, and a `fr-CH` session keeps
  Swiss grouping under French words. Only the strings are clamped, because the
  SDK either has the words or it does not, while the platform can format a number
  for any locale.

  A typo such as `"français"` is skipped rather than parsed into a locale nobody
  meant, so it costs neither the words nor the amount. Underscores are read as
  hyphens throughout, because `Locale.getDefault().toString()` returns `fr_FR`
  and that is the obvious thing for a merchant to pass.

- Google Pay's own sheet names its total line from `paycross_total` ("Total" /
  "Total"). It was a hardcoded English `"Payment"`. Google draws that string and
  does not translate a merchant's copy, so a French shopper read "Payment" there
  however the rest of the sheet was set. The card form still draws no Total
  caption of its own; the key is shared with the iOS sheet, which does.

- A rejected submit's own error sentence, and a merchant field group's own
  `required` and `pattern` messages, are shown exactly as the server wrote them.
  They were before too; this is now explicit rather than incidental, because the
  SDK has no way to know what language a server's sentence is in and never
  translates one.

### Not changed, deliberately

- **The Android card form still has no `Total` caption over the amount, and iOS
  still does.** The two sheets stay asymmetric this release rather than growing a
  label nobody asked for. `paycross_total` ships on Android all the same, because
  Google Pay's sheet needs those words.
- The invalid-field announcement on a card field is still Material's own
  `default_error_message`. Compose ships it in about forty languages; this SDK
  ships two, so borrowing it keeps more shoppers hearing their own.

## [0.7.0] - 2026-09-06

### Changed — binary-incompatible, and the next release is a MINOR bump

- `PayCross.init` gains a fifth parameter, `appearance: PayCrossAppearance?`,
  appended with a default. Kotlin source is unaffected: every existing call
  still compiles, including one that passes `brandColor`. What changes is the
  ABI and the Java surface. The four-argument descriptor and the old
  `init$default` are gone, so merchant code compiled against 0.6.0 must be
  **recompiled** rather than swapped in, and Java callers — which have no
  default arguments — must pass the extra argument.

### Added

- `PayCrossAppearance` themes the payment sheet: a `PayCrossColors` palette per
  mode with ten roles (`brand`, `onBrand`, `surface`, `component`,
  `componentBorder`, `text`, `textSecondary`, `placeholder`, `icon`, `error`), a
  `ThemeMode` of `SYSTEM`, `LIGHT` or `DARK`, `PayCrossShapes` for the corner
  radii and the field border width, `PayCrossPrimaryButton` for the Pay button,
  and a `PayCrossTypography` size scale clamped to 0.8–1.3.

  Every role is nullable and null means the next source down, so an empty
  appearance changes nothing and one colour is a complete configuration.
  `PayCrossAppearance.brand(color)` is the one-liner: that colour in both modes,
  platform defaults for the rest.

  A pinned mode applies to the sheet's own window and never to the host app.
  Layout, the card fields' internals, the wallet buttons' colours and labels,
  the 3-D Secure page and the error copy stay fixed by design; a merchant logo
  and a custom font family are deferred to a later release.

- The sheet picks up the brand colour the merchant set in the back office, with
  no code at all. Core publishes it into the session blob as
  `branding.brand_color` and the sheet reads it as the default `brand`. An
  appearance set in code wins, per role; a colour the SDK cannot parse costs the
  colour and nothing else; and every session minted before core started
  publishing the key decodes exactly as it does today.

### Deprecated

- `brandColor` on `PayCross.init`, in favour of
  `appearance = PayCrossAppearance.brand(color)`, which sets the same colour in
  both modes and opens the rest of the palette. It still works, still brands the
  sheet when no appearance is given, and loses to one when both are set. Kotlin
  cannot mark a single value parameter deprecated, so the parameter's KDoc and
  this entry are the deprecation; it will be removed a minor release from now.

### Fixed

- A corner radius, height or border width that is not a number no longer
  crashes the sheet. `Float.NaN` survives both `coerceIn` and the `Dp`
  constructor, and `Dp.roundToPx` throws on it rather than rounding, which the
  Google Pay button's radius reached. Every float the appearance accepts is now
  checked: a radius, height or thickness that is infinite, NaN or negative is
  ignored, and a size scale that is infinite or NaN falls back to 1 rather than
  clamping to the end of the range.

- A Pay button given a background and no label colour keeps a readable label.
  It used to hold whatever colour the brand derived, so a white button drew
  white text on it. The label is now derived from the button's own background
  when the merchant does not name one.

- A brand colour written with non-ASCII digits is refused rather than resolved
  to a colour nobody asked for. `Char.isDigit` is Unicode-wide and
  `Long.parseLong` reads those digits by value, so `#٣٣٣` used to parse.

- Text the sheet draws without an explicit colour is no longer black in dark
  mode. Material leaves `LocalContentColor` black until a `Surface` sets it, and
  the sheet's root was a plain `Box`, so under the dark mode that shipped in
  0.5.0 the amount header, the saved-card titles, "Use a new card", the
  save-card label, the CVV prompt, the field-group labels and the processing
  overlay's text were all painted black on a dark ground. The sheet now draws on
  a `Surface`, which is also what carries a merchant's `surface` colour to the
  window rather than leaving it framed by a system-coloured band.

- The Google Pay button follows the sheet's mode. `ButtonTheme.DARK` was
  hardcoded, so under the dark mode that shipped in 0.5.0 the button kept
  Google's dark variant and all but disappeared into the surface behind it.
  Google pairs a dark button with a light surface and a light button with a dark
  one, which is now what the sheet asks for.

## [0.6.0] - 2026-09-05

### Changed — binary-incompatible, and the next release is a MINOR bump

- `PayCrossResult.Success` gains a fifth member, `savedCardToken: String?`. It is
  the token for a card this payment stored, for charging that card again later,
  and it is null on every other success — including a payment made with a card
  that was already stored.

  Kotlin source is unaffected: the member is appended with a default, so
  four-argument construction still compiles and destructuring the four original
  components still works. What changes is the ABI. The four-argument constructor
  and the old `copy` descriptors are gone, so merchant code compiled against
  0.5.0 must be **recompiled** against this release rather than swapped in. Java
  code that constructs a `Success` — test doubles, mostly — needs the extra
  argument, since Java has no default arguments.

### Added

- The saved-card picker can remove a card. When the session carries
  `saved_cards_config.allow_removal`, every stored card gets a delete button that
  raises a confirmation before anything happens; confirming calls
  `DELETE /saved-cards/{uuid}` with the session bearer and drops the card from
  the sheet. A 404 drops it too: the card is not this customer's, either because
  it is already gone or because this session was never allowed to touch it, and
  neither reading justifies still offering it. An unauthorized or transient
  failure keeps the card and shows the error banner, since neither says anything
  about whether the card is still there. Removal is refused while a payment is in
  flight, and a second confirm for a card whose removal has not come back yet is
  ignored. Only the sheet's own list is rewritten: the session blob is written
  once at session creation, so reloading the same session lists the card again
  even after the server has disabled it.

- The first stored card can start selected, when the session carries
  `saved_cards_config.preselect`. Off by default, and off for every session
  minted before the backend shipped the key. It is a merchant opt-in rather than
  the default because a preselected card is one unnoticed tap from a charge; what
  makes it safe is that the CVV stays mandatory for a stored card, so the tap
  alone cannot pay.

- The picker is now a list of selectable rows — brand, `•••• 1234` and the
  expiry, then "Use a new card" — instead of a dropdown. A per-row delete button
  and the dialog it raises do not belong inside a menu that closes on the first
  touch, and the iOS sheet already draws the same list.

### Fixed

- A saved card whose `cardholder_name` is null no longer risks a null in a
  non-null field. The column is nullable in core and the value was passed
  straight through into a non-null Kotlin property, which Gson will write anyway;
  the crash then landed at the first read rather than at the decode.

## [0.5.0] - 2026-09-05

### Changed — source-incompatible, and the next release is a MINOR bump

- `PayCrossResult.Pending(transactionId, reason)` is a new member of the
  `PayCrossResult` sealed class, so an exhaustive `when (result)` in merchant
  code needs a branch for it. It means the SDK never learned the outcome: the
  payment MAY have succeeded, so the transaction must be reconciled
  server-side against `transactionId` before charging again. Previously this
  arrived as `Failure(transactionId, Recovery.VERIFY_BEFORE_RETRY)`, which
  merchant code that branches on `Failure` reads as a decline — the one
  outcome where treating it as one can charge a shopper twice.

- `Recovery.VERIFY_BEFORE_RETRY` is no longer carried by a `Failure`. The
  member stays in the enum, and `Recovery.fromString("verify_before_retry")`
  still returns it, so the wire value parses and round-trips; but no result the
  SDK produces holds it any more. Both routes to it now end in `Pending`: the
  SDK's own poll deadline as `PendingReason.POLL_TIMEOUT`, and a failed status
  carrying `recovery: verify_before_retry` as `PendingReason.SERVER_VERIFY`.
  Code that matched `Recovery.VERIFY_BEFORE_RETRY` on a `Failure` still
  compiles and is now dead; move it to the `Pending` branch.

- `PendingReason` is a new public enum: `POLL_TIMEOUT`, `RESULT_LOST`,
  `SERVER_VERIFY`. Each member's `wireName` is the value that crosses the
  platform boundary, shared verbatim with the iOS SDK and the Flutter plugin.
  `RESULT_LOST` is produced only by the Flutter plugin, for a result that was
  created but lost before it reached the host app; the native SDK never
  returns it.

### Fixed

- The payment sheet follows the system dark mode. It drew a light Material
  scheme whatever the device was set to, so a shopper in night mode got a white
  sheet over a dark host app. Both the activity's window and the Compose
  content switch now, and a merchant's brand colour still overrides the primary
  in either mode.

- The pay button's label and spinner are no longer always white. Both were
  hardcoded, so a light brand colour left near-white content on a near-white
  button, unreadable and well under the 4.5:1 contrast minimum. The label
  colour is now derived from the brand colour's luminance, at the WCAG
  crossover where black and white contrast equally, and the spinner follows
  the button's content colour.

## [0.4.0] - 2026-09-04

### Changed — source-incompatible

This release carries every public-API break together, so merchants absorb one.
Each entry here names what stops compiling and what to do about it.

- `Recovery.VERIFY_BEFORE_RETRY` is a new member, meaning the SDK never
  observed the payment's outcome and the transaction must be checked before
  re-collecting. It is not retryable. An exhaustive `when (recovery)` in
  merchant code needs a branch for it.

- `Recovery.UNRECOGNIZED` replaces `DO_NOT_RETRY` as the parse result for a
  recovery value this SDK version does not know, and `PayCrossResult.Failure`
  gains `recoveryRaw` holding the server's value verbatim. Previously an
  unknown value collapsed to `DO_NOT_RETRY` and the string was gone, so it
  could not be logged or quoted in a support thread, and Android reported it
  differently from iOS for the same response. Retry behaviour is unchanged:
  `isRetryable` is a whitelist and `UNRECOGNIZED` is not on it, so unknown
  instructions still fail closed. Two breaks to absorb: a new enum member, so
  an exhaustive `when (recovery)` needs a branch; and a third property on
  `Failure`, which has a default so construction still compiles but the
  two-argument constructor is gone at the binary level. `recoveryRaw` is set
  for every server decline, not only unrecognised ones, and is null when the
  SDK raised the failure itself.

- `PayCrossResult.Cancelled` carries the last known transaction id. It was a
  `data object` and is now `data class Cancelled(val transactionId: String?)`,
  so `is PayCrossResult.Cancelled` still matches but code that used
  `PayCrossResult.Cancelled` as a value must construct one. A shopper can
  cancel after a decline or part-way through a 3-D Secure challenge, both of
  which leave a real transaction on the merchant's side, and the host app had
  no way to correlate the attempt it had just abandoned. The id is null when
  the sheet was cancelled before any transaction existed.

### Fixed

- A saved American Express card can now have its 4-digit CID entered. The
  stored-card CVV box was built at `CardType.UNKNOWN`, so it capped input at 3
  digits and validated at 3 whatever the card's brand, leaving a saved Amex
  permanently unpayable. The length now comes from the brand the card was saved
  with.

- A CVV typed for one card is no longer carried across to another. One
  form-level `cvv` backs both entry modes and the saved-card selector left it
  alone, so a shopper who typed a new card's CVV and then picked a stored card
  submitted the first card's CVV against the second card's token, over a
  prompt that already looked answered. Picking a different card now clears it,
  in both directions.

- A status poll that reaches its deadline no longer reports `Recovery.RETRY`.
  The loop treats network errors and non-2xx responses as transient and keeps
  going, which is right for a blip but indistinguishable from a network that is
  gone for good, so the loop simply ran out and the deadline branch asserted a
  retryable failure over an outcome it had never seen. Measured twice against
  payments that had succeeded server-side with liability shifted to the issuer,
  where a merchant acting on `RETRY` re-collects money already taken. The
  deadline now reports `Recovery.VERIFY_BEFORE_RETRY` and still carries the
  transaction id, which is what resolves the outcome out of band.

- The payment sheet no longer outlives the session it was opened for. A
  retryable decline re-arms the card form and ends the poll job cleanly, so the
  poll deadline stopped applying and nothing bounded the sheet afterwards: it
  was observed still offering a live Pay button 45 minutes on, against a session
  the server had already expired. The sheet now resolves with a terminal
  `Failure` carrying `Recovery.RESTART` once the session token expires, which is
  what the SDK already reports for the same condition at launch. A submit or a
  poll in flight is never cut short; its outcome stays the poll's to report.

## [0.3.4] - 2026-09-03

### Changed

- The Google Pay button is no longer hidden on account-funding sessions. The
  backend now accepts wallet payments on those sessions and forwards the
  account-funding block to the acquirer, so `account_funding` in the session
  snapshot marks the session as a transfer rather than switching wallets off.
  An explicit `wallets.google_pay: false` still hides the button.

## [0.3.3] - 2026-08-28

### Removed

- The SDK no longer contacts `api.ipify.org`; the backend derives the client IP
  from the connection. Privacy: no third-party hosts are contacted.

## [0.3.2] - 2026-08-28

### Fixed

- Typing a card number no longer corrupts it. The card-number and expiry fields
  formatted their own value, which left the caret behind each inserted separator,
  so every digit after the fourth was entered one position too early: typing
  `4111111111170000` produced `4111 1111 1700 0011`. Grouping is now drawn with a
  `VisualTransformation` over the raw digits. Pasted and prefilled numbers were
  never affected.

[Unreleased]: https://github.com/paycross/payment-android-sdk/compare/v0.10.0...HEAD
[0.10.0]: https://github.com/paycross/payment-android-sdk/compare/v0.9.2...v0.10.0
[0.9.2]: https://github.com/paycross/payment-android-sdk/compare/v0.9.1...v0.9.2
[0.9.1]: https://github.com/paycross/payment-android-sdk/compare/v0.9.0...v0.9.1
[0.9.0]: https://github.com/paycross/payment-android-sdk/compare/v0.8.7...v0.9.0
[0.8.7]: https://github.com/paycross/payment-android-sdk/compare/v0.8.5...v0.8.7
[0.8.5]: https://github.com/paycross/payment-android-sdk/compare/v0.8.4...v0.8.5
[0.8.4]: https://github.com/paycross/payment-android-sdk/compare/v0.8.3...v0.8.4
[0.8.3]: https://github.com/paycross/payment-android-sdk/compare/v0.8.2...v0.8.3
[0.8.2]: https://github.com/paycross/payment-android-sdk/compare/v0.8.1...v0.8.2
[0.8.1]: https://github.com/paycross/payment-android-sdk/compare/v0.8.0...v0.8.1
[0.8.0]: https://github.com/paycross/payment-android-sdk/compare/v0.7.0...v0.8.0
[0.7.0]: https://github.com/paycross/payment-android-sdk/compare/v0.6.0...v0.7.0
[0.6.0]: https://github.com/paycross/payment-android-sdk/compare/v0.5.0...v0.6.0
[0.5.0]: https://github.com/paycross/payment-android-sdk/compare/v0.4.0...v0.5.0
[0.4.0]: https://github.com/paycross/payment-android-sdk/compare/v0.3.4...v0.4.0
[0.3.4]: https://github.com/paycross/payment-android-sdk/compare/v0.3.3...v0.3.4
[0.3.3]: https://github.com/paycross/payment-android-sdk/compare/v0.3.2...v0.3.3
[0.3.2]: https://github.com/paycross/payment-android-sdk/compare/v0.3.1...v0.3.2
