# Linux download verification

A new Linux install downloads the Arch Linux ARM archive from `os.archlinuxarm.org`, which sends it on to
a mirror over plain HTTP: Arch Linux ARM serves no HTTPS for it. The launcher then fetches the detached
`.sig` from the same mirror and checks it in Android, with Bouncy Castle, against the build-system key
bundled in `app/src/main/assets/security/archlinuxarm.asc`, pinned to fingerprint
`68B3537F39A313B3E574D06777193F152BDBE6A6` (published at https://archlinuxarm.org/about/package-signing).
Nothing in the archive is unpacked or run before that.

A signature that is missing, malformed, made with another key or a weak hash, or that doesn't match
fails the step: a downloaded archive is deleted, so the next try downloads a matching pair if `latest`
changed in between. An image put in the app's external files directory by ADB needs
`ArchLinuxARM-aarch64-latest.tar.gz.sig` beside it.

Installed systems are unchanged. Packages installed later keep pacman's own signature checks.

From SimonSchubert/omalauncher#148 (alirexa), without its HTTPS mirror, which pinned a single mirror.
