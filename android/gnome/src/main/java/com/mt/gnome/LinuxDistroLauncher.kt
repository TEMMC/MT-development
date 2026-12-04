package com.mt.gnome

import java.io.File
import java.util.concurrent.TimeUnit

/** Runs Linux GUI commands in an isolated mount namespace and exposes the MT-Desk X11 socket. */
internal object LinuxDistroLauncher {
    private const val HOST_SOCKET_DIR = "/data/user/0/com.mt.desktop/files/tmp/.X11-unix"

    private fun root(id: String): String =
        if (id == "alpine") "/data/local/mt-os/distros/alpine" else "/data/local/mt-os/distros/$id"

    private fun displayEnvironment(): String = """
        export HOME=/root USER=root LOGNAME=root
        export XDG_RUNTIME_DIR=/run/user/0
        export DISPLAY=:0
        unset WAYLAND_DISPLAY
        export XDG_SESSION_TYPE=x11
        export GDK_BACKEND=x11
        export QT_QPA_PLATFORM=xcb
        export SDL_VIDEODRIVER=x11
        mkdir -p /run/user/0 /tmp/.X11-unix
        chmod 700 /run/user/0
        chmod 1777 /tmp/.X11-unix
    """.trimIndent()

    fun launchGnomeTerminal(id: String): Pair<Int, String> {
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal process started'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun startWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            command -v weston >/dev/null 2>&1 || { echo 'Weston is not installed in this distribution'; exit 127; }
            command -v Xwayland >/dev/null 2>&1 || { echo 'Xwayland is not installed in this distribution'; exit 127; }
            mkdir -p /run/user/0
            chmod 700 /run/user/0
            if [ -f /run/user/0/mt-weston.pid ]; then
                old_pid=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}old_pid" ] || kill "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}old_pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            rm -f /tmp/mt-weston.log /tmp/mt-weston.stdout
            export DISPLAY=:0 XDG_RUNTIME_DIR=/run/user/0
            nohup weston --backend=x11-backend.so --socket=wayland-0 --xwayland --idle-time=0 \
                --log=/tmp/mt-weston.log >/tmp/mt-weston.stdout 2>&1 </dev/null &
            weston_pid=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            echo "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}weston_pid" > /run/user/0/mt-weston.pid
            i=0
            while [ "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}i" -lt 60 ]; do
                if ! kill -0 "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}weston_pid" 2>/dev/null; then
                    cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                    exit 1
                fi
                [ -S /run/user/0/wayland-0 ] && break
                sleep 0.25
                i=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}((i + 1))
            done
            if [ ! -S /run/user/0/wayland-0 ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston did not create its Wayland socket within 15 seconds'
                exit 1
            fi
            i=0
            while [ "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}i" -lt 40 ]; do
                xdisplay=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}(sed -n 's/.*xserver listening on display \(:[0-9][0-9]*\).*/\1/p' /tmp/mt-weston.log 2>/dev/null | tail -n 1)
                if [ -n "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}xdisplay" ]; then
                    echo "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}xdisplay" > /run/user/0/mt-xwayland-display
                    break
                fi
                sleep 0.25
                i=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}((i + 1))
            done
            if [ ! -s /run/user/0/mt-xwayland-display ]; then
                cat /tmp/mt-weston.log /tmp/mt-weston.stdout 2>/dev/null || true
                echo 'Weston started but Xwayland did not become ready'
                exit 1
            fi
            echo "Wayland compositor ready at wayland-0 (Weston PID ${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}weston_pid)"
            echo "Xwayland bridge ready on ${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}(cat /run/user/0/mt-xwayland-display)"
            tail -n 12 /tmp/mt-weston.log 2>/dev/null || true
        """.trimIndent()
        return runCommand(id, command, 30)
    }

    fun stopWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            if [ -f /run/user/0/mt-weston.pid ]; then
                pid=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}(cat /run/user/0/mt-weston.pid 2>/dev/null || true)
                [ -z "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" ] || kill "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null || true
            fi
            rm -f /run/user/0/mt-weston.pid /run/user/0/wayland-0 /run/user/0/wayland-0.lock /run/user/0/mt-xwayland-display
            echo 'Wayland compositor stopped'
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchGnomeTerminalWayland(id: String): Pair<Int, String> {
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11 QT_QPA_PLATFORM='wayland;xcb' SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}(cat /run/user/0/mt-xwayland-display)
            command -v gnome-terminal >/dev/null 2>&1 || { echo 'gnome-terminal executable not found'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            else
                nohup gnome-terminal >/tmp/mt-desk-terminal.log 2>&1 </dev/null &
            fi
            launch_pid=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            sleep 1
            if ! kill -0 "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-terminal.log 2>/dev/null || true
                exit 1
            fi
            echo 'GNOME Terminal launched through Wayland'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun checkWaylandCompositor(id: String): Pair<Int, String> {
        val command = """
            set -eu
            test -S /run/user/0/wayland-0 || { echo 'Wayland socket is missing'; exit 1; }
            test -f /run/user/0/mt-weston.pid || { echo 'Weston PID file is missing'; exit 1; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is missing'; exit 1; }
            display=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}(cat /run/user/0/mt-xwayland-display)
            display_number=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}{display#:}
            test -S "/tmp/.X11-unix/X${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}display_number" || { echo 'Xwayland Unix socket is missing'; exit 1; }
            pid=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}(cat /run/user/0/mt-weston.pid)
            kill -0 "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid" 2>/dev/null || { echo 'Weston process is not alive'; exit 1; }
            echo "Wayland and Xwayland are healthy (Weston PID ${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}pid, display ${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}display)"
        """.trimIndent()
        return runCommand(id, command, 15)
    }

    fun launchDesktopEntryWayland(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            test -S /run/user/0/wayland-0 || { echo 'Wayland compositor socket is unavailable'; exit 125; }
            test -s /run/user/0/mt-xwayland-display || { echo 'Xwayland display is unavailable'; exit 125; }
            export HOME=/root USER=root LOGNAME=root
            export XDG_RUNTIME_DIR=/run/user/0 WAYLAND_DISPLAY=wayland-0 XDG_SESSION_TYPE=wayland
            export GDK_BACKEND=wayland,x11
            export QT_QPA_PLATFORM='wayland;xcb'
            export SDL_VIDEODRIVER=wayland,x11
            export DISPLAY=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}(cat /run/user/0/mt-xwayland-display)
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-wayland-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}!
            sleep 1
            if ! kill -0 "${'
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-wayland-app.log 2>/dev/null || true
                exit 1
            fi
            echo "Linux application launch requested through Wayland: $safe"
        """.trimIndent()
        return runCommand(id, command, 45)
    }
    fun launchDesktopEntry(id: String, desktopId: String): Pair<Int, String> {
        val safe = desktopId.replace(Regex("[^A-Za-z0-9_.-]"), "")
        if (safe.isBlank()) return Pair(2, "Invalid desktop entry identifier")
        val command = """
            set -e
            ${displayEnvironment()}
            command -v gtk-launch >/dev/null 2>&1 || { echo 'gtk-launch is not installed'; exit 127; }
            if command -v dbus-run-session >/dev/null 2>&1; then
                nohup dbus-run-session -- gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            else
                nohup gtk-launch '$safe' >/tmp/mt-desk-app.log 2>&1 </dev/null &
            fi
            launch_pid=${'$'}!
            sleep 1
            if ! kill -0 "${'$'}launch_pid" 2>/dev/null; then
                cat /tmp/mt-desk-app.log 2>/dev/null || true
                exit 1
            fi
            echo 'Linux application launch requested: $safe'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(
        id: String,
        command: String,
        timeoutSeconds: Long = 1800,
        onOutput: (String) -> Unit = {}
    ): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"

        // Android-side root script: arguments are passed separately to preserve shell quoting.
        val inner = """
            set -eu
            BB="${'$'}1"
            R="${'$'}2"
            CMD="${'$'}3"
            HOST_SOCKET_DIR="${'$'}4"

            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
            test -S "${'$'}HOST_SOCKET_DIR/X0" || { echo "Host X11 socket is not a Unix socket: ${'$'}HOST_SOCKET_DIR/X0"; exit 125; }

            mkdir -p "${'$'}R/dev" "${'$'}R/proc" "${'$'}R/sys" "${'$'}R/run" "${'$'}R/tmp"
            "${'$'}BB" mount -t tmpfs -o mode=755,nosuid tmpfs "${'$'}R/dev"
            for spec in "null 1 3" "zero 1 5" "full 1 7" "random 1 8" "urandom 1 9" "tty 5 0"; do
                set -- ${'$'}spec
                "${'$'}BB" mknod "${'$'}R/dev/${'$'}1" c "${'$'}2" "${'$'}3"
                chmod 666 "${'$'}R/dev/${'$'}1"
                "${'$'}BB" mount --bind "/dev/${'$'}1" "${'$'}R/dev/${'$'}1"
            done

            mkdir -p "${'$'}R/dev/pts" "${'$'}R/dev/shm"
            "${'$'}BB" mount -t devpts -o newinstance,ptmxmode=0666,mode=0620 devpts "${'$'}R/dev/pts"
            ln -sf pts/ptmx "${'$'}R/dev/ptmx"
            "${'$'}BB" mount -t tmpfs -o mode=1777,nosuid,nodev tmpfs "${'$'}R/dev/shm"
            ln -sf /proc/self/fd "${'$'}R/dev/fd"
            ln -sf /proc/self/fd/0 "${'$'}R/dev/stdin"
            ln -sf /proc/self/fd/1 "${'$'}R/dev/stdout"
            ln -sf /proc/self/fd/2 "${'$'}R/dev/stderr"
            "${'$'}BB" mount -t proc proc "${'$'}R/proc"
            "${'$'}BB" mount -t sysfs sysfs "${'$'}R/sys"

            mkdir -p "${'$'}R/tmp/.X11-unix"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET_DIR" "${'$'}R/tmp/.X11-unix"
            test -S "${'$'}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }

            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()

        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=$(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote(HOST_SOCKET_DIR)}
        """.trimIndent()

        return try {
            val suPath = resolveSu()
            onOutput("Requesting root authorization through Magisk…")
            onOutput("Starting isolated Linux command for $id…")
            val process = Runtime.getRuntime().exec(arrayOf(suPath, "-c", "exec 2>&1; $script"))
            val output = StringBuilder()
            val reader = Thread {
                try {
                    process.inputStream.bufferedReader().useLines { lines ->
                        lines.forEach { line ->
                            synchronized(output) { output.append(line).append('\n') }
                            try { onOutput(line) } catch (_: Exception) { }
                        }
                    }
                } catch (_: Exception) { }
            }.apply { isDaemon = true; start() }

            if (!process.waitFor(timeoutSeconds, TimeUnit.SECONDS)) {
                process.destroy()
                if (process.isAlive) process.destroyForcibly()
                reader.join(500)
                return Pair(124, "Linux command timed out after $timeoutSeconds seconds")
            }
            reader.join(1500)
            Pair(process.exitValue(), synchronized(output) { output.toString() })
        } catch (error: Exception) {
            val message = error.message ?: error.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf(
            "/system/bin/su",
            "/system/xbin/su",
            "/sbin/su",
            "/debug_ramdisk/su",
            "/data/adb/magisk/su",
            "/data/adb/ksu/bin/su"
        )
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
