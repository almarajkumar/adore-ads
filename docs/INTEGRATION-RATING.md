# Adore Rating — Integration Guide

`com.adoreapps.ai:rating` asks happy users for a Google Play rating and gives unhappy users an
in-app feedback screen (option chips, message, optional email, up to 3 photos). It has no ads or
Firebase dependency: the app passes in Remote Config, its ad check, its analytics and its
backend call.

## 1. Dependency

Same GitHub Packages repository as the ads modules:

```groovy
implementation 'com.adoreapps.ai:rating:1.0.3'
```

## 2. Initialise in `Application.onCreate`

```java
AdoreRating.init(this, new RatingConfig.Builder()
        .setFeedbackSender(new BackendFeedbackSender(this))       // your API client, see §5
        .setFeedbackEmail("feedback.myapp@gmail.com")             // "Send by email instead" after a failed send
        .setShowGate((activity, trigger) ->
                !FullScreenAdCoordinator.isAnyShowing()           // adore-ads: no ad on screen
                && !FullScreenAdCoordinator.inQuietPeriod()       // and none closed in the last 3 s
                && !MyPaywall.isOpen())                           // anything else that must win
        .setAnalytics((name, params) -> FirebaseAnalytics.getInstance(this).logEvent(name, params))
        .setUseFakeReviewManager(BuildConfig.DEBUG)
        .build());
```

`setOnLeaveApp(Runnable)` runs right before the module sends the user out of the app (Play
Store page, photo picker, mail app). Leave it unset to keep the app's resume / app-open
behaviour as it is. To keep app-open ads off the feedback screen with AutoAds, add
`com.adoreapps.ai.rating.FeedbackActivity` to `excluded_app_open_activities` in Remote Config.

## 3. Remote Config

Pass one JSON value whenever Remote Config is ready (until then the prompt is off):

```java
AdoreRating.setConfigJson(remoteConfig.getString("rate_prompt_config"));
```

| Field | Default | Meaning |
|---|---|---|
| `enabled` | `false` | Master switch |
| `mode` | `"card"` | `"card"`: Google Play's review card, no question first. `"stars"`: our star dialog first |
| `triggers` | `[]` | Trigger names allowed to show it; empty = all |
| `min_successes` | `2` | `recordSuccess` calls before the first prompt |
| `min_sessions` | `2` | App sessions (30 min apart) before the first prompt |
| `min_hours_since_install` | `24` | Hours since the module first ran on the device |
| `cooldown_days` | `30` | Days between prompts |
| `max_prompts` | `3` | Prompts ever, per device |
| `show_delay_ms` | `800` | Wait after the trigger so the screen settles |
| `stars_to_store` | `4` | Stars mode: this many stars or more counts as happy |
| `default_stars` | — | Stars mode: stars already selected when the dialog opens (0-5); absent = the app's `setDefaultStars` |
| `happy_action` | `"store_page"` | Stars mode, happy users: `"store_page"` or `"card"` |
| `stop_after_feedback` | `true` | No more prompts once the user sent feedback |
| `star_texts` | — | Five texts shown under 1..5 stars (blank = built-in) |
| `feedback_tags` | built-in | Option chips; built-in keys are `results_wrong`, `too_many_ads`, `too_slow`, `crashes`, `too_expensive`, `other` |
| `feedback_max_photos` | `3` | 0 hides the photo picker (max 3) |
| `feedback_min_chars` | `0` | Minimum message length |
| `feedback_email_field` | `true` | Show the optional email field |

The prompt never shows again after a happy user went to the Play Store (stars mode), and at
most once per app session.

**Google's rules** ([in-app review](https://developer.android.com/guide/playcore/in-app-review)):
the app must not ask any question before or while showing the review card, and a button must
open the Play Store page rather than the card. Mode `card` follows this. Mode `stars` asks for
stars first, which Google's guidance advises against; use it knowingly.

## 4. Calls

```java
// A good moment happened (result saved / shared):
AdoreRating.recordSuccess("ai_image_save");

// Where a prompt may appear (a resumed FragmentActivity, after the success):
AdoreRating.maybeShow(activity, "ai_image_save");
AdoreRating.maybeShow(activity, "ai_image_save", outcome -> { /* optional */ });

// Settings:
AdoreRating.openStorePage(activity);           // "Rate us"
AdoreRating.showFeedback(activity, "settings"); // "Send feedback" (stars = 0)

// QA:
AdoreRating.resetState();
AdoreRating.describeState();
```

`maybeShow` returns `true` when a prompt was scheduled. It still checks, after `show_delay_ms`,
that the activity is resumed and the gate agrees.

## 5. Feedback sender

```java
public final class BackendFeedbackSender implements FeedbackSender {
    @Override public void send(RatingFeedback fb, Callback cb) {
        // multipart POST /api/feedback
        //   kind=rating (or kind=app when fb.stars == 0), stars, tags (comma list or JSON),
        //   message, email, trigger, device, photos[] (fb.photos are JPEG files)
        // then cb.onSuccess() or cb.onFailure("http_500")
    }
}
```

The photo files are already shrunk (max 1600 px, JPEG, no EXIF). The module deletes them after
a successful send. The funswap backend stores them privately and shows them on the admin
Feedback page (Ratings filter).

## 6. Events (through `setAnalytics`)

| Event | Params |
|---|---|
| `rating_prompt_shown` | trigger, mode |
| `rating_prompt_skipped` | trigger, reason (the rules said no: `disabled`, `trigger_not_allowed`, `already_rated`, `feedback_sent`, `shown_this_session`, `max_prompts`, `cooldown`, `min_successes`, `min_sessions`, `min_hours_since_install`) |
| `rating_prompt_blocked` | trigger (rules allowed it, the gate didn't) |
| `rating_card_requested` / `rating_card_done` / `rating_card_error` | trigger, error |
| `rating_star_selected` | stars, trigger |
| `rating_submit` | stars, trigger, action (`store` / `card` / `feedback`), touched (1 if the user picked the stars, 0 if left at the preset) |
| `rating_store_opened` | source (`prompt` / `settings`) |
| `rating_dismiss` | stage (`stars` / `feedback`), stars; stars stage also trigger, how (`button` / `outside_or_back`), touched |
| `rating_feedback_view` | stars, trigger |
| `rating_feedback_photo_added` | count |
| `rating_feedback_sent` | stars, tags, photos, has_email |
| `rating_feedback_failed` | error |
| `rating_feedback_email` | stars |

`rating_card_done` means Play's flow finished, not that the user rated: Google never says.

## 7. Restyling

Override in the app (same names): colours `adore_rating_accent`, `adore_rating_on_accent`,
`adore_rating_star_on`, `adore_rating_star_off`; styles `Theme.AdoreRating` (feedback screen)
and `AdoreRating.Dialog` (star dialog); layouts `adore_rating_dialog_stars`,
`adore_rating_activity_feedback`, `adore_rating_item_photo` (keep the view ids); any
`adore_rating_*` string. English plus 20 languages are built in.

Beyond the layout, `RatingConfig.Builder.setStarsBinder((root, stars) -> { ... })` (1.0.1) is
called when the stars dialog opens (`stars` 0, or the stars kept across a rotation) and on every
star tap, after the module has set the stars and the subtitle: change the emoji, title, message
or button text per star there. Views of your own in the layout are found on `root`.

## 8. Testing

`setUseFakeReviewManager(true)` uses Play's `FakeReviewManager` (no card appears, the flow
completes). The real card only appears for builds installed from Play (internal testing track
or internal app sharing), and Play's quota may hide it. The `sampleapp-rating` module shows
every screen with the rules turned off.
