"""Started by systemd in the VM: the laptop's side of a scene, named on the kernel command line (demo=<scene>), and
the director of the phone's side.

Asks host.py for things with lines on the serial port:

    @@ RECORD / @@ STOP       keep the frames of both screens from now on / no more
    @@ CAPTION <badge>|<text> the caption from now on, the badge may be empty
    @@ CMD <line>             a line of the console under the screens: what is run, and why things happen
    @@ PHONE <request>        on the phone: start (the app), home, shade (a swipe down), locate <text>,
                              tap <text> or tap <x>,<y> (in the screen's pixels), swipe <x0>,<y0>,<x1>,<y1>,<seconds>
    @@ END
"""

import base64, hashlib, hmac, os, re, shutil, subprocess, threading, time, traceback

DEMO = "/opt/demo"
PANEL = "/opt/panel"
RUNTIME = "/run/me"
SESSION_ENV = "/tmp/session.env"
DAEMON_LOG = "/tmp/bt-handoff.log"
LAPTOP, PHONE = "Laptop", "Pixel 9"
HEADPHONES = ("4C:87:5D:1A:2B:3C", "WH-1000XM5")

args = dict(a.split("=", 1) for a in open("/proc/cmdline").read().split() if "=" in a)
SCENE, KEY = args["demo"], args["key"]

environment = {
    "XDG_RUNTIME_DIR": RUNTIME,
    "XDG_SESSION_TYPE": "wayland",
    "XDG_CURRENT_DESKTOP": "sway",
    "HOME": "/home/me",
    "USER": "me",
    "LOGNAME": "me",
    "LANG": "C.UTF-8",
    "PATH": "/usr/local/bin:/usr/bin",
    "LIBSEAT_BACKEND": "seatd",
}


def ask(*what):
    print("@@", *what, flush=True)


def caption(text, badge=""):
    ask("CAPTION", f"{badge}|{text}")


def cmd(line):
    ask("CMD", line)


def phone(request):
    ask("PHONE", request)


def as_user(command):
    return ["setpriv", "--reuid", "me", "--regid", "me", "--init-groups", *command]


def start(*command, env={}, log=None):
    return subprocess.Popen(as_user(command), env={**environment, **env},
                            stdout=open(log, "w") if log else subprocess.DEVNULL, stderr=subprocess.STDOUT)


def run(*command, env={}):
    return subprocess.run(as_user(command), env={**environment, **env}, stdout=subprocess.PIPE,
                          stderr=subprocess.STDOUT, text=True).stdout


def swaymsg(command):
    return run("swaymsg", command)


def wait_for(condition, seconds=20, what="it"):
    end = time.monotonic() + seconds
    while not condition():
        if time.monotonic() > end:
            raise RuntimeError(f"waited for {what} in vain")
        time.sleep(0.1)


DESKTOP = """
xwayland disable
output * scale 2 bg /usr/share/backgrounds/demo.png fill
font pango:Inter SemiBold 10
default_border none
default_floating_border none
seat seat0 hide_cursor 0
seat seat0 xcursor_theme Adwaita 24
focus_follows_mouse no
exec sh -c 'env > /tmp/session.env'
"""


def start_session():
    """Sway as a user would start it, in a D-Bus session of its own, with nikarh's Waybar and a few windows on other
    workspaces"""
    fonts = "/home/me/.local/share/fonts"
    os.makedirs(fonts, exist_ok=True)
    shutil.copy(f"{DEMO}/waybar/BarIcons.ttf", fonts)
    subprocess.run(["chown", "-R", "me:me", "/home/me"])
    subprocess.Popen(["seatd", "-u", "me"], stderr=subprocess.DEVNULL)
    time.sleep(0.5)
    shutil.rmtree(RUNTIME, ignore_errors=True)
    os.makedirs(RUNTIME, 0o700)
    shutil.chown(RUNTIME, "me", "me")
    open("/tmp/sway.conf", "w").write(DESKTOP)
    # The pointer in the picture: QEMU's display leaves out a cursor plane
    start("dbus-run-session", "--", "sway", "-c", "/tmp/sway.conf", env={"WLR_NO_HARDWARE_CURSORS": "1"},
          log="/tmp/sway.log")
    wait_for(lambda: os.path.exists(SESSION_ENV) and "SWAYSOCK" in open(SESSION_ENV).read(), what="sway")
    for line in open(SESSION_ENV).read().splitlines():
        name, _, value = line.partition("=")
        if name in ("WAYLAND_DISPLAY", "SWAYSOCK", "DBUS_SESSION_BUS_ADDRESS"):
            environment[name] = value
    for workspace in (3, 2):
        swaymsg(f"workspace {workspace}")
        start("foot")
        time.sleep(0.6)
    swaymsg("workspace 1")
    start("waybar", "-c", f"{DEMO}/waybar/config.jsonc", "-s", f"{DEMO}/waybar/style.css", log="/tmp/waybar.log")
    time.sleep(2)


def point(x, y, seconds=0.5):
    """The pointer moves there, eased, 60 steps a second"""
    x0, y0 = point.at
    steps = max(1, round(seconds * 60))
    for n in range(1, steps + 1):
        k = n / steps
        e = k * k * (3 - 2 * k)
        swaymsg(f"seat seat0 cursor set {round(x0 + (x - x0) * e)} {round(y0 + (y - y0) * e)}")
        time.sleep(1 / 60)
    point.at = (x, y)


point.at = (760, 470)


def click(x, y, what, seconds=0.5):
    point(x, y, seconds)
    cmd(f"click: {what}")
    time.sleep(0.12)
    swaymsg("seat seat0 cursor press button1")
    time.sleep(0.09)
    swaymsg("seat seat0 cursor release button1")


def setup(laptop_has=(), in_app=False):
    os.makedirs("/home/me/.config/bt-handoff", exist_ok=True)
    open("/home/me/.config/bt-handoff/config.toml", "w").write(
        f'name = "{LAPTOP}"\nkey = "{KEY}"\npeers = ["10.0.2.2"]\ntailscale = false\nble_scan = "never"\n')
    os.chmod("/home/me/.config/bt-handoff/config.toml", 0o600)
    subprocess.run(["chown", "-R", "me:me", "/home/me"])
    # No Bluetooth in a VM: the same devices as the phone's, connected nowhere
    subprocess.Popen(["python3", "-u", f"{DEMO}/bluez.py", *laptop_has], stdout=open("/tmp/bluez.log", "w"),
                     stderr=subprocess.STDOUT)
    wait_for(lambda: "ready" in open("/tmp/bluez.log").read(), what="the simulated BlueZ")
    start_session()
    start("quickshell", "-p", f"{DEMO}/notifications/shell.qml", env={"NOTIFICATION_RIGHT": "432"},
          log="/tmp/notifications.log")
    wait_for(lambda: "org.freedesktop.Notifications" in run("busctl", "--user", "list", "--no-pager"),
             what="the notification daemon")
    phone("start")  # the app starts its service; the scenes begin on the home screen, or in the app
    time.sleep(3)
    if not in_app:
        phone("home")
    start("bt-handoff", "daemon", env={"RUST_LOG": "bt_handoff=debug"}, log=DAEMON_LOG)
    # list asks the other hosts where everything is: not too often
    wait_for(lambda: PHONE in run("bt-handoff", "list") or time.sleep(1), 40, "the phone")
    start("quickshell", "-p", PANEL, log="/tmp/panel.log")
    time.sleep(2)


def device_name(hex_id):
    key = base64.urlsafe_b64decode(KEY + "=" * (-len(KEY) % 4))
    for mac, name in (HEADPHONES, SPEAKER):
        if hmac.new(key, b"bt-handoff device v1" + mac.encode(), hashlib.sha256).hexdigest()[:8] == hex_id:
            return name
    return hex_id


def narrate():
    """The frames of the daemon, as lines of the console: what it sent and what came"""
    hosts = {}
    with open(DAEMON_LOG, errors="replace") as log:
        log.seek(0, os.SEEK_END)
        while True:
            line = log.readline()
            if not line:
                time.sleep(0.02)
                continue
            line = re.sub(r"\x1b\[[0-9;]*m", "", line)
            if m := re.search(r"host (\w+) is (.+)$", line):
                hosts[m[1]] = m[2].strip()
            elif m := re.search(r"send (Claim|Released|Held) (\w+)$", line.strip()):
                cmd(f"{LAPTOP} → {m[1].lower():9} {device_name(m[2])}")
            elif m := re.search(r"received (Claim|Released|Held) (\w+) from (\w+)", line):
                cmd(f"{LAPTOP} ← {m[1].lower():9} {device_name(m[2])}   from {hosts.get(m[3], PHONE)}")


def scene_handoff():
    setup()
    threading.Thread(target=narrate, daemon=True).start()
    time.sleep(1)
    ask("RECORD")
    caption("Headphones play on the phone")
    time.sleep(1.4)
    caption("Connect on the laptop takes them")
    click(*BAR_BLUETOOTH, "Bluetooth in the bar")
    time.sleep(1.0)
    click(*ROW, f"Connect {HEADPHONES[1]}")
    time.sleep(3.4)
    caption("The phone takes them back from its notification")
    cmd("swipe: the notifications (phone)")
    phone("shade")
    time.sleep(1.4)
    cmd("tap: Bluetooth handoff (phone)")
    phone(f"tap {PHONE_NOTIFICATION}")
    time.sleep(1.2)
    cmd(f"tap: {HEADPHONES[1]} (phone)")
    phone(f"tap {PHONE_ROW}")
    time.sleep(3.6)
    ask("STOP")


def scene_app():
    """The app on its own: the devices and where each is, a move, the settings, the household's code"""
    setup(laptop_has=[SPEAKER[0]], in_app=True)
    threading.Thread(target=narrate, daemon=True).start()
    time.sleep(1)
    ask("RECORD")
    caption("Your devices, and where each one is")
    time.sleep(1.6)
    cmd(f"tap: {SPEAKER[1]}")
    phone(f"tap {APP_SPEAKER}")
    time.sleep(2.6)
    caption("Settings: this phone, the household, the network")
    cmd("tap: Settings")
    phone(f"tap {APP_SETTINGS}")
    time.sleep(1.6)
    cmd("swipe: up")
    phone("swipe 540,1900,540,700,0.5")
    time.sleep(1.6)
    caption("A new phone joins by scanning a code")
    cmd("tap: Show the key as a code")
    phone(f"tap {SETTINGS_SHOW_CODE}")
    time.sleep(2.4)
    ask("STOP")


SPEAKER = ("F8:5C:7D:4E:5F:60", "JBL Flip 6")
# In the app, at its text size (density 480): the speaker's row, Settings, and the household's code in the settings,
# scrolled. Where `tap <text>` found them
APP_SPEAKER, APP_SETTINGS, SETTINGS_SHOW_CODE = "329,642", "996,252", "481,645"
BAR_BLUETOOTH = (912, 18)  # the Bluetooth icon in Waybar, in logical pixels
ROW = (850, 254)  # the headphones' row in the panel
# On the phone, in its screen's pixels: the app's notification in the shade, under the one saying the headphones moved,
# and the headphones' row in the picker. Where `tap <text>` found them (host.py prints it)
PHONE_NOTIFICATION = "435,1498"
PHONE_ROW = "460,1455"
try:
    {"handoff": scene_handoff, "app": scene_app}[SCENE]()
except Exception:
    traceback.print_exc()
    print("FAILED", flush=True)
print("--- bt-handoff list", run("bt-handoff", "list"), sep="\n", flush=True)
if os.path.exists(DAEMON_LOG):
    print("--- the daemon's first lines", "".join(open(DAEMON_LOG, errors="replace").readlines()[:30]), sep="\n", flush=True)
for log in ("/tmp/bt-handoff.log", "/tmp/panel.log", "/tmp/waybar.log", "/tmp/notifications.log", "/tmp/bluez.log", "/tmp/sway.log"):
    if os.path.exists(log):
        print(f"--- {log}", flush=True)
        print("".join(open(log, errors="replace").readlines()[-25:]), flush=True)
ask("END")
subprocess.run(["systemctl", "poweroff"])
