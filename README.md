# PayCross Android SDK

Card payments, 3-D Secure v2, saved cards and Google Pay for Android, as a
drop-in sheet. Your app hands it a payment session token and gets a result back.

## Install

```kotlin
// build.gradle.kts
dependencies {
    implementation("com.pay-cross:paycross-android:0.10.0")
}
```

```groovy
// build.gradle
dependencies {
    implementation 'com.pay-cross:paycross-android:0.10.0'
}
```

| | |
|---|---|
| `minSdk` | 24 |
| Language | Kotlin |
| UI | Jetpack Compose, Material 3 |

## Quickstart

```kotlin
PayCross.init(environment = PayCrossEnvironment.PRODUCTION) // Application.onCreate()
// Then, in your Activity or Fragment:
private val payment = registerForActivityResult(PayCrossContract()) { result ->
    when (result) {
        is PayCrossResult.Success -> // charged; result.transactionId
        is PayCrossResult.Failure -> // declined; result.recovery says what to offer
        is PayCrossResult.Pending -> // outcome unknown; resolve out of band
        is PayCrossResult.Cancelled -> // the shopper backed out
    }
}
payment.launch(sessionToken)
```

## Results

`Pending` means the SDK cannot tell whether the customer paid. Its reason is `server_verify` unless another is named.

| What happened | Result |
|---|---|
| The customer closes the sheet before pressing Pay, and no earlier Pay is unconfirmed | `Cancelled` |
| The payment request never left the phone (unknown host, refused connection, no route), nothing earlier is unconfirmed, then the customer closes the sheet | `Cancelled` |
| The payment request is refused, nothing earlier is unconfirmed, then the customer closes the sheet | `Cancelled` |
| The payment request gets no answer (timeout, dropped connection, server error or HTTP 409), then the customer closes the sheet | `Pending`, with no transaction id |
| An earlier payment request is still unanswered, and a later, different one ends in a final decline | `Pending`, with no transaction id |
| The payment request gets no answer, then the session token expires on the open form | `Pending`, with no transaction id |
| A decline the customer can retry, then they close the sheet | `Cancelled`, with the declined transaction id |
| A decline the customer can retry, then the session token expires | `Failure` with recovery `RESTART` |
| A final decline, and no earlier Pay is unconfirmed | `Failure` |
| The bank asks you to verify before retrying, or the SDK's status check times out (`poll_timeout`) | `Pending` |
| The customer cancels during 3-D Secure and the payment has already finished | `Success` or `Failure` (`Pending` if it must be verified, or if it was declined while an earlier Pay is unconfirmed) |
| The customer cancels during 3-D Secure and the outcome cannot be read or is still processing | `Pending`, with the transaction id |
| The customer cancels during 3-D Secure while the bank is still waiting for them, and no earlier Pay is unconfirmed | `Cancelled`, with the transaction id |
| The customer cancels during 3-D Secure while the bank is still waiting for them, and an earlier Pay is unconfirmed | `Pending`, with the transaction id |
| The sheet is reopened for the same session while the bank is still waiting, then the customer closes it without paying | `Pending`, with the transaction id. The sheet shows the form, not the old challenge |
| The session token had already expired when the sheet opened | `Pending`, with the transaction id if known. Always check your server first |
| The server says the session expired | `Failure` with recovery `RESTART`, with the session's latest transaction id if known |

Check your server on `Pending` and `Cancelled`, and on app restart. After a fresh app start an open session does not tell the SDK about a payment that is still running, so check your server before showing the form again.

## Failed attempts

```kotlin
PayCross.addFailedAttemptListener(this) { attempt ->
    Log.d("Checkout", "failed attempt ${attempt.transactionId}: ${attempt.recovery}")
}
```

The listener is called on the main thread for each payment attempt that fails while the sheet is open, also when the sheet stays open for a retry, until the owner is destroyed. It is not the outcome of the payment: the `PayCrossResult` and your server's webhook decide. The webhook is the source of truth. Do not fulfil or cancel an order, or create a new session, from it.

- The Activity that launched the sheet is behind it, so do not commit fragment transactions or show dialogs in the listener.
- Register in `onCreate`, next to `registerForActivityResult`. An attempt that fails while the owner is destroyed is not delivered later.
- After a process death the launching Activity is recreated only when the sheet closes. To keep hearing attempts, register in `Application.onCreate` with `ProcessLifecycleOwner.get()` (`androidx.lifecycle:lifecycle-process`) and capture no Activity.
- A refused Pay, or one that could not leave the phone, has no transaction id. An unanswered Pay is not reported.
- A reopened sheet can report the last failed attempt again, so deduplicate by transaction id.

## Data safety

The SDK sends payment data to the PayCross API over HTTPS: `https://checkout.pay-cross.com/api` in `PRODUCTION`, and `https://checkout.test-pay-cross.com/api` in `STAGING`. It keeps no card data on the device and does not log requests. Its only permission is `INTERNET`. It does not read an advertising ID, an Android ID, the location, contacts or the network state, and it has no analytics code. The SDK does not send the shopper's IP address; the server reads it. The bank's 3-D Secure page and Google Pay are served by their owners. A shopper can remove a saved card, which sends a delete request to the PayCross API.

| Data | Sent as | When | Suggested Play Console type |
|---|---|---|---|
| Payment session | `session` | Every payment | Financial info, User payment info |
| Payment method | `payment_method` | Every payment | Financial info, User payment info |
| Card details | `card` | Card payments | Financial info, User payment info |
| Card number | `pan` | Card payments | Financial info, User payment info |
| Expiry date | `expire_month`, `expire_year` | Card payments | Financial info, User payment info |
| Security code | `cvv` | Card payments | Financial info, User payment info |
| Cardholder name | `cardholder_name` | When the merchant asks for it | Personal info |
| Saved card | `saved_uuid`, `save` | Paying with a saved card, or saving a card | Financial info, User payment info |
| Google Pay token | `wallet_token` | Google Pay payments | Financial info, User payment info |
| Merchant fields | `field_groups` | When the merchant configures them: names, email, phone, address | Personal info |
| Browser and device attributes | `browser_info`, `user_agent`, `screen_width`, `screen_height`, `color_depth`, `timezone_offset`, `language`, `accept_header`, `java_enabled`, `javascript_enabled`, `device_type`, `device_os`, `device_model` | Every payment | Not an identifier; closest type App info and performance |
| SDK identity | `User-Agent: PayCross-Android/<version>` | Every API call | Not an identifier; closest type App info and performance |

For the device and browser attributes, the purpose is Fraud prevention, security, and compliance. These are suggested answers; check them against your own app.

## Accessibility

The payment sheet is designed to meet WCAG 2.1 level AA. That is a design goal and automated checks, not a certification; test your own screens with TalkBack.

- Each control's spoken name contains its visible text.
- The four card fields say `Required`, and a field error is read as a sentence.
- The amount and the merchant's group titles are headings.
- Reading order follows the layout.
- Saved cards are one radio group, and the selected card has a mark as well as its colour.
- A payment error is announced once; processing is announced, the session spinner is named `Loading payment...`, and the 3-D Secure step is titled and announced as `Card verification`.
- Nothing is clipped at 2x system text size.
- Touch targets are at least 48 dp.
- Default colours keep text at 4.5:1 and borders and marks at 3:1, in light and dark themes; `DefaultPaletteContrastTest` holds them there.
- Merchant colours are the merchant's; the SDK reports low contrast in them and does not change them.

Not covered: the bank's 3-D Secure page, and Google's button and sheet.

## Documentation

- **[Android guide](https://developers.pay-cross.com/guides/android/)** — appearance,
  languages, saved cards, Google Pay, test identifiers and accessibility.
- **[API reference](https://developers.pay-cross.com/reference/android/)** — every public type.
- **[Changelog](https://developers.pay-cross.com/resources/changelogs/android/)** —
  built from this repo's [`CHANGELOG.md`](CHANGELOG.md) at the latest released version.
- **[Support](https://developers.pay-cross.com/resources/support/)** — questions go to support@pay-cross.com.

The SDK's internals and its wire contract with the PayCross backend are written
up for maintainers in [`docs/internal/`](docs/internal/README.md).

## Contributing and security

Report a vulnerability the way [`SECURITY.md`](SECURITY.md) describes, never as a
public issue.
