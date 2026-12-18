# BeyGram iOS host

The iPhone/iPad host embeds the existing shared Compose workspace and its TDLib framework. It has a separate app identifier (`com.beykus.beygram.kmp.ios`). Storage is app-private and excluded from iCloud backup; it does not migrate or access another client's login.

This lane produces an **unsigned device archive for installer QA**, not an App Store, TestFlight, or directly installable distribution. It must not import certificate or provisioning-profile material or embed service credentials. See the dedicated `ios-ipa.yml` workflow for evidence of the exact build. A simulator build or archive inspection does not prove installation, physical audio output or login on an iPhone.
