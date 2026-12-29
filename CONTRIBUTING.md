# Contributing to Chaos Tamer

Thank you for helping. Bug reports, ideas and pull requests are all welcome.

## What helps most

- Steps that broke after Instagram changed its pages.
- Reports from the Android app on different phones.
- Corrections to the Persian or English texts.

## Report a problem or share an idea

[Open an issue](https://github.com/mhrshadfm/chaos-tamer/issues/new/choose) and say what you did, what you expected and what happened instead. A screenshot often helps. Please hide account names in screenshots.

## Run it from source

```bash
git clone https://github.com/mhrshadfm/chaos-tamer.git
cd chaos-tamer
npm install
npm run dev
```

You need Node.js 22 or newer. `npm run dev` opens the panel with 180 sample accounts, so you don't need Instagram for most changes. The Android build also needs JDK 17 and the Android SDK.

## Test your change

```bash
npm run typecheck
npm test
npm run build
```

GitHub runs these checks on every pull request too, and builds the Android app.

## Please keep

- Don't make the safety limits looser without a good reason in the pull request.
- Everything stays on the user's device: no server and no tracking.

## Send a pull request

1. Fork the repository and make a branch.
2. Keep it to one topic. For something big, open an issue first.
3. Say what changed and how you tested it.

By contributing, you agree that your work is shared under the [MIT License](LICENSE).
