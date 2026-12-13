# Axis — JJ's Agentic Launcher

A custom Android launcher for my Honor phone. The home screen is a rotating 3D graph:
**AXIS** (the AI agent) in the middle, then groups (Teacher, Trading, Builder, Worship, Social, Others), and each node is an app.

Give a command by voice and Axis does it **for real** on the phone, using Accessibility.
You can watch the agent cursors (Reader, Planner, Axis) moving on the screen while they work.

## Controls
- **Long-press AXIS** (center): voice command
- **Tap AXIS**: type a command (tap it again while it's running to stop it)
- **Tap a node**: open that app · drag to rotate · pinch to zoom
- **Floating ◉ bubble** (inside other apps): tap to give a command, tap ■ to stop

## Example commands
- "Buksan ang YouTube at i-search ang ICT 2022 mentorship, i-play ang unang video"
- "I-message mo si Con sa Messenger: ingat ka pauwi"
- "Isara mo ang TikTok"
- "I-click ang nasa kanang itaas"

## Setup (one time)
1. Download `Axis.apk` from **Releases → latest** and install it.
2. Open Axis, go to ⚙ Settings, and allow the mic.
3. **App info → ⋮ → Allow restricted settings** (needed for sideloaded apps).
4. **Accessibility → Axis Agent → On**.
5. Paste your Gemini API key (free at aistudio.google.com).
6. Set Axis as the **default launcher**, and turn off battery optimization for it.

## Notes
- Each step sends the screen content to Gemini. Axis refuses to touch banking or payment apps.
- If "Confirm before send/post" is on, Axis asks first before pressing Send or Post.
- The APK is built automatically by GitHub Actions on every push to `main`.
