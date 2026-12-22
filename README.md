# Gboard Rambler Enhancements

[![Add Source to Morphe](https://img.shields.io/badge/Morphe-Add%20Patch%20Source-4285F4?style=for-the-badge)](https://morphe.software/add-source?github=abotmaker/gboard-rambler-enhancements&name=Gboard%20Rambler%20Enhancements&app=com.google.android.inputmethod.latin&appName=Gboard)
[![Latest Release](https://img.shields.io/github/v/release/abotmaker/gboard-rambler-enhancements?style=for-the-badge&color=34A853)](https://github.com/abotmaker/gboard-rambler-enhancements/releases/latest)
[![Total Downloads](https://img.shields.io/github/downloads/abotmaker/gboard-rambler-enhancements/total?style=for-the-badge&color=FBBC05&label=Downloads)](https://github.com/abotmaker/gboard-rambler-enhancements/releases)
[![License: GPL v3](https://img.shields.io/badge/License-GPLv3-blue.svg?style=for-the-badge)](LICENSE)

[Morphe](https://morphe.software) patches for **Gboard Rambler** & **AI Rewrite V2**: **[Hex](https://github.com/anomalyco/hex)** custom waveforms, procedural dictation sounds, **saved prompts for AI Rewrite**, **voice translation and quick AI edits with your own AI key**, writing styles for each app, and voice shortcuts, all in one simple settings screen. Works on its own, or together with **[GboardWu](https://github.com/jasonwu1994/Gboard-patches)** (`v5.0.0+` on Gboard `18.8.3` & `v4.5.0+` on `18.5.4`).

<p align="center">
  <img src="assets/rambler-demo.webp" alt="Hold the space bar and talk: &quot;hey um I'm running ten minutes late uh can you grab us a table&quot; becomes clean text in the chat box" width="840" />
</p>

<p align="center">
  <img src="assets/rambler-card-hold.webp" alt="Hold the space bar, then slide to go hands-free, cancel or pause" width="412" />
  <img src="assets/rambler-card-quick-actions.webp" alt="Quick actions above the keyboard: Original, Spanish, Polish and Shorten" width="412" />
</p>

<p align="center">
  <img src="assets/rambler-card-translate.webp" alt="Speak English and send Spanish, with Original to go back" width="412" />
  <img src="assets/rambler-card-ai-rewrite.webp" alt="AI Rewrite turning a rough message into a professional one" width="412" />
</p>

<p align="center">
  <img src="assets/rambler-looks.webp" alt="Five waveform looks while you talk: Hex Pearl, Ocean Glow, Amber Warmth, Neon Matrix and Minimal" width="840" />
</p>

<p align="center">
  <img src="assets/rambler-settings-main.webp" alt="Rambler Enhancements main screen with dictation stats on top, the grouped settings list, and the Dictation page" width="840" />
</p>

<details>
  <summary>More pictures: AI tools, waveforms, writing style and voice actions</summary>
  <p align="center">
    <img src="assets/rambler-settings-ai.webp" alt="AI Rewrite with saved prompts, the AI service window, and Translate &amp; AI actions" width="840" />
  </p>
  <p align="center">
    <img src="assets/rambler-settings-voice.webp" alt="Waveform animation, Writing style by app, and Voice actions and replacements" width="840" />
  </p>
</details>

<sub>Drawn from the real keyboard and settings screens, filled with sample data. Waiting times are shortened. Pause is experimental: turn it on under <b>Dictation</b>. Quick actions and translation need an AI service.</sub>

## Features (9 Patches)

| Patch | What it adds |
|---|---|
| **AI Write & Saved Prompts** | **Describe your edit:** fixed on Gboard 18.8.3, including edits that were cut off<br>**Saved prompts:** tap `☆` to save an edit, then reuse it with one tap in AI Rewrite. You can also hide built-in styles<br>**AI service:** optionally use your own key from **Groq (free, default)**, **Gemini (free)**, **OpenRouter (free)** or **OpenAI**, or your own server on your phone or home network, such as Ollama<br>**When a service fails:** clear error messages, an optional spare service, and Gboard's own AI as the last backup<br>**Privacy:** keys are encrypted on your phone and never included in backups |
| **Waveform Animation** | **Listening:** Hex Dot Scope or Android Wave<br>**Processing:** Flow, Pulse or Sweep, plus a finishing sweep when text is inserted<br>**Looks:** 5 ready-made looks, custom colors, glow tuning and a live preview |
| **Productivity Tools** | **Start your way:** hold the space bar *(Both / Hold / Toggle)*, slide left to cancel or up to lock, or use the toolbar button<br>**While speaking:** minimize the keyboard, pause and resume *(experimental)*, longer dictations, and keep going when the screen rotates<br>**Translate & AI actions:** translate what you say, run custom prompts, or tap **Quick actions** to polish, shorten or translate, with **Original** to go back *(needs an AI service)*<br>**Voice actions:** send or search by voice, shortcuts that expand into longer text, find & replace, smart search bars, and auto-learn from your fixes *(Beta)*<br>**Feedback:** optional vibration and 5 sound styles with volume and headphones-only choices<br>**Your data:** private stats and history, plus backup and restore |
| **Custom Instructions** | **Writing style by app:** one style for all apps, and different ones for each app or keyboard language, with examples to start from |
| **Personal Dictionary** | **Voice dictionary:** names and words Rambler should spell correctly, with `.txt` import and export. Optional name checking is under **Advanced** |
| **Contact Names** | Adds up to 1,000 contact names to the voice dictionary, if you allow it *(requires Personal Dictionary)* |
| **Cursor-Aware Editing** | Edit selected text by voice, keep the cursor in the right place *(18.8+)*, keep your full transcript when you undo, or only ever add new words |
| **App Name & ID** | Lets the pack work without GboardWu. You can choose the keyboard's name here. Does nothing when GboardWu is there |
| **App Context** | Lets the AI see which app and type of text box you're in, so the text fits |

> Settings live at the top of **Gboard Settings** (with GboardWu: at the top of its **Patches** page), in **Gboard Settings → Voice typing → Rambler voice typing**, and via the **Rambler** toolbar icon. Can't find something? Use the search bar at the top.

## Quick Setup

1. Add this pack to **Morphe Manager**: [Add Gboard Rambler Enhancements](https://morphe.software/add-source?github=abotmaker/gboard-rambler-enhancements&name=Gboard%20Rambler%20Enhancements&app=com.google.android.inputmethod.latin&appName=Gboard)
2. Pick Gboard, patch it and install it. The default choices are fine.
3. Turn on the new keyboard, **Gboard Rambler**. Then hold the space bar and talk.

That's all. It installs next to Google's Gboard, and Rambler is already on.

### Want GboardWu's features too?

[GboardWu](https://github.com/jasonwu1994/Gboard-patches) adds themes, clipboard tools and much more. Both packs work together in one keyboard:

1. Add [GboardWu](https://morphe.software/add-source?github=jasonwu1994/Gboard-patches&name=GboardWu&app=com.google.android.inputmethod.latin&appName=Gboard) as a second source.
2. Turn on **Expert mode** in Morphe Manager's settings. Without it, Morphe uses only one source at a time.
3. Patch Gboard with both sources turned on. The keyboard keeps GboardWu's name and all your settings.
4. If you see **Rambler is off** at the top of the Rambler Enhancements settings, tap **Turn on**.

> **Already using both?** Nothing changes for you. Update as usual and leave the new **App Name & ID** patch as it is.

Please don't also turn on Rambler patches from another pack.

**Compatibility:** Use Gboard **`18.8.3.1022711984-release-arm64-v8a`**. Every feature is made for it, on its own or with GboardWu `v5.0.0+`. The older `18.5.4.993608717-release-arm64-v8a` is only supported together with GboardWu `v4.5.0+-4.7.x`. Newer versions may work too. **Android 13+** required for Hex waveforms.

## FAQ & Troubleshooting

Trouble with AI Rewrite, API keys, slow dictation, languages or work apps like Microsoft Teams? Check the **[FAQ & Troubleshooting Guide](TROUBLESHOOTING.md)**.

## Translations

Bundled UI languages currently include **English**, **Russian (`ru`)**, **Ukrainian (`uk`)** (contributed by `@MANCrimSon`), and partial **Traditional Chinese (`zh-Hant`)**, which you can change under **Rambler Enhancements -> Help -> UI language**. Want to add another language? See [`TRANSLATING.md`](TRANSLATING.md) — you only need to add one XML file under `extensions/extension/src/main/settings-text/values-<locale>/` with no Java/Kotlin edits required.

## Feedback & Issues

If you find these patches useful, consider giving the repo a ⭐, and feel free to open an [issue](https://github.com/abotmaker/gboard-rambler-enhancements/issues) anytime for bug reports, improvements, or feature requests. For bugs, open **Rambler Enhancements -> Help -> Something not working?** and attach the report. It never includes your text.

## Credits & License

- Waveforms & Auto-Learn From Fixes ported from [Hex by Anomaly](https://github.com/anomalyco/hex); Dictation Sounds concept & style themes inspired by Hex (MIT, see [`THIRD-PARTY-NOTICES.md`](THIRD-PARTY-NOTICES.md))
- Rambler patches adapted from [`nl-morphe-patches`](https://gitlab.com/johninnld/nl-morphe-patches) · Built for [Morphe](https://morphe.software) & [GboardWu](https://github.com/jasonwu1994/Gboard-patches) · **[GPL v3.0](LICENSE)**
