# Security Policy

Jarvis can read your screen and act on your phone, so security matters a lot here.

## Reporting a vulnerability

**Please don't open a public issue for security problems.**

Report it privately through [GitHub's private vulnerability reporting](../../security/advisories/new) (Security tab → *Report a vulnerability*), or email **judejulius12@gmail.com**.

Please include:
- what the problem is and what an attacker could do with it
- steps to reproduce, and the Android version and phone model
- any ideas you have for a fix

You'll get a reply within a week. Once a fix is released, we'll credit you, unless you'd rather stay anonymous.

## What counts

Examples of things we want to hear about:

- **Prompt injection:** text on a web page, message or notification that makes Jarvis take actions the user didn't ask for, especially ones that get past the safety rules (payments, deletions, security settings, sending messages).
- API keys or other data leaking out of the app's private storage, logs or crash reports.
- Model downloads being tampered with or unpacked outside their folder.
- Other apps being able to trigger Jarvis's service or actions.

## About this fork

This repository is a fork of judejulius/jarvis. Problems in the fork's own additions (phone unlock, saved PIN, backups, web search, scheduled tasks, the
lock-screen pop-up) should be reported through this repository's own *Security* tab (*Report a vulnerability*), not to the original author.

Things worth knowing about the fork:

- **Debug signing key.** The debug APK is signed with the key committed in `app/jarvis-debug.keystore` so updates install over the old app. Anyone with this
  public repository can sign an app with the same key, so only install APKs you built yourself from your own copy. For a version you share, use your own key
  (see the release workflow).
- **Saved unlock PIN** is stored encrypted with the Android Keystore and typed into the lock screen by the accessibility service. Anyone who can trigger Jarvis (for
  example by saying the wake word nearby) while Phone unlock is on can unlock the phone.
- **Backups** are encrypted with a password you choose (PBKDF2 + AES-256-GCM) but contain your API keys; keep the file and password safe.

## Supported versions

Only the latest release gets security fixes.
