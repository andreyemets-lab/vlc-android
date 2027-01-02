#!/usr/bin/env python3
"""Runs the application on an Android TV emulator, the way a person with a remote and a phone would."""
import functools, hashlib, html, http.server, json, os, random, re, shutil, socketserver, subprocess, sys, threading, time, urllib.parse
import datetime
import xml.etree.ElementTree as ET

PKG = "io.github.andreyemets_lab.player"
OUT = os.path.abspath(sys.argv[2])
APK = sys.argv[1]
MEDIA = os.path.join(OUT, "..", "media")
os.makedirs(OUT, exist_ok=True); os.makedirs(MEDIA, exist_ok=True)
log_file = open(os.path.join(OUT, "log.txt"), "w", encoding="utf-8")
failures = []
count = 0

def log(*a):
    line = time.strftime("%H:%M:%S ") + " ".join(str(x) for x in a)
    print(line, flush=True); log_file.write(line + "\n"); log_file.flush()

def check(name, ok, detail=""):
    log("ok   " if ok else "FAIL ", name, detail if not ok else "")
    if not ok: failures.append(name)
    return ok

def run(*cmd, timeout=60, binary=False):
    try:
        r = subprocess.run(cmd, capture_output=True, timeout=timeout)
        return r.stdout if binary else (r.stdout + r.stderr).decode("utf-8", "replace")
    except subprocess.TimeoutExpired:
        log("timeout", cmd); return b"" if binary else ""

def sh(cmd, timeout=60): return run("adb", "shell", cmd, timeout=timeout)

def key(*names, wait=0.8):
    for n in names:
        sh(f"input keyevent KEYCODE_{n}"); time.sleep(wait)

def screenshot():
    raw = os.path.join(MEDIA, "last.png")
    open(raw, "wb").write(run("adb", "exec-out", "screencap", "-p", binary=True))
    return raw

def frame():
    """To know if something moves on the screen"""
    return hashlib.md5(open(screenshot(), "rb").read()).hexdigest()

def shot(name):
    global count
    count += 1
    raw = screenshot()
    small = os.path.join(OUT, f"{count:02d}-{name}.jpg")
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", raw, "-vf", "scale=960:-1", "-q:v", "5", small])
    log("shot", os.path.basename(small))
    return raw

named = set()
def nodes():
    for _ in range(3):
        sh("rm -f /sdcard/ui.xml"); sh("uiautomator dump /sdcard/ui.xml", timeout=40)
        x = sh("cat /sdcard/ui.xml")
        if "<hierarchy" in x:
            try: found = list(ET.fromstring(x[x.index("<?xml"):] if "<?xml" in x else x).iter("node"))
            except ET.ParseError: found = None
            if found is not None:
                named.update(t for n in found if n.get("package") == PKG for t in (n.get("text"), n.get("content-desc")) if t and "VLC" in t)
                return found
        time.sleep(1)
    return []

def texts(ns=None): return [n.get("text") or n.get("content-desc") for n in (nodes() if ns is None else ns) if n.get("text") or n.get("content-desc")]

def focused():
    for n in nodes():
        if n.get("focused") == "true":
            return " | ".join(t for t in texts(list(n.iter("node")))) or n.get("class")
    return None

def wait_text(text, timeout=30):
    end = time.time() + timeout
    while time.time() < end:
        t = texts()
        if any(text in x for x in t): return t
        time.sleep(1)
    return None

def top(): 
    m = re.findall(r"(?:mResumedActivity|topResumedActivity|ResumedActivity)[=:]\s*ActivityRecord\{\S+ \S+ (\S+)", sh("dumpsys activity activities"))
    return m[0] if m else "?"

def at_home(): return re.search("tvlauncher|leanbacklauncher", top()) is not None

def window():
    """What receives the keys"""
    return " ".join(re.findall(r"(mCurrentFocus=\S+ \S+ [^}\s]+|mFocusedApp=\S+ \S+ \S+)", sh("dumpsys window displays | grep -E 'mCurrentFocus|mFocusedApp'"))).replace(PKG, "")

def session():
    # The old versions only tell the number of the state
    names = {"1": "STOPPED(1)", "2": "PAUSED(2)", "3": "PLAYING(3)"}
    d = re.sub(r"PlaybackState \{state=(\d+),", lambda m: "PlaybackState {state=" + names.get(m.group(1), m.group(1)) + ",", sh("dumpsys media_session"))
    part = d.split(PKG, 1)
    state = re.search(r"package=" + re.escape(PKG) + r".*?state=PlaybackState \{state=(\w+)(?:\((\d+)\))?, position=(\d+)", d, re.S)
    desc = re.search(r"package=" + re.escape(PKG) + r".*?description=([^\n]*)", d, re.S)
    return (state.group(0)[-60:].replace("\n", " ") if state else None, desc.group(1) if desc else None)

def playing(): 
    s, d = session()
    return bool(s and re.search(r"state=(PLAYING|3)", s)), d, s

def wait_playing(title=None, timeout=30):
    end = time.time() + timeout
    while time.time() < end:
        p, d, _ = playing()
        if p and (title is None or (d and title in d)): return True
        time.sleep(1)
    return False

# --- content served to the emulator -------------------------------------------------
def make_media():
    def ff(*a): subprocess.run(["ffmpeg", "-y", "-loglevel", "error", *a], check=True)
    enc = ["-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "25", "-c:a", "aac"]
    ff("-f", "lavfi", "-i", "testsrc2=s=640x360:r=25", "-f", "lavfi", "-i", "sine=440", "-t", "900", *enc, "-b:v", "500k", os.path.join(MEDIA, "one.ts"))
    ff("-f", "lavfi", "-i", "smptehdbars=s=640x360:r=25", "-f", "lavfi", "-i", "sine=880", "-t", "900", *enc, "-b:v", "300k", os.path.join(MEDIA, "two.ts"))
    ff("-f", "lavfi", "-i", "testsrc=s=640x360:r=25", "-f", "lavfi", "-i", "sine=300", "-t", "12", *enc, os.path.join(MEDIA, "loop.mp4"))
    ff("-f", "lavfi", "-i", "color=c=orange:s=200x120", "-frames:v", "1", os.path.join(MEDIA, "logo.png"))
    root = "http://10.0.2.2:8000"
    lines = [f'#EXTM3U url-tvg="{root}/guide.xml"',
             f'#EXTINF:-1 tvg-id="one" tvg-logo="{root}/logo.png" group-title="Загальні",Перший канал', "#EXTVLCOPT:http-user-agent=TestAgent/1.0", f"{root}/one.ts",
             f'#EXTINF:-1 tvg-id="two" tvg-logo="{root}/missing.png" group-title="Загальні",Другий канал HD', f"{root}/two.ts",
             f'#EXTINF:-1 group-title="Новини",Новини без програми', f"{root}/one.ts?copy=1"]
    for i in range(4, 40): lines += [f'#EXTINF:-1 group-title="{"Кіно" if i % 2 else "Спорт"}",Канал {i}', f"{root}/two.ts?n={i}"]
    for name, file in (("Короткий канал", "short.ts"), ("Мертвий канал", "dead.ts"), ("Вкладений канал", "nested.m3u")): lines += [f'#EXTINF:-1 group-title="Перевірка",{name}', f"{root}/{file}"]
    lines += ['#EXTINF:-1 group-title="Перевірка",Канал RTSP', "rtsp://10.0.2.2:8600/live"]
    open(os.path.join(MEDIA, "list.m3u"), "w", encoding="utf-8").write("\n".join(lines) + "\n")
    open(os.path.join(MEDIA, "list2.m3u"), "w", encoding="utf-8").write(f'#EXTM3U\n#EXTINF:-1 group-title="Додатковий",Канал другого списку\n{root}/two.ts?second\n')
    login = "username=SecretUser&password=SecretPass"
    open(os.path.join(MEDIA, "secret.m3u"), "w", encoding="utf-8").write(f'#EXTM3U\n#EXTINF:-1 group-title="З паролем",Канал з паролем\n{root}/two.ts?{login}\n#EXTINF:-1 group-title="З паролем",Мертвий канал з паролем\n{root}/live/SecretUser/SecretPass/77.ts\n')
    now = datetime.datetime.now(datetime.timezone.utc)
    f = lambda m: (now + datetime.timedelta(minutes=m)).strftime("%Y%m%d%H%M%S +0000")
    epg = "<?xml version='1.0' encoding='UTF-8'?><!DOCTYPE tv SYSTEM 'xmltv.dtd'><tv>"
    for ch, a, b in (("one", "Ранкові новини", "Документальний фільм"), ("two", "Мультфільми", "Прогноз погоди")):
        epg += f'<programme start="{f(-90)}" stop="{f(90)}" channel="{ch}"><title>{a}</title></programme><programme start="{f(90)}" stop="{f(200)}" channel="{ch}"><title>{b}</title></programme>'
        # The rest of the day, and more than what is kept
        for i in range(28): epg += f'<programme start="{f(200 + 60 * i)}" stop="{f(260 + 60 * i)}" channel="{ch}"><title>{"Дуже довга назва передачі, яка не вміщується у два рядки, але її видно цілком, коли на ній фокус" if i == 1 else f"Передача {i + 1}"}</title></programme>'
    open(os.path.join(MEDIA, "guide.xml"), "w", encoding="utf-8").write(epg + "</tv>")

HLS = os.path.join(MEDIA, "hls")
def make_hls():
    """Only for the tests which need it"""
    os.makedirs(HLS, exist_ok=True)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", os.path.join(MEDIA, "one.ts"), "-c", "copy", "-f", "hls", "-hls_time", "2", "-hls_list_size", "0", "-hls_segment_filename", os.path.join(HLS, "%04d.ts"), os.path.join(MEDIA, "files.m3u8")], check=True)
    lines = ["#EXTM3U"]
    for i in range(1, 9): lines += [f'#EXTINF:-1 group-title="HLS",Канал HLS {i}', f"http://10.0.2.2:8000/hls/{i}.m3u8"]
    open(os.path.join(MEDIA, "hls.m3u"), "w", encoding="utf-8").write("\n".join(lines) + "\n")

agents = {}
hits = {}
last = {}
hls_down = False
def request(path, agent):
    agents.setdefault(path, set()).add(agent); last[path] = agent

class Rtsp(socketserver.StreamRequestHandler):
    """Only listens to the name of the player"""
    def handle(self):
        for line in iter(self.rfile.readline, b"\r\n"):
            if not line: break
            if line.lower().startswith(b"user-agent:"): request("rtsp", line.split(b":", 1)[1].decode(errors="replace").strip())

class Handler(http.server.SimpleHTTPRequestHandler):
    def __init__(self, *a, **k): super().__init__(*a, directory=MEDIA, **k)
    def do_GET(self):
        request(self.path, self.headers.get("User-Agent"))
        if self.path not in hits: log("request", self.path, dict(self.headers.items()))
        hits[self.path] = hits.get(self.path, 0) + 1
        path = self.path.split("?")[0]
        if path == "/dead.ts": self.send_error(404); return
        if path == "/short.ts": self.reply("video/mp2t", open(os.path.join(MEDIA, "one.ts"), "rb").read(188 * 3200)); return
        if path == "/nested.m3u": self.reply("audio/x-mpegurl", b"#EXTM3U\n#EXTINF:-1,inner title\nhttp://10.0.2.2:8000/one.ts?nested\n"); return
        if path.startswith("/hls/"):
            if hls_down: self.send_error(503)
            else: self.hls(path)
            return
        try: super().do_GET()
        except (BrokenPipeError, ConnectionResetError): pass
    def hls(self, path):
        """A live channel made of small files, as most of the channels of the providers: /hls/5.m3u8, then /hls/<number>.ts"""
        count = len(os.listdir(HLS)); m = re.match(r"/hls/(\d+)\.(m3u8|ts)$", path)
        def reply(kind, data): self.reply(kind, data, ("Content-Length", str(len(data))))
        if m.group(2) == "ts": reply("video/mp2t", open(os.path.join(HLS, f"{int(m.group(1)) % count:04d}.ts"), "rb").read()); return
        first = int(time.time() / 2) - 5
        lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:2", f"#EXT-X-MEDIA-SEQUENCE:{first}"]
        for i in range(first, first + 5): lines += (["#EXT-X-DISCONTINUITY"] if i % count == 0 else []) + ["#EXTINF:2.0,", f"{i}.ts"]
        reply("application/vnd.apple.mpegurl", ("\n".join(lines) + "\n").encode())
    def reply(self, kind, data, *headers):
        self.send_response(200); self.send_header("Content-Type", kind); self.send_header("Connection", "close")
        for name, value in headers: self.send_header(name, value)
        self.end_headers()
        try: self.wfile.write(data)
        except (BrokenPipeError, ConnectionResetError): pass
    def log_message(self, *a): pass

# --- phone ---------------------------------------------------------------------------
class Phone:
    """Browser of a phone: curl negotiates HTTP/2 the same way"""
    n = 0
    def __init__(self):
        Phone.n += 1
        self.jar = os.path.join(MEDIA, f"jar{Phone.n}"); self.headers = ""; self.version = None
    def open(self, url, data=None, *options):
        out, head = os.path.join(MEDIA, "page"), os.path.join(MEDIA, "head")
        for f in (out, head): open(f, "w").close()
        cmd = ["curl", "-sSk", "-L", "--max-time", "30", "--compressed", "-c", self.jar, "-b", self.jar, "-o", out, "-D", head, "-w", "%{http_code} %{http_version}", *options]
        if data is not None: cmd += ["-d", urllib.parse.urlencode(data)]
        r = run(*cmd, url)
        self.headers = open(head, encoding="utf-8", errors="replace").read()
        m = re.search(r"(\d{3}) (\S+)$", r.strip())
        self.version = m.group(2) if m else None
        return (int(m.group(1)) if m else 0), open(out, encoding="utf-8", errors="replace").read() or r

fatal = []
def save_log(name):
    """Messages of the application during a step"""
    text = run("adb", "logcat", "-d", "-v", "threadtime", timeout=120); sh("logcat -c")
    pids = set(re.findall(r"Start proc (\d+):" + re.escape(PKG), text)) | set(sh("pidof " + PKG).split()) | known; known.update(pids)
    mine = [l for l in text.splitlines() if (len(l.split()) > 4 and l.split()[2] in pids and not re.search(r" D VLC +:| V ", l)) or "AndroidRuntime" in l or PKG in l]
    os.makedirs(os.path.join(OUT, "..", "logs"), exist_ok=True)
    open(os.path.join(OUT, "..", "logs", f"{len(os.listdir(os.path.join(OUT, '..', 'logs'))) + 1:02d}-{name}.txt"), "w", encoding="utf-8").write("\n".join(mine)[-300000:])
    for m in re.finditer(r"FATAL EXCEPTION.*?(?=\n\S+ \S+ +\d+ +\d+ [^E])", text, re.S):
        if PKG in m.group(0): fatal.append(m.group(0)); check("no crash in " + name, False, m.group(0)[:5000])
    if "ANR in " + PKG in text: check("no freeze in " + name, False); save_freezes(name)
    # Everything the device has said, when something has failed
    if len(failures) > saved[0]: open(os.path.join(OUT, "..", "logs", f"all-{name}.txt"), "w", encoding="utf-8").write(text[-5000000:])
    saved[0] = len(failures)
    for m in re.findall(r" I TvDecoder: (.*)", text): decoder[m.strip()] = decoder.get(m.strip(), 0) + 1
known = set()
decoder = {}
saved = [0]

def save_freezes(name):
    """What each thread was doing when the application has frozen"""
    open(os.path.join(OUT, "..", "logs", f"freeze-{name}.txt"), "w", encoding="utf-8").write(run("adb", "shell", "dumpsys dropbox --print data_app_anr", timeout=120)[-3000000:])

def step(f):
    @functools.wraps(f)
    def g(*a):
        log("=====", f.__name__)
        try: return f(*a)
        except Exception as e:
            check(f.__name__ + " finished", False, repr(e)); shot("error-" + f.__name__)
        finally: save_log(f.__name__)
    return g

TABS = ["Канали", "Відео", "Аудіо", "Огляд", "Списки відтворення", "Більше"]
def tabs_shown(ns=None): return "Підключити телефон" in texts(ns)

def focused_tab():
    """The main tabs have an icon, the ones below them don't"""
    f = (focused() or "").split(" | ")
    return f[1] if len(f) == 2 and f[0] == "Очистити" and f[1] in TABS else None

def open_tab(name):
    """Goes to a tab with the remote"""
    for i in range(5):
        f = focused_tab()
        if f: break
        # Back shows the tabs, up goes from the tabs of the second line to the ones of the first line
        k = "DPAD_LEFT" if "Підключити телефон" in (focused() or "") else "DPAD_RIGHT" if focused() == "Пошук" else "DPAD_UP" if tabs_shown() else "BACK"
        if i > 1: log("to the tabs", i, k, "from", focused(), top().split("/")[-1], window())
        key(k, wait=1.5)
    if not f: log("not on the tabs:", focused(), texts()[:8]); return False
    d = TABS.index(name) - TABS.index(f)
    for _ in range(abs(d)): key("DPAD_RIGHT" if d > 0 else "DPAD_LEFT", wait=0.9)
    return focused_tab() == name

CONTINUE = "Продовжити"
def offered():
    """The video which can be continued on the first screen, None if there isn't any"""
    t = texts(); return t[t.index(CONTINUE) + 1] if CONTINUE in t else None

def to_channels():
    """From the tab to the channels, or to the message shown instead of them: the button of the last video can be above"""
    key("DPAD_DOWN", wait=1.2)
    if (focused() or "").startswith(CONTINUE): key("DPAD_DOWN", wait=1)

version = 0
def restart():
    run("adb", "reboot"); time.sleep(15); run("adb", "wait-for-device", timeout=180)
    for _ in range(90):
        if sh("getprop sys.boot_completed").strip() == "1": break
        time.sleep(2)

def speak_ukrainian():
    """The whole TV speaks the language of its owner. With another one for the application only, the keyboard of Android 16 keeps
    the arrows for itself in the other applications"""
    sh("settings put system system_locales uk-UA"); time.sleep(3); restart(); time.sleep(25)
    log("locale", re.findall(r"config: \S*?([a-z]{2}-r[A-Z]{2})", sh("am get-config")), top())

def prepare():
    global version
    version = int(sh("getprop ro.build.version.sdk").strip() or 0)
    if "uk" not in sh("settings get system system_locales"): speak_ukrainian()
    # The emulators of the old versions really stop during the standby, and don't answer anymore
    if version < 26:
        log(run("adb", "root").strip()); time.sleep(5); run("adb", "wait-for-device", timeout=60)
        log("kept awake", sh("echo tv_test > /sys/power/wake_lock; cat /sys/power/wake_lock").strip())

def installed():
    check("installed", PKG in sh("pm list packages " + PKG))
    log("processor", sh("getprop ro.product.cpu.abilist").strip(), "version", re.findall(r"primaryCpuAbi=(\S+)", sh("dumpsys package " + PKG))[:1], "Android", sh("getprop ro.build.version.release").strip())
    sh("settings put system screen_off_timeout 1800000; settings put secure sleep_timeout -1; logcat -G 16M; logcat -c")

@step
def install():
    """Without any permission, as on a real TV"""
    prepare(); log(run("adb", "install", "-r", APK, timeout=300).strip()); installed()

@step
def install_with_files():
    """With the access to the files from the start. Only on demand, instead of install"""
    prepare(); log(run("adb", "install", "-g", "-r", APK, timeout=300).strip()); installed()
    sh(f"appops set --uid {PKG} MANAGE_EXTERNAL_STORAGE allow")

def install_from_file(apk):
    """As a person does it: the window of the system, opened from a file"""
    log(run("adb", "push", apk, "/sdcard/Download/player.apk", timeout=300).strip()[-200:]); sh("settings put secure install_non_market_apps 1; logcat -c")
    log(sh("am start -a android.intent.action.VIEW -d file:///sdcard/Download/player.apk -t application/vnd.android.package-archive").strip()); time.sleep(8); shot("installer")
    for _ in range(40):
        t = texts(); f = focused() or ""; log(top(), "|", f, "|", t[:12])
        if any(re.search("installed|встановлено", x, re.I) for x in t): break
        if re.search("^(install|next|встановити|далі)$", f, re.I): key("DPAD_CENTER", wait=4)
        elif any(re.search("installing|встановлення", x, re.I) for x in t): time.sleep(4)
        else: key("DPAD_RIGHT" if _ % 2 else "DPAD_DOWN", wait=1)
    shot("installer-end"); log(sh("logcat -d -v time " + INSTALLER)[-4000:])
    check("the window of the system installs it", PKG in sh("pm list packages " + PKG), texts()); key("HOME", wait=2); run("adb", "uninstall", PKG); sh("rm -f /sdcard/Download/player.apk")

INSTALLER = "PackageManager:D PackageInstaller:D PackageInstallerSession:D PackageParser:D InstallAppProgress:D NativeLibraryHelper:D ApkSignatureSchemeV2Verifier:D installd:D dex2oat:W art:W System.err:W *:S"

@step
def install_for_tv():
    """The APK of the TVs, given by [old: 123], on an emulator which can't run it: the system checks it in the same way. Only on demand"""
    prepare()
    for options in ([], ["--abi", "armeabi-v7a"]):
        sh("logcat -c"); out = run("adb", "install", *options, os.environ["OLD_APK"], timeout=900).strip(); log(options, out[-600:]); log(sh("logcat -d -v time " + INSTALLER)[-4000:])
    check("the APK of the TVs can be installed", "Success" in out, out[-600:]); run("adb", "uninstall", PKG); install_from_file(APK)

old = False

@step
def install_old():
    """Another version, given by [old: 123] in the message of the commit. Only on demand, instead of install and first_launch"""
    global old
    prepare(); log(run("adb", "install", "-g", "-r", os.environ["OLD_APK"], timeout=300).strip()); installed()
    # Since the version 20, a phone can ask to be connected without the code
    number = re.search(r"versionName=(\d+)", sh("dumpsys package " + PKG)); old = not number or int(number.group(1)) < 20; log("old version", number and number.group(1))
    sh(f"appops set --uid {PKG} MANAGE_EXTERNAL_STORAGE allow"); key("HOME", wait=2)
    sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(10)
    for _ in range(4):
        t = texts(); log(top(), "|", focused(), "|", t)
        if any("Каналів ще немає" in x for x in t): break
        # The greeting of VLC, until the version 13
        key("DPAD_CENTER", wait=6)
    check("the old version is ready", any("Каналів ще немає" in x for x in t), t)

@step
def first_launch():
    """The channels are there at once, without any greeting or question"""
    key("HOME", wait=2); shot("launcher")
    log(sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1").strip().splitlines()[-1:])
    time.sleep(1.5); shot("opening"); time.sleep(8); shot("main"); t = texts(); log(top(), t)
    check("main screen", "television.ui.MainActivity" in top(), top())
    check("channels tab is shown first", any("Каналів ще немає" in x for x in t), t)

def read_qr():
    for i in range(30):
        m = re.search(r"QR-Code:(\S+)", run("zbarimg", "-q", shot("qr") if i % 10 == 0 else screenshot()))
        if m: return m.group(1)
        time.sleep(2)
    return None

connected = {}

@step
def pairing():
    key("DPAD_DOWN", wait=1.5); log("focus", focused()); shot("empty-focused")
    key("DPAD_CENTER", wait=3)
    if "PhonePair" not in top(): 
        log("not on the phone screen:", top()); shot("not-pairing")
        sh(f"am start -n {PKG}/tvfork.pairing.PhonePairActivity"); time.sleep(3)
    url = read_qr(); log("qr", url); shot("qr-ready"); log(texts())
    if not check("the QR code is readable", bool(url)): return None
    u = urllib.parse.urlparse(url); check("the port is the one kept by the phone, Chromecast has 8443", u.port == 8877, u.port)
    # The same port, as the server reads it from the address
    run("adb", "forward", f"tcp:{u.port}", f"tcp:{u.port}")
    base = f"https://127.0.0.1:{u.port}"
    phone = Phone(); connected.update(phone=phone, base=base)
    for name, options in (("like a browser", ()), ("http/1.1", ("--http1.1",)), ("without negotiation", ("--no-alpn",)), ("tls 1.2", ("--tls-max", "1.2"))):
        s, body = phone.open(base + "/iptv", None, *options); log("client", name, s, "HTTP", phone.version, body[:120] if not s else "")
    for path in ("/iptv/channels", "/iptv/now", "/iptv/lists", "/iptv/logo?id=1") + (() if old else ("/iptv/diagnostics",)): s, body = phone.open(base + path); check(f"{path} needs a connected phone", s == 401, (s, body[:200]))
    s, body = phone.open(base + "/iptv/play", {"id": "1"}); check("choosing a channel too", s == 401, (s, body[:200]))
    question = "Телефон не підключено" if old else "Підтвердьте на телевізорі"
    s, body = phone.open(base + "/iptv"); check("the page of the channels leads to the question", s == 200 and question in body, (s, body[:200]))
    if not old:
        for path in ("/", "/index.html", "/iptv/lists", "/pair/done"):
            s, body = phone.open(base + path, None, "-H", "Accept: text/html"); check(f"{path} too", s == 200 and question in body and 'data-next="' + ("/iptv" if path == "/" else path) + '"' in body, (s, body[-700:]))
        for path in ("/code", "/verify-code"): s, body = phone.open(base + path, {"code": "1", "challenge": ""}); check(f"{path} of VLC is gone", s in (401, 404, 405), (s, body[:200]))
        check("the question isn't shown by a page alone", "PhonePair" in top(), top())
    s, body = phone.open(base + "/pair?code=" + "0" * 32); check("a wrong code is refused", s == 403, (s, body[:200]))
    s, body = phone.open(base + u.path + "?" + u.query)
    check("the phone is accepted", s == 200 and "Телефон підключено" in body, (s, body[:300]))
    check("the session has a secure cookie", bool(re.search(r"(?im)^set-cookie: user_session=[^\n]*secure", phone.headers)), re.sub(r"=[^;\s]{12,}", "=...", phone.headers))
    time.sleep(1); shot("phone-connected"); time.sleep(4)
    check("the TV leaves the code screen", "PhonePair" not in top(), top())
    s, body = Phone().open(base + u.path + "?" + u.query); check("the used code doesn't work anymore", s == 403, (s, body[:200]))
    s, body = phone.open(base + "/index.html"); check("the VLC remote opens", s == 200 and "<html" in body.lower(), (s, body[:200]))
    s, body = phone.open(base + "/iptv/add", {"url": "tv.example/list", "epg": "", "name": ""}); check("a bad address is explained", "http://" in body and "role=\"alert\"" in body, (s, body[-600:]))
    s, body = phone.open(base + "/iptv/add", {"url": "http://10.0.2.2:8000/list.m3u", "epg": "", "name": "Тест"}); check("the list is added", s == 200 and 'id="channels"' in body, (s, body[-600:]))
    s, body = phone.open(base + "/iptv/lists"); check("it's in the lists", s == 200 and "Тест" in body and "list.m3u" not in body, (s, body[-600:]))
    s, body = Phone().open(base + "/iptv/lists"); check("another phone is refused", s == 401, (s, body[:200]))
    return phone

@step
def typed_address():
    """The address can be typed on the TV too"""
    open_tab("Канали"); to_channels(); log("focus", focused())
    for _ in range(25):
        if "Списки каналів" in (focused() or ""): break
        key("DPAD_LEFT" if re.match(r"\d+ \|", focused() or "") else "DPAD_DOWN", wait=0.4)
    log("focus", focused()); key("DPAD_CENTER", wait=2); shot("sources-dialog"); log(focused(), texts())
    key("DPAD_DOWN", wait=2); shot("address-field"); log(focused(), sh("dumpsys input_method | grep -E 'mInputShown|mServedView'").strip())
    sh("input text http://10.0.2.2:8000/list2.m3u"); time.sleep(1); shot("address-typed")
    key("ENTER", wait=1); log("next", focused()); key("ENTER", wait=1); log("next", focused())
    sh("input text Second"); key("ENTER", wait=1.5); shot("name-typed"); log("done", focused())
    for _ in range(6):
        f = focused() or ""
        if f.strip() in ("Додати", "ДОДАТИ"): break
        key("DPAD_RIGHT" if "касувати" in f.lower() else "DPAD_DOWN", wait=1)
    log("focus", focused()); shot("add-button"); key("DPAD_CENTER", wait=3); shot("after-add"); t = texts(); log(t)
    check("the typed list is added", any("Додатковий" in x for x in t), t)
    # The keyboard of Android TV 11 keeps the arrows for itself when it isn't closed as it wants
    check("the arrows still work after the keyboard", open_tab("Відео") and open_tab("Канали"), focused())

@step
def search():
    """Another screen with the keyboard"""
    open_tab("Канали")
    for _ in range(4):
        if (focused() or "").startswith("Пошук"): break
        key("DPAD_LEFT", wait=0.8)
    log("focus", focused()); key("DPAD_CENTER", wait=4); log(top(), focused()); sh("input text abc"); time.sleep(2); shot("search")
    key("ENTER", wait=2); log("after", focused(), sh("dumpsys input_method | grep -oE 'mInputShown=[a-z]+'").split()); key("DPAD_DOWN", wait=1.5); log("down", focused())
    for _ in range(4):
        if "television.ui.MainActivity" in top(): break
        key("BACK", wait=2)
    check("the arrows still work after the search", open_tab("Відео") and open_tab("Канали"), (top(), focused()))

@step
def channels():
    t = wait_text("Перший канал", 30); shot("channels"); log(t)
    log("focus after the phone", focused(), "tabs shown", tabs_shown())
    if not check("the channels are shown", bool(t)): return
    check("the groups are shown", all(any(g == x for x in t) for g in ("Усі канали", "Загальні", "Новини", "Кіно", "Спорт", "Перевірка")), t)
    t = wait_text("Ранкові новини", 15); check("the current programme is shown", bool(t)); check("the next programme is shown", any("Документальний фільм" in x for x in t or []))
    f = focused(); check("the first channel gets the focus", "Перший канал" in (f or ""), f)
    key("DPAD_LEFT", wait=1.2); f = focused(); check("left goes to the selected group", "Усі канали" in (f or ""), f); shot("groups-focus")
    key("DPAD_DOWN", wait=1.2); log("focus", focused()); key("DPAD_CENTER", wait=1.5); shot("group-selected"); t = texts(); log(t)
    check("the group has its channels only", any("Другий канал" in x for x in t) and not any("Канал 4" == x for x in t), t)
    key("DPAD_RIGHT", wait=1.5); f = focused(); log("focus", f); shot("channel-focus")
    check("right goes to the channels", bool(f) and "канал" in f.lower(), f)

@step
def arrival():
    """The first channels take the focus of the button that they replace"""
    phone, base = connected["phone"], connected["base"]
    for i in range(6):
        for source in re.findall(r'name="id" value="([^"]+)"', phone.open(base + "/iptv/lists")[1]): phone.open(base + "/iptv/remove", {"id": source})
        time.sleep(2); open_tab("Канали"); to_channels(); f = focused() or ""
        if not check(f"{i + 1}: the list is removed", "Додати з телефона" in f, f): shot("arrival-error")
        phone.open(base + "/iptv/add", {"url": "http://10.0.2.2:8000/list.m3u", "epg": "", "name": "Тест"}); time.sleep(3); f = focused() or ""
        if not check(f"{i + 1}: the first channel gets the focus", "Перший канал" in f and not tabs_shown(), f): shot("arrival-focus-error")

def open_group(group):
    """Goes to the channels of a group with the remote, and tells which one gets the focus"""
    open_tab("Канали"); to_channels()
    for _ in range(3):
        if re.match(r"\d+ \|", focused() or ""): key("DPAD_LEFT", wait=1)
        else: break
    for _ in range(8):
        if (focused() or "").startswith("Усі канали"): break
        key("DPAD_UP", wait=0.5)
    for _ in range(10):
        if (focused() or "").startswith(group): break
        key("DPAD_DOWN", wait=0.5)
    key("DPAD_CENTER", wait=1.2); key("DPAD_RIGHT", wait=1)
    return focused() or ""

def select_channel(group, number):
    """Focuses a channel of a group with the remote"""
    open_group(group)
    for _ in range(10):
        f = focused() or ""; m = re.match(r"(\d+) \|", f)
        if not m: log("not on a channel:", f); return False
        if int(m.group(1)) == number: return True
        key("DPAD_UP" if int(m.group(1)) > number else "DPAD_DOWN", wait=0.5)
    return False

def current(): return (session()[1] or "").split(",")[0]

@step
def play():
    check("the first channel is reached", select_channel("Загальні", 1), focused())
    key("DPAD_CENTER", wait=2)
    ok = wait_playing("Перший канал", 40); time.sleep(4); shot("playing"); log(top(), session())
    check("the channel is playing", ok, session()); check("the video player is open", "VideoPlayerActivity" in top(), top())
    key("CHANNEL_UP", wait=1.2); shot("banner")
    check("the channel key changes the channel", wait_playing("Другий канал HD", 15), session()); time.sleep(5); shot("second")
    key("CHANNEL_UP", wait=2); check("the first channel comes after the last one", wait_playing("Перший канал", 15), session())
    key("CHANNEL_DOWN", wait=2); check("and the last one before the first one", wait_playing("Другий канал HD", 15), session())
    key("DPAD_LEFT", wait=2); check("the left key does the same", wait_playing("Перший канал", 15), session()); time.sleep(3)
    key("MEDIA_PREVIOUS", wait=2); check("the previous key goes to the last channel", wait_playing("Другий канал HD", 15), session()); time.sleep(3)
    key("MEDIA_NEXT", wait=2); check("the next key goes back to the first one", wait_playing("Перший канал", 15), session())
    check("the channel user agent is used", any("TestAgent" in str(a) for a in agents.get("/one.ts", ())), agents.get("/one.ts"))
    key("BACK", wait=2.5); shot("after-back");
    if "VideoPlayerActivity" in top(): key("BACK", wait=2.5); shot("after-back-2")
    log(top(), "focus", focused()); check("back returns to the channels", "MainActivity" in top(), top())

@step
def fast_switching():
    check("the channel is reached", select_channel("Усі канали", 1), focused()); key("DPAD_CENTER", wait=2); wait_playing("Перший канал", 30); time.sleep(2)
    before = dict(hits)
    sh("input keyevent KEYCODE_CHANNEL_UP KEYCODE_CHANNEL_UP KEYCODE_CHANNEL_UP KEYCODE_CHANNEL_UP"); time.sleep(1); shot("fast"); 
    check("the last chosen channel is played", wait_playing("Канал 5", 15), session())
    log("opened", {k: v - before.get(k, 0) for k, v in hits.items() if v != before.get(k, 0)}); key("BACK", wait=2.5)

@step
def unstable():
    check("the channel is reached", select_channel("Перевірка", 1), focused()); key("DPAD_CENTER", wait=2)
    check("the short channel is playing", wait_playing("Короткий канал", 30), session())
    a = hits.get("/short.ts"); time.sleep(25); b = hits.get("/short.ts"); log("short", a, b, current(), top()); shot("short")
    check("a channel losing its connection is opened again", b > a and current() == "Короткий канал" and "VideoPlayerActivity" in top(), (a, b, session(), top()))
    key("CHANNEL_UP", wait=6); a = hits.get("/dead.ts", 0); shot("dead"); time.sleep(12); shot("dead-later"); b = hits.get("/dead.ts", 0); log("dead", a, b, current(), top())
    check("a dead channel is tried again", b > a > 0 and "VideoPlayerActivity" in top(), (a, b, session(), top()))
    key("CHANNEL_UP", wait=2); check("the next channel can be chosen while loading", wait_playing("Вкладений канал", 20), session()); time.sleep(4); shot("nested")
    log("nested", hits.get("/nested.m3u"), hits.get("/one.ts?nested"), session()); check("a nested list is opened", hits.get("/one.ts?nested", 0) > 0 and current() == "Вкладений канал", (hits, session()))
    key("CHANNEL_UP", wait=8); log("rtsp", last.get("rtsp"), current())
    key("BACK", wait=2.5); check("back returns to the channels", "MainActivity" in top(), top())

def start(group, number, title):
    """Watches a channel long enough for it to be the previous one later"""
    if "VideoPlayerActivity" in top(): key("BACK", wait=2.5)
    check(f"{title}: the channel is reached", select_channel(group, number), focused()); key("DPAD_CENTER", wait=2)
    check(f"{title}: it's playing", wait_playing(title, 40), session()); time.sleep(7)

def expect(name, title, timeout=15): 
    ok = check(name, wait_playing(title, timeout) and current() == title, session())
    if not ok: shot("error")
    return ok

@step
def numbers():
    """The digits of the remote"""
    start("Усі канали", 1, "Перший канал")
    key("2", wait=0.5); shot("number-typed"); check("another digit is expected first", current() == "Перший канал", session())
    expect("the typed channel opens after a while", "Другий канал HD"); shot("number-opened"); time.sleep(2)
    key("5", wait=0.1); expect("at once if no other digit is possible", "Канал 5", 4)
    sh("input keyevent KEYCODE_3 KEYCODE_9"); expect("two digits", "Канал 39", 5); time.sleep(2)
    sh("input keyevent KEYCODE_4 KEYCODE_9"); time.sleep(0.5); shot("number-unknown"); time.sleep(3); check("an unknown number changes nothing", current() == "Канал 39" and playing()[0], session())
    sh("input keyevent KEYCODE_1 KEYCODE_DPAD_CENTER"); expect("OK opens it without waiting", "Перший канал", 4); time.sleep(2)
    sh("input keyevent KEYCODE_3 KEYCODE_BACK"); time.sleep(4); check("back forgets the number", current() == "Перший канал" and "VideoPlayerActivity" in top(), (session(), top()))
    key("NUMPAD_7", wait=0.1); expect("the digits of a keyboard", "Канал 7", 5)
    key("CHANNEL_UP", wait=1); expect("the next channel is the one after", "Канал 8"); time.sleep(3)
    key("DPAD_CENTER", wait=1.5); a = session(); shot("paused"); key("DPAD_CENTER", wait=1.5); b = playing()
    check("OK still pauses and plays", "PAUSED" in str(a[0]) and b[0], (a, b)); time.sleep(4)
    key("DPAD_CENTER", wait=1.5); key("CHANNEL_UP", wait=1); shot("paused-then-changed"); expect("a channel can be chosen while paused", "Канал 9"); key("BACK", wait=2.5); check("one press on back leaves the player", "MainActivity" in top(), top())

@step
def previous_channel():
    start("Усі канали", 6, "Канал 6")
    key("8", wait=0.1); expect("another channel", "Канал 8", 5); time.sleep(8)
    key("0", wait=0.7); shot("previous"); expect("0 goes back to the previous channel", "Канал 6", 5); time.sleep(3)
    key("0", wait=0.1); expect("and again to the other one", "Канал 8", 5); time.sleep(3)
    key("LAST_CHANNEL", wait=0.1); expect("the key of some remotes does the same", "Канал 6", 5); time.sleep(8)
    key("CHANNEL_UP", wait=2.5); key("CHANNEL_UP", wait=2.5); expect("other channels are passed through", "Канал 8"); key("0", wait=0.1); expect("they are not the previous one", "Канал 6", 5); time.sleep(8)
    for _ in range(3):
        # The simulated press is sometimes a little too short: it pauses then
        sh("input keyevent --longpress KEYCODE_DPAD_CENTER"); time.sleep(1.5)
        if current() != "Канал 6": break
        log("too short", session()); key("DPAD_CENTER", wait=1.5)
    shot("long-press"); expect("a long press on OK does it too", "Канал 8", 8); time.sleep(7)
    start("Новини", 1, "Новини без програми"); key("0", wait=0.1); expect("it can be in another list", "Канал 8", 6); time.sleep(2)
    key("CHANNEL_UP", wait=1); expect("whose channels are around it again", "Канал 9"); key("BACK", wait=2.5)

@step
def programs():
    """The programmes of the day, on the right of the channels"""
    check("the first channel is reached", select_channel("Усі канали", 1), focused()); time.sleep(1); shot("programs"); t = texts(); log(t)
    check("its programmes are shown", all(any(p == x for x in t) for p in ("Ранкові новини", "Документальний фільм", "Передача 1")), t)
    key("DPAD_RIGHT", wait=1.2); f = focused() or ""; check("right goes to the current programme", "Ранкові новини" in f and "Перший канал" not in f, f); shot("programs-focus")
    key("DPAD_DOWN", "DPAD_DOWN", "DPAD_DOWN", wait=0.5); f = focused() or ""; check("a long title is entirely shown", "коли на ній фокус" in f, f); shot("program-title")
    days = [x for x in t if x.lower() == "завтра"]
    for _ in range(6):
        for _ in range(5): key("DPAD_DOWN", wait=0.25)
        t = texts(); days += [x for x in t if x.lower() == "завтра"]
    shot("programs-end"); log(focused(), t); last = [int(x.split()[1]) for x in t if re.fullmatch(r"Передача \d+", x)]
    check("the programmes of the next 24 hours are there, not the ones after", last and 20 <= max(last) <= 22, last); check("the next day is told", bool(days), t)
    key("DPAD_LEFT", wait=1.2); f = focused() or ""; check("left goes back to the same channel", "Перший канал" in f, f)
    key("DPAD_DOWN", "DPAD_DOWN", wait=0.5); time.sleep(0.8); f = focused() or ""; t = texts(); check("a channel without guide tells it", f.startswith("3 |") and "Програми передач немає" in t, (f, t)); shot("no-programs")
    key("DPAD_RIGHT", wait=1); f = focused() or ""; check("and keeps the focus", f.startswith("3 |"), f)
    # Faster than the programmes can change
    sh("input keyevent KEYCODE_DPAD_UP KEYCODE_DPAD_RIGHT"); time.sleep(1.5); f = focused(); log("fast keys", f); check("the focus isn't lost", bool(f) and f != "android.view.View", f)
    if f and not re.match(r"\d+ \|", f): key("DPAD_LEFT", wait=1)
    key("DPAD_LEFT", wait=1.2); f = focused() or ""; check("left goes to the groups", f.startswith("Усі канали"), f)

def images_shown():
    """A live channel has no position to look at"""
    m = re.search(r"Images: (\d+) shown", connected["phone"].open(connected["base"] + "/iptv/diagnostics")[1])
    return int(m.group(1)) if m else -1

def list_open(): return "Усі канали" in texts() and "VideoPlayerActivity" in top()

@step
def list_over_video():
    """The channels over the video, which goes on"""
    check("the channel is reached", select_channel("Спорт", 2), focused()); key("DPAD_CENTER", wait=3); check("it plays", wait_playing("Канал 6", 30), session()); time.sleep(5)
    key("CHANNEL_UP", wait=1.2); shot("list-hint"); t = texts(); log(t); expect("the next channel plays", "Канал 8"); time.sleep(5)
    key("DPAD_UP", wait=2.5); shot("list-over-video"); f, t = focused() or "", texts(); log(window(), f, t)
    check("the list opens over the video", list_open(), (top(), t)); check("on the current channel, in its group", "Канал 8" in f and f.startswith("3 |"), f); check("it says that it's on the screen", "Зараз на екрані" in t or "Зараз на екрані" in f, (f, t))
    a = images_shown(); time.sleep(3); b = images_shown(); log("images shown", a, b); check("the video goes on", b - a > 40 and playing()[0], (a, b))
    key("DPAD_DOWN", "DPAD_DOWN", wait=0.6); log("focus", focused()); key("DPAD_CENTER", wait=1.5); shot("chosen-in-the-list"); expect("another channel is chosen", "Канал 12"); check("the list is closed", not list_open(), texts()); time.sleep(5)
    key("CHANNEL_UP", wait=1); expect("with the neighbours of this group", "Канал 14"); time.sleep(5)
    key("DPAD_UP", wait=2); check("it opens again", list_open(), top()); key("DPAD_CENTER", wait=1.5); check("the current channel only closes it", not list_open() and playing()[0] and current() == "Канал 14", (texts(), session()))
    key("DPAD_UP", wait=2); key("BACK", wait=1.5); check("back closes it", not list_open() and "VideoPlayerActivity" in top() and playing()[0] and current() == "Канал 14", (top(), session()))
    key("DPAD_UP", wait=2); key("CHANNEL_DOWN", wait=1); expect("the keys of the channels work in it", "Канал 12"); check("and close it", not list_open(), texts()); time.sleep(4)
    key("DPAD_UP", wait=2); key("DPAD_LEFT", wait=1.2); f = focused() or ""; check("left goes to the group of the channel", f.startswith("Спорт"), f)
    for _ in range(8):
        if (focused() or "").startswith("Кіно"): break
        key("DPAD_DOWN", wait=0.6)
    key("DPAD_CENTER", wait=1.2); key("DPAD_RIGHT", wait=1.2); log("focus", focused()); key("DPAD_DOWN", wait=0.6); shot("list-other-group"); key("DPAD_CENTER", wait=1.5); expect("a channel of another group", "Канал 7"); time.sleep(4)
    key("CHANNEL_UP", wait=1); expect("the remote stays in this group", "Канал 9"); time.sleep(4)
    key("DPAD_UP", wait=2); key("5", wait=0.8); shot("number-in-the-list"); expect("a number can be typed", "Канал 13", 12); check("the list is closed", not list_open(), texts()); time.sleep(4)
    key("CHANNEL_UP", wait=1.2); t = texts(); check("the key isn't told anymore", not any("Список каналів" in x for x in t), t); time.sleep(4)
    # Also while a channel doesn't answer
    s, body = connected["phone"].open(connected["base"] + "/iptv/channels"); dead = re.search(r'"id":"(\w+)","name":"Мертвий канал"', body).group(1); connected["phone"].open(connected["base"] + "/iptv/play", {"id": dead, "group": "all"}); time.sleep(4)
    key("DPAD_UP", wait=2.5); shot("list-over-dead-channel"); f = focused() or ""; check("it opens while a channel is loading", list_open() and "Мертвий канал" in f, (top(), f)); key("DPAD_UP", "DPAD_UP", wait=0.6); log("focus", focused()); key("DPAD_CENTER", wait=1.5); ok = wait_playing(None, 15) and "Мертвий" not in current(); check("and leads to another one", ok, session()); time.sleep(4)
    before = current(); key("DPAD_UP", wait=2); check("it's open", list_open(), top()); time.sleep(31); shot("list-later"); check("it goes away by itself", not list_open() and playing()[0] and current() == before, (texts(), session()))
    key("DPAD_UP", wait=2); key("HOME", wait=3); check("the home screen opens over it", at_home(), top())
    sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(5); log(top(), focused())
    for _ in range(3):
        if "television.ui.MainActivity" in top(): break
        key("BACK", wait=2.5)
    check("the application comes back", "television.ui.MainActivity" in top(), top())

@step
def many_channels():
    """More channels than the play queue can have"""
    phone, base = connected["phone"], connected["base"]
    lines = ["#EXTM3U"]
    for i in range(1, 5001): lines += [f'#EXTINF:-1 group-title="Багато",Номер {i}', f"http://10.0.2.2:8000/two.ts?many={i}"]
    open(os.path.join(MEDIA, "many.m3u"), "w", encoding="utf-8").write("\n".join(lines) + "\n")
    phone.open(base + "/iptv/add", {"url": "http://10.0.2.2:8000/many.m3u", "epg": "", "name": "Великий"}); time.sleep(8)
    a = time.time(); s, body = phone.open(base + "/iptv/channels"); log("5 000 channels for the phone:", round(time.time() - a, 2), "s", len(body), "bytes"); check("the phone gets all of them", s == 200 and body.count('"name":"Номер ') == 5000, (s, body[:300]))
    check("without their addresses", "10.0.2.2" not in body and "two.ts" not in body)
    start("Багато", 2, "Номер 2")
    sh("input keyevent KEYCODE_4 KEYCODE_0 KEYCODE_0 KEYCODE_0"); expect("a far channel", "Номер 4000", 12); shot("far"); time.sleep(6)
    key("CHANNEL_UP", wait=1); expect("with its neighbours", "Номер 4001"); time.sleep(6)
    key("0", wait=0.1); expect("the previous one", "Номер 4000", 8); key("0", wait=0.1); expect("and back", "Номер 4001", 8)
    sh("input keyevent KEYCODE_1 KEYCODE_DPAD_CENTER"); expect("the first one", "Номер 1", 8); key("CHANNEL_DOWN", wait=1); expect("the last one is before the first one", "Номер 5000", 12)
    key("BACK", wait=2.5)
    s, body = phone.open(base + "/iptv/lists"); m = re.search(r'value="([^"]+)"[^>]*>\s*<div><b>Великий', body)
    if check("the list can be removed", bool(m), body[-900:]): phone.open(base + "/iptv/remove", {"id": m.group(1)})
    time.sleep(3)

@step
def phone_channels():
    """Channels chosen on the phone"""
    from playwright.sync_api import sync_playwright
    sh(f"pm revoke {PKG} android.permission.SYSTEM_ALERT_WINDOW; appops set {PKG} SYSTEM_ALERT_WINDOW default")
    phone, base = connected["phone"], connected["base"]
    def photo(name):
        global count
        count += 1; page.screenshot(path=os.path.join(OUT, f"{count:02d}-phone-{name}.jpg"), type="jpeg", quality=70); log("phone", name, page.url)
    def tap(name): page.click(f"#channels button:has(.name:text-is('{name}'))")
    def highlighted(): return page.eval_on_selector_all("#channels [aria-current] .name", "e => e.map(x => x.textContent)")
    def wait_highlighted(name, timeout=9):
        end = time.time() + timeout
        while time.time() < end and highlighted() != [name]: page.wait_for_timeout(300)
        return highlighted() == [name] and name in page.inner_text("#now")
    if "VideoPlayerActivity" in top(): key("BACK", wait=2.5)
    open_tab("Відео")
    with sync_playwright() as p:
        browser = p.chromium.launch(channel="chrome", args=["--no-sandbox"])
        context = browser.new_context(**p.devices["Pixel 7"], ignore_https_errors=True, locale="uk-UA"); page = context.new_page()
        messages = []; page.on("console", lambda m: messages.append(m.text)); page.on("pageerror", lambda e: messages.append(repr(e)))
        # An unknown phone opens the address of the TV, without any code
        page.goto(base + "/"); page.wait_for_timeout(2500); photo("asking"); t = texts(); f = focused(); shot("device-request"); log(top(), f, t)
        check("an unknown phone is told to look at the TV", "Підтвердьте на телевізорі" in page.inner_text("body") and "Chrome, Android" in page.inner_text("body"), page.inner_text("body"))
        check("the TV asks the question", "DeviceRequestActivity" in top() and any("Chrome, Android" in x for x in t), (top(), t)); check("the first answer is to allow it", "Дозволити" in (f or ""), f)
        key("DPAD_CENTER", wait=0.5); page.wait_for_selector("#channels li", timeout=15000); check("the phone opens the channels by itself", page.url == base + "/iptv", page.url); time.sleep(1); check("the TV is back where it was", "television.ui.MainActivity" in top() and focused_tab() == "Відео", (top(), focused()))
        page.wait_for_timeout(1500); photo("channels")
        names = page.eval_on_selector_all("#channels .name", "e => e.map(x => x.textContent)"); check("all the channels are there", len(names) == 43 and names[:2] == ["Перший канал", "Другий канал HD"], names)
        check("with the current programme", "Ранкові новини" in page.inner_text("#channels li:first-child"), page.inner_text("#channels li:first-child"))
        check("and the logo", page.evaluate("document.querySelector('#channels li:first-child img')?.naturalWidth") == 200, page.inner_html("#channels li:first-child")); check("or a letter without it", page.inner_text("#channels li:nth-child(2) .logo") == "Д", page.inner_html("#channels li:nth-child(2)"))
        a = time.time(); tap("Перший канал"); ok = wait_playing("Перший канал", 20); log("opened in", round(time.time() - a, 1), "s"); check("the channel opens on the TV", ok and "VideoPlayerActivity" in top(), (session(), top())); time.sleep(3); shot("chosen-on-the-phone"); page.wait_for_timeout(3000); check("the phone shows it", wait_highlighted("Перший канал"), highlighted())
        page.fill("#search", "канал 1"); page.wait_for_timeout(300); photo("search"); names = page.eval_on_selector_all("#channels .name", "e => e.map(x => x.textContent)"); check("the search finds channels", names[:2] == ["Канал 10", "Канал 11"] and names[-2:] == ["Канал 21", "Канал 31"], names)
        key("DPAD_CENTER", wait=1.5); tap("Канал 12"); time.sleep(0.6); shot("banner-from-the-phone"); expect("another channel is chosen, even while paused", "Канал 12", 8); page.wait_for_timeout(500); photo("chosen"); page.fill("#search", ""); time.sleep(5)
        key("CHANNEL_UP", wait=1); expect("the remote goes to the next one", "Канал 13"); check("the phone follows the remote", wait_highlighted("Канал 13"), highlighted())
        key("0", wait=0.1); expect("the previous channel is the one of the phone", "Канал 12", 6)
        tap("Канал 20"); page.wait_for_timeout(100); tap("Канал 21"); page.wait_for_timeout(100); tap("Канал 22"); expect("the last one of several fast choices", "Канал 22", 10); time.sleep(3); check("and it stays", current() == "Канал 22" and playing()[0], session())
        for first, second, pause in ((23, 24, 30), (25, 26, 80), (27, 28, 160), (29, 30, 300)):
            page.evaluate("""async ([a, b, pause]) => {
                const play = name => fetch('/iptv/play', { method: 'POST', body: new URLSearchParams({ group: 'all', id: [...document.querySelectorAll('#channels button')].find(e => e.querySelector('.name').textContent === name).dataset.id }) });
                const one = play(a); await new Promise(done => setTimeout(done, pause)); await Promise.all([one, play(b)]); }""", [f"Канал {first}", f"Канал {second}", pause])
            expect(f"two choices {pause} ms apart", f"Канал {second}", 10); time.sleep(2); check("the second one stays", current() == f"Канал {second}" and playing()[0], session())
        page.click("#groups button:has-text('Перевірка')"); page.wait_for_timeout(300); photo("group"); tap("Вкладений канал"); expect("a channel of a group", "Вкладений канал", 20); time.sleep(8); key("CHANNEL_DOWN", wait=6); key("0", wait=1); expect("the remote stays in this group", "Вкладений канал", 12)
        page.click("#groups button:has-text('Усі канали')")
        key("HOME", wait=4); log("home", top(), session()); before = top()
        # Before Android 10 no permission is needed
        if version >= 29:
            tap("Канал 15"); page.wait_for_timeout(1500); photo("needs-the-player"); check("without the permission the phone tells what to do", "Відкрийте «Мій плеєр»" in page.inner_text("#problem"), page.inner_text("body")[-300:]); check("and nothing opens", top() == before, top())
        sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow"); page.wait_for_timeout(1000)
        tap("Канал 16"); time.sleep(1.2); shot("from-home"); expect("with it the channel opens over the home screen", "Канал 16", 20); check("in the video player", "VideoPlayerActivity" in top(), top()); time.sleep(3); shot("from-home-playing")
        key("CHANNEL_UP", wait=1); expect("with its neighbours", "Канал 17"); time.sleep(6)
        key("SLEEP", wait=7); log("asleep", session(), sh("dumpsys power | grep -E 'mWakefulness='").strip())
        tap("Канал 18"); time.sleep(8); shot("from-standby"); w = sh("dumpsys power | grep -E 'mWakefulness='").strip(); expect("the channel opens from the standby", "Канал 18", 15); check("the TV is awake", "Awake" in w, w); check("in the video player", "VideoPlayerActivity" in top(), top())
        if "Awake" not in w: key("WAKEUP", wait=6)
        # A list which can't be read must not make the TV read all of them again and again while the page is open
        phone.open(base + "/iptv/add", {"url": "http://10.0.2.2:8000/absent.m3u", "epg": "", "name": "Зниклий"}); page.wait_for_timeout(8000); photo("failed-list"); check("the list which can't be read is told", "Не вдалося прочитати: Зниклий" in page.inner_text("#failed"), page.inner_text("main")[:200])
        before = dict(hits); page.reload(); page.wait_for_timeout(20000); reads = {k: hits.get(k, 0) - before.get(k, 0) for k in ("/absent.m3u", "/list.m3u")}; log("reads in 20 s", reads); check("it's not read again all the time", reads["/absent.m3u"] <= 2, reads)
        m = re.search(r'value="([^"]+)"[^>]*>\s*<div><b>Зниклий', phone.open(base + "/iptv/lists")[1]); phone.open(base + "/iptv/remove", {"id": m.group(1)}) if m else check("the failed list is removed", False)
        key("BACK", wait=2.5); page.wait_for_timeout(6000); photo("stopped"); check("nothing is highlighted once the player is closed", highlighted() == [] and page.inner_text("#now") == "", (highlighted(), page.inner_text("#now")))
        page.goto(base + "/iptv/lists"); page.click("text=Діагностика"); page.wait_for_selector("#report", timeout=30000); photo("diagnostics")
        context.grant_permissions(["clipboard-read", "clipboard-write"], origin=base); page.click("#copy"); page.wait_for_timeout(500)
        check("the diagnostics are copied", page.inner_text("#copy") == "Скопійовано" and page.evaluate("navigator.clipboard.readText()") == page.input_value("#report"), (page.inner_text("#copy"), page.evaluate("isSecureContext")))
        log("console", [m for m in messages if "401" not in m and "404" not in m and "409" not in m])
        browser.close()
    sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW default")
    if "MainActivity" not in top(): sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(5)

@step
def device_requests():
    """Devices connected or refused with the remote, over what is on the screen"""
    base = connected["base"]; computer = ("-A", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36")
    def ask(phone, *options): s, body = phone.open(base + "/connect/ask", {}, *options); time.sleep(2.5); return s, body
    def answer(phone, id): return phone.open(base + "/connect/answer", {"id": id})
    open_tab("Канали"); select_channel("Загальні", 1); key("DPAD_CENTER", wait=2); check("a channel plays", wait_playing("Перший канал", 30), session()); time.sleep(4)
    first, second = Phone(), Phone()
    s, id = ask(first, *computer); shot("request-over-video"); t = texts(); log(s, top(), focused(), t); check("the question is shown over the video", s == 200 and "DeviceRequestActivity" in top() and any("Chrome, Windows" in x for x in t), (s, top(), t))
    a = frame(); time.sleep(2); b = frame(); check("the video goes on behind it", playing()[0] and a != b, session())
    s, body = answer(first, id); check("the computer waits", s == 202, (s, body[:200])); s, body = ask(second); check("another device can't ask at the same time", s == 429 and "Спробуйте" in body, (s, body[:200]))
    s, body = answer(second, "0" * 32); check("it doesn't get the answer of the first one", s == 410, (s, body[:200]))
    key("DPAD_RIGHT", wait=0.8); f = focused() or ""; shot("request-refused"); check("the second answer is to deny it", "Відхилити" in f, f); key("DPAD_CENTER", wait=1.5)
    s, body = answer(first, id); check("the computer is refused", s == 403 and "відхилено" in body, (s, body[:200])); s, body = first.open(base + "/iptv/channels"); check("and sees nothing", s == 401, (s, body[:200]))
    check("the channel is still there", "VideoPlayerActivity" in top() and wait_playing("Перший канал", 5), (top(), session()))
    s, id = ask(first, *computer); key("BACK", wait=1.5); s, body = answer(first, id); check("the back key refuses too", s == 403 and "VideoPlayerActivity" in top(), (s, body[:200], top()))
    s, id = ask(first, *computer); key("DPAD_CENTER", wait=1.5); s, body = answer(first, id); check("the computer is accepted", s == 204 and "user_session=" in first.headers, (s, body[:200])); s, body = answer(first, id); check("only once", s == 410, (s, body[:200]))
    s, body = first.open(base + "/iptv/channels"); check("it sees the channels", s == 200 and "Перший канал" in body, (s, body[:200])); s, body = first.open(base + "/connect?to=/iptv/lists"); check("it isn't asked again", s == 200 and "Тест" in body, (s, body[-400:]))
    s, id = ask(second); log(top()); time.sleep(62); s, body = answer(second, id); check("nobody answers", s == 410 and "ніхто не відповів" in body, (s, body[:200])); check("the question leaves the screen", "VideoPlayerActivity" in top(), top())
    key("BACK", wait=2.5); sh(f"am force-stop {PKG}"); time.sleep(2); sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(12)
    for _ in range(10):
        s, body = first.open(base + "/iptv/channels")
        if s: break
        time.sleep(2)
    check("the computer is still connected once the player is started again", s == 200 and "Перший канал" in body, (s, body[:200])); check("without any question", "DeviceRequest" not in top(), top())

@step
def episodes():
    """One file with the addresses of several episodes, given in the ways other applications can use"""
    base = connected["base"]; phone = connected["phone"]; root = "http://10.0.2.2:8000"; names = ["Серія 1", "Серія 2", "Серія 3"]
    for i in (1, 2, 3): subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", os.path.join(MEDIA, "loop.mp4"), "-c", "copy", "-movflags", "+faststart", os.path.join(MEDIA, f"ep{i}.mp4")], check=True)
    def write(name, address): open(os.path.join(MEDIA, name), "w", encoding="utf-8").write("#EXTM3U\n" + "".join(f'#EXTINF:12 tvg-logo="{root}/logo.png" group-title="Тестовий серіал",Серія {i}\n{address}ep{i}.mp4\n' for i in (1, 2, 3)))
    write("season.m3u", root + "/"); write("relative.m3u8", "")
    def seen(seconds):
        """The titles played one after the other"""
        found = []; end = time.time() + seconds
        while time.time() < end:
            p, d, _ = playing(); name = next((n for n in names if d and n in d), None)
            if p and name and (not found or found[-1] != name): found.append(name)
            time.sleep(1)
        return found
    def queue():
        for _ in range(8):
            s, body = phone.open(base + "/longpolling")
            try: messages = json.loads(body)
            except ValueError: continue
            for m in messages:
                if m.get("type") == "play-queue": return [x["title"] for x in m["medias"]]
        return None
    def command(message): return phone.open(base + "/playback-event?message=" + message)[0]
    def open_path(address, more=""): return phone.open(base + "/play?id=0&path=" + urllib.parse.quote(address, safe="") + more)[0]
    key("HOME", wait=2); sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(6)

    s = open_path(root + "/season.m3u"); time.sleep(5); log("playlist", s, session(), top()); shot("episodes"); q = queue(); log("queue", q)
    check("the API opens a file with several episodes", s == 200 and wait_playing("Серія 1", 10), (s, session(), top())); check("all of them are in the queue", q == names, q)
    f = seen(32); check("they are played one after the other", f == names, f); time.sleep(6); log("after the last one", session(), top())
    s = open_path(root + "/season.m3u"); time.sleep(5); a = command("next"); time.sleep(3); b = session(); c = command("previous"); time.sleep(3); d = session(); log(s, a, b, c, d); check("next goes to the next episode", "Серія 2" in str(b), b); check("previous comes back", "Серія 1" in str(d), d)
    key("BACK", wait=2.5)

    s = open_path(root + "/ep1.mp4"); time.sleep(3); more = [open_path(f"{root}/ep{i}.mp4", "&append=true") for i in (2, 3)]; time.sleep(1); q = queue(); before = {i: hits.get(f"/ep{i}.mp4", 0) for i in (2, 3)}; time.sleep(30)
    after = {i: hits.get(f"/ep{i}.mp4", 0) for i in (2, 3)}; log("one by one", s, more, q, before, after, session()); check("episodes can be added to the queue one by one", more == [200, 200] and q is not None and len(q) == 3 and all(after[i] > before[i] for i in after), (more, q, before, after))
    key("BACK", wait=2.5)

    # Episodes which are lists themselves: a stream made of small files, with its qualities in another list
    first = os.path.join(MEDIA, "s1"); os.makedirs(first, exist_ok=True); started = time.time()
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=s=160x90:r=5", "-f", "lavfi", "-i", "sine=300", "-t", "660", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "10", "-c:a", "aac", "-b:a", "32k", "-f", "hls", "-hls_time", "6", "-hls_playlist_type", "vod", "-hls_segment_filename", os.path.join(first, "%03d.ts"), os.path.join(first, "video.m3u8")], check=True)
    open(os.path.join(first, "index.m3u8"), "w").write("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=300000,RESOLUTION=160x90\nvideo.m3u8\n")
    lines = open(os.path.join(first, "video.m3u8")).read().split("\n"); open(os.path.join(first, "short.m3u8"), "w").write("\n".join(lines[:lines.index("003.ts") + 1] + ["#EXT-X-ENDLIST", ""]))
    for i in (2, 3): shutil.copytree(first, os.path.join(MEDIA, f"s{i}"), dirs_exist_ok=True)
    log("streams made in", round(time.time() - started, 1), "s")
    def write_streams(name, file, group): open(os.path.join(MEDIA, name), "w", encoding="utf-8").write("#EXTM3U\n" + "".join(f'#EXTINF:-1 group-title="{group}",Серія {i}\n{root}/s{i}/{file}\n' for i in (1, 2, 3)))
    write_streams("streams.m3u", "index.m3u8", "Серіал потоками"); write_streams("short.m3u", "short.m3u8", "Короткі серії")
    def almost_ended(): command("set-progress&id=648000"); return seen(30)
    s = open_path(root + "/streams.m3u"); time.sleep(8); log("streams", s, session(), top()); shot("episodes-streams"); q = queue(); check("episodes which are lists open too", s == 200 and q == names and wait_playing("Серія 1", 10), (s, q, session()))
    f = almost_ended(); log(f, session()); check("the next stream follows", f == names[:2], f); a = command("next"); time.sleep(6); check("next works with streams", "Серія 3" in str(session()), session()); key("BACK", wait=2.5)
    s, body = phone.open(base + "/iptv/add", {"url": root + "/streams.m3u", "epg": "", "name": "Потоки"}); s, body = phone.open(base + "/iptv/add", {"url": root + "/short.m3u", "epg": "", "name": "Короткі"}); time.sleep(3); sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(4)
    s, body = phone.open(base + "/iptv/channels"); state = json.loads(body); index = [g["name"] for g in state["groups"]].index("Серіал потоками"); id = next(c["id"] for c in state["channels"] if c["group"] == index)
    s, body = phone.open(base + "/iptv/play", {"id": id, "group": "group:Серіал потоками", "index": "0"}); time.sleep(8); f = almost_ended(); log("streams in the lists", s, f, session()); check("streams follow each other in the lists too", s == 204 and f == names[:2], (s, f))
    index = [g["name"] for g in state["groups"]].index("Короткі серії"); id = next(c["id"] for c in state["channels"] if c["group"] == index); s, body = phone.open(base + "/iptv/play", {"id": id, "group": "group:Короткі серії", "index": "0"}); f = seen(95); log("streams of 24 s in the lists", s, f, session()); check("short streams follow each other", f == names, f)
    s, body = phone.open(base + "/iptv/lists")
    for name in ("Потоки", "Короткі"):
        m = re.search(r'name="id" value="([^"]+)"><div><b>' + name + "</b>", body); phone.open(base + "/iptv/remove", {"id": m.group(1)}) if m else log("not found", name)

    for file, kind in (("season.m3u", "audio/x-mpegurl"), ("relative.m3u8", "application/x-mpegurl")):
        log(sh(f"am start -a android.intent.action.VIEW -d {root}/{file} -t {kind} -p {PKG}")); time.sleep(5); log(file, session(), top()); f = seen(32); check(f"another application opens {file}", f == names or f == names[1:], f); key("BACK", wait=2.5)

    s, body = phone.open(base + "/iptv/add", {"url": root + "/season.m3u", "epg": "", "name": "Серіали"}); time.sleep(3); s, body = phone.open(base + "/iptv/channels"); state = json.loads(body); group = [g["name"] for g in state["groups"]].index("Тестовий серіал"); found = [c for c in state["channels"] if c["group"] == group]
    check("in the lists it's a group", [c["name"] for c in found] == names, found); sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(4)
    s, body = phone.open(base + "/iptv/play", {"id": found[0]["id"], "group": "group:Тестовий серіал", "index": "0"}); time.sleep(4); shot("episode-in-channels"); f = seen(32); check("a group is played one after the other too", s == 204 and f[:3] == names, (s, f)); f = seen(14); log("after the last one of the group", f, session(), top()); check("but not in a loop", not playing()[0] and "television.ui.MainActivity" in top(), (f, session(), top()))
    s, body = phone.open(base + "/iptv/lists"); m = re.search(r'name="id" value="([^"]+)"><div><b>Серіали</b>', body); check("the list of the series is there", m is not None, body[-600:]); phone.open(base + "/iptv/remove", {"id": m.group(1)})

def make_streams(folder, numbers, seconds):
    """Episodes made of small files: http://10.0.2.2:8000/<folder><number>/index.m3u8"""
    first = os.path.join(MEDIA, folder + str(numbers[0])); os.makedirs(first, exist_ok=True)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "testsrc=s=320x180:r=10", "-f", "lavfi", "-i", "sine=300", "-t", str(seconds), "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "20", "-c:a", "aac", "-b:a", "32k", "-f", "hls", "-hls_time", "6", "-hls_playlist_type", "vod", "-hls_segment_filename", os.path.join(first, "%03d.ts"), os.path.join(first, "index.m3u8")], check=True)
    for i in numbers[1:]: shutil.copytree(first, os.path.join(MEDIA, folder + str(i)), dirs_exist_ok=True)

def play_queue():
    """The titles of the queue, as the remote of VLC gets them"""
    found = None
    for _ in range(4):
        try: messages = json.loads(connected["phone"].open(connected["base"] + "/longpolling")[1])
        except ValueError: continue
        found = next(([x["title"] for x in m["medias"]] for m in reversed(messages) if m.get("type") == "play-queue"), found)
    return found

def played(names, seconds):
    """The names of the media which are played one after the other during this time"""
    found = []; end = time.time() + seconds
    while time.time() < end:
        p, d, _ = playing(); name = next((n for n in names if d and d.startswith(n)), None)
        if p and name and (not found or found[-1] != name): found.append(name)
        time.sleep(1)
    return found

def moves():
    """Something is moving on the screen: a video"""
    a = frame(); time.sleep(1.2); return a != frame()

def picture(timeout=20):
    """How many seconds the video takes to fill the middle of the screen, None if it stays black"""
    start = time.time()
    while time.time() - start < timeout:
        middle = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", screenshot(), "-vf", "crop=iw/2:ih/2,scale=32:18,format=gray", "-f", "rawvideo", "-"], capture_output=True).stdout
        if middle and sum(c > 24 for c in middle) > len(middle) * 0.6 and "VideoPlayerActivity" in top(): return round(time.time() - start, 1)
        time.sleep(0.5)
    return None

def wakefulness():
    """Awake, Dreaming (the screensaver) or Asleep (the standby)"""
    return " ".join(re.findall(r"mWakefulness=(\w+)", sh("dumpsys power")))

def dream():
    """Shows the screensaver of the TV at once"""
    # The one chosen by the emulators isn't always installed
    basic = "com.android.dreams.basic"
    if basic in sh("pm list packages " + basic): sh(f"settings put secure screensaver_components {basic}/{basic}.Colors")
    sh("settings put secure screensaver_enabled 1; settings put secure screensaver_activate_on_sleep 0"); out = sh("am start -n com.android.systemui/.Somnambulator")
    for _ in range(12):
        time.sleep(1)
        if wakefulness() == "Dreaming": time.sleep(2); return True
    log("no screensaver", out.strip()[-200:], sh("settings get secure screensaver_components").strip(), sh("pm list packages | grep -iE 'dream|backdrop'").split()); return False

def journal(): return [l.split("TV/Journal: ")[-1].strip() for l in sh("logcat -d -s TV/Journal").split("\n") if "TV/Journal" in l]

def prepare_fonts():
    """VLC reads all the fonts of the system once: the first video only appears after that, and it's long on an emulator"""
    phone, base = connected["phone"], connected["base"]; start = time.time()
    phone.open(base + "/play?id=0&path=" + urllib.parse.quote("http://10.0.2.2:8000/one.ts", safe="")); time.sleep(6)
    while time.time() - start < 150 and not (moves() and moves()): time.sleep(1)
    log("first video after", round(time.time() - start), "s", session()); key("BACK", wait=2.5)

def open_application():
    if PKG not in top(): sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(4)

@step
def sent_episodes():
    """Another application sends the addresses of the episodes one right after the other, with their names"""
    base = connected["base"]; phone = connected["phone"]; numbers = range(1, 7); make_streams("q", numbers, 45)
    names = [f"Серія {i} · Ззовні & всередині 2 сезон · Студія" for i in numbers]; quote = functools.partial(urllib.parse.quote, safe="")
    addresses = [f"{base}/play?id=0&path={quote(f'http://10.0.2.2:8000/q{i}/index.m3u8?token=a%2Fb&x={i}')}&title={quote(name)}" + ("&append=true" if i > 1 else "") for i, name in zip(numbers, names)]
    def send(together):
        """With one connection for all of them nothing is faster, otherwise each one has its own as in most applications"""
        a = time.time(); groups = [addresses] if together else [[x] for x in addresses]
        answers = [run("curl", "-sSk", "--max-time", "30", "-b", phone.jar, "-w", "%{http_code} ", *[x for address in g for x in ("-o", "/dev/null", address)]).strip() for g in groups]
        return " ".join(answers).split(), round(time.time() - a, 2)
    def cold():
        sh(f"am force-stop {PKG}"); time.sleep(2); sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1")
        for _ in range(60):
            if phone.open(base + "/wsticket")[0] == 200: break
            time.sleep(0.5)
        time.sleep(2)
    prepare_fonts()
    for n, (together, is_cold) in enumerate([(True, True), (True, True), (False, True), (True, True), (True, False), (True, False), (False, False), (True, False)], 1):
        cold() if is_cold else key("BACK", "BACK", wait=2)
        if not is_cold: sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(3)
        answers, duration = send(together); p = wait_playing(names[0], 20); q = play_queue(); log("sending", n, "cold" if is_cold else "opened before", answers, "in", duration, "s:", q, session(), top())
        check(f"sending {n}: the first episode plays and the others wait in their order, with their names", answers == ["200"] * len(names) and p and q == names, (answers, p, q, session()))
        seen = picture(); log("picture after", seen, "s")
        if not check(f"sending {n}: its picture is on the screen", seen is not None, (top(), session())): shot("black")
    time.sleep(3); key("DPAD_CENTER", wait=1.5); shot("episode-name"); check("its name is on the screen", names[0] in " ".join(filter(None, texts())), texts())
    key("DPAD_UP", "DPAD_UP", wait=0.6); log("focus", focused()); key("DPAD_CENTER", wait=2); shot("episode-queue"); log("queue on the screen", [x for x in texts() if x and "Серія" in x], top()); key("BACK", wait=1.5)
    if not playing()[0]: phone.open(base + "/playback-event?message=play")
    check("the video is on the screen", "VideoPlayerActivity" in top() and moves(), top())
    check("the next one follows by itself and keeps its name", wait_playing(names[1], 60), session()); check("with its picture", picture() is not None, top())
    phone.open(base + "/playback-event?message=next"); check("next works", wait_playing(names[2], 15), session()); check("with the picture too", picture() is not None, top()); time.sleep(3)
    q = play_queue(); check("the names are still there once the episodes have been opened", q == names, q)
    answers, duration = send(False); time.sleep(4); q = play_queue(); log("sent again", answers, q, session()); check("sending them again doesn't put them twice in the queue", q == names and wait_playing(names[0], 10), (q, session()))
    time.sleep(4); answers, duration = send(False); time.sleep(3); q = play_queue(); check("even when the first one is on the screen", q == names, q)
    # The same as in the application without a name, and an address which isn't a stream
    s, _ = phone.open(addresses[0].split("&title=")[0].replace("q1", "q2")); time.sleep(4); log("without a name", s, play_queue(), session()); s, _ = phone.open(addresses[1].replace("title=", "title=%20%0A&x=")); log("empty name", s)
    cold(); s, _ = phone.open(base + "/resume-playback"); time.sleep(8); q = play_queue(); log("after a restart", s, q, session(), top()); send(True); time.sleep(3)
    cold(); s, _ = phone.open(base + "/resume-playback"); time.sleep(8); q = play_queue(); log("after a restart", s, q, session(), top()); check("the names are still there after a restart", q == names, q); check("and the picture", picture() is not None, (top(), session()))
    key("BACK", "BACK", wait=2)

def send_series(name, folder, numbers):
    """Episodes sent by another application. Returns their names, and what the TV has answered"""
    phone, base = connected["phone"], connected["base"]; quote = functools.partial(urllib.parse.quote, safe=""); names = [f"Серія {i} · {name}" for i in numbers]
    return names, [phone.open(f"{base}/play?id=0&path={quote(f'http://10.0.2.2:8000/{folder}{i}/index.m3u8')}&title={quote(n)}" + ("&append=true" if i != numbers[0] else ""))[0] for i, n in zip(numbers, names)]

def command(message): return connected["phone"].open(connected["base"] + "/playback-event?message=" + message)[0]

def progress():
    """Seconds since the beginning of the video, as the remote of VLC gets them"""
    for _ in range(4):
        try: messages = json.loads(connected["phone"].open(connected["base"] + "/longpolling")[1])
        except ValueError: continue
        found = next((m for m in reversed(messages) if m.get("type") == "now-playing"), None)
        if found: return round(int(found.get("progress", 0)) / 1000)
    return None

def leave():
    """Goes back from the video. Returns what gets the focus then"""
    for _ in range(3):
        key("BACK", wait=3)
        if "VideoPlayerActivity" not in top(): break
    return focused() or ""

def start_again():
    """The application is started from nothing, as the next day"""
    key("HOME", wait=2); sh(f"am force-stop {PKG}"); time.sleep(2); sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(10)
    for _ in range(30):
        if connected["phone"].open(connected["base"] + "/wsticket")[0] == 200: break
        time.sleep(1)
    return focused() or ""

def wait_end(timeout):
    """The player closes by itself"""
    end = time.time() + timeout
    while time.time() < end and "VideoPlayerActivity" in top(): time.sleep(1)
    time.sleep(3); return focused() or ""

left = []

@step
def leave_series():
    """Only on demand, before upgrade: the version 21 has no way to go back to the series of a phone"""
    numbers = range(1, 4); make_streams("b", numbers, 300); open_application(); names, answers = send_series("Ззовні", "b", numbers); ok = wait_playing(names[0], 40); time.sleep(3); command("next")
    check("the second episode plays", ok and wait_playing(names[1], 30), (answers, session())); time.sleep(20); left.append(names[1]); log("left at", progress(), leave())

@step
def going_back():
    """The button of the first screen: the episode which has been left, at the same place, then the next ones"""
    numbers = range(1, 4); make_streams("b", numbers, 300); open_application(); open_tab("Відео"); names, answers = send_series("Ззовні", "b", numbers); button = lambda i: f"{CONTINUE} | {names[i]}"
    check("the episodes are sent", answers == [200] * 3 and wait_playing(names[0], 40), (answers, session())); time.sleep(3); command("next"); check("the second one plays", wait_playing(names[1], 20), session()); time.sleep(20)
    a = progress(); f = leave(); shot("continue"); log("left at", a, f, top()); check("the button has the focus once the episode is left, whatever the tab was", f == button(1) and "television.ui.MainActivity" in top(), (f, top(), texts()[:12]))
    key("DPAD_CENTER", wait=2); ok = wait_playing(names[1], 20); seen = picture(); b, q = progress(), play_queue(); log("continued at", b, q, "picture after", seen)
    check("it goes on from the same place", ok and seen is not None and None not in (a, b) and a - 8 <= b <= a + 40, (a, b, seen, session())); check("with the other episodes", q == names, q); f = leave(); check("it's offered again", f == button(1), f)
    key("DPAD_DOWN", wait=1); f = focused() or ""; check("down goes to the channels", re.match(r"\d+ \|", f) is not None, f)
    for _ in range(5):
        key("DPAD_UP", wait=1); f = focused() or ""
        if not re.match(r"\d+ \|", f): break
    check("up comes back to the button", f == button(1), f); key("DPAD_UP", wait=1.5); check("then to the tabs", focused_tab() == "Канали", focused())
    check("the channel is reached", select_channel("Загальні", 1), focused()); key("DPAD_CENTER", wait=2); check("a channel plays", wait_playing("Перший канал", 30), session()); time.sleep(12); f = leave(); t = offered()
    check("the focus stays on the channel", "Перший канал" in f, f); check("the channel doesn't take the place of the episode", t == names[1], t)
    open_tab("Більше"); f = start_again(); shot("continue-cold"); check("the episode is offered when the application starts, whatever the last tab was", f == button(1), (f, top()))
    key("DPAD_CENTER", wait=2); ok = wait_playing(names[1], 30); seen = picture(); q = play_queue(); log("continued at", progress(), q, "picture after", seen); check("and goes on", ok and seen is not None and q == names, (seen, q, session()))
    command("set-progress&id=288000"); time.sleep(4); log("credits", progress()); f = leave(); check("the next one is offered when the credits are left", f == button(2), (f, session()))
    key("DPAD_CENTER", wait=2); check("it plays", wait_playing(names[2], 20), session()); time.sleep(4); command("set-progress&id=292000"); f = wait_end(40); shot("nothing-to-continue")
    check("nothing is offered after the last one", offered() is None and "television.ui.MainActivity" in top(), (top(), texts()[:12])); check("the channels get the focus of the button", re.match(r"\d+ \|", f) is not None, f)
    # A list whose address is the one of a film: only its server can tell that it isn't a live channel, once the player is closed
    phone, base = connected["phone"], connected["base"]; film = "Фільм потоком"; phone.open(base + "/iptv/add", {"url": "http://10.0.2.2:8000/b1/index.m3u8", "epg": "", "name": film}); time.sleep(4)
    id = next((c["id"] for c in json.loads(phone.open(base + "/iptv/channels")[1])["channels"] if c["name"] == film), ""); s, body = phone.open(base + "/iptv/play", {"id": id, "group": "all"}); check("a film of the lists plays", s == 204 and wait_playing(film, 30), (s, body[:200], session())); time.sleep(20)
    a = progress(); leave(); time.sleep(4); t = offered(); check("it's offered too", t == film, t); open_tab("Канали"); key("DPAD_DOWN", wait=1.2); log(focused()); key("DPAD_CENTER", wait=2); ok = wait_playing(film, 30); picture(); b = progress()
    check("and goes on from the same place", ok and None not in (a, b) and a - 8 <= b <= a + 40, (a, b, session())); leave(); m = re.search(r'name="id" value="([^"]+)"><div><b>' + film, phone.open(base + "/iptv/lists")[1]); phone.open(base + "/iptv/remove", {"id": m.group(1)}) if m else log("not found", film)

@step
def sent_lists():
    """Seasons kept in the lists by another application, to watch several series at the same time"""
    phone, base = connected["phone"], connected["base"]; numbers = range(1, 5); make_streams("d", numbers, 60); one, two = "Ззовні 2 сезон · DniproFilm", "Перевізник & Ко"; names = [f"Серія {i}" for i in numbers]
    def save(name, mark, numbers, device=phone, text=None):
        text = "#EXTM3U\n" + "".join(f"#EXTINF:-1,Серія {i}\nhttp://10.0.2.2:8000/d{i}/index.m3u8?token=a%2Fb&s={mark}\n" for i in numbers) if text is None else text
        s, body = device.open(base + "/iptv/save", {"name": name, "list": text}); time.sleep(2.5); return s
    def season(name):
        """What the phones see"""
        state = json.loads(phone.open(base + "/iptv/channels")[1]); index = [i for i, g in enumerate(state["groups"]) if g["name"] == name]
        return index, [c["name"] for c in state["channels"] if c["group"] in index]
    s = save(one, 1, [1], Phone()); check("an unknown device can't send a list", s == 401 and season(one) == ([], []), s)
    wrong = [save("", 1, [1]), save(one, 1, [1], text=""), save(one, 1, [1], text="#EXTM3U\n"), save(" \n", 1, [1])]; check("an empty list is refused", wrong == [400] * 4 and season(one) == ([], []), (wrong, season(one)))
    s = save(one, 1, [1, 2, 3]); check("a season is one list", s == 204 and season(one) == ([0], names[:3]), (s, season(one))); s = save(one, 1, numbers); check("sent again, it takes the place of the previous one", s == 204 and season(one) == ([0], names), (s, season(one)))
    s = save(two, 2, [1, 2]); check("another one is added", s == 204 and season(two) == ([1], names[:2]) and season(one) == ([0], names), (s, season(two), season(one)))
    s, body = phone.open(base + "/iptv/lists"); check("both are in the lists", body.count("Надіслано з іншого пристрою") == 2 and f"<b>{one}</b>" in body and "index.m3u8" not in body, body[-1500:])
    open_application(); open_tab("Канали"); time.sleep(1); shot("seasons"); t = texts(); check("the TV shows them before the groups of the channels", one in t and two in t and t.index(one) < t.index(two) < t.index("Загальні"), t)
    check("the episode is reached", select_channel(one, 1), focused()); shot("season"); key("DPAD_CENTER", wait=2); seen = played(names, 80); a = progress(); f = leave(); log(seen, "left at", a, f); check("the episodes follow each other", seen == names[:2], seen); check("the last one is offered with the name of its season", f == f"{CONTINUE} | Серія 2 · {one}", f)
    check("the other season is reached", select_channel(two, 1), focused()); key("DPAD_CENTER", wait=2); check("its episode plays", wait_playing("Серія 1", 20), session()); time.sleep(12); f = leave(); check("the focus stays in the list", f.startswith("1 |"), f); t = offered(); check("this one is offered now", t == f"Серія 1 · {two}", t)
    f = open_group(one); shot("season-again"); check("the first season opens where it has been left", f.startswith("2 |"), f); key("DPAD_CENTER", wait=2); ok = wait_playing("Серія 2", 20); picture(); b = progress(); check("the episode goes on from the same place", ok and None not in (a, b) and a - 5 <= b <= a + 25, (a, b, session())); key("CHANNEL_UP", wait=2); check("the keys go through the season", wait_playing("Серія 3", 15), session()); time.sleep(12)
    f = start_again(); check("offered after a restart", f == f"{CONTINUE} | Серія 3 · {one}", f); before = dict(hits); s = save(one, 3, numbers); key("DPAD_CENTER", wait=2); ok = wait_playing("Серія 3", 30); seen = picture(); new = [k for k in hits if "s=3" in k and hits[k] > before.get(k, 0)]
    check("it goes on with the addresses which have been sent since", s == 204 and ok and seen is not None and any(k.startswith("/d3/") for k in new), (s, session(), new)); key("CHANNEL_UP", wait=2); check("with its neighbours", wait_playing("Серія 4", 15), session()); time.sleep(4)
    command("set-progress&id=56000"); f = wait_end(40); log("after the last one", f); check("nothing is offered after the end of the season", offered() is None and "television.ui.MainActivity" in top(), (top(), texts()[:12])); f = open_group(one); check("the season starts again from its first episode", f.startswith("1 |"), f)
    body = phone.open(base + "/iptv/lists")[1]
    for name in (one, html.escape(two)):
        m = re.search(r'name="id" value="([^"]+)"><div><b>' + re.escape(name) + "</b>", body); phone.open(base + "/iptv/remove", {"id": m.group(1)}) if m else check(f"{name} can be removed", False, body[-1500:])
    time.sleep(2); check("they can be removed", season(one) == season(two) == ([], []), (season(one), season(two))); t = texts(); check("also from the TV", one not in t and "Перший канал" in t, t)

def writing():
    """What is bright at the bottom of the screen: with a black video, these are the subtitles"""
    raw = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", screenshot(), "-vf", "crop=iw:ih*0.35:0:ih*0.65,scale=480:96,format=gray", "-f", "rawvideo", "-"], capture_output=True).stdout
    return sum(c > 140 for c in raw)

def text_tracks():
    """Names of the subtitles and the chosen one, as the phone gets them"""
    for _ in range(5):
        try: messages = json.loads(connected["phone"].open(connected["base"] + "/longpolling")[1])
        except ValueError: continue
        found = next((m for m in reversed(messages) if m.get("type") == "now-playing"), None)
        if found: return [x["name"] for x in found.get("subtitleTracks", [])], [x["id"] for x in found.get("subtitleTracks", [])], found.get("currentSubtitleTrack")
    return None, None, None

@step
def subtitles():
    """Subtitles sent with the episodes: they are shown by themselves, until someone disables them"""
    phone, base = connected["phone"], connected["base"]; root = "http://10.0.2.2:8000"; quote = functools.partial(urllib.parse.quote, safe=""); numbers = range(1, 5); first = os.path.join(MEDIA, "k1"); os.makedirs(first, exist_ok=True)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", "color=c=black:s=640x360:r=10", "-f", "lavfi", "-i", "sine=300", "-t", "300", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "20", "-c:a", "aac", "-b:a", "32k", "-f", "hls", "-hls_time", "6", "-hls_playlist_type", "vod", "-hls_segment_filename", os.path.join(first, "%03d.ts"), os.path.join(first, "index.m3u8")], check=True)
    for i in numbers[1:]: shutil.copytree(first, os.path.join(MEDIA, f"k{i}"), dirs_exist_ok=True)
    stamp = lambda s: f"{s // 60:02d}:{s % 60:02d}.000"
    for i in (1, 2): open(os.path.join(MEDIA, f"k{i}.vtt"), "w", encoding="utf-8").write("WEBVTT\n\n" + "".join(f"{stamp(s)} --> {stamp(s + 10)}\nНАПИС ЇЖАКА {i}\n\n" for s in range(0, 300, 10)))
    # Another kind of file, which doesn't tell what it is
    open(os.path.join(MEDIA, "k2en"), "w", encoding="utf-8").write("".join(f"{n}\n00:{stamp(s).replace('.', ',')} --> 00:{stamp(s + 10).replace('.', ',')}\nENGLISH WRITING\n\n" for n, s in enumerate(range(0, 300, 10), 1)))
    names = [f"Серія {i} · Субтитри" for i in numbers]; sub = lambda i: "".join("&subtitles=" + quote(f"{root}/{x}") for x in {1: ["k1.vtt?token=a%2Fb"], 2: ["k2en#English", "k2.vtt#Українські"], 4: ["absent.vtt"]}.get(i, []))
    def send(): return [phone.open(f"{base}/play?id=0&path={quote(f'{root}/k{i}/index.m3u8')}&title={quote(n)}{sub(i)}" + ("&append=true" if i > 1 else ""))[0] for i, n in zip(numbers, names)]
    def look(name, title, expected):
        """The buttons of the player are gone after a few seconds, and the first writing with them: it's lost when the video comes late"""
        ok = wait_playing(title, 30); time.sleep(12); w, tracks = writing(), text_tracks(); shot("subtitles-" + name.split(":")[0].replace(" ", "-")); log(name, w, tracks, session(), top())
        check(name, ok and "VideoPlayerActivity" in top() and (w > 100) == expected and (tracks[2] not in (None, "-1")) == expected, (ok, w, tracks, top())); return tracks
    # The fonts are also needed for the subtitles
    prepare_fonts(); open_application(); answers = send(); look("they are shown", names[0], True); check("the episodes are sent", answers == [200] * 4, answers); check("their address is the one which has been sent", hits.get("/k1.vtt?token=a%2Fb", 0) > 0, [k for k in hits if "vtt" in k])
    command("next"); tracks = look("the next ones too", names[1], True); check("the other ones can be chosen, with their names", tracks[0] == ["Disable", "English", "Українські"], tracks); command("next"); tracks = look("an episode without subtitles", names[2], False); check("nothing is left of the previous ones", tracks[0] == [], tracks)
    command("next"); tracks = look("missing subtitles", names[3], False); a = progress(); time.sleep(4); b = progress(); check("the episode plays without them", b is not None and a is not None and b > a and hits.get("/absent.vtt", 0) > 0 and not any("absent" in x for x in texts()), (a, b, texts()[:6]))
    send(); wait_playing(names[0], 30); time.sleep(14); f = leave(); check("the episode is offered", f == f"{CONTINUE} | {names[0]}", f); key("DPAD_CENTER", wait=2); tracks = look("still there when it goes on", names[0], True)
    command("set-subtitle-track&stringValue=-1"); time.sleep(3); look("disabled", names[0], False); command("next"); tracks = look("also for the next episode", names[1], False); check("where they can be chosen", len(tracks[1] or []) > 0, tracks)
    f = start_again(); key("DPAD_CENTER", wait=2); tracks = look("and after a restart", names[1], False); shown = [i for i in tracks[1] or [] if i != "-1"]; command("set-subtitle-track&stringValue=" + (shown[0] if shown else "0")); time.sleep(3); look("chosen again", names[1], True)
    key("CAPTIONS", wait=2.5); t = texts(); shot("subtitles-list"); check("the names are on the screen", "English" in t and "Українські" in t, t); key("BACK", wait=2); leave()
    other = "Серія 5 · Субтитри"; phone.open(f"{base}/play?id=0&path={quote(root + '/k4/index.m3u8?5')}&title={quote(other)}" + "".join("&subtitles=" + quote(root + x) for x in ("/absent.vtt?5#English", "/k2.vtt?5#Українські")))
    tracks = look("the other language when the first one is missing", other, True); check("with its name", tracks[0] == ["Disable", "Українські"], tracks); leave()
    s, body = phone.open(base + "/iptv/save", {"name": "Сезон із субтитрами", "list": "#EXTM3U\n" + "".join(f"#EXTINF:-1,Серія {i}\n" + (f"#EXTVLCOPT:sub-file={root}/k{i}.vtt?list#Мова {i}\n" if i < 3 else "") + f"{root}/k{i}/index.m3u8?list\n" for i in (1, 2, 3))}); time.sleep(3)
    check("the season is there", s == 204 and select_channel("Сезон із субтитрами", 1), (s, body[:200], focused())); key("DPAD_CENTER", wait=2); tracks = look("in a season of the lists", "Серія 1", True); check("with its name too", tracks[0] == ["Disable", "Мова 1"], tracks); key("CHANNEL_UP", wait=2); look("and its next episode", "Серія 2", True); key("CHANNEL_UP", wait=2); look("not the one which has none", "Серія 3", False); leave()
    m = re.search(r'name="id" value="([^"]+)"><div><b>Сезон із субтитрами</b>', phone.open(base + "/iptv/lists")[1]); phone.open(base + "/iptv/remove", {"id": m.group(1)}) if m else log("not found")

def late():
    """How long after the picture the subtitles come, in seconds: both are in a video of the screen, see subtitles_sync"""
    film = os.path.join(MEDIA, "late.mp4"); width, height = 320, 180; size = width * height
    sh("rm -f /sdcard/late.mp4"); said = sh("screenrecord --size 640x360 --time-limit 14 /sdcard/late.mp4"); run("adb", "pull", "/sdcard/late.mp4", film)
    raw = subprocess.run(["ffmpeg", "-loglevel", "error", "-i", film, "-vf", f"fps=25,scale={width}:{height},format=gray", "-f", "rawvideo", "-"], capture_output=True).stdout
    def starts(top, bottom, least):
        lit = [sum(c > 140 for c in raw[i + top * width:i + bottom * width]) > least for i in range(0, len(raw) - size + 1, size)]
        return [i / 25 for i in range(1, len(lit)) if lit[i] and not lit[i - 1]]
    pictures, writings = starts(5, 50, 7000), starts(120, 180, 15); found = sorted(min((w - p for w in writings), key=abs) for p in pictures) if writings else []
    log("pictures", pictures, "writings", writings, said.strip()[:200]); return round(found[len(found) // 2], 2) if found else None

@step
def subtitles_sync():
    """libVLC follows the clock of the files of a stream, which seldom starts at 0. The one of the subtitles does"""
    phone, base = connected["phone"], connected["base"]; root = "http://10.0.2.2:8000"; quote = functools.partial(urllib.parse.quote, safe="")
    # The top of the picture is white at the same time as there is something to read
    picture = "color=c=black:s=640x360:r=20,drawbox=w=640:h=120:color=white:t=fill:enable='gte(t,4)*lt(mod(t,4),2)'"
    for name, kind, options in (("y1", "ts", []), ("y2", "ts", ["-output_ts_offset", "8.6"]), ("y3", "m4s", ["-hls_segment_type", "fmp4"])):
        folder = os.path.join(MEDIA, name); os.makedirs(folder, exist_ok=True)
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", picture, "-f", "lavfi", "-i", "sine=300", "-t", "300", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "40", "-c:a", "aac", "-b:a", "32k", "-f", "hls", "-hls_time", "6", "-hls_playlist_type", "vod", *options, "-hls_segment_filename", os.path.join(folder, "%03d." + kind), os.path.join(folder, "index.m3u8")], check=True)
    stamp = lambda s: f"00:{s // 60:02d}:{s % 60:02d},000"; open(os.path.join(MEDIA, "y.srt"), "w").write("".join(f"{n}\n{stamp(s)} --> {stamp(s + 2)}\nMMMMMMMMMMMMMMM\n\n" for n, s in enumerate(range(4, 184, 4), 1)))
    def send(address, title, more=""): return phone.open(f"{base}/play?id=0&path={quote(root + address)}&title={quote(title)}&subtitles={quote(root + '/y.srt')}{more}")[0]
    # Without the buttons of the player
    def measure(title, seconds=10): ok = wait_playing(title, 30); time.sleep(seconds); return late() if ok else None
    def chosen(name, title, seconds=10): d = measure(title, seconds); check(name, d is not None and 0.35 < d < 0.65, (d, session(), top()))
    prepare_fonts(); open_application()
    for name, folder in (("a clock which starts at 1.4 s", "y1"), ("a clock which starts at 10 s", "y2"), ("files of another kind", "y3")):
        s = send(f"/{folder}/index.m3u8", name); d = measure(name); check(f"{name}: the subtitles come with the picture", s == 200 and d is not None and abs(d) < 0.15, (s, d, session(), top()))
    names = [f"Серія {i} · Затримка" for i in (1, 2)]; send("/y1/index.m3u8?1", names[0]); send("/y1/index.m3u8?2", names[1], "&append=true"); wait_playing(names[0], 30); time.sleep(8); key(*["H"] * 10, wait=0.3); shot("delay")
    chosen("half a second later, as chosen", names[0], 6); command("next"); chosen("the next episode too", names[1]); leave()
    start_again(); key("DPAD_CENTER", wait=2); chosen("and after a restart", names[1]); key(*["G"] * 10, wait=0.3); d = measure(names[1], 6); check("until it's removed", d is not None and abs(d) < 0.15, d); leave(); log(journal())

@step
def subtitles_of_another_version():
    """The subtitles are often made for a version which has a few seconds more at the beginning: they are moved to where someone speaks"""
    phone, base = connected["phone"], connected["base"]; root = "http://10.0.2.2:8000"; quote = functools.partial(urllib.parse.quote, safe=""); names = {i: f"Серія {i} · Голоси" for i in (1, 2, 3)}
    stamp = lambda s: f"00:{int(s) // 60:02d}:{int(s) % 60:02d},{round(s % 1 * 1000) % 1000:03d}"; shifts = {1: 4.8, 2: 4.7, 3: 1.5}
    for i, shift in shifts.items():
        # The top of the picture is white and there is a noise at the same time: someone speaks
        r = random.Random(i); phrases = []; s = 3.0
        while s < 290: e = s + r.uniform(0.8, 3); phrases.append((round(s, 2), round(e, 2))); s = e + 0.4 + (r.uniform(2, 12) if r.random() < 0.15 else r.uniform(0, 1.6))
        speaks = "+".join(f"between(t,{a},{b})" for a, b in phrases); folder = os.path.join(MEDIA, f"z{i}"); os.makedirs(folder, exist_ok=True)
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-f", "lavfi", "-i", f"color=c=black:s=640x360:r=20,drawbox=w=640:h=120:color=white:t=fill:enable='{speaks}'", "-f", "lavfi", "-i", f"anoisesrc=a=0.4:c=pink:r=44100,volume=0.03:enable='not({speaks})'",
            "-t", "300", "-c:v", "libx264", "-preset", "ultrafast", "-pix_fmt", "yuv420p", "-g", "40", "-c:a", "aac", "-b:a", "64k", "-ac", "2", "-f", "hls", "-hls_time", "5", "-hls_playlist_type", "vod", "-hls_segment_filename", os.path.join(folder, "%03d.ts"), os.path.join(folder, "index.m3u8")], check=True)
        open(os.path.join(MEDIA, f"z{i}.srt"), "w").write(f"1\n00:00:00,100 --> {stamp(shift)}\nMade for another version\n\n" + "".join(f"{n}\n{stamp(a + shift)} --> {stamp(b + shift)}\nMMMMMMMMMMMMMMM\n\n" for n, (a, b) in enumerate(phrases, 2)))
    def found(): return [x for x in journal() if "moved by" in x]
    def wait_for(condition, timeout):
        start = time.time()
        while time.time() - start < timeout:
            if condition(): return round(time.time() - start, 1)
            time.sleep(0.5)
    def are_right(name, seconds=6): time.sleep(seconds); d = late(); tracks = text_tracks(); check(name, d is not None and abs(d) < 0.3, (d, tracks, session(), top())); check(f"{name}: they are listed once", tracks[0] == ["Disable", "English"] and tracks[2] not in (None, "-1"), tracks)
    prepare_fonts(); open_application(); before = len(found())
    for i in names: phone.open(f"{base}/play?id=0&path={quote(f'{root}/z{i}/index.m3u8')}&title={quote(names[i])}&subtitles={quote(f'{root}/z{i}.srt#English')}" + ("&append=true" if i > 1 else ""))
    ok = wait_playing(names[1], 40); time.sleep(1); shot("matching"); seconds = wait_for(lambda: len(found()) > before, 60); log("compared after", seconds, found()[before:]); check("they are compared with the voices", ok and seconds is not None, (ok, journal()[-8:])); are_right("the first episode")
    asked = lambda i: sum(n for k, n in hits.items() if k.startswith(f"/z{i}/")); command("next"); ok = wait_playing(names[2], 30); seconds = wait_for(lambda: (text_tracks()[2] or "-1") != "-1", 12); log("shown after", seconds, found()[before:]); check("the next one has them at once", ok and seconds is not None and seconds < 8, (ok, seconds)); are_right("the next episode")
    before = len(found()); command("next"); ok = wait_playing(names[3], 30); seconds = wait_for(lambda: len(found()) > before, 60); log("compared after", seconds, found()[before:]); check("another episode can need something else", ok and seconds is not None, (ok, journal()[-8:])); are_right("the last episode"); shot("matched")
    leave(); before = len(found()); count = asked(3); start_again(); key("DPAD_CENTER", wait=2); ok = wait_playing(names[3], 30); are_right("the same one after a restart", 12); check("it isn't compared again", ok and not any("moved by" in x for x in journal()[-4:]), journal()[-8:]); log("files", asked(3) - count); leave(); log(journal()[-40:])

@step
def sent_anywhere():
    """What another device sends is shown whatever was on the TV, even nothing"""
    base = connected["base"]; phone = connected["phone"]; numbers = range(1, 4); make_streams("q", numbers, 24); quote = functools.partial(urllib.parse.quote, safe="")
    names = [f"Серія {i} · Звідусіль" for i in numbers]; sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    def send(i): return phone.open(f"{base}/play?id=0&path={quote(f'http://10.0.2.2:8000/q{i}/index.m3u8')}&title={quote(names[i - 1])}" + ("&append=true" if i > 1 else ""))[0]
    def menu():
        open_application()
        for _ in range(4):
            if "television.ui.MainActivity" in top(): return True
            key("BACK", wait=2)
    def other(): key("HOME", wait=4); return True
    def asleep(): key("SLEEP", wait=6); return wakefulness() == "Asleep"
    for name, *states in (("from the menu", menu), ("from another application", menu, other), ("under the screensaver", menu, dream), ("under the screensaver of another application", menu, other, dream), ("in standby", menu, asleep), ("in standby, in another application", menu, other, asleep)):
        ready = [s() for s in states]; before = (top(), wakefulness())
        if not ready[-1]: log(name, "can't be tested here", before); key("WAKEUP", wait=3); continue
        sh("logcat -c"); start = time.time(); s = send(1); duration = round(time.time() - start, 1); others = [send(2), send(3)]; seen = picture(25); time.sleep(4); stays = picture(4); q = play_queue()
        log("sent", name, before, s, "in", duration, "s", others, "picture after", seen, "s", stays, top(), wakefulness(), q, journal())
        if not check(f"sent {name}: it's on the screen", [s] + others == [200] * 3 and None not in (seen, stays) and wakefulness() == "Awake" and playing()[0] and q == names, (s, others, seen, stays, top(), wakefulness(), q)): shot("sent")
        check(f"sent {name}: the other device doesn't wait too long", duration < 7.5, duration)
        key("BACK", wait=2.5)
    menu()
    if dream():
        other = Phone(); s, id = other.open(base + "/connect/ask", {}); time.sleep(5); t = texts(); shot("request-over-screensaver"); log(s, top(), wakefulness(), focused(), t)
        check("a device asking to be connected is shown instead of the screensaver", s == 200 and "DeviceRequestActivity" in top() and wakefulness() == "Awake", (s, top(), t)); key("DPAD_CENTER", wait=1.5)
        s, body = other.open(base + "/connect/answer", {"id": id}); check("and can be accepted", s == 204, (s, body[:200])); menu()
    if dream():
        state = json.loads(phone.open(base + "/iptv/channels")[1]); id = next(c["id"] for c in state["channels"] if c["name"] == "Перший канал"); s, _ = phone.open(base + "/iptv/play", {"id": id, "group": "all"}); seen = picture(25); time.sleep(4); log("channel", s, seen, top(), session())
        check("a channel chosen on the phone is shown instead of the screensaver", s == 204 and seen is not None and "VideoPlayerActivity" in top() and current() == "Перший канал", (s, seen, top(), session())); key("BACK", wait=2.5)

@step
def series_lists():
    """The episodes of a channel list are played until the last one, the live channels are opened again"""
    global hls_down
    base = connected["base"]; phone = connected["phone"]; root = "http://10.0.2.2:8000"; names = ["Серія 1", "Серія 2", "Серія 3"]; make_streams("q", range(1, 4), 24); make_hls()
    for i in (1, 2, 3): subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", os.path.join(MEDIA, "loop.mp4"), "-c", "copy", "-movflags", "+faststart", os.path.join(MEDIA, f"ep{i}.mp4")], check=True)
    def write(name, group, file): open(os.path.join(MEDIA, name), "w", encoding="utf-8").write("#EXTM3U\n" + "".join(f'#EXTINF:-1 group-title="{group}",{n}\n{root}/{file.format(i)}\n' for i, n in enumerate(names, 1)))
    write("short.m3u", "Короткі серії", "q{}/index.m3u8"); write("files.m3u", "Серії файлами", "ep{}.mp4"); prepare_fonts()
    for name, file in (("Короткі", "short.m3u"), ("Файли", "files.m3u"), ("Прямий ефір", "hls.m3u")): phone.open(base + "/iptv/add", {"url": f"{root}/{file}", "epg": "", "name": name})
    time.sleep(4)
    def choose(group):
        open_application()
        state = json.loads(phone.open(base + "/iptv/channels")[1]); index = [g["name"] for g in state["groups"]].index(group); id = next(c["id"] for c in state["channels"] if c["group"] == index)
        return phone.open(base + "/iptv/play", {"id": id, "group": "group:" + group, "index": "0"})[0]
    for group, seconds in (("Короткі серії", 100), ("Серії файлами", 60)):
        s = choose(group); f = played(names, seconds); log(group, s, f, session(), top())
        check(f"{group}: each one is played once", s == 204 and f == names, (s, f)); check(f"{group}: the player closes after the last one", not playing()[0] and "television.ui.MainActivity" in top(), (session(), top()))
    # The last one again: the remote still goes in a loop
    s = choose("Короткі серії"); wait_playing("Серія 1", 20); key("CHANNEL_DOWN", wait=6); check("the key of the previous channel goes to the last one", wait_playing("Серія 3", 15), session()); key("CHANNEL_UP", wait=6); check("the key of the next channel comes back to the first one", wait_playing("Серія 1", 15), session()); key("BACK", wait=2.5)
    s = choose("HLS"); ok = wait_playing("Канал HLS 1", 30); time.sleep(12)
    m = next((m for m in json.loads(phone.open(base + "/longpolling")[1]) if m.get("type") == "now-playing"), {}); log("live", s, ok, "length", m.get("duration"), "position", m.get("progress"), "address", m.get("uri"), session())
    before = sum(v for k, v in hits.items() if k.startswith("/hls/1.m3u8")); sh("logcat -c"); hls_down = True; time.sleep(25); log("while the server is down", session(), top()); hls_down = False; time.sleep(30)
    after = sum(v for k, v in hits.items() if k.startswith("/hls/1.m3u8")); journal = [l.split("TV/Journal: ")[-1] for l in sh("logcat -d -s TV/Journal").split("\n") if "TV/Journal" in l]; log("live again", before, after, session(), top(), journal)
    check("a live channel made of small files is opened again", ok and any("has stopped" in l for l in journal) and playing()[0] and current() == "Канал HLS 1" and "VideoPlayerActivity" in top(), (session(), top(), journal)); check("and its picture moves", moves(), top()); key("BACK", wait=2.5)
    time.sleep(3); t = offered(); check("it can't be continued", t is None or "HLS" not in t, t)
    s, body = phone.open(base + "/iptv/lists")
    for name in ("Короткі", "Файли", "Прямий ефір"):
        m = re.search(r'name="id" value="([^"]+)"><div><b>' + name + "</b>", body); phone.open(base + "/iptv/remove", {"id": m.group(1)}) if m else log("not found", name)

class Listener:
    """A device which opens the live connection of the remote of VLC"""
    def __init__(self, base):
        import base64, socket, ssl
        u = urllib.parse.urlparse(base); self.socket = socket.create_connection((u.hostname, u.port), timeout=5); self.data = b""
        if u.scheme == "https": context = ssl._create_unverified_context(); context.set_alpn_protocols(["http/1.1"]); self.socket = context.wrap_socket(self.socket)
        self.socket.sendall((f"GET /echo HTTP/1.1\r\nHost: {u.netloc}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {base64.b64encode(os.urandom(16)).decode()}\r\n"
            "Sec-WebSocket-Version: 13\r\nSec-WebSocket-Protocol: player\r\n\r\n").encode())
        while b"\r\n\r\n" not in self.data:
            received = self.socket.recv(4096)
            if not received: raise ConnectionError("closed without an answer")
            self.data += received
        head, self.data = self.data.split(b"\r\n\r\n", 1); self.status = head.decode().split("\r\n")[0]
    def send(self, **message):
        text = json.dumps(message).encode(); mask = os.urandom(4); size = bytes([0x80 | len(text)]) if len(text) < 126 else bytes([0x80 | 126]) + len(text).to_bytes(2, "big")
        self.socket.sendall(b"\x81" + size + mask + bytes(c ^ mask[i % 4] for i, c in enumerate(text)))
    def messages(self, seconds):
        """What is received during this time"""
        found = []; end = time.time() + seconds; self.socket.settimeout(0.5)
        while time.time() < end:
            try: received = self.socket.recv(65536)
            except TimeoutError: received = None
            if received == b"": break
            self.data += received or b""
            while len(self.data) >= 2:
                size = self.data[1] & 127; start = 2
                if size == 126: size = int.from_bytes(self.data[2:4], "big"); start = 4
                elif size == 127: size = int.from_bytes(self.data[2:10], "big"); start = 10
                if len(self.data) < start + size: break
                if self.data[0] & 15 == 1: found.append(self.data[start:start + size].decode())
                self.data = self.data[start + size:]
        return found

@step
def live_connection():
    """The live connection of the remote of VLC only tells what is played to the accepted devices"""
    phone, base = connected["phone"], connected["base"]; phone.open(base + "/iptv/add", {"url": "http://10.0.2.2:8000/secret.m3u", "epg": "", "name": "Секретний"}); time.sleep(3)
    open_application()
    state = json.loads(phone.open(base + "/iptv/channels")[1]); id = next(c["id"] for c in state["channels"] if c["name"] == "Канал з паролем"); s, _ = phone.open(base + "/iptv/play", {"id": id, "group": "all"}); check("a channel is playing", s == 204 and wait_playing("Канал з паролем", 30), session())
    run("adb", "forward", "tcp:8080", "tcp:8080")
    for name, address in (("encrypted", base), ("not encrypted", "http://127.0.0.1:8080")):
        try: stranger = Listener(address)
        except (OSError, IndexError) as e: log(name, "refused", repr(e)); continue
        first = stranger.messages(8); stranger.send(message="hello"); second = stranger.messages(6); stranger.send(message="hello", authTicket="x" * 45); second += stranger.messages(6)
        log(name, stranger.status, "without a word", len(first), "after its messages", [m[:90] for m in second]); check(f"a stranger learns nothing ({name})", not first and all('"auth"' in m for m in second), (first[:1], second[:3]))
    ticket = phone.open(base + "/wsticket")[1]; friend = Listener(base); friend.send(message="hello", authTicket=ticket); m = friend.messages(8); now = [json.loads(x) for x in m if '"now-playing"' in x]; log("accepted", len(m), now[:1])
    check("an accepted device is told what is played", bool(now) and now[0]["title"] == "Канал з паролем", m[:3]); check("but not the address with the password of the provider", bool(m) and not any("Secret" in x for x in m) and now[0]["uri"].startswith("channel:"), [x[:400] for x in m if "Secret" in x][:2])
    s, body = phone.open(base + "/longpolling"); check("the same without the live connection", "Secret" not in body, body[:400]); key("BACK", wait=2.5)
    s, body = phone.open(base + "/iptv/lists"); m = re.search(r'name="id" value="([^"]+)"><div><b>Секретний</b>', body); phone.open(base + "/iptv/remove", {"id": m.group(1)}) if m else log("not found")

@step
def stress():
    """Changes the channel at any moment of its opening. It's long: only run on demand, with [steps: ..., stress]"""
    import random
    phone, base = connected["phone"], connected["base"]
    make_hls(); s, _ = phone.open(base + "/iptv/add", {"name": "HLS", "url": "http://10.0.2.2:8000/hls.m3u"}); check("the HLS channels are added", s == 200, s); time.sleep(3)
    names = dict(re.findall(r'"id":"(\w+)","name":"([^"]+)"', phone.open(base + "/iptv/channels")[1])); kinds = {}
    for i, name in names.items(): kinds.setdefault("HLS" if " HLS " in name else "TS" if re.match(r"Канал \d", name) else "other", []).append(i)
    log("channels", {k: len(v) for k, v in kinds.items()}); check("all kinds of channels are there", len(kinds) == 3 and len(kinds["HLS"]) == 8, kinds.keys())
    for i in kinds["HLS"][:2]: phone.open(base + "/iptv/play", {"id": i, "group": "all"}); check("an HLS channel plays", wait_playing(names[i], 20), session()); time.sleep(6); shot("hls"); log(session())
    chance = random.Random(int(os.environ.get("SEED", "7"))); end = time.time() + 60 * float(os.environ.get("STRESS_MINUTES", "20")); n = 0; slowest = 0
    while time.time() < end:
        kind = chance.choices(["TS", "HLS", "other"], [5, 4, 1])[0]; i = chance.choice(kinds[kind])
        a = time.time(); s, body = phone.open(base + "/iptv/play", {"id": i, "group": "all"}, "--max-time", "8"); n += 1; duration = time.time() - a; slowest = max(slowest, duration)
        if s != 204 or duration > 4:
            log("change", n, names[i], "status", s, "after", round(duration, 1), "s", body[:200]); shot("frozen"); key("DPAD_UP", wait=12); check("the application still answers", False, n); break
        time.sleep(chance.uniform(0.1, 1.8))
        if n % 50 == 0: log("changes", n, current(), top().split("/")[-1], "slowest answer", round(slowest, 1), "s")
        # Also from time to time a channel which is really watched
        if n % 100 == 0:
            i = chance.choice(kinds["TS"] + kinds["HLS"]); phone.open(base + "/iptv/play", {"id": i, "group": "all"}); check("the chosen channel plays", wait_playing(names[i], 25), (names[i], session()))
    log("changes of channel", n); i = kinds["TS"][0]; phone.open(base + "/iptv/play", {"id": i, "group": "all"}); check("a channel is playing", wait_playing(names[i], 25), session())

def reload_lists():
    open_tab("Канали"); key("DPAD_DOWN", wait=1.2)
    for _ in range(25):
        f = focused() or ""
        if f.startswith("Оновити"): break
        key("DPAD_LEFT" if re.match(r"\d+ \|", f) else "DPAD_DOWN", wait=0.4)
    log("focus", focused()); key("DPAD_CENTER", wait=5)

def set_user_agent(value):
    open_tab("Більше"); key("DPAD_DOWN", wait=1.2); key("DPAD_CENTER", wait=4)
    for _ in range(14):
        if (focused() or "").startswith("Додатково"): break
        key("DPAD_DOWN", wait=0.5)
    log("category", focused()); key("DPAD_RIGHT", wait=1)
    for _ in range(40):
        if "HTTP-браузер" in (focused() or ""): break
        key("DPAD_DOWN", wait=0.35)
    log("setting", focused()); key("DPAD_CENTER", wait=2)
    if value: sh(f"input text {value}")
    else: key("DEL", wait=0.5)
    time.sleep(1); shot("user-agent"); key("ENTER", wait=2); log("after", focused())
    for _ in range(4):
        if "MainActivity" in top(): break
        key("BACK", wait=1.5)

@step
def user_agent():
    """The player has its own name for the servers, or the one of the settings"""
    log("agents", {k: sorted(map(str, v)) for k, v in agents.items()})
    names = {str(a) for path, v in agents.items() for a in v}
    check("no server is told about VLC or the TV", not any(re.search("vlc|dalvik|android", a, re.I) for a in names), names)
    check("the list, the guide, the logo and the channels get the same name", all(last.get(x) == "Player/1.0" for x in ("/list.m3u", "/guide.xml", "/logo.png", "/two.ts", "/dead.ts")), last)
    set_user_agent("Custom/2.0"); reload_lists(); check("the list gets the name of the settings", last.get("/list.m3u") == "Custom/2.0", last)
    select_channel("Загальні", 2); key("DPAD_CENTER", wait=2); wait_playing("Другий канал HD", 30); time.sleep(2)
    check("the channel too", last.get("/two.ts") == "Custom/2.0", last); key("BACK", wait=2.5)
    set_user_agent(""); reload_lists(); check("without it the list gets the usual name", last.get("/list.m3u") == "Player/1.0", last)

@step
def phone_browser():
    """A real browser of a phone: the page of the QR code, the channel lists, the remote"""
    from playwright.sync_api import sync_playwright
    global count
    open_tab("Більше")
    for _ in range(4):
        if "Підключити телефон" in (focused() or ""): break
        key("DPAD_RIGHT", wait=0.8)
    log("focus", focused()); key("DPAD_CENTER", wait=4); url = read_qr()
    if not check("the code is shown again", bool(url)): return
    u = urllib.parse.urlparse(url); run("adb", "forward", f"tcp:{u.port}", f"tcp:{u.port}"); base = f"https://127.0.0.1:{u.port}"
    def photo(name):
        global count
        count += 1; page.screenshot(path=os.path.join(OUT, f"{count:02d}-phone-{name}.jpg"), type="jpeg", quality=60); log("phone", name, page.url.replace(u.query, "..."), " / ".join(page.inner_text("body").split("\n"))[:600])
    with sync_playwright() as p:
        browser = p.chromium.launch(channel="chrome", args=["--no-sandbox"])
        page = browser.new_context(**p.devices["Pixel 7"], ignore_https_errors=True, locale="uk-UA").new_page()
        messages = []; page.on("console", lambda m: messages.append(m.text)); page.on("pageerror", lambda e: messages.append(repr(e)))
        page.goto(f"{base}{u.path}?{u.query}"); photo("connected")
        page.click("text=Канали"); page.wait_for_selector("#channels li"); page.click("text=Списки"); page.wait_for_load_state(); photo("lists")
        check("the phone sees the channel lists", "Тест" in page.inner_text("body"))
        # A real browser: curl doesn't tell where a form comes from
        page.fill("input[name=url]", "http://10.0.2.2:8000/list2.m3u"); page.fill("input[name=name]", "З браузера"); page.click("form[action='/iptv/add'] button"); page.wait_for_load_state(); photo("list-added")
        check("a list is added with the form", page.url == base + "/iptv", (page.url, page.inner_text("body")[:300])); page.wait_for_selector("#channels .name:has-text('Канал другого списку')", timeout=15000)
        page.goto(base + "/iptv/lists"); check("it's in the lists", "З браузера" in page.inner_text("body"), page.inner_text("body")[:500])
        page.click("form.list:has(b:text-is('З браузера')) button"); page.wait_for_load_state(); photo("list-removed"); check("it's removed with its button", "/iptv/lists" in page.url and "З браузера" not in page.inner_text("body") and "Тест" in page.inner_text("body"), (page.url, page.inner_text("body")[:500]))
        page.goto(base + "/pair/done"); page.click("text=Керувати плеєром"); page.wait_for_timeout(8000); photo("remote")
        time.sleep(3); check("the TV leaves the code screen", "PhonePair" not in top(), top())
        select_channel("Загальні", 1); key("DPAD_CENTER", wait=2); wait_playing("Перший канал", 30); page.wait_for_timeout(5000); photo("playing")
        # The player is behind the round button at the bottom
        page.mouse.click(page.viewport_size["width"] - 40, page.viewport_size["height"] - 40); page.wait_for_timeout(3000); photo("player")
        check("the phone knows what is played", "Перший канал" in page.inner_text("body"), page.inner_text("body")[:500])
        log("controls", page.evaluate("""() => [...document.querySelectorAll('button, [role=button], a, img, [data-bs-toggle]')].filter(e => e.offsetParent).map(e => e.tagName + '#' + e.id + '.' + e.className + ' ' + (e.title || e.alt || e.getAttribute('aria-label') || e.innerText || '')).join('\\n').slice(0, 6000)"""))
        browser.close()
    key("BACK", wait=2.5)

@step
def favorite():
    check("the channel is reached", select_channel("Загальні", 2), focused())
    for _ in range(4):
        # The simulated press is sometimes a little too short, and has no length at all on the old versions
        if version >= 30: sh("input keyevent --longpress KEYCODE_DPAD_CENTER")
        else:
            log(run("adb", "emu", "event", "send", "EV_KEY:232:1", "EV_SYN:0:0").strip()); time.sleep(0.9)
            log(run("adb", "emu", "event", "send", "EV_KEY:232:0", "EV_SYN:0:0").strip())
        time.sleep(2)
        if "VideoPlayerActivity" not in top(): break
        key("BACK", wait=2.5)
    shot("favorite"); t = texts(); log(top(), t)
    check("a long press adds to the favorites", any("Обрані" == x for x in t), t)
    if "VideoPlayerActivity" in top(): key("BACK", "BACK", wait=2)

@step
def tabs():
    log("start", focused(), "tabs shown", tabs_shown())
    for name in TABS:
        ok = open_tab(name); check(f"{name}: the tab opens", ok, (focused(), texts()[:12]))
        if not ok: shot("tab-error"); continue
        key("DPAD_DOWN", wait=1.5); a, shown = focused(), tabs_shown(); shot("in-" + str(TABS.index(name)))
        if focused_tab(): key("DPAD_DOWN", wait=1.5); a, shown = focused(), tabs_shown()
        log(name, "content focus", a, "tabs shown", shown)
        for i in range(4):
            key("DPAD_UP", wait=1.5); f, shown = focused_tab(), tabs_shown(); log("  up", i + 1, f or focused(), "tabs shown", shown)
            if f: break
        shot("out-" + str(TABS.index(name))); check(f"{name}: up returns to the tabs", f == name and shown, (f, shown))
    check("no crash in the tabs", "MainActivity" in top(), top())

@step
def settings():
    log(sh(f"pm revoke {PKG} android.permission.SYSTEM_ALERT_WINDOW; appops set {PKG} SYSTEM_ALERT_WINDOW default; appops get {PKG} SYSTEM_ALERT_WINDOW").strip())
    if "MainActivity" not in top(): sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(6)
    check("the More tab opens", open_tab("Більше")); key("DPAD_DOWN", wait=1.5); log("focus", focused())
    key("DPAD_CENTER", wait=4); shot("settings"); log(top(), texts())
    found = False
    for i in range(45):
        f = focused() or ""
        if "Продовжувати перегляд" in f: found = True; break
        key("DPAD_DOWN" if i else "DPAD_RIGHT", wait=0.4)
    shot("autoshow-setting"); check("the setting is reachable with the remote", found, focused())
    if not found: return
    key("DPAD_CENTER", wait=2.5); shot("autoshow-permission"); t = texts(); log(t)
    if version < 29: check("no permission is needed", PKG in top() and not any("Потрібен дозвіл" in x for x in t), t); check("the service is running", "AutoShowService" in sh(f"dumpsys activity services {PKG}")); return
    check("the permission is explained", any("Потрібен дозвіл" in x for x in t), t)
    log("focus", focused()); key("DPAD_CENTER", wait=4); shot("overlay-settings"); log(top(), focused(), texts()[:15])
    check("the screen of the permission opens", PKG not in top(), top())
    for i in range(12):
        f = focused() or ""
        if "Мій плеєр" in f: break
        if i > 6: log("in the list", f, window())
        key("DPAD_DOWN", wait=0.5)
    log("focus", focused()); key("DPAD_CENTER", wait=2); shot("overlay-allowed"); mode = sh(f"appops get {PKG} SYSTEM_ALERT_WINDOW").strip(); log(mode)
    if not check("the permission is given with the remote", "allow" in mode, mode): sh(f"appops set {PKG} SYSTEM_ALERT_WINDOW allow")
    for _ in range(4):
        if PKG in top(): break
        key("BACK", wait=1.5)
    log(sh(f"dumpsys activity services {PKG} | grep -E 'ServiceRecord|isForeground'").strip())
    check("the service is running", "AutoShowService" in sh(f"dumpsys activity services {PKG}"))
@step
def certificates():
    """The old TVs trust the servers using the newest certification authorities, for the lists and for the videos. The unknown authorities still aren't trusted"""
    phone, base = connected["phone"], connected["base"]; open_application(); quote = functools.partial(urllib.parse.quote, safe="")
    log("authorities of the system", sh("ls /system/etc/security/cacerts | wc -l").strip())
    for host, trusted in (("test-root-2022-rsa.ssl.com", True), ("good.gtsr4.demosite.pki.goog", True), ("untrusted-root.badssl.com", False)):
        here = run("curl", "-sSk", "-o", "/dev/null", "--max-time", "15", "-w", "%{http_code}", f"https://{host}/").strip()
        if not re.fullmatch(r"[1-5]\d\d", here): log(host, "doesn't answer", here[:200]); continue
        sh("logcat -c"); phone.open(base + "/iptv/add", {"url": f"https://{host}/", "epg": "", "name": host}); time.sleep(7); list_log = [l for l in journal() if "channel" in l]
        phone.open(f"{base}/play?id=0&path={quote(f'https://{host}/film.mp4')}"); time.sleep(9); t = texts(); question = any("You attempted to reach" in x for x in t); tls = [l.split("tls client: ")[-1].strip() for l in sh("logcat -d -v raw | grep 'tls client'").split("\n") if "tls client" in l]
        log(host, here, list_log, "question" if question else "no question", [l for l in tls if re.search("trusted CAs|ertificat", l)][:6], top())
        check(f"{host}: {'trusted' if trusted else 'not trusted'} for the lists", any("SSLHandshakeException" in l for l in list_log) != trusted, list_log)
        check(f"{host}: {'trusted' if trusted else 'not trusted'} for the videos", any("loaded" in l and "/data/" in l for l in tls) and any("verification failure" in l for l in tls) != trusted and question != trusted, (tls[:8], t[:6]))
        for _ in range(3):
            if "television.ui.MainActivity" in top(): break
            key("BACK", wait=2)
        m = re.search(r'name="id" value="([^"]+)"><div><b>' + re.escape(host) + "</b>", phone.open(base + "/iptv/lists")[1]); phone.open(base + "/iptv/remove", {"id": m.group(1)}) if m else log("not found", host)

@step
def leaving():
    """Leaving a channel which doesn't answer, at any time between two attempts: it must not come back by itself"""
    phone, base = connected["phone"], connected["base"]
    body = phone.open(base + "/iptv/channels")[1]; dead = re.search(r'"id":"(\w+)","name":"Мертвий канал"', body).group(1); alive = re.search(r'"id":"(\w+)","name":"Канал 6"', body).group(1)
    def choose(channel): return phone.open(base + "/iptv/play", {"id": channel, "group": "all"})
    sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(5)
    for _ in range(4):
        if "television.ui.MainActivity" in top(): break
        key("BACK", wait=2)
    for name, home in (("BACK", False), ("HOME", True)):
        for i in range(10):
            choose(dead); time.sleep(1.2 + i * 0.17)
            if "VideoPlayerActivity" not in top(): check(f"{name} {i}: the player is open", False, top())
            sh(f"input keyevent KEYCODE_{name}"); time.sleep(3.2); t = top(); log(name, i, t)
            if not check(f"{name} {i}: the player doesn't come back", ("tvlauncher" if home else "television.ui.MainActivity") in t, t): shot("came-back"); key("BACK", wait=2)
    sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(4)
    choose(alive); wait_playing("Канал 6", 20); time.sleep(2)
    for i in range(5):
        sh("input keyevent KEYCODE_CHANNEL_UP KEYCODE_BACK"); time.sleep(3); t = top(); check(f"a channel chosen just before leaving isn't opened {i}", "MainActivity" in t, t)
        choose(alive); wait_playing("Канал 6", 20); time.sleep(1)
    key("BACK", wait=2.5); s, body = phone.open(base + "/iptv/now"); check("nothing is playing anymore", '"playing":null' in body, body)

@step
def wake_up():
    key("HOME", wait=3); log(top()); shot("home-before-sleep")
    sh("cmd media_session dispatch stop"); time.sleep(2); log("before", session())
    key("SLEEP", wait=6); log(sh("dumpsys power | grep -E 'mWakefulness='").strip())
    key("WAKEUP", wait=2); shot("wake-1"); time.sleep(10); shot("wake-2"); log(top(), session())
    check("the last channel opens after the standby", "VideoPlayerActivity" in top() and playing()[0], (top(), session()))
    check("with its name", "канал" in (session()[1] or "").lower(), session()[1])

@step
def standby_while_playing():
    sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(5); log(top())
    if "VideoPlayerActivity" in top(): key("BACK", wait=2.5)
    check("the channel is reached", select_channel("Загальні", 2), focused()); key("DPAD_CENTER", wait=2); wait_playing("Другий канал HD", 30); time.sleep(22)
    key("SLEEP", wait=8); log("asleep", session(), sh("dumpsys power | grep -E 'mWakefulness='").strip())
    key("WAKEUP", wait=12); shot("awake"); log(top(), session())
    check("the channel is still there after the standby", "VideoPlayerActivity" in top() and playing()[0] and current() == "Другий канал HD", (top(), session()))
    key("HOME", wait=2)

@step
def reboot():
    sh("appops write-settings"); time.sleep(2)
    restart(); log("booted", sh(f"appops get {PKG} SYSTEM_ALERT_WINDOW").strip()); time.sleep(3)
    for i in range(12):
        time.sleep(5)
        if "VideoPlayerActivity" in top(): break
    time.sleep(5); shot("after-reboot"); log(top(), session())
    check("the last channel opens after a restart", "VideoPlayerActivity" in top() and playing()[0], (top(), session()))
    if connected:
        port = connected["base"].rsplit(":", 1)[1]; run("adb", "forward", f"tcp:{port}", f"tcp:{port}")
        s, body = connected["phone"].open(connected["base"] + "/iptv/now"); log(s, body); check("the phone is still connected and knows the channel", s == 200 and '"playing":"' in body, (s, body))
        s, body = connected["phone"].open(connected["base"] + "/iptv/channels"); check("and sees the channels", s == 200 and "Перший канал" in body, (s, body[:300]))

@step
def loop():
    key("HOME", wait=2); run("adb", "push", os.path.join(MEDIA, "loop.mp4"), "/sdcard/Movies/loop.mp4")
    log(sh(f"am start -a android.intent.action.VIEW -d file:///sdcard/Movies/loop.mp4 -t video/mp4 {PKG}").strip()); time.sleep(6); shot("file"); log(top(), session())
    key("HOME", wait=2); sh("cmd media_session dispatch stop"); time.sleep(20)
    key("SLEEP", wait=5); key("WAKEUP", wait=8); shot("file-after-wake"); log(top(), session())
    check("the last video plays after the standby", playing()[0] and "VideoPlayerActivity" in top(), (top(), session()))
    time.sleep(16); a = playing(); shot("file-loop"); log(a)
    check("and plays again after its end", a[0] and "VideoPlayerActivity" in top(), (top(), a))

@step
def without_animations():
    """Many people disable the animations on a slow TV"""
    sh("settings put global animator_duration_scale 0"); sh(f"am force-stop {PKG}")
    sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(8)
    ok = open_tab("Канали"); key("DPAD_DOWN", wait=1.5); a, shown = focused(), tabs_shown(); log("content focus", a, "tabs shown", shown)
    for i in range(12):
        key("DPAD_UP", wait=1); f, shown = focused_tab(), tabs_shown(); log("  up", i + 1, f or focused(), "tabs shown", shown)
        if f: break
    shot("without-animations"); check("up returns to the tabs without animations", ok and f == "Канали" and shown, (ok, f, shown))
    sh("settings put global animator_duration_scale 1")

@step
def diagnostics():
    """What the user can send when something doesn't work. The TV has been turned off and on before it"""
    phone, base = connected["phone"], connected["base"]
    phone.open(base + "/iptv/add", {"url": "http://10.0.2.2:8000/secret.m3u?username=SecretUser&password=SecretPass", "epg": "", "name": "Таємний"}); time.sleep(4)
    ids = {name: i for i, name in re.findall(r'"id":"(\w+)","name":"([^"]+)"', phone.open(base + "/iptv/channels")[1])}
    for name in ("Мертвий канал з паролем", "Канал з паролем"): log(name, phone.open(base + "/iptv/play", {"id": ids[name], "group": "all"})[0]); time.sleep(9)
    a = time.time(); s, body = phone.open(base + "/iptv/diagnostics", None, "--max-time", "60"); log("made in", round(time.time() - a, 1), "s")
    m = re.search(r"<textarea[^>]*>(.*)</textarea>", body, re.S); report = html.unescape(m.group(1)) if m else ""
    open(os.path.join(OUT, "..", "diagnostics.txt"), "w", encoding="utf-8").write(report); log(len(report), "characters")
    check("the report opens", s == 200 and len(report) > 2000, (s, body[:300]))
    check("nothing is missing in it", "Unavailable" not in report, [l for l in report.splitlines() if "Unavailable" in l])
    for text in ("== TV\n", "Android " + sh("getprop ro.build.version.release").strip(), ": Канал з паролем", "The channel has stopped", "Playing after", "Playing: true", "Video: ", "waiting: true"): check(f"it tells: {text.strip()}", text in report)
    for text in ("Screen on", "Screen off", "Auto-show: opening", "Shown: VideoPlayerActivity") + (("BOOT_COMPLETED",) if not chosen or "reboot" in chosen else ()): check(f"it remembers: {text}", text in report)
    leaks = [l for l in report.splitlines() if re.search(r"Secret|:8000|secret\.m3u|two\.ts|list\.m3u", l)]; check("it has no address and no password", not leaks, leaks[:10])
    for i in re.findall(r'value="([^"]+)"[^>]*>\s*<div><b>Таємний', phone.open(base + "/iptv/lists")[1]): phone.open(base + "/iptv/remove", {"id": i})
    key("BACK", wait=2.5)

@step
def upgrade():
    """The next version, with the channels and the phone of the previous one. Only on demand, after install_old"""
    global old
    old = False; log(run("adb", "install", "-r", APK, timeout=300).strip()); named.clear(); key("HOME", wait=3); sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(9); shot("upgraded"); t = texts(); log(top(), t)
    check("the channels are still there", any("Перший канал" in x for x in t), t)
    if left:
        f = focused(); check("the series left with the previous version is offered", f == f"{CONTINUE} | {left[0]}", f); key("DPAD_CENTER", wait=2); ok = wait_playing(left[0], 40); seen = picture(40); log("continued at", progress(), play_queue(), "picture after", seen); check("and goes on", ok and seen is not None, session()); leave()
    s, body = connected["phone"].open(connected["base"] + "/iptv/channels"); check("the phone is still connected", s == 200 and "Перший канал" in body, (s, body[:300]))
    s, body = connected["phone"].open(connected["base"] + "/iptv/diagnostics"); check("the diagnostics are there", s == 200 and "== Events" in body, (s, body[:300]))

@step
def about():
    """The only screen which tells that the application comes from VLC"""
    check("the More tab opens", open_tab("Більше")); key("DPAD_DOWN", wait=1.5)
    for _ in range(4):
        if (focused() or "").startswith("Про програму"): break
        key("DPAD_RIGHT", wait=0.8)
    before = set(named); key("DPAD_CENTER", wait=3); shot("about"); t = texts(); log(top(), t)
    check("the application says where it comes from", "AboutActivity" in top() and any("форк VLC" in x for x in t), t)
    named.clear(); named.update(before); key("BACK", wait=2)

def can_read_files():
    if version >= 30 and "MANAGE_EXTERNAL_STORAGE: allow" in sh(f"appops get --uid {PKG} MANAGE_EXTERNAL_STORAGE") + sh(f"appops get {PKG} MANAGE_EXTERNAL_STORAGE"): return True
    return bool(re.search(r"READ_(EXTERNAL_STORAGE|MEDIA_VIDEO): granted=true", sh("dumpsys package " + PKG)))

@step
def file_access():
    """Only the tabs which show the files ask for the access to them"""
    run("adb", "push", os.path.join(MEDIA, "loop.mp4"), "/sdcard/Movies/loop.mp4"); sh("am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Movies/loop.mp4")
    if can_read_files(): log("already given"); return
    if "television.ui.MainActivity" not in top(): sh(f"monkey -p {PKG} -c android.intent.category.LEANBACK_LAUNCHER 1"); time.sleep(6)
    check("the Video tab opens", open_tab("Відео")); key("DPAD_DOWN", wait=1.5)
    if "Надати дозвіл" not in (focused() or ""): key("DPAD_DOWN", wait=1.5)
    f = focused() or ""; shot("no-file-access"); check("it offers to give the access", "Надати дозвіл" in f, (f, texts()))
    key("DPAD_CENTER", wait=4)
    for i in range(24):
        f, t = focused() or "", texts(); log(top(), "|", f, "|", t[:8])
        if can_read_files(): break
        # The last choice of our dialog, then the application in the list of the system, or the first answer of its question
        ours = "Дозволи" in t and PKG in top(); listed = "com.android.tv.settings" in top() and "Мій плеєр" in t
        if ours and "усіх файлів" not in f or listed and "Мій плеєр" not in f: key("DPAD_DOWN", wait=1)
        else: shot("file-access"); key("DPAD_CENTER", wait=3)
    check("the access is given with the remote", can_read_files(), sh(f"appops get {PKG}"))
    for _ in range(5):
        if "television.ui.MainActivity" in top() and tabs_shown(): break
        key("BACK", wait=2)
    log(top(), focused()); t = wait_text("loop", 40); shot("files"); check("the videos of the device are shown", bool(t), texts())

make_media()
server = http.server.ThreadingHTTPServer(("0.0.0.0", 8000), Handler); threading.Thread(target=server.serve_forever, daemon=True).start()
rtsp = socketserver.ThreadingTCPServer(("0.0.0.0", 8600), Rtsp); rtsp.daemon_threads = True; threading.Thread(target=rtsp.serve_forever, daemon=True).start()
log(run("adb", "root").strip()); time.sleep(3); run("adb", "wait-for-device")
steps = [install, first_launch, pairing, channels, upgrade, arrival, play, fast_switching, unstable, numbers, previous_channel, programs, list_over_video, many_channels, phone_channels, device_requests, sent_episodes, going_back, sent_lists, subtitles, subtitles_sync, subtitles_of_another_version, sent_anywhere, series_lists, live_connection, certificates, episodes, user_agent, phone_browser, favorite, tabs, about, typed_address, search, settings, leaving, wake_up, standby_while_playing, reboot, diagnostics, file_access, loop, without_animations]
# "[steps: install, first_launch, pairing, ...]" in the message of the commit runs only these ones, in this order. Without settings,
# the last playback isn't started again after the standby
chosen = re.findall(r"\w+", os.environ.get("STEPS", ""))
if not chosen: steps.remove(upgrade)
by_name = {f.__name__: f for f in [install_with_files, install_old, install_for_tv, leave_series] + steps + [stress]}
for f in [by_name[name] for name in chosen] if chosen else steps: f()
check("no crash at all", not fatal)
check("VLC is only named in the About screen", not named, named)
# See application/decoder: how many times libVLC would have been blocked
log("decoder", decoder)
if not chosen or {"play", "stress"} & set(chosen): check("libVLC opens its decoder with application/decoder", "Opened by libVLC" in decoder, decoder)
log("RESULT", "all good" if not failures else "failed: " + "; ".join(failures))
sys.exit(1 if failures else 0)
