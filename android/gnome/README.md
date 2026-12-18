# MT-Desk

MT-Desk is a standalone native Android HOME launcher in the NativOS repository. It provides a PC-style desktop shell on Android; it is not a custom ROM or a complete Linux desktop session.

- Application ID: `com.mt.gnome`
- Target device: Samsung Galaxy A04e / Android 14 / ARM64
- UI: Kotlin and native Android Views
- Optional root integration: Magisk `su` for isolated Linux launch and Android freeform settings
- Signing: reuses the existing NativOS release keystore configuration and GitHub Actions secrets

## Desktop shell

The default desktop is intentionally clean, like an XFCE workstation: **installed apps do not automatically appear as desktop icons**. Open the Applications menu to search and browse installed apps by category. Each app has an explicit add-to-desktop control; the desktop shows only shortcuts selected by the user.

Android applications are classified into Internet, Multimedia, Office, Development, System, Utilities, Games and Other. Linux desktop entries are read from each distro's `.desktop` files, including their `Categories=` metadata. Kali-style security categories are recognised where supplied by the distro metadata, including Information Gathering, Vulnerability Analysis, Web Application Analysis, Database Assessment, Password Attacks, Wireless Attacks, Reverse Engineering, Exploitation Tools, Sniffing & Spoofing, Post Exploitation, Forensics, Reporting, Social Engineering and System Services. Unknown or incomplete metadata is placed in an Other category.

Android and Linux app visibility are separate settings and both default to enabled. Hiding a category or app type does not uninstall or disable its packages.

## Wallpaper selection

Five offline built-in nature wallpapers are packaged in `src/main/assets/wallpapers`: Mountain Lake, Forest, Mountain Peaks, Tropical Beach and Open Landscape. The wallpaper picker renders a large image preview for each choice before applying it. Users can also select a wallpaper through Android's Storage Access Framework. The GitHub Actions build downloads and validates the bundled JPEG files before packaging.

## Root and BusyBox prerequisite

For the full root-assisted Linux distribution workflow, install and enable a **BusyBox for Android / Magisk BusyBox module** in Magisk, then reboot. The BusyBox executable must be available to the root shell or a standard Magisk module path. It supplies common Unix command-line utilities used by distro-management and diagnostic shell scripts.

Verify from a root shell:

```sh
su -c 'B=$(command -v busybox); [ -n "$B" ] && "$B" | head -n 1'
```

The app also provides Settings → System & Security → **Magisk BusyBox check**. The basic Android desktop can open without BusyBox, but root-assisted distro operations may be incomplete if it is unavailable.

BusyBox is a utility collection, not a security boundary. It does not grant root permission or make shell commands inherently safe. Linux application launch continues to use a private mount namespace and a separate `devpts` instance; do not bind the Android host's complete `/dev` or share its PTY.

## MT-Desk native window and MT Apps work

The `feat/mt-desk-native-window-manager` branch introduces the first reusable
in-process window-manager component and the versioned MT Apps registration
contract:

- `MTWindowManager` owns view-backed windows, focus, taskbar restore, minimize,
  maximize, close, title-bar dragging and touch resizing.
- The desktop keeps one root `FrameLayout`; desktop refreshes replace only the
  wallpaper/shortcut layer so managed windows can remain open.
- MT Settings now uses an `MTManagedDialog` adapter backed by MTWindowManager,
  not an Android `Dialog`.
- `MTAppRegistry` registers MT Apps by stable ID, rejects duplicates and
  incompatible API versions; `MTAppsHost` launches registered plugin Views as
  independent managed windows. The built-in MT Settings entry is exposed in the
  MT Apps menu.
- Registry regression tests are wired into the MT-Desk Gradle unit-test task.

**Integration status:** Linux GUI launches now use `MTLinuxDisplayView`,
which attaches the bundled `LorieView` directly to an MTWindowManager window.
The old `LinuxDisplayHostActivity` source and manifest entry are removed.
Touch events and key events are forwarded through the bundled Termux:X11 input
pipeline. Hardware mouse capture, multi-client lifecycle handling, and
end-to-end Galaxy A04e validation still require testing. The MT Apps registry
remains an in-process extension API; a secure on-device plugin package
installer, signature verification and permission UI are not yet implemented.

The Linux launcher now initializes a persistent per-distro session D-Bus socket
at `/run/user/0/bus` before X11 GTK launches and changes the terminal shortcut
to request real GNOME Terminal rather than silently substituting xterm. Debian
X11 provisioning includes D-Bus, Thunar and xfconf dependencies. These shell
changes still require a device test against the installed Debian rootfs.

## Graphics architecture: X11 and Wayland

The Android project packages both pinned MagicDesk graphics engines:

- **X11:** embedded X server from `:x11-runtime`, including its native Lorie engine.
- **Wayland:** embedded per-toplevel compositor from `:wayland-runtime`.
- **Shared hosting:** both depend on `:hosted-runtime` for Android Surface presentation, shared frame transport and graphics handling.
- X11 and Wayland are separate session protocols. Xwayland is not enabled by the pinned Wayland runtime; X11 applications use the X11 backend, while native Wayland applications use Wayland.

Packaging these engines is a graphics-runtime foundation, not proof that Linux GUI applications already render correctly as Android desktop windows. The Linux GUI path still requires session lifecycle management, selected-distro command execution, display socket integration, Android Surface hosting, input and clipboard bridges, and device validation. A discovered `.desktop` file or installed GUI package does not prove that its window can be displayed on the A04e.

## MT Terminal plugin and GNOME Terminal source

The branch pins the upstream GNOME Terminal repository as a recursive Git
submodule at `vendor/mt-terminal/gnome-terminal`:

- Upstream: https://github.com/GNOME/gnome-terminal
- Pinned upstream commit: `18605d5d69940fc6bf46e563bf193efadd4f7f41`
- License: GPL-3.0 (see the upstream `COPYING` file).
- The GitHub Actions workflow verifies the pinned source and builds the MT-Desk
  APK containing the `mt.terminal` MT Apps plugin entry.

The MT Terminal plugin opens as an independent MTWindowManager-managed window.
It provides the GNOME Terminal launch entry and Linux distribution management.
The actual GNOME Terminal executable is installed inside the selected Linux
root filesystem by that distribution's package manager; it is not a standalone
Android GTK binary. GNOME Terminal relies on GTK and VTE and runs as a Linux
guest application.

**Embedded display architecture:** Linux applications are now routed to
`MTLinuxDisplayView`, a View attached directly to an `MTWindowManager`
window. It initializes the bundled Lorie renderer, binds to the in-process X11
server service, forwards touchscreen input, and launches the guest Linux
application on the shared X11 display. The Android
`LinuxDisplayHostActivity` and its manifest registration have been removed;
Linux launches no longer use Android freeform Activities.

The GNOME Terminal executable and VTE remain ARM64 Linux guest packages supplied
by the selected distribution. The Android APK contains the MT plugin and
renderer integration, not a cross-compiled Android GTK/VTE binary. The new
embedded surface path still requires a successful CI build and on-device
validation before it can be considered verified.

## Linux distributions and GNOME Terminal

The Terminal dock shortcut opens the distribution catalogue. MT-Desk checks installed supported distributions for the real `gnome-terminal` package; if it is missing, the catalogue provides an install action for the selected distro. MT-Desk does not embed a terminal emulator, Termux terminal view, or interactive host PTY.

Linux applications run inside the selected distro rootfs using a private mount namespace and private `devpts`. The launcher does not bind-mount the Android host's complete `/dev` or share the host PTY. A visible GNOME Terminal or Linux app window still depends on a functioning X11 or Wayland display session and working display/input integration.

MT-Desk does not install or start MT-Phosh, MT-Phoc, Phosh or Phoc.

## Build

From `NativOS/android`:

```bash
./gradlew :x11-runtime:testDebugUnitTest
./gradlew :wayland-runtime:testDebugUnitTest :wayland-runtime:lintDebug
./gradlew :gnome:assembleDebug
./gradlew :gnome:assembleRelease
```

The release build reads `signing/keystore.properties`, the same file used by the existing MT-OS module. The MT-Desk workflow materializes it from `MTOS_KEYSTORE_BASE64`, `MTOS_KEYSTORE_PASSWORD`, `MTOS_KEY_ALIAS` and `MTOS_KEY_PASSWORD`. No keystore or password is committed.

The Wayland native build uses Meson 1.9.1 and the Android NDK configured by the GitHub Actions workflow.

## Platform boundaries

MT-Desk is an Android application, not a replacement for Android's WindowManager. Android controls app permissions, task management, notification policy, protected storage, audio routing and actual window placement. Samsung firmware may ignore or restrict freeform mode. A launcher shortcut to a system page is not an in-app replacement for that system service.

Linux GUI rendering, independent multi-window workspaces, compositor lifecycle, clipboard/input integration and external-display desktop mode must be validated on the target device before being described as complete.
