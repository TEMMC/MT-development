package com.mt.gnome

import java.io.File
import java.util.concurrent.TimeUnit

/** Runs Linux commands in an isolated mount namespace. Display variables require live sockets. */
internal object LinuxDistroLauncher {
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
            echo 'Linux application launch requested'
        """.trimIndent()
        return runCommand(id, command, 45)
    }

    fun runCommand(id: String, command: String, timeoutSeconds: Long = 1800, onOutput: (String) -> Unit = {}): Pair<Int, String> {
        val rootPath = root(id)
        val bbPath = "/data/adb/magisk/busybox"
        val inner = """
            set -eu
            BB="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            mkdir -p "${'
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}1"; R="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}2"; CMD="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}3"; HOST_SOCKET_DIR="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}4"
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}R/tmp/.X11-unix"
            "${'
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}1"; R="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}2"; CMD="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}3"; HOST_SOCKET_DIR="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}4"
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}BB" mount --bind "${'
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}1"; R="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}2"; CMD="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}3"; HOST_SOCKET_DIR="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}4"
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}HOST_SOCKET_DIR" "${'
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}1"; R="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}2"; CMD="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}3"; HOST_SOCKET_DIR="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}4"
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}R/tmp/.X11-unix"
            test -S "${'
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}1"; R="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}2"; CMD="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}3"; HOST_SOCKET_DIR="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}4"
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}R/tmp/.X11-unix/X0" || { echo "X11 socket did not appear inside Linux rootfs"; exit 125; }
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}1"; R="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}2"; CMD="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}3"; HOST_SOCKET_DIR="${'
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
}4"
            "${'$'}BB" mount --make-rprivate /
            test -x "${'$'}R/bin/sh" || { echo "Linux rootfs is missing /bin/sh: ${'$'}R"; exit 127; }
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
            rm -f "${'$'}R/tmp/.X11-unix/X0"
            : > "${'$'}R/tmp/.X11-unix/X0"
            "${'$'}BB" mount --bind "${'$'}HOST_SOCKET" "${'$'}R/tmp/.X11-unix/X0"
            exec chroot "${'$'}R" /bin/sh -c 'export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin; export HOME=/root USER=root LOGNAME=root DISPLAY=:0; unset WAYLAND_DISPLAY; exec /bin/sh -c "${'$'}1"' _ "${'$'}CMD"
        """.trimIndent()
        val script = """
            PATH=/system/bin:/system/xbin:/sbin:/data/adb/magisk:/vendor/bin:/product/bin:${'$'}PATH
            export PATH
            BB='$bbPath'
            if [ ! -x "${'$'}BB" ]; then BB=${'$'}(command -v busybox) || exit 126; fi
            exec unshare -m /system/bin/sh -c ${quote(inner)} _ "${'$'}BB" ${quote(rootPath)} ${quote(command)} ${quote("/data/user/0/com.mt.desktop/files/tmp/.X11-unix/X0")}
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
        } catch (e: Exception) {
            val message = e.message ?: e.toString()
            try { onOutput("ROOT / LAUNCH ERROR: $message") } catch (_: Exception) { }
            Pair(126, message)
        }
    }

    private fun resolveSu(): String {
        val candidates = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/data/adb/magisk/su", "/data/adb/ksu/bin/su")
        return candidates.firstOrNull { File(it).canExecute() } ?: "su"
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}
