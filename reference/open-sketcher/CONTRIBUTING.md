# Contributing to Open Sketcher

Thank you for your interest in contributing to **Open Sketcher**!

## Clean-Room & Licensing Policy

Open Sketcher is a strictly **clean-room, open-source** project:

- **Do NOT submit** proprietary vendor artwork, cartridge dumps, APKs, decompiled vendor source code, or copyrighted coloring sheets.
- All bundled drawings must be original creations or permissively licensed (CC0, MIT, Apache 2.0) with clear attribution in `THIRD_PARTY_NOTICES.md`.
- Never commit API keys, `.env` files, `android/local.properties`, keystores, or personal device logs.
- Never implement or expose destructive hardware commands (such as `0x15` SD card reset).

## Development Setup

### Android
1. Install **JDK 17+** and **Android SDK Platform 35**.
2. Open `android/` in Android Studio or run from the CLI:
   ```bash
   cd android
   ./gradlew testDebugUnitTest assembleDebug
   ```

### Python Desktop Tools
```bash
python3 -m venv .venv
source .venv/bin/activate
pip install -r requirements.txt
python -m unittest prototype/test_prototype.py
```

## Adding a Bundled Vector Drawing

Vector drawings live in `android/app/src/main/assets/drawings/<name>.json` on a `160×128` canvas:
- Use 4–6 progressive steps.
- Each step's `shapes` array must contain **only the new shapes** for that step (our renderer keeps prior steps black and highlights new shapes in bright red).
- Include both `title` + `title_en` and `instruction` + `instruction_en`.
- Supported primitives: `ellipse`, `arc`, `line`, `polygon`, `cubic`, `rect`.

## Pull Request Checklist

- [ ] All Android unit tests (`./gradlew testDebugUnitTest`) and Python unit tests pass.
- [ ] No secrets, personal IPs, or proprietary assets added.
- [ ] New UI strings added in both English (`EN`) and Bulgarian (`BG`) in `AppStrings.kt`.
- [ ] `CHANGELOG.md` updated under `[Unreleased]` for user-facing changes.
