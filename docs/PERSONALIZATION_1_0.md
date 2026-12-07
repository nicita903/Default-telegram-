# Personalization 1.0

## Features

Appearance uses the existing Settings route and compact controls, with sections for Accent Color, Application Background, Chat Background, Messages, Visual Effects and Reset Appearance. The home dashboard and global navigation are unchanged. The small preview renders synthetic text only and never initializes a conversation or messaging collector.

- The requested curated palette is available, plus the two legacy Violet/Mint values so existing selections remain exact. Default Blue retains the existing `#7C8CFF`. Custom accents use HSV controls and `#RRGGBB` input. Semantic control accents are adjusted toward black/white only when needed to reach 4.5:1 contrast against their surface; filled controls select the more readable foreground. Error/warning/online and Anti-Delete semantic colors are independent.
- Application backgrounds: existing Default, AMOLED, Graphite, Midnight, Carbon, Obsidian, static Aurora and custom RGB. Surface, elevated surface, separator and text colors are derived within the existing theme. Light custom backgrounds use dark foreground and system-bar icons.
- Global conversation wallpapers: Default, black, solid, two-color gradient, dots, diagonal lines, grid and system-photo-picker images. An editor offers preview, dimming/brightness, blur, Apply and Reset. Blur is computed for images; pattern blur reduces pattern contrast; solid colors stay flat.
- Conversation menu → Chat background opens the same editor for that chat. Overrides use `CoreIdentityCodec.encode(CoreChatId)` built from the current `TelegramProvider` account via `TelegramIds`, preserving provider/account/chat identity. Resolution is override → global → existing Default. Demo/signed-out chats use global appearance, with individual editing unavailable.
- Message text size, bubble corners, bubble tint and conversation density use restrained variations. Default text and corner geometry retain the existing definitions. Android font scaling remains applied. Alignment, media, replies, status and selection handlers are unchanged.
- Aurora Glass is an optional surface treatment. Transparency, reduced/default animation intensity and off/subtle/default haptics are configurable. Existing advanced motion and gesture preferences remain accessible. Subtle maps Compose feedback to the platform's light text-handle tick; native feedback retains its existing device behavior. System accessibility restrictions remain effective without overwriting stored preferences.

## Migration and persistence

The appearance model remains in `:default`; persistence remains in `AppearanceStore` and the existing `appearance_v2` SharedPreferences. No additional settings engine or provider is introduced. Existing `accent` indices 0–2 retain their exact colors. Existing `amoledBlack` migrates to the independent AMOLED background. A stored Console style is rewritten to Standard on load and receives opaque surfaces unless transparency was already configured. No unrelated keys are cleared. Console typography and selection controls were removed; the legacy enum token remains solely for compatibility, and shared components remain.

Wallpaper records and qualified overrides are stored as JSON under appearance-owned keys. Invalid records are ignored; image names are validated. Missing/inaccessible image files render the existing Default background rather than breaking the conversation. Reset Appearance restores global presentation only and retains per-chat overrides, gesture configuration, Pressure Hold settings, authentication, sessions, messages, privacy, music and media.

## Wallpaper files and performance

The Android system picker returns a URI used once for import. `WallpaperFiles` copies a decoded, orientation-corrected image to the app's private `files/appearance_wallpapers/` directory, resized to at most 1600 pixels on its longest edge, JPEG encoded at quality 85 and checked against a 6 MB limit. No persisted external URI permission is needed, and nothing is uploaded to Telegram. No original user photo is modified.

Decode and separable blur run off the main thread. Blurred images are sampled to at most about 400 pixels per edge before processing. A 16 MB LRU cache retains prepared bitmaps; entries are not decoded as messages scroll. Drawing uses cached brushes and static patterns; no wallpaper runtime blur or continuous wallpaper animation is added. Only the background layer is dimmed/blurred.

Cleanup considers references from both the global wallpaper and all per-chat overrides. Only validated wallpaper filenames inside the dedicated directory are eligible. Unreferenced imports have a 24-hour grace period to protect canceled/in-progress editors, and cleanup runs on entering Appearance and after apply/reset. Cache references to unused images are removed safely; no Telegram/media/database directories are traversed or deleted. Images already displayed remain valid when evicted; bitmaps in use are not recycled.

## Files

| File | Change |
| --- | --- |
| `default/src/main/kotlin/com/vector/messenger/feature/AppearanceSettings.kt` | Extended shared model, palette, safe normalization, wallpaper precedence and scoped reset |
| `default/src/main/kotlin/com/vector/messenger/design/AppearanceContrast.kt` | Shared contrast policy |
| `app/src/main/java/com/vector/messenger/feature/AppearanceSettings.kt` | Existing store migration and serialization |
| `app/src/main/java/com/vector/messenger/feature/PersonalizationSettings.kt` | Appearance sections, swatches, color editor, wallpaper editor and lightweight preview |
| `app/src/main/java/com/vector/messenger/feature/ChatWallpapers.kt` | Private image import, bounded bitmap cache, static background drawing and safe cleanup |
| `app/src/main/java/com/vector/messenger/design/DefaultTheme.kt` | Existing semantic palette derivation, canonical typography and message geometry |
| `app/src/main/java/com/vector/messenger/design/AuroraField.kt` | Static atmospheric preset using existing field rendering |
| `app/src/main/java/com/vector/messenger/design/DesignMaterials.kt` | Optional glass surface opacity |
| `app/src/main/java/com/vector/messenger/feature/AccessibleAppearance.kt` | System-respecting Compose haptic adapter |
| `app/src/main/java/com/vector/messenger/feature/PreferencesViewModel.kt` | Appearance actions and provider-qualified wallpaper identities |
| `app/src/main/java/com/vector/messenger/feature/SettingsWorkspace.kt` | Appearance route and search integration; no Console option |
| `app/src/main/java/com/vector/messenger/feature/ConversationOptions.kt` | Local chat-background entry |
| `app/src/main/java/com/vector/messenger/feature/ConversationScreen.kt` | Background-only layer, restrained message spacing/text and corner styling |
| `app/src/main/java/com/vector/messenger/MainActivity.kt` | Shared personalization host, foreground contrast and haptic adapter |
| `default/src/test/kotlin/com/vector/messenger/PersonalizationTest.kt` | Focused migration, isolation, reset, path, palette, accessibility and contrast tests |

The existing unrelated `.github/workflows/android.yml` worktree change is untouched.

## Verification

Seven focused `:default:testDebugUnitTest --tests com.vector.messenger.PersonalizationTest` tests passed, with zero failures. They cover Console compatibility without resetting unrelated preferences, provider/account/chat isolation, override/global fallback, preservation of per-chat backgrounds and navigation settings on reset, wallpaper filename validation, every palette index/custom colors, system reduced-motion overrides and 4.5:1 semantic-accent contrast on light/dark/mid-tone surfaces.

The final Android debug build is recorded in `personalization-build.log`. Compilation initially found two Kotlin cross-module nullable-property smart casts; these were corrected without changing behavior. A subsequent final contrast review corrected text/system-bar foregrounds and bubble-tint limits for mid-gray custom backgrounds, requiring a new APK after those code changes. No unrelated test suite, TDLib rebuild or calling/WebRTC rebuild was requested.

Final result, December 7, 2026: `BUILD SUCCESSFUL`, seven focused tests passed, and `adb -s RFCYA11WD1B install -r` returned `Success`. Installation preserved app data. Phone interaction was left to the user according to their earlier preference; no appearance choices, wallpapers, messages or account settings were changed on the device during this task. Physical-device checks below remain pending.

### Physical-device checklist

Compilation and model tests do not establish device behavior. Check deliberately on the installed build:

1. Start from an existing Console install; verify standard typography/layout, original accent/AMOLED/gesture preferences and account session survive. Restart and confirm persistence.
2. Try every accent, then custom very dark/light/gray colors. Check controls, unread indicators, selected messages and text readability. Check semantic error/warning and Anti-Delete colors.
3. Try all app backgrounds, including a light custom RGB value and AMOLED. Check system bars, menus, floating surfaces, chat list and existing player presentation.
4. Apply each global wallpaper. Change dimming/blur and verify only the wallpaper is affected; check message/composer readability and scrolling.
5. Set distinct wallpapers in two chats. Verify isolation, switch accounts where available, then reset one chat to global.
6. Import a large/rotated photo. Restart the app and revoke source access/remove the original photo; the private copy should still display. Test a missing private wallpaper in a test install and confirm Default fallback.
7. Cancel a photo import/editor, reset global appearance, and verify per-chat wallpaper overrides and unrelated settings/data remain. Old unreferenced imports are eligible for cleanup only after 24 hours.
8. Exercise Pressure Hold, Message Control, selection/Anti-Delete, reply/edit, composer expansion, emoji, sticker/GIF library, calls and notifications. No handlers, thresholds, renderers or provider infrastructure were intentionally changed.
9. Test Android large fonts, reduced animations and disabled system haptics, and assess frame/memory behavior on the target MediaTek device. Wallpaper rendering performance has not been physically profiled.
