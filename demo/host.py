"""The outside of the VM and the phone: films both screens, links their networks, and does on the phone what the scene
asks for.

host.py <vm dir> <work dir> <width> <height>

The laptop's screen is what the VM's monitor shows, over VNC; the phone's comes from the emulator's gRPC stream. Frames
go to <work>/laptop/ and <work>/phone/ as raw pixels, with their times in <work>/<screen>.times; what the scene asked
for (see guest/main.py), and where the phone was touched, go to <work>/events.json. Times are in seconds from
@@ RECORD.

The network: the VM and the emulator each sit behind their own NAT, where the other end is 10.0.2.2. Both send their
frames to 10.0.2.2:47417, which is a hub here that hands every datagram to both (the VM's port 47417 is forwarded from
47502, the phone's from 47501). Each ignores its own frames, as on a real network. The phone gets 10.0.2.2 as a host
it has heard from before (container.sh): what the emulator forwards to it comes from 127.0.0.1.
"""

import json, os, re, select, socket, struct, subprocess, sys, threading, time
import xml.etree.ElementTree as ET

DIR, WORK = sys.argv[1], sys.argv[2]
SIZE = int(sys.argv[3]), int(sys.argv[4])
ADB = ["/sdk/platform-tools/adb", "-s", "emulator-5554"]
PHONE_WIDTH = 720  # of the phone's frames; the screen is 1080 wide

recording = threading.Event()
stopped = threading.Event()
start = 0.0
events = []
screens = []


def connect(name):
    s = socket.socket(socket.AF_UNIX)
    for _ in range(600):
        try:
            s.connect(f"{DIR}/{name}")
            return s
        except OSError:
            time.sleep(0.05)
    sys.exit(f"The VM didn't start: {open(DIR + '/qemu').read()}")


class Screen:
    def __init__(self, name):
        self.folder = f"{WORK}/{name}"
        os.makedirs(self.folder, exist_ok=True)
        self.times = open(f"{WORK}/{name}.times", "w")
        self.count, self.last = 0, None
        self.lock = threading.Lock()
        screens.append(self)

    def frame(self, pixels, width, height, mode):
        """A new picture: kept if recording, else remembered as what the recording starts with"""
        now = time.monotonic()
        with self.lock:
            if not recording.is_set():
                self.last = (bytes(pixels), width, height, mode)
                return
        self.flush()
        with self.lock:
            self.write(now - start, bytes(pixels), width, height, mode)

    def flush(self):
        """What was on the screen when the recording started"""
        with self.lock:
            if recording.is_set() and self.last:
                self.write(0.0, *self.last)
                self.last = None

    def write(self, t, pixels, width, height, mode):
        with open(f"{self.folder}/{self.count:05d}.raw", "wb") as f:
            f.write(pixels)
        self.times.write(f"{t:.4f} {width} {height} {mode}\n")
        self.times.flush()
        self.count += 1


def film_laptop():
    """VNC, with only as much of the protocol as it takes to read pixels"""
    s = connect("vnc0")
    screen = Screen("laptop")

    def read(n):
        data = bytearray()
        while len(data) < n:
            chunk = s.recv(min(n - len(data), 1 << 22))
            if not chunk:
                raise EOFError
            data += chunk
        return bytes(data)

    def request(incremental):
        s.sendall(struct.pack(">BBHHHH", 3, incremental, 0, 0, width, height))

    read(12)
    s.sendall(b"RFB 003.008\n")
    read(read(1)[0])
    s.sendall(b"\1")  # no password
    read(4)
    s.sendall(b"\1")
    hello = read(24)
    width, height = struct.unpack(">HH", hello[:4])
    read(struct.unpack(">I", hello[20:])[0])
    s.sendall(b"\0\0\0\0" + struct.pack(">BBBBHHHBBB3x", 32, 24, 0, 1, 255, 255, 255, 16, 8, 0))
    s.sendall(struct.pack(">BxHiii", 2, 3, 0, -223, -308))  # raw pixels, and tell me when the size changes
    # A size for the screen: QEMU connects a monitor of the VM only once a display asks for one
    s.sendall(struct.pack(">BxHHBxIHHHHI", 251, *SIZE, 1, 0, 0, 0, *SIZE, 0))
    pixels = bytearray(width * height * 4)
    request(0)
    while not stopped.is_set():
        if not select.select([s], [], [], 0.02)[0]:
            screen.flush()
            continue
        kind = read(1)[0]
        if kind == 2:  # bell
            continue
        if kind == 3:  # clipboard
            read(3)
            read(struct.unpack(">I", read(4))[0])
            continue
        if kind != 0:
            raise RuntimeError(f"unknown VNC message {kind}")
        resized = False
        for _ in range(struct.unpack(">xH", read(3))[0]):
            x, y, w, h, encoding = struct.unpack(">HHHHi", read(12))
            if encoding == -308:  # the answer to the size: the screens, which aren't needed
                screens = read(4)[0]
                read(16 * screens)
                if w and h and (w, h) != (width, height):
                    width, height, resized = w, h, True
                    pixels = bytearray(width * height * 4)
                continue
            if encoding == -223:
                width, height, resized = w, h, True
                pixels = bytearray(width * height * 4)
                continue
            data = read(w * h * 4)
            if x == 0 and w == width:
                pixels[y * width * 4 : (y + h) * width * 4] = data
            else:
                for row in range(h):
                    at = ((y + row) * width + x) * 4
                    pixels[at : at + w * 4] = data[row * w * 4 : (row + 1) * w * 4]
        request(0 if resized else 1)
        screen.frame(pixels, width, height, "BGRX")


def film_phone():
    """The emulator's own stream of its screen: a picture whenever it changes"""
    import grpc

    sys.path.insert(0, "/tmp/grpc")
    os.makedirs("/tmp/grpc", exist_ok=True)
    from grpc_tools import protoc

    protoc.main(["protoc", "-I/sdk/emulator/lib", f"-I{os.path.dirname(protoc.__file__)}/_proto",
                 "--python_out=/tmp/grpc", "--grpc_python_out=/tmp/grpc", "/sdk/emulator/lib/emulator_controller.proto"])
    import emulator_controller_pb2 as pb, emulator_controller_pb2_grpc as rpc

    screen = Screen("phone")
    channel = grpc.insecure_channel("localhost:8554", options=[("grpc.max_receive_message_length", 32 << 20)])
    stub = rpc.EmulatorControllerStub(channel)
    fmt = pb.ImageFormat(format=pb.ImageFormat.RGB888, width=PHONE_WIDTH, height=PHONE_WIDTH * 2400 // 1080)
    for image in stub.streamScreenshot(fmt):
        if stopped.is_set():
            break
        screen.frame(image.image, image.format.width, image.format.height, "RGB")
    screen.flush()


def hub():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.bind(("127.0.0.1", 47417))
    ends = [("127.0.0.1", 47501), ("127.0.0.1", 47502)]  # the phone, the laptop
    heard = set()
    while True:
        data, source = s.recvfrom(2048)
        if source not in heard:
            heard.add(source)
            print(f"    hub: frames from {source[0]}:{source[1]}", flush=True)
        for end in ends:
            s.sendto(data, end)


def adb(*args):
    return subprocess.run([*ADB, *args], capture_output=True, text=True).stdout


located = {}


def locate(text):
    """Where on the phone's screen the row showing this text is, from the accessibility tree"""
    adb("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    tree = ET.fromstring(adb("shell", "cat", "/sdcard/ui.xml"))
    for node in tree.iter("node"):
        if text in (node.get("text"), node.get("content-desc")):
            x0, y0, x1, y1 = map(int, re.findall(r"\d+", node.get("bounds")))
            located[text] = ((x0 + x1) // 2, (y0 + y1) // 2)
            return
    print(f"    not on the phone's screen: {text}", flush=True)


PHONE_SCREEN = (1080, 2400)
SWIPE = (540, 10, 540, 1600, 0.4)  # the notifications pulled down: from, to, seconds


def touched(kind, *where):
    """Where a finger touched the phone, for compose.py to draw it: fractions of the screen, when it ended"""
    if recording.is_set():
        w, h = PHONE_SCREEN
        xy = [v / (w if n % 2 == 0 else h) for n, v in enumerate(where[:4])]
        events.append({"t": time.monotonic() - start, "what": kind, "arg": " ".join(f"{v:.4f}" for v in [*xy, *where[4:]])})


def on_phone(arg):
    what, _, rest = arg.partition(" ")
    if what == "locate":
        locate(rest)
    elif what == "tap":
        if m := re.fullmatch(r"(\d+),(\d+)", rest):  # a place on the screen
            x, y = int(m[1]), int(m[2])
        else:  # the text there, found in the accessibility tree: 2 to 3 seconds
            if rest not in located:
                locate(rest)
            if rest not in located:
                return
            x, y = located.pop(rest)
            print(f"    {rest} is at {x},{y}", flush=True)
        adb("shell", "input", "tap", str(x), str(y))
        touched("TAP", x, y)
    elif what in ("shade", "swipe"):  # the notifications pulled down, or a swipe x0,y0,x1,y1,seconds
        x0, y0, x1, y1, seconds = SWIPE if what == "shade" else map(float, rest.split(","))
        adb("shell", "input", "swipe", *(str(round(v)) for v in (x0, y0, x1, y1, seconds * 1000)))
        touched("SWIPE", x0, y0, x1, y1, seconds)
    elif what == "home":
        adb("shell", "input", "keyevent", "KEYCODE_HOME")
    elif what == "start":
        adb("shell", "am", "start", "-W", "-n", "dev.nikarh.bthandoff/.ui.MainActivity")
    else:
        print(f"    unknown phone request: {arg}", flush=True)


def thread(f, *args):
    def run():
        try:
            f(*args)
        except EOFError:
            pass
        except Exception:
            import traceback
            print(f"{f.__name__}:", traceback.format_exc(), flush=True)
    threading.Thread(target=run, daemon=True).start()


monitor = connect("monitor")
thread(hub)
thread(film_laptop)
thread(film_phone)

position, rest, finished, failed = 0, "", False, False
deadline = time.time() + 280
while not finished and time.time() < deadline:
    with open(DIR + "/serial", errors="replace") as f:
        f.seek(position)
        rest += f.read()
        position = f.tell()
    *lines, rest = rest.split("\n")
    for line in lines:
        line = re.sub(r"\x1b\[[0-9;]*m", "", line).rstrip()
        request = re.search(r"@@ (\w+) ?(.*)", line)
        if not request:
            if line.strip():
                print("   ", line, flush=True)
            failed |= line == "FAILED"
            continue
        what, arg = request[1], request[2]
        t = time.monotonic() - start if recording.is_set() else 0.0
        if what == "RECORD":
            start = time.monotonic()
            recording.set()
            for screen in screens:
                screen.flush()
        elif what == "STOP":
            events.append({"t": t, "what": "STOP", "arg": ""})
            time.sleep(0.2)
            stopped.set()
        elif what == "PHONE":
            thread(on_phone, arg)
        elif what == "END":
            finished = True
        else:
            events.append({"t": t, "what": what, "arg": arg})
    time.sleep(0.003)

json.dump(events, open(f"{WORK}/events.json", "w"), indent=1)
if not finished or failed:
    print(open(DIR + "/serial", errors="replace").read()[-3000:] if not finished else "", flush=True)
    sys.exit(1)
