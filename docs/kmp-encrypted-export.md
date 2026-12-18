# Owner-only encrypted package export (optional)

This is separate from the public ordinary builds and from the non-exporting signing check.

A recipient key is one-use and generated locally. Only the public `age1…` recipient and its exact SHA-256 fingerprint are needed for workflow setup. The private key never leaves the owner’s computer. Use a protected `main` and an owner-approved deployment environment before dispatching. Only ciphertext is suitable for the public run: a signed APK, Windows package, generated application identity and keystore are never plain public artifacts.
