# WHY: (a) ThreeDsWebView has no JavascriptInterface, so its WebViewClient overrides need no rule.
# WHY: (b) Google Pay is called directly and play-services ships its own rules.
# WHY: (c) Retrofit and OkHttp ship their own rules; (d) Gson reflects only on internal.api.models, kept below.
# WHY: (e) PayCrossResult, Recovery and PendingReason stay kept for Parcelize.
-keep class com.paycross.sdk.internal.api.models.** { *; }

-keep class com.paycross.sdk.PayCrossResult { *; }
-keep class com.paycross.sdk.PayCrossResult$* { *; }
-keep enum com.paycross.sdk.Recovery { *; }
# Parcelize reads PendingReason back with valueOf, which R8 renaming would break.
-keep enum com.paycross.sdk.PendingReason { *; }

# Retrofit reads generic signatures and annotations at runtime.
-keepattributes Signature
-keepattributes *Annotation*
